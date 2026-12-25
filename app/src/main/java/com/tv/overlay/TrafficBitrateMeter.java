package com.tv.overlay;

import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * 通用视频码率兜底（v1.13）。
 *
 * Android 15 对其它 uid 隐藏 TrafficStats（返回 -1），因此这里不直接调用 TrafficStats：
 * 由 root 进程内的只读 watcher（dumpsys netstats 的 mAppUidStatsMap）或 Shizuku 路线
 * 的只读 dumpsys 提供当前视频应用的累计接收字节快照，这里按最近约 6 秒的增量计算平均接收速率，
 * 作为拿不到容器/播放器整体码率时的实时码率兜底。只统计当前视频应用自己的 uid，不使用整机网速。
 */
final class TrafficBitrateMeter {

    private static final long WINDOW_MS = 6000L;
    private static final long HOLD_MS = 5000L;
    private static final long MIN_TOTAL_DT_MS = 900L;

    private static volatile String lastDebug = "未采样";
    private static volatile String loggedDebug = "";

    private String pkg;
    private long lastRx = -1L;
    private long lastElapsed;
    private long holdBps;
    private long holdAt;
    /** {elapsedMs, bytesDelta, dtMs} */
    private final ArrayDeque<long[]> samples = new ArrayDeque<long[]>();

    static String lastDebugText() {
        return lastDebug;
    }

    private static void publishDebug(String msg) {
        lastDebug = msg;
        if (!msg.equals(loggedDebug)) {
            loggedDebug = msg;
            Log.i("TvTrafficMeter", msg);
        }
    }

    /**
     * @param packageName 当前视频应用包名
     * @param rxBytes 该应用累计接收字节快照（>=0 有效；-1 表示当前无快照）
     * @return 最近 6 秒平均接收速率（bps）；0 表示暂不可用
     */
    synchronized long sample(String packageName, long rxBytes) {
        if (packageName == null || packageName.length() == 0) {
            reset();
            publishDebug("无前台视频应用");
            return 0L;
        }
        if (!packageName.equals(pkg)) {
            reset();
            pkg = packageName;
        }
        long now = SystemClock.elapsedRealtime();
        if (rxBytes < 0L) {
            if (holdBps > 0L && now - holdAt <= HOLD_MS) {
                publishDebug(pkg + " 暂无快照 hold=" + fmtBps(holdBps));
                return holdBps;
            }
            publishDebug(pkg + " 暂无接收字节快照");
            return 0L;
        }
        if (lastRx >= 0L && rxBytes >= lastRx) {
            long dt = now - lastElapsed;
            if (dt >= 250L) {
                long delta = rxBytes - lastRx;
                samples.addLast(new long[]{now, delta, dt});
            }
        }
        lastRx = rxBytes;
        lastElapsed = now;
        prune(now);

        long totalBytes = 0L;
        long totalDt = 0L;
        for (long[] s : samples) {
            totalBytes += s[1];
            totalDt += s[2];
        }
        if (totalDt >= MIN_TOTAL_DT_MS) {
            long avg = totalDt > 0 ? Math.round((double) totalBytes * 1000.0 / totalDt) : 0L;
            if (avg >= 30000L && avg <= 500000000L) {
                holdBps = avg;
                holdAt = now;
                publishDebug(pkg + " rx=" + rxBytes + " avg=" + fmtBps(avg)
                        + " window=" + totalDt + "ms");
                return avg;
            }
            holdBps = 0L;
        }
        if (holdBps > 0L && now - holdAt <= HOLD_MS) {
            publishDebug(pkg + " rx=" + rxBytes + " hold=" + fmtBps(holdBps));
            return holdBps;
        }
        publishDebug(pkg + " rx=" + rxBytes + " 速率不足");
        return 0L;
    }

    synchronized void reset() {
        pkg = null;
        lastRx = -1L;
        lastElapsed = 0L;
        holdBps = 0L;
        holdAt = 0L;
        samples.clear();
    }

    private void prune(long now) {
        while (!samples.isEmpty() && now - samples.peekFirst()[0] > WINDOW_MS) {
            samples.removeFirst();
        }
    }

    private static String fmtBps(long bps) {
        double mbps = bps / 1000000.0;
        if (mbps >= 1.0) return String.format(Locale.US, "%.2fMbps", mbps);
        return Math.round(bps / 1000.0) + "Kbps";
    }
}
