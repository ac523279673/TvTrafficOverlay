package com.tv.overlay;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Locale;

/**
 * Root 直读路线（v1.13）。
 *
 * 当画面信息通过 root 开启时，在后台以 root 身份运行 {@link RootMemProbe} watcher：
 * 面向任意前台视频应用（v1.13 起不再只限飞牛TV），读取整体码率、帧率、位深、像素格式：
 *  - 直读 Media3/ExoPlayer 等播放器当前 Format：整体码率 = 当前视频轨码率 + 音频轨码率；
 *  - 兼容播放器进程内已有媒体元数据/码率字符串（如飞牛TV 播放信息）；
 *  - 本地视频读取进程打开的媒体文件整体码率（文件大小 × 8 / 时长）；
 *  - 拿不到真实码率时显示 --，不再用整机/应用流量速率估算。
 * 画面模式 / 分辨率 / 解码器由 SurfaceFlinger 实际画面给出（见 SystemCaptureProbe）。
 *
 * 只在 SurfaceFlinger 检测到前台视频层时运行；视频层消失立即停止并清空结果。
 */
final class RootCaptureProbe {

    static final String FNTV_PACKAGE = "com.trim.tv";
    static final long RESULT_MAX_AGE_MS = 6000L;
    private static final long TICK_MS = 500L;
    private static final long STALE_MS = 8000L;

    private static volatile Result lastResult;
    private static volatile String lastStatus = "未启动 root 直读";
    /** 当前检测到正在显示视频的前台应用包名；null 表示没有视频画面 */
    private static volatile String targetPackage;
    /** SystemCaptureProbe 最近一次检测到的视频应用包名 */
    private static volatile String detectedPackage;
    /** 无障碍上报的飞牛TV 播放页是否在前台（仅用于快速启动诊断） */
    private static volatile boolean targetForeground = false;
    private static volatile long trafficRxBytes = -1L;
    private static volatile long trafficRxAt = 0L;
    private static volatile String trafficRxPkg;

    private final Context ctx;
    private final Prefs prefs;
    private final Runnable onChange;
    private final Handler mainHandler;
    private HandlerThread thread;
    private Handler handler;
    private volatile boolean started;
    private Process proc;
    private Thread readerThread;
    private long lastLineAt;
    private long nextAttemptAt;
    private int failures;
    private boolean sawOutput;
    private boolean permissionDenied;
    private String runningPackage;

    static final class Result {
        final String packageName;
        final float fps;
        final long bitrateBps;
        /** 当前视频轨码率，未知为 -1 */
        final long videoBitrateBps;
        /** 当前音频轨码率，未知为 -1 */
        final long audioBitrateBps;
        final long localBitrateBps;
        final long trafficRxBytes;
        final int bitDepth;
        final String pixelFormat;
        final long sampledAt;

        Result(String packageName, float fps, long bitrateBps,
               long videoBitrateBps, long audioBitrateBps, long localBitrateBps,
               long trafficRxBytes, int bitDepth, String pixelFormat, long sampledAt) {
            this.packageName = packageName;
            this.fps = fps;
            this.bitrateBps = bitrateBps;
            this.videoBitrateBps = videoBitrateBps;
            this.audioBitrateBps = audioBitrateBps;
            this.localBitrateBps = localBitrateBps;
            this.trafficRxBytes = trafficRxBytes;
            this.bitDepth = bitDepth;
            this.pixelFormat = pixelFormat;
            this.sampledAt = sampledAt;
        }

        boolean hasSpec() {
            return fps > 0f || bitrateBps > 0L || localBitrateBps > 0L
                    || bitDepth > 0 || nonEmpty(pixelFormat);
        }

        boolean fresh(long now, long maxAgeMs) {
            return sampledAt > 0 && now >= sampledAt && now - sampledAt <= maxAgeMs;
        }

        boolean sameAs(Result o) {
            if (o == null) return false;
            if (Math.abs(fps - o.fps) > 0.05f) return false;
            if (bitrateBps != o.bitrateBps || localBitrateBps != o.localBitrateBps
                    || videoBitrateBps != o.videoBitrateBps
                    || audioBitrateBps != o.audioBitrateBps
                    || bitDepth != o.bitDepth) return false;
            if (packageName == null ? o.packageName != null : !packageName.equals(o.packageName)) return false;
            return eq(pixelFormat, o.pixelFormat);
        }

        String summary() {
            StringBuilder sb = new StringBuilder();
            if (nonEmpty(packageName)) sb.append(packageName).append(" · ");
            sb.append(fps > 0f ? ScreenInfoSampler.fpsLabel(fps) : "--fps");
            sb.append(" · ");
            long b = bitrateBps > 0L ? bitrateBps : localBitrateBps;
            sb.append(b > 0L ? Fmt.bitrateBps(b) : "--");
            if (bitDepth > 0) sb.append(" · ").append(bitDepth).append("bit");
            if (nonEmpty(pixelFormat)) sb.append(" · ").append(pixelFormat);
            return sb.toString();
        }
    }

    RootCaptureProbe(Context ctx, Runnable onChange) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = new Prefs(this.ctx);
        this.onChange = onChange;
        this.mainHandler = new Handler(this.ctx.getMainLooper());
    }

    static void setTargetForeground(boolean foreground) {
        targetForeground = foreground;
        if (foreground) {
            targetPackage = FNTV_PACKAGE;
        } else if (FNTV_PACKAGE.equals(targetPackage)) {
            targetPackage = null;
        }
    }

    static boolean isTargetForeground() {
        return targetForeground;
    }

    static void setDetectedVideoPackage(String pkg) {
        detectedPackage = pkg;
        if (pkg != null && pkg.length() > 0) {
            targetPackage = pkg;
        } else if (targetPackage != null && targetPackage.equals(detectedPackage)) {
            targetPackage = null;
        }
    }

    static String getTargetPackage() {
        return targetPackage;
    }

    /** 最近一次由 root watcher 读到的该应用累计接收字节；用于在无媒体码率时计算实时速率。 */
    static long readTrafficRxBytes(String pkg) {
        if (pkg == null || !pkg.equals(trafficRxPkg)) return -1L;
        if (trafficRxAt <= 0L || SystemClock.elapsedRealtime() - trafficRxAt > 6000L) return -1L;
        return trafficRxBytes;
    }

    private void updateTrafficRx(String pkg, long rxBytes) {
        if (pkg == null || pkg.length() == 0 || rxBytes < 0L) return;
        if (!pkg.equals(trafficRxPkg)) {
            trafficRxBytes = -1L;
        }
        trafficRxPkg = pkg;
        trafficRxBytes = rxBytes;
        trafficRxAt = SystemClock.elapsedRealtime();
    }

    static Result readFresh(Context ctx) {
        Result r = lastResult;
        if (r == null) return null;
        String target = targetPackage;
        if (target == null || target.length() == 0) return null;
        if (r.packageName == null || !target.equals(r.packageName)) return null;
        Prefs p = new Prefs(ctx);
        if (!p.showSpecs() || !p.rootMode()) return null;
        long now = System.currentTimeMillis();
        return r.fresh(now, RESULT_MAX_AGE_MS) ? r : null;
    }

    static String lastStatusText() {
        return lastStatus;
    }

    static String lastResultSummary() {
        Result r = lastResult;
        return r == null ? "无" : r.summary();
    }

    static void resetSnapshot() {
        lastResult = null;
        targetPackage = null;
        detectedPackage = null;
        trafficRxPkg = null;
        trafficRxBytes = -1L;
        trafficRxAt = 0L;
        lastStatus = "未启动 root 直读";
    }

    /** 在后台线程调用：检查 su 是否可用并且拿到 uid=0。 */
    static boolean checkRootAvailable() {
        Process p = null;
        final StringBuilder out = new StringBuilder();
        try {
            p = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            final Process fp = p;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        BufferedReader br = new BufferedReader(
                                new InputStreamReader(fp.getInputStream(), Charset.forName("UTF-8")));
                        String line;
                        while ((line = br.readLine()) != null) {
                            synchronized (out) {
                                if (out.length() < 400) out.append(line).append('\n');
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "tvto-root-check");
            t.setDaemon(true);
            t.start();
            long deadline = SystemClock.elapsedRealtime() + 8000L;
            while (SystemClock.elapsedRealtime() < deadline) {
                try {
                    int code = p.exitValue();
                    t.join(400L);
                    String text;
                    synchronized (out) {
                        text = out.toString();
                    }
                    return code == 0 && text.contains("uid=0");
                } catch (IllegalThreadStateException running) {
                    try {
                        Thread.sleep(100L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (p != null) {
            try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    void start() {
        if (started) return;
        started = true;
        thread = new HandlerThread("tvto-rootprobe");
        thread.setDaemon(true);
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!started) return;
                try {
                    tick();
                } catch (Throwable t) {
                    lastStatus = "root 直读异常：" + shortText(String.valueOf(t));
                    stopProcess();
                    clearResult();
                } finally {
                    if (started && handler != null) handler.postDelayed(this, TICK_MS);
                }
            }
        }, 300L);
    }

    void stop() {
        started = false;
        Handler h = handler;
        handler = null;
        if (h != null) {
            try {
                h.removeCallbacksAndMessages(null);
            } catch (Throwable ignored) {
            }
        }
        stopProcess();
        HandlerThread t = thread;
        thread = null;
        if (t != null) {
            try {
                t.quit();
            } catch (Throwable ignored) {
            }
        }
        clearResult();
    }

    private void tick() {
        String target = targetPackage;
        boolean needRun = prefs.showSpecs() && prefs.rootMode()
                && target != null && target.length() > 0;
        long now = SystemClock.elapsedRealtime();
        if (!needRun) {
            if (proc != null) stopProcess();
            failures = 0;
            nextAttemptAt = 0L;
            lastLineAt = 0L;
            if (!prefs.showSpecs()) {
                lastStatus = "画面信息已关闭";
            } else if (!prefs.rootMode()) {
                lastStatus = "未启用 root 直读";
            } else {
                lastStatus = "等待前台视频画面";
            }
            clearResult();
            return;
        }
        if (proc != null && runningPackage != null && !runningPackage.equals(target)) {
            // 前台视频应用已切换：重启只读探针，改为扫描新的视频进程
            stopProcess();
            failures = 0;
            nextAttemptAt = 0L;
            lastLineAt = 0L;
            clearResult();
        }
        if (proc != null) {
            if (lastLineAt > 0L && now - lastLineAt > STALE_MS) {
                lastStatus = "root 直读无响应，重新启动";
                stopProcess();
                failures++;
                nextAttemptAt = now + backoffMs();
                clearResult();
            }
            return;
        }
        if (now < nextAttemptAt) return;
        startProcess();
    }

    private long backoffMs() {
        if (permissionDenied) return 60000L;
        if (failures <= 1) return 1500L;
        if (failures == 2) return 4000L;
        if (failures == 3) return 8000L;
        return 30000L;
    }

    private void startProcess() {
        permissionDenied = false;
        sawOutput = false;
        final String watchPkg = targetPackage;
        if (watchPkg == null || watchPkg.length() == 0) return;
        runningPackage = watchPkg;
        final String codePath = ctx.getPackageCodePath();
        String command = "CLASSPATH=" + shellQuote(codePath)
                + " app_process /system/bin com.tv.overlay.RootMemProbe"
                + " --watch " + shellQuote(watchPkg) + " 1500 --stdin";
        try {
            Process p = new ProcessBuilder("su", "-c", command)
                    .redirectErrorStream(true)
                    .start();
            proc = p;
            lastLineAt = SystemClock.elapsedRealtime();
            lastStatus = "正在启动 root 直读…";
            Thread rt = new Thread(new Runnable() {
                @Override
                public void run() {
                    readLoop(p);
                }
            }, "tvto-root-reader");
            rt.setDaemon(true);
            readerThread = rt;
            rt.start();
        } catch (Throwable t) {
            proc = null;
            failures++;
            nextAttemptAt = SystemClock.elapsedRealtime() + backoffMs();
            lastStatus = "无法启动 root 直读：" + shortText(String.valueOf(t));
            clearResult();
        }
    }

    private void readLoop(Process p) {
        try {
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), Charset.forName("UTF-8")));
            String line;
            while ((line = br.readLine()) != null) {
                lastLineAt = SystemClock.elapsedRealtime();
                handleLine(line);
            }
        } catch (Throwable ignored) {
        } finally {
            onProcessExit(p);
        }
    }

    private void handleLine(String raw) {
        if (raw == null) return;
        String line = raw.trim();
        if (line.length() == 0) return;
        if (!line.startsWith("state=")) {
            String lower = line.toLowerCase(Locale.US);
            if (lower.contains("permission denied") || lower.contains("not allowed")
                    || lower.contains("not permitted") || lower.contains("denied")) {
                permissionDenied = true;
                lastStatus = "root 授权被拒绝或失败";
            } else if (lower.contains("classnotfound") || lower.contains("unable to open")
                    || lower.contains("error") || lower.contains("killed")) {
                lastStatus = "root 直读失败：" + shortText(line);
            }
            return;
        }
        sawOutput = true;
        String state = valueOf(line, "state");
        String linePkg = runningPackage != null ? runningPackage : targetPackage;
        long rxBytes = parseLong(valueOf(line, "trafficRxBytes"));
        if (rxBytes > 0L) updateTrafficRx(linePkg, rxBytes);
        if ("ok".equals(state)) {
            String pix = clean(valueOf(line, "pix"));
            float fps = parseFloat(valueOf(line, "fps"));
            long bps = parseLong(valueOf(line, "bitrateBps"));
            long videoBps = parseLong(valueOf(line, "videoBitrateBps"));
            long audioBps = parseLong(valueOf(line, "audioBitrateBps"));
            long localBps = parseLong(valueOf(line, "localBitrateBps"));
            int depth = parseInt(valueOf(line, "bitDepth"));
            long scan = parseLong(valueOf(line, "scanMs"));
            if (depth <= 0 && nonEmpty(pix)) depth = bitDepthFromPixelFormat(pix);
            String pkg = linePkg;
            Result r = new Result(pkg, fps, bps, videoBps, audioBps, localBps,
                    rxBytes, depth, pix, System.currentTimeMillis());
            if (r.hasSpec()) {
                failures = 0;
                Result prev = lastResult;
                lastResult = r;
                lastStatus = "root 直读：" + r.summary()
                        + (scan > 0L ? " · " + scan + "ms" : "");
                if (!r.sameAs(prev)) notifyChange();
            } else {
                lastStatus = "root 直读：未找到媒体参数";
                clearResult();
            }
        } else if ("nopid".equals(state)) {
            lastStatus = "等待视频应用进程";
            clearResult();
        } else if ("empty".equals(state)) {
            lastStatus = "root 直读：等待播放信息";
            clearResult();
        } else if ("error".equals(state)) {
            String msg = valueOf(line, "msg");
            lastStatus = "root 直读失败：" + shortText(msg == null ? "error" : msg);
            clearResult();
        }
    }

    private void onProcessExit(Process p) {
        if (proc != p) return;
        proc = null;
        readerThread = null;
        if (!started) return;
        failures++;
        long now = SystemClock.elapsedRealtime();
        nextAttemptAt = now + backoffMs();
        if (permissionDenied) {
            lastStatus = "root 授权被拒绝或失败";
        } else if (!sawOutput) {
            lastStatus = "root 辅助已退出（su 不可用或未授权）";
        }
        clearResult();
    }

    private void stopProcess() {
        Process p = proc;
        proc = null;
        readerThread = null;
        runningPackage = null;
        trafficRxPkg = null;
        trafficRxBytes = -1L;
        trafficRxAt = 0L;
        if (p == null) return;
        try {
            OutputStream os = p.getOutputStream();
            if (os != null) os.close();
        } catch (Throwable ignored) {
        }
        try {
            p.destroy();
        } catch (Throwable ignored) {
        }
    }

    private void clearResult() {
        Result prev = lastResult;
        lastResult = null;
        if (prev != null) notifyChange();
    }

    private void notifyChange() {
        if (onChange == null) return;
        if (mainHandler != null) mainHandler.post(onChange);
        else onChange.run();
    }

    private static String valueOf(String line, String key) {
        String prefix = key + "=";
        int from = 0;
        while (true) {
            int i = line.indexOf(prefix, from);
            if (i < 0) return null;
            if (i == 0 || line.charAt(i - 1) == ' ') {
                int end = line.indexOf(' ', i + prefix.length());
                return end < 0 ? line.substring(i + prefix.length())
                        : line.substring(i + prefix.length(), end);
            }
            from = i + prefix.length();
        }
    }

    private static String clean(String v) {
        if (v == null) return null;
        String s = v.trim();
        if (s.length() == 0 || "-".equals(s)) return null;
        return s;
    }

    private static int bitDepthFromPixelFormat(String pix) {
        if (pix == null) return 0;
        String p = pix.toLowerCase(Locale.US);
        if (p.contains("p016") || p.contains("16le") || p.contains("16be")) return 16;
        if (p.contains("p012") || p.contains("12le") || p.contains("12be")) return 12;
        if (p.contains("p010") || p.contains("10le") || p.contains("10be")) return 10;
        if (p.startsWith("yuv") || p.startsWith("nv") || p.startsWith("p0") || p.startsWith("ayuv")) return 8;
        return 0;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s == null ? "" : s.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s == null ? "" : s.trim());
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static float parseFloat(String s) {
        try {
            return Float.parseFloat(s == null ? "" : s.trim());
        } catch (Throwable t) {
            return 0f;
        }
    }

    private static String shortText(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 90 ? t.substring(0, 90) + "…" : t;
    }

    private static boolean nonEmpty(String s) {
        return s != null && s.length() > 0;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
