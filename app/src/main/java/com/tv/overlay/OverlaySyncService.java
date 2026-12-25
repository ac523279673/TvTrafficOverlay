package com.tv.overlay;

import android.accounts.Account;
import android.content.AbstractThreadedSyncAdapter;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.Intent;
import android.content.SyncResult;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 参考 Aerial 的同步适配器保活：账号挂在 settings 授权下，系统任何设置写入
 * （包括系统把本应用的无障碍服务从 enabled_accessibility_services 移除）后约 30 秒，
 * SyncManager 会跑一次本地同步。同步任务属于系统，应用被强停后仍然保留。
 *
 * 这里不传输任何真实数据，只做三件事：
 *  1) 仍处于「悬浮窗开启」状态时，如果之前开过无障碍且拿到 WRITE_SECURE_SETTINGS，尝试把无障碍服务写回启用列表；
 *  2) 检查悬浮窗服务是否还活着，不在就拉起；
 *  3) 顺便请求系统重新绑定通知监听服务（若通知监听不可用则靠同步框架本身）。
 */
public class OverlaySyncService extends android.app.Service {

    private AbstractThreadedSyncAdapter adapter;

    @Override
    public void onCreate() {
        super.onCreate();
        adapter = new Adapter(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        if (adapter == null) adapter = new Adapter(this);
        return adapter.getSyncAdapterBinder();
    }

    private static final class Adapter extends AbstractThreadedSyncAdapter {

        Adapter(Context context) {
            super(context, true);
        }

        @Override
        public void onPerformSync(Account account, Bundle extras, String authority,
                                  ContentProviderClient provider, SyncResult syncResult) {
            final Context ctx = getContext();
            if (ctx == null || !RevivalSetup.isUserUnlocked(ctx)
                    || !RevivalSetup.supportsKeepAlive()) return;
            try {
                final Prefs prefs = new Prefs(ctx);
                if (!prefs.anyOverlayEnabled()) return;

                // Aerial 式守护：同步线程本身在后台，直接补回启用列表；设置还在但没绑定时摘下再写回
                if (prefs.accessibilityUsed()) {
                    OverlayAccessibilityService.guardOnBackground(ctx);
                }

                if (OverlayService.running || OverlayService.hasInstance()) return;
                RevivalSetup.requestNotificationRebind(ctx);

                final Handler main = new Handler(Looper.getMainLooper());
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        OverlayService.reviveIfNeeded(ctx);
                    }
                });
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        OverlayService.reviveIfNeeded(ctx);
                    }
                }, 5000L);
            } catch (Throwable ignored) {
            }
        }
    }
}