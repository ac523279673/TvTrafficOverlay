package com.tv.overlay;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.io.InputStream;

/**
 * 实际画面（SurfaceFlinger 系统 dump）路线（v1.11）：
 * 每 2 秒以 root（su）或 Shizuku（shell，uid 2000）身份读取 SurfaceFlinger 可见图层，
 * 取当前实际合成的视频层 dataspace 模式、sourceCrop 分辨率、真实帧间隔和 HWC 像素格式，
 * 并用 media.metrics 补视频解码器。root 路线不需要 Shizuku 授权。
 *
 * 这是悬浮窗画面模式的唯一来源：不再信播放器/文件自报的模式。
 * Shizuku 路线可尝试读取 media.metrics 中播放器/解码器主动上报的码率，没上报就显示 --。
 */
final class SystemCaptureProbe {

    static final long POLL_INTERVAL_MS = 2000L;
    static final long RESULT_MAX_AGE_MS = 6000L;
    private static final long METRICS_CACHE_MS = 5000L;
    private static final int CMD_TIMEOUT_MS = 6000;
    private static final int LATENCY_TIMEOUT_MS = 1800;

    private static volatile Result lastResult;
    private static volatile long lastAttemptAt;
    private static volatile String lastStatus = "未采样";

    private final Context ctx;
    private final Prefs prefs;
    private final ForegroundAppTracker fgTracker = new ForegroundAppTracker();
    private final String homePackage;
    private final Runnable onChange;
    private HandlerThread thread;
    private Handler handler;
    private boolean started;
    private String lastGoodPackage;
    /** 暂停时沿用同层最后测得的真实帧率/解码器，避免退回显示刷新率或丢失。 */
    private float lastVideoFps;
    private String lastVideoFpsKey;
    private String lastVideoCodec;
    private String lastVideoCodecKey;
    private CodecMetrics cachedMetrics;
    private int cachedMetricsUid = -1;
    private long cachedMetricsAtMs;
    private Handler mainHandler;

    SystemCaptureProbe(Context ctx, Runnable onChange) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = new Prefs(this.ctx);
        this.onChange = onChange;
        this.mainHandler = new Handler(this.ctx.getMainLooper());
        String hp = null;
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = this.ctx.getPackageManager()
                    .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) hp = ri.activityInfo.packageName;
        } catch (Throwable ignored) {
        }
        this.homePackage = hp;
    }

    static final class Result {
        final String mode;
        final int width;
        final int height;
        final float refreshRate;
        final String layerName;
        final String videoCodec;
        final int bitDepth;
        final String pixelFormat;
        final long sampledAt;
        /** true 表示当前没有视频层，仅展示 HDMI/屏幕实际显示输出（模式/分辨率/刷新率） */
        final boolean displayOutput;
        /** 当前视频所属应用包名；v1.13 起用于通用码率采集（root 直读/本地文件/应用流量） */
        final String packageName;
        /** 当前视频应用累计接收字节快照（Shizuku 路线通过 dumpsys netstats 读取） */
        final long trafficRxBytes;
        /** Shizuku 路线从 media.metrics 读到的视频码率 bit/s；未知为 -1 */
        final long videoBitrateBps;
        /** Shizuku 路线从 media.metrics 读到的音频码率 bit/s；未知为 -1 */
        final long audioBitrateBps;

        Result(String mode, int width, int height, float refreshRate, String layerName,
               String videoCodec, int bitDepth, String pixelFormat, long sampledAt,
               boolean displayOutput, String packageName, long trafficRxBytes,
               long videoBitrateBps, long audioBitrateBps) {
            this.mode = mode == null ? "SDR" : mode;
            this.width = width;
            this.height = height;
            this.refreshRate = refreshRate;
            this.layerName = layerName;
            this.videoCodec = videoCodec;
            this.bitDepth = bitDepth;
            this.pixelFormat = pixelFormat;
            this.sampledAt = sampledAt;
            this.displayOutput = displayOutput;
            this.packageName = packageName;
            this.trafficRxBytes = trafficRxBytes;
            this.videoBitrateBps = videoBitrateBps;
            this.audioBitrateBps = audioBitrateBps;
        }

        boolean hasSpec() {
            return width > 0 && height > 0;
        }

        boolean fresh(long now, long maxAgeMs) {
            return sampledAt > 0 && now >= sampledAt && now - sampledAt <= maxAgeMs;
        }

        boolean sameAs(Result o) {
            if (o == null) return false;
            if (width != o.width || height != o.height) return false;
            if (Math.abs(refreshRate - o.refreshRate) > 0.05f) return false;
            if (mode == null ? o.mode != null : !mode.equals(o.mode)) return false;
            if (layerName == null ? o.layerName != null : !layerName.equals(o.layerName)) return false;
            if (bitDepth != o.bitDepth) return false;
            if (videoCodec == null ? o.videoCodec != null : !videoCodec.equals(o.videoCodec)) return false;
            if (pixelFormat == null ? o.pixelFormat != null : !pixelFormat.equals(o.pixelFormat)) return false;
            if (displayOutput != o.displayOutput) return false;
            if (packageName == null ? o.packageName != null : !packageName.equals(o.packageName)) return false;
            if (videoBitrateBps != o.videoBitrateBps || audioBitrateBps != o.audioBitrateBps) return false;
            return true;
        }

        String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(mode).append(" · ").append(width).append('×').append(height);
            if (refreshRate > 0f) {
                sb.append('@').append(DisplayProbe.refreshLabel(refreshRate));
            }
            if (videoCodec != null && videoCodec.length() > 0) {
                sb.append(" · ").append(videoCodec);
            }
            if (videoBitrateBps > 0L) {
                sb.append(" · ").append(Fmt.bitrateBps(videoBitrateBps));
            }
            if (bitDepth > 0) sb.append(" · ").append(bitDepth).append("bit");
            if (pixelFormat != null && pixelFormat.length() > 0) {
                sb.append(" · ").append(pixelFormat);
            }
            if (layerName != null && layerName.length() > 0) {
                sb.append(" · ").append(layerName);
            }
            return sb.toString();
        }
    }

    static Result readFresh(Context ctx) {
        Result r = lastResult;
        if (r == null) return null;
        Prefs p = new Prefs(ctx);
        if (!p.showSpecs() || (!p.systemCapture() && !p.rootMode())) return null;
        long now = System.currentTimeMillis();
        if (!r.fresh(now, RESULT_MAX_AGE_MS)) return null;
        return r;
    }

    static String lastStatusText() {
        return lastStatus;
    }

    static String lastResultSummary() {
        Result r = lastResult;
        return r == null ? "无" : r.summary();
    }

    void start() {
        if (started) return;
        started = true;
        thread = new HandlerThread("tvto-sysprobe");
        thread.setDaemon(true);
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!started) return;
                try {
                    probeOnce();
                } catch (Throwable t) {
                    lastStatus = "采样异常: " + t;
                    clearResult();
                } finally {
                    if (started && handler != null) {
                        handler.postDelayed(this, POLL_INTERVAL_MS);
                    }
                }
            }
        }, 600L);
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

    private void probeOnce() {
        lastAttemptAt = System.currentTimeMillis();
        if (Build.VERSION.SDK_INT < 24) {
            lastStatus = "系统级采集需要 Android 7.0+";
            clearResult();
            return;
        }
        boolean rootRoute = prefs.rootMode();
        if (!prefs.showSpecs() || (!prefs.systemCapture() && !rootRoute)) {
            lastStatus = prefs.showSpecs()
                    ? "显示输出模式（未启用 Shizuku / root）"
                    : "画面信息已关闭";
            clearResult();
            return;
        }
        if (!rootRoute) {
            int st = ShizukuController.status(ctx);
            if (st != ShizukuController.STATUS_GRANTED) {
                if (st == ShizukuController.STATUS_NOT_RUNNING) {
                    lastStatus = "Shizuku 未运行";
                } else if (st == ShizukuController.STATUS_NOT_GRANTED) {
                    lastStatus = "Shizuku 已连接但未授权";
                } else {
                    lastStatus = "Shizuku 不可用";
                }
                clearResult();
                return;
            }
        }

        long nowMs = System.currentTimeMillis();
        String fg = fgTracker.update(ctx, nowMs);
        if ((fg == null || fg.length() == 0) && RootCaptureProbe.getTargetPackage() != null) {
            fg = RootCaptureProbe.getTargetPackage();
        }
        if ("com.android.systemui".equals(fg)) {
            fg = lastGoodPackage;
        } else if (fg != null && !isNoisePackage(fg)) {
            lastGoodPackage = fg;
        } else if (fg != null && isNoisePackage(fg)) {
            lastGoodPackage = null;
            clearVideoCache();
            // 桌面/本应用前台没有视频流：不再输出 HDR 能力列表或手机主屏规格，
            // 改为从 SurfaceFlinger 读取 HDMI/当前物理显示输出的真实模式与分辨率。
            String dispDump = execCmd("dumpsys SurfaceFlinger 2>/dev/null", CMD_TIMEOUT_MS);
            if (!setDisplayOutputResult(dispDump)) {
                lastStatus = "前台为桌面或本应用（未取到当前显示输出）";
            }
            return;
        }

        String pidPkg = fg != null && fg.length() > 0 ? fg : RootCaptureProbe.FNTV_PACKAGE;
        int fgUid = -1;
        try {
            fgUid = ctx.getPackageManager().getApplicationInfo(pidPkg, 0).uid;
        } catch (Throwable ignored) {
        }
        String script = "dumpsys SurfaceFlinger 2>/dev/null; "
                + "echo '__TVTO_SF_LIST__'; "
                + "dumpsys SurfaceFlinger --list 2>/dev/null; "
                + "echo '__TVTO_PID__'; pidof " + shellQuote(pidPkg) + " 2>/dev/null; "
                + "echo '__TVTO_NET__'; "
                + (fgUid >= 0 ? "dumpsys netstats 2>/dev/null | grep -E '^    " + fgUid + " ' | head -1" : "true");
        long t0 = SystemClock.elapsedRealtime();
        String out = execCmd(script, CMD_TIMEOUT_MS);
        long cost = SystemClock.elapsedRealtime() - t0;
        if (out == null) {
            lastStatus = (rootRoute ? "root" : "Shizuku") + " 执行 dumpsys 超时/失败 (" + cost + "ms)";
            clearResult();
            return;
        }
        int marker = out.indexOf("__TVTO_SF_LIST__");
        String dump;
        String rest = "";
        if (marker >= 0) {
            dump = out.substring(0, marker);
            rest = out.substring(marker + "__TVTO_SF_LIST__".length());
        } else {
            dump = out;
        }
        int pidMarker = rest.indexOf("__TVTO_PID__");
        String list = pidMarker >= 0 ? rest.substring(0, pidMarker) : rest;
        String pidText = pidMarker >= 0
                ? rest.substring(pidMarker + "__TVTO_PID__".length()).trim() : "";
        String netText = "";
        int netMarker = pidText.indexOf("__TVTO_NET__");
        if (netMarker >= 0) {
            netText = pidText.substring(netMarker + "__TVTO_NET__".length()).trim();
            pidText = pidText.substring(0, netMarker).trim();
        }
        long shizukuRxBytes = -1L;
        if (netText.length() > 0) {
            try {
                // dumpsys netstats mAppUidStatsMap 行格式：uid rxBytes rxPackets txBytes txPackets
                String[] netParts = netText.split("\\s+");
                if (netParts.length >= 2) {
                    shizukuRxBytes = Long.parseLong(netParts[1]);
                }
            } catch (Throwable ignored) {
                shizukuRxBytes = -1L;
            }
        }
        int fgPid = 0;
        try {
            String first = pidText.split("\\s+")[0].trim();
            fgPid = Integer.parseInt(first);
        } catch (Throwable ignored) {
        }
        java.util.List<SurfaceFlingerParser.Layer> layers = SurfaceFlingerParser.parseLayers(dump);
        SurfaceFlingerParser.Layer best = SurfaceFlingerParser.pickBest(
                layers, fg, homePackage, ctx.getPackageName());
        if (best == null) {
            if (!RootCaptureProbe.isTargetForeground() && setDisplayOutputResult(dump)) {
                return;
            }
            lastStatus = "未发现视频 SurfaceView 层 (" + layers.size() + " layers, " + cost + "ms)";
            clearResult();
            return;
        }

        String layerKey = videoLayerKey(best.name);
        boolean layerMatchesFg = fg != null && fg.length() > 0
                && (best.name.contains(fg) || (best.pkg != null && best.pkg.equals(fg)));
        boolean layerStrong = best.surfaceView || best.protectedContent || best.yuv;
        String alt = SurfaceFlingerParser.pickLatencyName(best.name, list);
        String[] names = alt != null && alt.length() > 0 && !alt.equals(best.name)
                ? new String[]{best.name, alt} : new String[]{best.name};
        SurfaceFlingerParser.Latency lat = SurfaceFlingerParser.Latency.INVALID;
        boolean hadValidLatency = false;
        boolean hadStaleLatency = false;
        for (String name : names) {
            String latOut = execCmd(
                    "dumpsys SurfaceFlinger --latency " + shellQuote(name), LATENCY_TIMEOUT_MS);
            if (latOut == null || latOut.length() == 0) continue;
            SurfaceFlingerParser.Latency cur =
                    SurfaceFlingerParser.parseLatency(latOut, System.nanoTime());
            if (cur.valid) {
                lat = cur;
                hadValidLatency = true;
                if (cur.fresh) break;
                hadStaleLatency = true;
            }
        }

        if (hadValidLatency) {
            if (!lat.fresh) {
                // 暂停/缓冲时画面层仍在：只要前台仍是该视频层所属应用（或未启用无障碍时
                // 直接按图层包名匹配），就保留实际画面的模式/分辨率/解码器与暂停前帧率，
                // 不再切回桌面显示输出，也不让暂停时画面信息消失。
                boolean fgUnknown = fg == null || fg.length() == 0;
                boolean stillPlayer = layerStrong
                        && (RootCaptureProbe.isTargetForeground() || fgUnknown || layerMatchesFg);
                if (!stillPlayer) {
                    if (!RootCaptureProbe.isTargetForeground() && setDisplayOutputResult(dump)) {
                        return;
                    }
                    lastStatus = "视频层无新帧（可能已暂停/缓冲）"
                            + (hadStaleLatency ? " · age=" + lat.frameAgeMs + "ms" : "");
                    clearResult();
                    return;
                }
            }
        } else {
            // Some ROMs disable FrameTracker data for SurfaceView layers; keep
            // resolution/HDR from the layer dump, but only when the layer has
            // strong video evidence (SurfaceView / protected / YUV).
            boolean strong = layerStrong;
            boolean fgMatch = layerMatchesFg;
            if (!strong || (fg != null && !fgMatch && best.pkg != null && !best.pkg.equals(fg))) {
                if (!RootCaptureProbe.isTargetForeground() && setDisplayOutputResult(dump)) {
                    return;
                }
                lastStatus = "SurfaceFlinger --latency 无帧数据，无法确认正在播放";
                clearResult();
                return;
            }
        }

        int depth = SurfaceFlingerParser.bitDepthFromFormat(best.format);
        String pix = SurfaceFlingerParser.pixelFormatFromHwc(best.format);
        String codec = null;
        long metricVideoBps = -1L;
        long metricAudioBps = -1L;
        // 优先取当前进程正在使用的解码器（media.resource_manager 实时列出活跃 codec client）；
        // 拿不到再退回 media.metrics 历史上报（可能滞后一轮）。
        try {
            if (fgPid > 0) {
                String rm = execCmd("dumpsys media.resource_manager 2>/dev/null", 2500);
                codec = parseActiveVideoCodec(rm, fgPid);
            }
        } catch (Throwable ignored) {
        }
        // Shizuku 路线无法读播放器进程内存，只能尽力读取 media.metrics 中播放器上报的码率；
        // root 路线仍以 root 直读为准，只在缺解码器时才查 media.metrics。
        // 解码器已由 resource_manager 给出时，media.metrics 结果缓存 5 秒，避免每 2 秒重复 dump 2MB 文本。
        if (!rootRoute || codec == null) {
            try {
                boolean cacheFresh = !rootRoute && codec != null
                        && cachedMetrics != null && cachedMetricsUid == fgUid
                        && nowMs - cachedMetricsAtMs < METRICS_CACHE_MS;
                CodecMetrics cm = cacheFresh ? cachedMetrics : null;
                if (cm == null) {
                    String metrics = execCmd("dumpsys media.metrics --all 2>/dev/null", 3500);
                    if (metrics != null) {
                        cm = parseCodecMetrics(metrics, fgUid);
                        if (codec == null) {
                            codec = cm.videoCodec;
                            if (codec == null) codec = parseVideoCodec(metrics);
                        }
                        if (!rootRoute) {
                            cachedMetrics = cm;
                            cachedMetricsUid = fgUid;
                            cachedMetricsAtMs = nowMs;
                        }
                    }
                }
                if (cm != null && !rootRoute) {
                    metricVideoBps = cm.videoBitrateBps;
                    metricAudioBps = cm.audioBitrateBps;
                }
            } catch (Throwable ignored) {
            }
        }
        if (codec != null && codec.length() > 0) {
            lastVideoCodec = codec;
            lastVideoCodecKey = layerKey;
        } else if (layerKey.equals(lastVideoCodecKey) && lastVideoCodec != null) {
            // 暂停时活跃解码器列表可能暂时为空，沿用同层暂停前的解码器。
            codec = lastVideoCodec;
        }
        boolean freshFps = hadValidLatency && lat.fresh && lat.fps > 0f;
        boolean staleFps = hadValidLatency && !lat.fresh && lat.valid && lat.fps > 0f;
        float sfFps = freshFps ? lat.fps : 0f;
        if (freshFps) {
            lastVideoFps = sfFps;
            lastVideoFpsKey = layerKey;
        } else if (staleFps) {
            // 暂停后 FrameTracker 保留的最后一批帧仍可算出真实帧率。
            sfFps = lat.fps;
            lastVideoFps = sfFps;
            lastVideoFpsKey = layerKey;
        } else if (layerKey.equals(lastVideoFpsKey) && lastVideoFps > 0f) {
            // 暂停后 SurfaceFlinger 不再产生新帧，沿用该视频层最后测得的真实帧率。
            sfFps = lastVideoFps;
        }
        if (sfFps <= 0f) {
            // 画面层暂时拿不到 FrameTracker 帧间隔且没有暂停前缓存时，退回当前显示输出的刷新率（Hz）。
            try {
                SurfaceFlingerParser.DisplayOutput dout = SurfaceFlingerParser.pickDisplayOutput(dump);
                if (dout != null && dout.refreshRate > 0f) sfFps = dout.refreshRate;
            } catch (Throwable ignored) {
            }
        }
        String videoPkg = best.pkg != null && best.pkg.length() > 0 ? best.pkg : fg;
        if (videoPkg == null || videoPkg.length() == 0) videoPkg = packageFromLayerName(best.name);
        RootCaptureProbe.setDetectedVideoPackage(videoPkg);
        Result r = new Result(best.mode, best.width, best.height,
                sfFps, best.name,
                codec, depth, pix, System.currentTimeMillis(), false, videoPkg,
                shizukuRxBytes, metricVideoBps, metricAudioBps);
        Result prev = lastResult;
        lastResult = r;
        StringBuilder stb = new StringBuilder();
        stb.append("系统 dump：").append(r.summary());
        stb.append(" · ").append(layers.size()).append(" 层 · ").append(cost).append("ms");
        if (!hadValidLatency) stb.append(" · latency无数据");
        else if (!lat.fresh) stb.append(" · 暂停/缓冲保留");
        lastStatus = stb.toString();
        if (!r.sameAs(prev)) notifyChange();
    }


    /**
     * 解析 `dumpsys media.resource_manager`：定位指定 pid 的活跃 Client，取视频解码器名。
     * 这是当前正在解码的真实 decoder（如 c2.qti.hevc.decoder），比 media.metrics 实时。
     */
    static String parseActiveVideoCodec(String dump, int pid) {
        if (dump == null || dump.length() == 0 || pid <= 0) return null;
        try {
            java.util.regex.Matcher pm = java.util.regex.Pattern.compile(
                    "(?ms)^\\s*Pid:\\s*" + pid + "\\s*$(.*?)(?=^\\s*Pid:\\s*\\d+\\s*$|\\z)")
                    .matcher(dump);
            if (!pm.find()) return null;
            String block = pm.group(1);
            java.util.regex.Matcher nm = java.util.regex.Pattern.compile(
                    "(?m)^\\s*Name:\\s*(\\S+)").matcher(block);
            while (nm.find()) {
                String label = codecLabelFromName(nm.group(1));
                if (label != null) return label;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** codec 组件名（c2.qti.hevc.decoder / OMX.qcom.video.decoder.avc 等）→ 显示标签 */
    static String codecLabelFromName(String name) {
        if (name == null || name.length() == 0) return null;
        String lower = name.toLowerCase(java.util.Locale.US);
        if (lower.contains("opus") || lower.contains("aac") || lower.contains("mp3")
                || lower.contains("flac") || lower.contains("ac3") || lower.contains("eac3")
                || lower.contains("ac4") || lower.contains("vorbis") || lower.contains("raw")) {
            return null;
        }
        if (lower.contains("hevc") || lower.contains("h265") || lower.contains("h.265")) return "HEVC";
        if (lower.contains("avc") || lower.contains("h264") || lower.contains("h.264")) return "H.264";
        if (lower.contains("av1")) return "AV1";
        if (lower.contains("vp9")) return "VP9";
        if (lower.contains("vp8")) return "VP8";
        if (lower.contains("mpeg2")) return "MPEG-2";
        if (lower.contains("mpeg4") || lower.contains("mp4v")) return "MPEG-4";
        return null;
    }

    /** 从 `dumpsys media.metrics --all` 中取时间戳最新的 video/encoder=0 codec。 */
    static String parseVideoCodec(String dump) {
        if (dump == null || dump.length() == 0) return null;
        java.util.regex.Pattern mimeP = java.util.regex.Pattern.compile(" mime:(\\S+)");
        java.util.regex.Pattern codecP = java.util.regex.Pattern.compile(" codec:(\\S+)");
        java.util.regex.Pattern tsP = java.util.regex.Pattern.compile(" timestamp_nanos:(\\d+)");
        String last = null;
        long lastTs = -1L;
        for (String line : dump.split("\\r?\\n")) {
            if (!line.contains("mediametrics_codec_reported")) continue;
            if (!line.contains(" mode:video") || !line.contains(" encoder:0")) continue;
            long ts = -1L;
            java.util.regex.Matcher tm = tsP.matcher(line);
            if (tm.find()) {
                try {
                    ts = Long.parseLong(tm.group(1));
                } catch (Throwable ignored) {
                }
            }
            if (ts >= 0L && lastTs >= 0L && ts < lastTs) continue;
            String mime = null;
            String codecName = null;
            java.util.regex.Matcher mm = mimeP.matcher(line);
            if (mm.find()) mime = mm.group(1);
            java.util.regex.Matcher cm = codecP.matcher(line);
            if (cm.find()) codecName = cm.group(1);
            if ((mime == null || mime.length() == 0) && codecName != null) {
                String lower = codecName.toLowerCase(java.util.Locale.US);
                if (lower.contains("hevc") || lower.contains("h265")) mime = "video/hevc";
                else if (lower.contains("avc") || lower.contains("h264")) mime = "video/avc";
                else if (lower.contains("vp9")) mime = "video/x-vnd.on2.vp9";
                else if (lower.contains("av1")) mime = "video/av01";
            }
            String label = FormatLabels.videoCodecLabel(mime == null ? "" : mime,
                    codecName == null ? "" : codecName);
            if (label != null && label.length() > 0 && !label.equals("视频")) {
                last = label;
                if (ts >= 0L) lastTs = ts;
            }
        }
        return last;
    }

    /** media.metrics 中同一应用解码器上报的码率（拿不到为 -1）。 */
    static final class CodecMetrics {
        final String videoCodec;
        final long videoBitrateBps;
        final long audioBitrateBps;

        CodecMetrics(String videoCodec, long videoBitrateBps, long audioBitrateBps) {
            this.videoCodec = videoCodec;
            this.videoBitrateBps = videoBitrateBps;
            this.audioBitrateBps = audioBitrateBps;
        }
    }

    /**
     * 解析 `dumpsys media.metrics --all` 中指定 uid 最新的视频/音频解码记录：
     * 取 video codec 名称和 bitrate（优先 bitrate，其次 original_bitrate）。
     * 播放器没上报 bitrate 时 media.metrics 里是 -1，这里保持 -1，不用流量估算。
     */
    static CodecMetrics parseCodecMetrics(String dump, int uid) {
        if (dump == null || dump.length() == 0) {
            return new CodecMetrics(null, -1L, -1L);
        }
        java.util.regex.Pattern mimeP = java.util.regex.Pattern.compile(" mime:(\\S+)");
        java.util.regex.Pattern codecP = java.util.regex.Pattern.compile(" codec:(\\S+)");
        java.util.regex.Pattern tsP = java.util.regex.Pattern.compile(" timestamp_nanos:(\\d+)");
        java.util.regex.Pattern bitrateP = java.util.regex.Pattern.compile("(?:^|\\s)bitrate:(-?\\d+)");
        java.util.regex.Pattern originalP = java.util.regex.Pattern.compile("(?:^|\\s)original_bitrate:(-?\\d+)");
        java.util.regex.Pattern uidP = java.util.regex.Pattern.compile(" app_uid:(\\d+)");
        String videoLabel = null;
        long videoBps = -1L;
        long audioBps = -1L;
        long lastVideoTs = -1L;
        long lastAudioTs = -1L;
        for (String line : dump.split("\\r?\\n")) {
            if (!line.contains("mediametrics_codec_reported")) continue;
            if (!line.contains(" encoder:0")) continue;
            boolean isVideo = line.contains(" mode:video");
            boolean isAudio = line.contains(" mode:audio");
            if (!isVideo && !isAudio) continue;
            if (uid > 0) {
                java.util.regex.Matcher um = uidP.matcher(line);
                if (um.find()) {
                    try {
                        if (Long.parseLong(um.group(1)) != uid) continue;
                    } catch (Throwable ignored) {
                    }
                }
            }
            long ts = -1L;
            java.util.regex.Matcher tm = tsP.matcher(line);
            if (tm.find()) {
                try {
                    ts = Long.parseLong(tm.group(1));
                } catch (Throwable ignored) {
                }
            }
            if (isVideo) {
                if (ts >= 0L && lastVideoTs >= 0L && ts < lastVideoTs) continue;
                String mime = null;
                String codecName = null;
                java.util.regex.Matcher mm = mimeP.matcher(line);
                if (mm.find()) mime = mm.group(1);
                java.util.regex.Matcher cm = codecP.matcher(line);
                if (cm.find()) codecName = cm.group(1);
                if ((mime == null || mime.length() == 0) && codecName != null) {
                    String lower = codecName.toLowerCase(java.util.Locale.US);
                    if (lower.contains("hevc") || lower.contains("h265")) mime = "video/hevc";
                    else if (lower.contains("avc") || lower.contains("h264")) mime = "video/avc";
                    else if (lower.contains("vp9")) mime = "video/x-vnd.on2.vp9";
                    else if (lower.contains("av1")) mime = "video/av01";
                }
                String label = FormatLabels.videoCodecLabel(mime == null ? "" : mime,
                        codecName == null ? "" : codecName);
                if (label != null && label.length() > 0 && !label.equals("视频")) {
                    videoLabel = label;
                }
                videoBps = extractBitrate(line, bitrateP, originalP);
                if (ts >= 0L) lastVideoTs = ts;
            } else {
                if (ts >= 0L && lastAudioTs >= 0L && ts < lastAudioTs) continue;
                audioBps = extractBitrate(line, bitrateP, originalP);
                if (ts >= 0L) lastAudioTs = ts;
            }
        }
        return new CodecMetrics(videoLabel, videoBps, audioBps);
    }

    private static long extractBitrate(String line, java.util.regex.Pattern bitrateP,
                                       java.util.regex.Pattern originalP) {
        long b = matchLong(bitrateP, line);
        if (b > 0L) return b;
        long ob = matchLong(originalP, line);
        return ob > 0L ? ob : -1L;
    }

    private static long matchLong(java.util.regex.Pattern p, String line) {
        try {
            java.util.regex.Matcher m = p.matcher(line);
            if (m.find()) return Long.parseLong(m.group(1));
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    /** 按当前路线选择执行方式：root 路线用 su；Shizuku 路线用 Shizuku shell。 */
    private String execCmd(String script, int timeoutMs) {
        if (prefs.rootMode()) return execRoot(script, timeoutMs);
        return ShizukuController.exec(ctx, script, timeoutMs);
    }

    /** root 路线：su -c 执行只读 dumpsys，超时返回 null。 */
    private static String execRoot(String command, int timeoutMs) {
        Process p = null;
        final StringBuilder out = new StringBuilder();
        try {
            p = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            final InputStream is = p.getInputStream();
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) >= 0) {
                            if (n <= 0) continue;
                            synchronized (out) {
                                if (out.length() < 4 * 1024 * 1024) {
                                    out.append(new String(buf, 0, n, java.nio.charset.Charset.forName("UTF-8")));
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "tvto-root-dump");
            reader.setDaemon(true);
            reader.start();
            long deadline = SystemClock.elapsedRealtime() + Math.max(1000, timeoutMs);
            while (SystemClock.elapsedRealtime() < deadline) {
                try {
                    int code = p.exitValue();
                    reader.join(300L);
                    String text;
                    synchronized (out) {
                        text = out.toString();
                    }
                    return text.length() > 0 ? text : null;
                } catch (IllegalThreadStateException running) {
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
            }
        } catch (Throwable t) {
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private boolean isNoisePackage(String pkg) {
        if (pkg == null || pkg.length() == 0) return true;
        if (pkg.equals(ctx.getPackageName())) return true;
        if (homePackage != null && pkg.equals(homePackage)) return true;
        return false;
    }

    private void clearVideoCache() {
        lastVideoFps = 0f;
        lastVideoFpsKey = null;
        lastVideoCodec = null;
        lastVideoCodecKey = null;
    }

    private static String videoLayerKey(String name) {
        if (name == null) return "";
        return name.replaceAll("#\\d+$", "").trim();
    }

    /**
     * 无视频播放时，用 SurfaceFlinger 物理显示输出的 activeMode 与显示级 dataspace 生成
     * “当前画面”回退：优先 HDMI/外部屏，输出单一实际模式（如 SDR）和当前分辨率/刷新率，
     * 不再使用 Display#getHdrCapabilities() 的能力列表或手机默认显示规格。
     */
    private boolean setDisplayOutputResult(String dump) {
        SurfaceFlingerParser.DisplayOutput d = SurfaceFlingerParser.pickDisplayOutput(dump);
        if (d == null || d.width <= 0 || d.height <= 0) {
            clearResult();
            return false;
        }
        String source = d.external ? "HDMI" : (d.name != null && d.name.length() > 0 ? d.name : "HDMI");
        RootCaptureProbe.setDetectedVideoPackage(null);
        Result r = new Result(d.mode, d.width, d.height, d.refreshRate,
                source, null, 0, "", System.currentTimeMillis(), true, null, -1L,
                -1L, -1L);
        Result prev = lastResult;
        lastResult = r;
        lastStatus = "当前显示输出：" + r.summary();
        if (!r.sameAs(prev)) notifyChange();
        return true;
    }

    private void clearResult() {
        RootCaptureProbe.setDetectedVideoPackage(null);
        Result prev = lastResult;
        lastResult = null;
        if (prev != null) notifyChange();
    }

    private static String packageFromLayerName(String name) {
        if (name == null) return null;
        int lb = name.indexOf('[');
        int slash = name.indexOf('/', lb < 0 ? 0 : lb + 1);
        if (lb >= 0 && slash > lb + 1) {
            String pkg = name.substring(lb + 1, slash);
            if (pkg.indexOf('.') > 0 && !pkg.contains(" ")) return pkg;
        }
        return null;
    }

    private void notifyChange() {
        if (onChange == null) return;
        if (mainHandler != null) {
            mainHandler.post(onChange);
        } else {
            onChange.run();
        }
    }

    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }
}