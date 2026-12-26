package com.tv.overlay;

import java.util.Locale;

/** 速率 / 流量格式化 */
public final class Fmt {

    private Fmt() {
    }

    /** 1234567 -> "1.23 MB/s" */
    public static String speed(long bytesPerSec) {
        if (bytesPerSec < 0) return "--";
        double v = bytesPerSec;
        if (v < 1024) {
            return String.format(Locale.US, "%d B/s", (long) v);
        } else if (v < 1024 * 1024) {
            double k = v / 1024.0;
            return k < 10 ? String.format(Locale.US, "%.2f KB/s", k)
                    : String.format(Locale.US, "%.1f KB/s", k);
        } else if (v < 1024L * 1024 * 1024) {
            double m = v / (1024.0 * 1024.0);
            return m < 10 ? String.format(Locale.US, "%.2f MB/s", m)
                    : String.format(Locale.US, "%.1f MB/s", m);
        } else {
            return String.format(Locale.US, "%.2f GB/s", v / (1024.0 * 1024.0 * 1024.0));
        }
    }

    /** 累计流量 1234567 -> "1.18 MB" */
    public static String volume(long bytes) {
        if (bytes < 0) return "--";
        if (bytes < 1024) return bytes + " B";
        double k = bytes / 1024.0;
        if (k < 1024) return String.format(Locale.US, "%.1f KB", k);
        double m = k / 1024.0;
        if (m < 1024) return String.format(Locale.US, "%.1f MB", m);
        double g = m / 1024.0;
        return String.format(Locale.US, "%.2f GB", g);
    }

    /** 悬浮窗用的速率：KB/s 起保留 1 位小数，数字与单位之间留空格，列宽由悬浮窗紧凑锁定 */
    public static String speedForOverlay(long bytesPerSec) {
        if (bytesPerSec < 0) return "--";
        double v = bytesPerSec;
        if (v < 1024) return Math.round(v) + " B/s";
        if (v < 1024 * 1024) return String.format(Locale.US, "%.1f KB/s", v / 1024.0);
        if (v < 1024L * 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB/s", v / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.1f GB/s", v / (1024.0 * 1024.0 * 1024.0));
    }

    /** 悬浮窗用的码率：最多保留 1 位小数，数字与单位之间留空格 */
    public static String bitrateForOverlay(long bitsPerSec) {
        if (bitsPerSec <= 0L) return "--";
        if (bitsPerSec < 1000L) return bitsPerSec + " bps";
        if (bitsPerSec < 1_000_000L) {
            return trimNumber(bitsPerSec / 1000.0, 1) + " Kbps";
        }
        double mbps = bitsPerSec / 1_000_000.0;
        return trimNumber(mbps, 1) + " Mbps";
    }

    /** 码率：字节/秒 → Mbps（1 Mbps = 1,000,000 bit/s） */
    public static String bitrate(long bytesPerSec) {
        if (bytesPerSec < 0) return "--";
        double mbps = bytesPerSec * 8.0 / 1000000.0;
        if (mbps < 100.0) return String.format(Locale.US, "%.1fMbps", mbps);
        return String.format(Locale.US, "%.0fMbps", mbps);
    }

    /** 播放器上报的精确码率：bit/s → Mbps / Kbps / bps（1 Mbps = 1,000,000 bit/s） */
    public static String bitrateBps(long bitsPerSec) {
        if (bitsPerSec <= 0L) return "--";
        if (bitsPerSec < 1000L) return bitsPerSec + "bps";
        if (bitsPerSec < 1_000_000L) {
            return trimNumber(bitsPerSec / 1000.0, 2) + "Kbps";
        }
        double mbps = bitsPerSec / 1_000_000.0;
        if (mbps < 10.0) return trimNumber(mbps, 2) + "Mbps";
        if (mbps < 100.0) return trimNumber(mbps, 1) + "Mbps";
        return String.format(Locale.US, "%.0fMbps", mbps);
    }

    /** 缓冲时长：毫秒 → 1m06s / 6s / 1h02m03s */
    public static String durationMs(long ms) {
        if (ms < 0L) return "--";
        long totalSec = Math.round(ms / 1000.0);
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0L) {
            return String.format(Locale.US, "%dh%02dm%02ds", h, m, s);
        }
        if (m > 0L) {
            return String.format(Locale.US, "%dm%02ds", m, s);
        }
        return s + "s";
    }

    private static String trimNumber(double v, int maxDecimals) {
        String s = String.format(Locale.US, "%." + maxDecimals + "f", v);
        if (s.indexOf('.') >= 0) {
            while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
            if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
