package com.tv.overlay;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机自启：开机完成后（或本应用升级后）自动恢复悬浮窗。
 * 前提是上次关闭前悬浮窗是开着的，且「开机自启」开关没有被关掉。
 *
 * 电视开机时窗口服务 / 桌面可能还没就绪，直接 addView 会失败；
 * 所以开机后除了让服务延迟 8 秒并退避重试外，这里再用 AlarmManager
 * 排两次延时重试广播兜底（万一开机阶段进程被 ROM 清掉）。
 */
public class BootReceiver extends BroadcastReceiver {

    /** 开机后延时重试用的内部广播（显式组件，不需要在清单里声明 intent-filter） */
    public static final String ACTION_BOOT_RETRY = "com.tv.overlay.BOOT_RETRY";

    private static final int REQ_RETRY_1 = 1001;
    private static final int REQ_RETRY_2 = 1002;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null || intent.getAction() == null ? "" : intent.getAction();
        boolean bootAction = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action);
        boolean retryAction = ACTION_BOOT_RETRY.equals(action);

        Prefs prefs = new Prefs(context);
        if (!prefs.autoStart() || !prefs.anyOverlayEnabled()) return;
        if (!Compat.canShowOverlay(context)) return;

        // Aerial 式守护：仅 Android 6.0+ 启用小米电视 / 澎湃 OS 保活
        OverlayAccessibilityService.guardNow(context);

        if (bootAction) {
            scheduleRetry(context, 25000L, REQ_RETRY_1);
            scheduleRetry(context, 90000L, REQ_RETRY_2);
            // Android 6.0+ 确保同步保活账号已注册；旧系统会清理遗留账号
            RevivalSetup.ensureSync(context);
            if (RevivalSetup.supportsKeepAlive()) {
                // 主动请求重绑通知监听，逼系统回调一次 onListenerConnected（Android 7.0+）
                RevivalSetup.requestNotificationRebind(context);
            }
        }

        try {
            // 开机 / 重试场景延后 8 秒拉起，等 Launcher 和窗口服务就绪；
            // 服务内部失败会自动退避重试，不再把「已开启」状态清掉
            OverlayService.start(context, bootAction || retryAction);
        } catch (Throwable ignored) {
            // 部分电视会拦截后台启动前台服务，静默失败即可
        }
    }

    private static void scheduleRetry(Context context, long delayMs, int reqCode) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(context, BootReceiver.class);
            i.setAction(ACTION_BOOT_RETRY);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(context, reqCode, i, flags);
            long triggerAt = System.currentTimeMillis() + delayMs;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                // 不需要精确闹钟权限，Doze 下也允许触发
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        } catch (Throwable ignored) {
        }
    }
}