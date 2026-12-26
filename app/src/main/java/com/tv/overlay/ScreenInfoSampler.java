package com.tv.overlay;

import android.content.Context;
import android.os.Build;
import android.os.Handler;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 生成悬浮窗「画面信息」：
 *   第 1 行：来源 · 模式（DV / HDR10+ / HDR10 / HLG / SDR）· 分辨率 · 帧率
 *   第 2 行：总码率 · 视频码率 · 音频码率
 *   第 3 行：解码器 · 位深 · 像素格式。
 * 打开「只显示数值」后，第 2、3 行去掉名称标签，只留数值。
 *
 * 画面模式的唯一来源（v1.11）：系统实际合成的视频层 dataspace（SurfaceFlinger：DV / HDR10+ / HDR10 / HLG / SDR），
 * 不再读取飞牛TV/播放器进程里的模式字符串。分辨率与解码器也取系统实际值（SurfaceFlinger / media.metrics）。
 * root 堆直读提供整体码率、帧率、位深、像素格式：Media3/ExoPlayer 当前视频轨 + 音频轨码率，
 * 本地视频按文件大小 × 8 / 时长；其它播放器字符串元数据做兼容。
 *
 * 数据来源与优先级（v1.13）：
 *  1. 播放器主动上报：显式广播优先，其次是 MediaSession extras；模式仍用系统实际模式覆盖；
 *  2. root 路线：SurfaceFlinger 实际画面（模式/分辨率/解码器）+ root 内存直读整体码率等参数；
 *  3. Shizuku 系统 dump（SurfaceFlinger 层信息 + media.metrics 补解码器与上报码率，没上报则显示 --）；
 *  4. 没有播放：当前 HDMI/显示输出模式。
 *
 * 开启「画面信息」本身需要 Shizuku 或 root；码率只显示当前播放内容的真实整体码率，
 * 拿不到就显示 --，不再用整机/应用网速冒充。
 */
final class ScreenInfoSampler {

    private final Context ctx;
    private final Prefs prefs;
    /** 实际类型是 DisplayWatcher17，仅 API 17+ 创建；用 Object 避免低版本类验证问题 */
    private Object displayWatcher;
    /** 实际类型是 SystemCaptureProbe，Shizuku 相关类只在 API 24+ 路径里用到 */
    private SystemCaptureProbe systemProbe;
    private RootCaptureProbe rootProbe;
    /** 最近一次实时采样得到的原始快照，供设置页按当前开关重新拼装预览 */
    private Snapshot lastSnapshot;

    ScreenInfoSampler(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = new Prefs(this.ctx);
    }

    /** 在悬浮窗服务创建时调用：监听 HDMI/显示输出模式切换，并启动 root 直读 watcher */
    void start(Handler handler, Runnable onChange) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            try {
                displayWatcher = new DisplayWatcher17(ctx, handler, onChange);
            } catch (Throwable ignored) {
            }
        }
        try {
            rootProbe = new RootCaptureProbe(ctx, onChange);
            rootProbe.start();
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                systemProbe = new SystemCaptureProbe(ctx, onChange);
                systemProbe.start();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 悬浮窗服务销毁时调用 */
    void stop() {
        Object w = displayWatcher;
        displayWatcher = null;
        if (w != null) {
            try {
                ((DisplayWatcher17) w).stop();
            } catch (Throwable ignored) {
            }
        }
        RootCaptureProbe rp = rootProbe;
        rootProbe = null;
        if (rp != null) {
            try {
                rp.stop();
            } catch (Throwable ignored) {
            }
        }
        SystemCaptureProbe sp = systemProbe;
        systemProbe = null;
        if (sp != null) {
            try {
                sp.stop();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * @param totalDownBytesPerSec 兼容旧调用保留；不再拿它充当视频码率
     * @return 纯文本版本，保持与旧版三行格式兼容
     */
    String sample(long totalDownBytesPerSec) {
        return sampleData(totalDownBytesPerSec).plain();
    }

    /** 结构化排版数据：三行分组，每项带独立标签与数值，供悬浮窗分层绘制 */
    SpecsData sampleData(long totalDownBytesPerSec) {
        lastSnapshot = null;
        if (!prefs.showSpecs()) return new SpecsData();
        boolean rootRoute = prefs.rootMode();
        boolean sysRoute = Build.VERSION.SDK_INT >= 24 && (prefs.systemCapture() || prefs.rootMode());

        RootCaptureProbe.Result root = null;
        if (rootRoute) {
            try {
                root = RootCaptureProbe.readFresh(ctx);
            } catch (Throwable ignored) {
            }
        }
        SystemCaptureProbe.Result sys = null;
        if (sysRoute) {
            try {
                sys = SystemCaptureProbe.readFresh(ctx);
            } catch (Throwable ignored) {
            }
        }

        boolean hasSys = sys != null && sys.hasSpec();
        boolean hasRoot = root != null && root.hasSpec();

        // 0) 当前没有视频层：只显示 HDMI/当前屏幕的真实显示输出（单一当前模式 + 当前分辨率）
        if (hasSys && sys.displayOutput) {
            Snapshot s = new Snapshot();
            s.source = ctx.getString(R.string.specs_source_hdmi);
            s.mode = sys.mode;
            s.width = sys.width;
            s.height = sys.height;
            s.rateLabel = DisplayProbe.refreshLabel(sys.refreshRate);
            return remember(s);
        }

        // 1) 播放器主动上报：模式/分辨率/解码器改用系统实际值，播放器只提供码率/帧率/位深/像素格式
        PlayerInfo.Result player = readPlayerReport();
        if (player != null && player.hasSpec()) {
            PlayerInfo.Builder pb = player.buildUpon();
            if (hasSys) {
                pb.forceMode(sys.mode);
                pb.forceSize(sys.width, sys.height);
                pb.forceVideoCodec(sys.videoCodec);
            } else {
                // 实际画面尚未采样到：先不显示模式，等 SurfaceFlinger 结果，绝不用播放器自报模式
                pb.clearMode();
            }
            PlayerInfo.Result merged = pb.build();
            if (hasRoot) merged = fillMissingFromRoot(merged, root);
            if (hasSys) merged = fillMissingFromSystem(merged, sys);
            return remember(fromPlayer(ctx.getString(R.string.specs_source_player), merged));
        }

        // 2) root 路线：实际画面取 SurfaceFlinger；码率取 root 直读的视频轨/音频轨/整体码率
        if (rootRoute && hasSys) {
            PlayerInfo.Builder b = new PlayerInfo.Builder();
            b.mode(sys.mode);
            if (sys.width > 0 && sys.height > 0) b.size(sys.width, sys.height);
            b.videoCodec(sys.videoCodec);
            boolean rootBitrate = applyRoot(b, root);
            PlayerInfo.Result r = b.build();
            r = fillMissingScalarsFromSystem(r, sys);
            String src = rootBitrate ? ctx.getString(R.string.specs_source_direct)
                    : ctx.getString(R.string.specs_source_system);
            return remember(fromPlayer(src, r));
        }

        // 2b) root 路线但 SurfaceFlinger 首次采样/暂停采样时：只显示 root 读到的参数
        if (rootRoute && hasRoot) {
            PlayerInfo.Builder b = new PlayerInfo.Builder();
            boolean rootBitrate = applyRoot(b, root);
            String src = rootBitrate ? ctx.getString(R.string.specs_source_direct)
                    : ctx.getString(R.string.specs_source_system);
            return remember(fromPlayer(src, b.build()));
        }

        // 3) Shizuku SurfaceFlinger 系统 dump：码率取 media.metrics 中播放器主动上报值，没上报显示 --
        if (hasSys) {
            PlayerInfo.Builder b = new PlayerInfo.Builder();
            b.mode(sys.mode);
            if (sys.width > 0 && sys.height > 0) b.size(sys.width, sys.height);
            b.fps(sys.refreshRate);
            b.videoCodec(sys.videoCodec);
            b.bitDepth(sys.bitDepth);
            b.pixelFormat(sys.pixelFormat);
            b.videoBitrate(sys.videoBitrateBps);
            b.audioBitrate(sys.audioBitrateBps);
            return remember(fromPlayer(ctx.getString(R.string.specs_source_system), b.build()));
        }

        // 4) 没有任何实际画面数据时，不拿 HDR 能力列表或手机主屏规格冒充当前画面；
        // 无 Shizuku / root 时用系统公开的显示输出信息（模式为空时仍显示分辨率与刷新率）
        DisplayProbe.Result d = DisplayProbe.collect(ctx);
        if (d == null) return new SpecsData();
        if (d.width <= 0 || d.height <= 0) return new SpecsData();
        Snapshot s = new Snapshot();
        s.source = ctx.getString(R.string.specs_source_hdmi);
        s.mode = d.hdrLabel;
        s.width = d.width;
        s.height = d.height;
        s.rateLabel = DisplayProbe.refreshLabel(d.refreshRate);
        return remember(s);
    }

    private SpecsData remember(Snapshot s) {
        lastSnapshot = s;
        return buildSpecs(ctx, prefs, s);
    }

    /** 最近一次采样得到的原始画面快照；没有采样或未开启时返回 null */
    Snapshot lastSnapshot() {
        return lastSnapshot;
    }

    /** 独立的画面信息数据模型：各参数可单独显示/隐藏，三条码率互不混淆 */
    static final class Snapshot {
        String source;
        String mode;
        int width;
        int height;
        String rateLabel;
        long totalBitrateBps = -1L;
        long videoBitrateBps = -1L;
        long audioBitrateBps = -1L;
        String videoCodec;
        int bitDepth;
        String pixelFormat;
    }

    private Snapshot fromPlayer(String source, PlayerInfo.Result r) {
        Snapshot s = new Snapshot();
        s.source = source;
        if (r == null) return s;
        s.mode = r.mode;
        s.width = r.width;
        s.height = r.height;
        s.rateLabel = fpsLabel(r.refreshRate);
        s.videoCodec = r.videoCodec;
        s.bitDepth = r.bitDepth;
        s.pixelFormat = r.pixelFormat;
        s.videoBitrateBps = r.bitrateBps;
        s.audioBitrateBps = r.audioBitrateBps;
        if (r.playbackBitrateBps > 0L) {
            s.totalBitrateBps = r.playbackBitrateBps;
        } else if (r.bitrateBps > 0L && r.audioBitrateBps > 0L) {
            s.totalBitrateBps = r.bitrateBps + r.audioBitrateBps;
        }
        return s;
    }

    static final int TONE_PRIMARY = 0;
    static final int TONE_SECONDARY = 1;

    /** 画面信息里的一项：label 可为空，valuesOnly 时标签已被去掉 */
    static final class SpecToken {
        final String label;
        final String value;
        final int tone;

        SpecToken(String label, String value, int tone) {
            this.label = label;
            this.value = value == null ? "" : value;
            this.tone = tone;
        }

        String plain() {
            if (label != null && label.length() > 0) return label + " " + value;
            return value;
        }
    }

    /** 一组画面信息；例如基础参数、码率、编码参数各一行 */
    static final class SpecLine {
        final List<SpecToken> tokens = new ArrayList<>();

        void add(String label, String value, int tone) {
            tokens.add(new SpecToken(label, value, tone));
        }

        boolean isEmpty() {
            return tokens.isEmpty();
        }

        String plain() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < tokens.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(tokens.get(i).plain());
            }
            return sb.toString();
        }
    }

    /** 三行结构化画面信息 */
    static final class SpecsData {
        final SpecLine line1 = new SpecLine();
        final SpecLine line2 = new SpecLine();
        final SpecLine line3 = new SpecLine();

        boolean isEmpty() {
            return line1.isEmpty() && line2.isEmpty() && line3.isEmpty();
        }

        String plain() {
            StringBuilder out = new StringBuilder();
            appendLine(out, line1);
            appendLine(out, line2);
            appendLine(out, line3);
            return out.toString();
        }

        private static void appendLine(StringBuilder out, SpecLine line) {
            if (line.isEmpty()) return;
            if (out.length() > 0) out.append('\n');
            out.append(line.plain());
        }
    }

    /** 按「悬浮窗设置」里的逐项开关拼装画面信息：基础参数、三条码率、编码参数各占一行 */
    SpecsData buildSpecs(Snapshot s) {
        return buildSpecs(ctx, prefs, s);
    }

    /** 按当前字段开关把原始快照拼装成三行；设置页预览也走同一路径，保证与悬浮窗一致 */
    static SpecsData buildSpecs(Context ctx, Prefs prefs, Snapshot s) {
        SpecsData data = new SpecsData();
        if (s == null || !prefs.showSpecs()) return data;
        boolean hideEmpty = prefs.specsHideEmpty();
        boolean valuesOnly = prefs.specsValuesOnly();

        if (prefs.showSpecField(Prefs.SPEC_FIELD_SOURCE) && nonEmpty(s.source)) {
            data.line1.add(null, s.source, TONE_SECONDARY);
        }
        if (prefs.showSpecField(Prefs.SPEC_FIELD_MODE)) {
            if (nonEmpty(s.mode)) data.line1.add(null, s.mode, TONE_PRIMARY);
            else if (!hideEmpty) data.line1.add(null, "----", TONE_PRIMARY);
        }
        if (prefs.showSpecField(Prefs.SPEC_FIELD_RES)) {
            if (s.width > 0 && s.height > 0) {
                data.line1.add(null, s.width + "×" + s.height, TONE_PRIMARY);
            } else if (!hideEmpty) {
                data.line1.add(null, "----", TONE_PRIMARY);
            }
        }
        if (prefs.showSpecField(Prefs.SPEC_FIELD_FPS)) {
            if (nonEmpty(s.rateLabel)) data.line1.add(null, s.rateLabel, TONE_PRIMARY);
            else if (!hideEmpty) data.line1.add(null, "--", TONE_PRIMARY);
        }

        if (prefs.showSpecField(Prefs.SPEC_FIELD_TOTAL_BITRATE)) {
            addMaybe(data.line2, ctx.getString(R.string.spec_lbl_total),
                    s.totalBitrateBps > 0L ? bitrateLabel(s.totalBitrateBps) : null,
                    valuesOnly, hideEmpty);
        }
        if (prefs.showSpecField(Prefs.SPEC_FIELD_VIDEO_BITRATE)) {
            addMaybe(data.line2, ctx.getString(R.string.spec_lbl_video),
                    s.videoBitrateBps > 0L ? bitrateLabel(s.videoBitrateBps) : null,
                    valuesOnly, hideEmpty);
        }
        if (prefs.showSpecField(Prefs.SPEC_FIELD_AUDIO_BITRATE)) {
            addMaybe(data.line2, ctx.getString(R.string.spec_lbl_audio),
                    s.audioBitrateBps > 0L ? bitrateLabel(s.audioBitrateBps) : null,
                    valuesOnly, hideEmpty);
        }

        if (prefs.showSpecField(Prefs.SPEC_FIELD_DECODER)) {
            addMaybe(data.line3, ctx.getString(R.string.spec_lbl_decoder),
                    nonEmpty(s.videoCodec) ? s.videoCodec : null, valuesOnly, hideEmpty);
        }
        if (prefs.showSpecField(Prefs.SPEC_FIELD_DEPTH)) {
            addMaybe(data.line3, ctx.getString(R.string.spec_lbl_depth),
                    s.bitDepth > 0 ? s.bitDepth + " bit" : null, valuesOnly, hideEmpty);
        }
        if (prefs.showSpecField(Prefs.SPEC_FIELD_PIXEL_FORMAT)) {
            addMaybe(data.line3, ctx.getString(R.string.spec_lbl_pixfmt),
                    pixelFormatLabel(s.pixelFormat), valuesOnly, hideEmpty);
        }
        return data;
    }

    private static String bitrateLabel(long bps) {
        return bps > 0L ? Fmt.bitrateForOverlay(bps) : "--";
    }

    /** 像素格式统一大写显示，例如 yuv420p -> YUV420P */
    private static String pixelFormatLabel(String raw) {
        if (!nonEmpty(raw)) return null;
        return raw.trim().toUpperCase(Locale.US);
    }

    /** 有数值就显示；无数据时按开关隐藏，关闭隐藏时保留 -- 占位 */
    private static void addMaybe(SpecLine line, String label, String value,
                                 boolean valuesOnly, boolean hideEmpty) {
        if (value == null || value.length() == 0) {
            if (hideEmpty) return;
            value = "--";
        }
        line.add(valuesOnly ? null : label, value, TONE_PRIMARY);
    }

    /** 把 root 直读结果并入 Builder；返回是否提供了码率 */
    private static boolean applyRoot(PlayerInfo.Builder b, RootCaptureProbe.Result root) {
        if (b == null || root == null) return false;
        long overall = root.bitrateBps > 0L ? root.bitrateBps : root.localBitrateBps;
        if (overall > 0L) b.playbackBitrate(overall);
        if (root.videoBitrateBps > 0L) b.videoBitrate(root.videoBitrateBps);
        if (root.audioBitrateBps > 0L) b.audioBitrate(root.audioBitrateBps);
        if (root.fps > 0f) b.fps(root.fps);
        if (root.bitDepth > 0) b.bitDepth(root.bitDepth);
        if (root.pixelFormat != null && root.pixelFormat.length() > 0) {
            b.pixelFormat(root.pixelFormat);
        }
        return overall > 0L || root.videoBitrateBps > 0L || root.audioBitrateBps > 0L;
    }

    /** root 堆直读补媒体参数；不覆盖已有值 */
    private static PlayerInfo.Result fillMissingFromRoot(PlayerInfo.Result r,
                                                         RootCaptureProbe.Result root) {
        if (r == null || root == null) return r;
        PlayerInfo.Builder b = r.buildUpon();
        applyRoot(b, root);
        return b.build();
    }

    /** 系统 dump 的补齐：不补模式/分辨率/解码器（它们已由实际画面给出），只补缺项 */
    private static PlayerInfo.Result fillMissingFromSystem(PlayerInfo.Result r,
                                                           SystemCaptureProbe.Result sys) {
        if (r == null || sys == null) return r;
        PlayerInfo.Builder b = r.buildUpon();
        b.fps(sys.refreshRate)
                .videoCodec(sys.videoCodec)
                .bitDepth(sys.bitDepth)
                .pixelFormat(sys.pixelFormat)
                .videoBitrate(sys.videoBitrateBps)
                .audioBitrate(sys.audioBitrateBps);
        return b.build();
    }

    /** root 路线：系统实际画面只提供模式/分辨率/解码器，其余缺省时用系统值补齐 */
    private static PlayerInfo.Result fillMissingScalarsFromSystem(PlayerInfo.Result r,
                                                                  SystemCaptureProbe.Result sys) {
        if (r == null || sys == null) return r;
        PlayerInfo.Builder b = r.buildUpon();
        b.fps(sys.refreshRate)
                .bitDepth(sys.bitDepth)
                .pixelFormat(sys.pixelFormat);
        return b.build();
    }

    private PlayerInfo.Result readPlayerReport() {
        // 显式广播放最前面：便于调试时用 adb 覆盖当前播放器状态
        try {
            PlayerInfo.Result r = PlayerInfo.readBroadcastReport(ctx);
            if (r != null && r.hasSpec()) return r;
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                PlayerInfo.Result r = PlayerInfoProbe21.read(ctx);
                if (r != null && r.hasSpec()) return r;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 统一格式化，方便单元测试；不依赖 Android 资源或 Context */
    static String formatLine(String source, String mode, int width, int height,
                             float refreshRate, String bitrate) {
        return formatLineInternal(source, mode, width, height,
                DisplayProbe.refreshLabel(refreshRate), bitrate);
    }

    /** 播放器/直读行用 fps 单位（片源帧率 25fps），HDMI/系统仍用 Hz */
    static String formatPlayerLine(String source, String mode, int width, int height,
                                   float fps, String bitrate) {
        return formatLineInternal(source, mode, width, height, fpsLabel(fps), bitrate);
    }

    private static String formatLineInternal(String source, String mode, int width, int height,
                                             String rateLabel, String bitrate) {
        StringBuilder sb = new StringBuilder();
        if (source != null && source.length() > 0) {
            sb.append(source).append(" · ");
        }
        sb.append(mode != null && mode.length() > 0 ? mode : "----");
        sb.append(" · ");
        if (width > 0 && height > 0) {
            sb.append(width).append('×').append(height);
        } else {
            sb.append("----");
        }
        if (rateLabel != null && rateLabel.length() > 0) sb.append('@').append(rateLabel);
        sb.append(" · ").append(bitrate != null && bitrate.length() > 0 ? bitrate : "--");
        return sb.toString();
    }

    static String fpsLabel(float fps) {
        if (!(fps > 0f) || Float.isNaN(fps) || Float.isInfinite(fps)) return "";
        double v = Math.round(fps * 1000.0) / 1000.0;
        int nearest = (int) Math.round(v);
        if (Math.abs(v - nearest) < 0.0005) return nearest + " fps";
        String s = String.format(Locale.US, "%.3f", v);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s + " fps";
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static boolean nonEmpty(String s) {
        return s != null && s.length() > 0;
    }
}
