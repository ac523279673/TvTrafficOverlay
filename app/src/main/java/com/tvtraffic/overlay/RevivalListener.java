package com.tvtraffic.overlay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;

/**
 * 进程被固件强杀后的复活通道，实现思路借鉴 Aerial 的 {@code RevivalListener}。
 *
 * 小米 / 澎湃 OS 等定制固件在待机或回桌面时会批量 force-stop 第三方应用：
 * 无障碍服务的授权会被一并清掉，而通知监听服务的授权系统会保留，并在进程死亡后重新绑定。
 * 这个重绑就是少数能可靠把应用拉回来的时机，本服务只借它做复活触发，不读取、不展示任何通知。
 *
 * 分层对应：
 *  - 窗口脱离（进程存活、视图被桌面层收走）：由 {@link OverlayService} 的看门狗重挂；
 *  - 进程被杀（窗口随进程销毁）：前台服务 START_STICKY + 开机广播先兜底，
 *    本监听服务在系统重绑后按退避节奏把悬浮窗服务重新拉起。
 */
public class RevivalListener extends NotificationListenerService {

    /** 与 Aerial 一致的退避节奏：5s、5s、10s、15s、30s、60s，最后一轮再复查一次 */
    private static final long[] RETRY_DELAYS_MS = {
            5000L, 5000L, 10000L, 15000L, 30000L, 60000L
    };
    private static final long FINAL_CHECK_DELAY_MS = 5000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean recovering;
    private boolean destroyed;
    private int attempt;
    private BroadcastReceiver unlockReceiver;
    private boolean watchingUnlock;

    private final Runnable check = new Runnable() {
        @Override
        public void run() {
            checkGuard();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        // 部分固件在开机未解锁阶段就绑定服务，onListenerConnected 可能缺失；
        // 再监听一次解锁广播，两条路径都能触发复活检查。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            unlockReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    startRecovery();
                }
            };
            try {
                registerReceiver(unlockReceiver, new IntentFilter(Intent.ACTION_USER_UNLOCKED));
                watchingUnlock = true;
            } catch (Throwable ignored) {
            }
        }
        startRecovery();
    }

    @Override
    public void onListenerConnected() {
        if (destroyed) return;
        startRecovery();
    }

    private void startRecovery() {
        if (destroyed || recovering) return;
        recovering = true;
        attempt = 0;
        handler.removeCallbacks(check);
        handler.postDelayed(check, RETRY_DELAYS_MS[0]);
    }

    private void checkGuard() {
        if (destroyed || !recovering) return;

        // 服务还活着：本轮复活结束，等待下一次系统重绑
        if (OverlayService.running) {
            finishRecovery();
            return;
        }
        if (attempt >= RETRY_DELAYS_MS.length) {
            finishRecovery();
            return;
        }

        attempt++;
        Prefs prefs = new Prefs(this);
        // 只在用户上次确实开着悬浮窗、且悬浮窗权限仍在时拉起，避免后台空跑
        if (prefs.enabled() && Compat.canDrawOverlays(this)) {
            try {
                OverlayService.start(this);
            } catch (Throwable ignored) {
            }
        }

        long delay = attempt < RETRY_DELAYS_MS.length
                ? RETRY_DELAYS_MS[attempt] : FINAL_CHECK_DELAY_MS;
        handler.postDelayed(check, delay);
    }

    private void finishRecovery() {
        recovering = false;
        handler.removeCallbacks(check);
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        recovering = false;
        handler.removeCallbacks(check);
        if (watchingUnlock && unlockReceiver != null) {
            try {
                unregisterReceiver(unlockReceiver);
            } catch (Throwable ignored) {
            }
        }
        watchingUnlock = false;
        super.onDestroy();
    }
}
