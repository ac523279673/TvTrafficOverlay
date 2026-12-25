package com.tv.overlay;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Builds a user-shareable diagnostic text for the system-level capture route. */
final class SystemDiagnostics {

    static final class Report {
        final String summary;
        final String fullText;
        final String filePath;

        Report(String summary, String fullText, String filePath) {
            this.summary = summary;
            this.fullText = fullText;
            this.filePath = filePath;
        }
    }

    private SystemDiagnostics() {}

    static Report run(Context ctx) {
        Context app = ctx.getApplicationContext();
        Prefs prefs = new Prefs(app);
        StringBuilder sb = new StringBuilder();
        sb.append("电视悬浮窗 系统级采集诊断\n");
        sb.append("time=").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("android=").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("package=").append(app.getPackageName()).append('\n');
        sb.append("accessibilityEnabled=").append(OverlayAccessibilityService.isEnabled(app)).append('\n');
        sb.append("specsEnabled=").append(prefs.showSpecs()).append('\n');
        sb.append("rootMode=").append(prefs.rootMode()).append('\n');
        sb.append("systemCapture=").append(prefs.systemCapture()).append('\n');
        sb.append("pendingSpecsEnable=").append(prefs.pendingSpecsEnable()).append('\n');
        sb.append("fntvPlayerForeground=").append(RootCaptureProbe.isTargetForeground()).append('\n');
        sb.append("videoTargetPackage=").append(RootCaptureProbe.getTargetPackage()).append('\n');
        sb.append("trafficMeter=").append(TrafficBitrateMeter.lastDebugText()).append('\n');
        sb.append("rootStatus=").append(RootCaptureProbe.lastStatusText()).append('\n');
        sb.append("rootResult=").append(RootCaptureProbe.lastResultSummary()).append('\n');
        sb.append("shizukuStatus=").append(statusName(ShizukuController.status(app))).append('\n');
        sb.append("shizukuInfo=").append(ShizukuController.info(app)).append('\n');
        String probeStatus = Build.VERSION.SDK_INT >= 24
                ? SystemCaptureProbe.lastStatusText() : "unsupported";
        String probeResult = Build.VERSION.SDK_INT >= 24
                ? SystemCaptureProbe.lastResultSummary() : "unsupported";
        sb.append("lastProbeStatus=").append(probeStatus).append('\n');
        sb.append("lastProbeResult=").append(probeResult).append('\n');
        try {
            PlayerInfo.Result player = PlayerInfo.readBroadcastReport(app);
            if (player != null) appendResult(sb, "playerActive", player);
        } catch (Throwable ignored) {
        }
        try {
            DisplayProbe.Result d = DisplayProbe.collect(app);
            sb.append("display=").append(d.hdrLabel).append(' ')
                    .append(d.width).append('x').append(d.height).append('@')
                    .append(d.refreshRate).append('\n');
        } catch (Throwable t) {
            sb.append("displayError=").append(t).append('\n');
        }

        String homePkg = null;
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = app.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) homePkg = ri.activityInfo.packageName;
        } catch (Throwable ignored) {
        }
        sb.append("homePackage=").append(homePkg).append('\n');

        String fg = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fg = new ForegroundAppTracker().update(app, System.currentTimeMillis());
            }
        } catch (Throwable ignored) {
        }
        sb.append("foregroundByUsage=").append(fg).append('\n');

        if (ShizukuController.isGranted(app)) {
            sb.append("\n===== SurfaceFlinger raw probe =====\n");
            String script = "dumpsys SurfaceFlinger 2>/dev/null; "
                    + "echo '__TVTO_SF_LIST__'; "
                    + "dumpsys SurfaceFlinger --list 2>/dev/null";
            String out = ShizukuController.exec(app, script, 6000);
            if (out == null) {
                sb.append("exec failed/timeout\n");
            } else {
                int marker = out.indexOf("__TVTO_SF_LIST__");
                String dump = marker >= 0 ? out.substring(0, marker) : out;
                String list = marker >= 0 ? out.substring(marker + "__TVTO_SF_LIST__".length()) : "";
                List<SurfaceFlingerParser.Layer> layers = SurfaceFlingerParser.parseLayers(dump);
                SurfaceFlingerParser.Layer best = SurfaceFlingerParser.pickBest(
                        layers, fg, homePkg, app.getPackageName());
                sb.append("parsedLayers=").append(layers.size()).append('\n');
                sb.append("bestLayer=").append(best == null ? "null" : best.name).append('\n');
                if (best != null) {
                    sb.append("bestLayerPackage=").append(best.pkg).append('\n');
                    sb.append("bestLayerWidth=").append(best.width).append('\n');
                    sb.append("bestLayerHeight=").append(best.height).append('\n');
                    sb.append("bestLayerMode=").append(best.mode).append('\n');
                    sb.append("bestLayerDataspace=").append(best.dataspace).append('\n');
                    sb.append("bestLayerFormat=").append(best.format).append('\n');
                    sb.append("bestLayerBitDepth=")
                            .append(SurfaceFlingerParser.bitDepthFromFormat(best.format)).append('\n');
                    sb.append("bestLayerPixelFormat=")
                            .append(SurfaceFlingerParser.pixelFormatFromHwc(best.format)).append('\n');
                    sb.append("bestLayerHdrTypes=").append(best.hdrMetadataTypes).append('\n');
                    sb.append("bestLayerSurfaceView=").append(best.surfaceView).append('\n');
                    sb.append("bestLayerProtected=").append(best.protectedContent).append('\n');
                    sb.append("bestLayerYuv=").append(best.yuv).append('\n');
                    String alt = SurfaceFlingerParser.pickLatencyName(best.name, list);
                    String[] names = alt != null && alt.length() > 0 && !alt.equals(best.name)
                            ? new String[]{best.name, alt} : new String[]{best.name};
                    for (String name : names) {
                        String lat = ShizukuController.exec(app,
                                "dumpsys SurfaceFlinger --latency " + shellQuote(name), 2500);
                        sb.append("\n--- latency name=").append(name).append(" ---\n");
                        if (lat == null) {
                            sb.append("null/timeout\n");
                        } else {
                            SurfaceFlingerParser.Latency parsed =
                                    SurfaceFlingerParser.parseLatency(lat, System.nanoTime());
                            sb.append("valid=").append(parsed.valid).append(" fresh=").append(parsed.fresh)
                                    .append(" fps=").append(parsed.fps).append(" ageMs=").append(parsed.frameAgeMs)
                                    .append('\n');
                            sb.append(limit(lat, 6000)).append('\n');
                        }
                    }
                }
                sb.append("\n--- layer list ---\n").append(limit(list, 16000)).append('\n');
                sb.append("\n--- SurfaceFlinger dump (truncated) ---\n").append(limit(dump, 160000)).append('\n');
            }
        } else {
            sb.append("\nShizuku 未运行/未授权，未执行 dumpsys。\n");
        }

        String path = null;
        try {
            File dir = app.getExternalFilesDir(null);
            if (dir == null) dir = app.getFilesDir();
            if (dir != null && !dir.exists()) dir.mkdirs();
            File f = new File(dir, "tvoverlay-system-diag-"
                    + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt");
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(sb.toString().getBytes("UTF-8"));
                fos.flush();
            } finally {
                fos.close();
            }
            path = f.getAbsolutePath();
        } catch (Throwable t) {
            sb.append("\nwriteDiagFileError=").append(t).append('\n');
        }

        String summary = "设备：" + Build.MANUFACTURER + " " + Build.MODEL
                + " / Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "Shizuku：" + statusName(ShizukuController.status(app))
                + " / 系统级采集：" + (prefs.systemCapture() ? "开" : "关") + "\n"
                + "最近采样：" + probeStatus + "\n"
                + "最近结果：" + probeResult
                + (path != null ? "\n\n完整诊断已保存：\n" + path : "\n\n诊断文件写入失败");
        return new Report(summary, sb.toString(), path);
    }

    private static void appendResult(StringBuilder sb, String name, PlayerInfo.Result r) {
        sb.append(name).append("=mode=").append(r.mode)
                .append(" size=").append(r.width).append('x').append(r.height)
                .append(" fps=").append(r.refreshRate)
                .append(" vCodec=").append(r.videoCodec)
                .append(" depth=").append(r.bitDepth)
                .append(" pix=").append(r.pixelFormat)
                .append(" container=").append(r.container)
                .append(" type=").append(r.playbackType)
                .append(" vBitrate=").append(r.bitrateBps)
                .append(" playBitrate=").append(r.playbackBitrateBps)
                .append(" bufferMs=").append(r.bufferDurationMs)
                .append(" fileSize=").append(r.fileSizeBytes)
                .append(" aCodec=").append(r.audioCodec)
                .append(" ch=").append(r.audioChannels)
                .append(" aBitrate=").append(r.audioBitrateBps)
                .append(" sampleRate=").append(r.audioSampleRate)
                .append('\n');
    }

    static String statusName(int status) {
        switch (status) {
            case ShizukuController.STATUS_GRANTED:
                return "已授权";
            case ShizukuController.STATUS_NOT_GRANTED:
                return "已连接未授权";
            case ShizukuController.STATUS_NOT_RUNNING:
                return "未运行";
            default:
                return "不支持（需 Android 7.0+）";
        }
    }

    private static String limit(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max) + "\n... [truncated " + (s.length() - max) + " chars]";
    }

    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }
}