package com.tv.overlay;

import android.annotation.TargetApi;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * 参考 Aerial 的通知监听保活：本服务只是系统重新绑定时的「唤醒点」，不读取任何通知内容。
 *
 * 小米/澎湃OS 待机强停第三方应用后，无障碍服务会被系统从启用列表移除且不会自动恢复，
 * 但通知监听授权会保留；进程被杀后系统会重新绑定本服务，这里借机把悬浮窗服务拉回来。
 * 需要在系统「通知使用权」里开启本应用（部分电视设置里叫「通知监听」）。
 */
@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR2)
public class OverlayNotificationListenerService extends NotificationListenerService {

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** 绑定后隔一会儿再试几次，防止绑定早于桌面 / 窗口服务就绪；8 秒节流在 reviveIfNeeded 内部 */
    private final long[] retryDelays = {500L, 3000L, 10000L, 30000L, 60000L};

    private final Runnable reviveTask = new Runnable() {
        @Override
        public void run() {
            if (!RevivalSetup.supportsKeepAlive()) return;
            // Aerial 式守护：先补回/重绑无障碍，再拉起悬浮窗
            OverlayAccessibilityService.guardNow(OverlayNotificationListenerService.this);
            OverlayService.reviveIfNeeded(OverlayNotificationListenerService.this);
        }
    };

    private void scheduleRevive() {
        handler.removeCallbacks(reviveTask);
        if (!RevivalSetup.supportsKeepAlive()) return;
        for (long d : retryDelays) {
            handler.postDelayed(reviveTask, d);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!RevivalSetup.supportsKeepAlive()) return;
        OverlayAccessibilityService.watchEnabledList(this);
        // 部分电视开机只绑定服务、不上报 onListenerConnected，这里也主动试
        scheduleRevive();
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        if (!RevivalSetup.supportsKeepAlive()) return;
        OverlayAccessibilityService.watchEnabledList(this);
        OverlayAccessibilityService.guardNow(this);
        scheduleRevive();
        OverlayService.reviveIfNeeded(this);
    }

    /** 通知到来只是顺手检查一次；完全不读取通知内容 */
    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (!RevivalSetup.supportsKeepAlive()) return;
        OverlayAccessibilityService.guardNow(this);
        OverlayService.reviveIfNeeded(this);
    }

    /** Android 5.0 以前这是抽象方法，必须实现；同样不读取任何通知内容 */
    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(reviveTask);
        super.onDestroy();
    }
}