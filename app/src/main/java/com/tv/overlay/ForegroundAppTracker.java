package com.tv.overlay;

import android.annotation.SuppressLint;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;

/**
 * 跟踪当前前台应用包名（用于估算当前应用的实时下行码率）。
 *
 * 使用 UsageStatsManager.queryEvents()（Android 5.0+，通常需要「使用情况访问」权限），
 * 只读取应用切换事件里的事件包名，不读取界面内容，也不涉及无障碍服务。
 * 查询失败或没有权限时返回 null，悬浮窗的码率位会显示 --，不影响其他功能。
 */
@SuppressLint({"NewApi", "InlinedApi"})
final class ForegroundAppTracker {

    private long lastQueryEnd = 0L;
    private String lastPackage = null;

    String update(Context ctx, long now) {
        try {
            UsageStatsManager usm =
                    (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return lastPackage;

            long start;
            if (lastQueryEnd <= 0L) {
                // 服务刚起来时先向前看 24 小时，避免用户已在播放中却读不到前台应用
                start = Math.max(0L, now - 24L * 60L * 60L * 1000L);
            } else {
                start = Math.max(0L, lastQueryEnd - 1500L);
            }

            UsageEvents events = usm.queryEvents(start, now);
            if (events != null) {
                UsageEvents.Event ev = new UsageEvents.Event();
                long bestTs = -1L;
                String bestPkg = null;
                while (events.hasNextEvent()) {
                    if (!events.getNextEvent(ev)) break;
                    if (ev.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                        String pkg = ev.getPackageName();
                        long ts = ev.getTimeStamp();
                        if (pkg != null && ts >= bestTs) {
                            bestTs = ts;
                            bestPkg = pkg;
                        }
                    }
                }
                if (bestPkg != null) lastPackage = bestPkg;
            }
            lastQueryEnd = now;
        } catch (Throwable ignored) {
        }
        return lastPackage;
    }
}