package com.tv.overlay;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 播放器画面信息上报协议（v1.05）。
 *
 * 播放器有三种上报方式，字段键名相同：
 *  1. MediaSession 会话 extras：在播放中把字段放进 MediaSession.setExtras(Bundle)，
 *     本应用通过通知使用权读取当前活跃会话；
 *  2. 显式广播：发送到 com.tv.overlay.PlayerInfoReceiver，播放器每 2~5 秒发一次
 *     心跳，暂停/停止时发送 PLAYING=false 或 PLAYER_CLEAR；超过
 *     {@link #BROADCAST_TTL_MS} 没有心跳会自动回退到 HDMI 输出信息；
 *
 * 除基础的模式/分辨率/帧率/视频码率外，v1.05 新增播放类型、容器、视频编码、
 * 位深、像素格式、播放码率、缓冲时长、文件大小以及音频编码/声道/码率/采样率。
 */
final class PlayerInfo {

    static final String ACTION_REPORT = "com.tv.overlay.action.PLAYER_REPORT";
    static final String ACTION_CLEAR = "com.tv.overlay.action.PLAYER_CLEAR";

    static final String EXTRA_PLAYING = "com.tv.overlay.extra.PLAYING";
    static final String EXTRA_MODE = "com.tv.overlay.extra.VIDEO_MODE";
    static final String EXTRA_WIDTH = "com.tv.overlay.extra.VIDEO_WIDTH";
    static final String EXTRA_HEIGHT = "com.tv.overlay.extra.VIDEO_HEIGHT";
    static final String EXTRA_REFRESH_RATE = "com.tv.overlay.extra.VIDEO_REFRESH_RATE";
    static final String EXTRA_BITRATE = "com.tv.overlay.extra.VIDEO_BITRATE";
    static final String EXTRA_VIDEO_CODEC = "com.tv.overlay.extra.VIDEO_CODEC";
    static final String EXTRA_BIT_DEPTH = "com.tv.overlay.extra.VIDEO_BIT_DEPTH";
    static final String EXTRA_PIXEL_FORMAT = "com.tv.overlay.extra.VIDEO_PIXEL_FORMAT";
    static final String EXTRA_CONTAINER = "com.tv.overlay.extra.VIDEO_CONTAINER";
    static final String EXTRA_PLAYBACK_TYPE = "com.tv.overlay.extra.PLAYBACK_TYPE";
    static final String EXTRA_PLAYBACK_BITRATE = "com.tv.overlay.extra.PLAYBACK_BITRATE";
    static final String EXTRA_BUFFER_MS = "com.tv.overlay.extra.BUFFER_DURATION_MS";
    static final String EXTRA_FILE_SIZE = "com.tv.overlay.extra.FILE_SIZE_BYTES";
    static final String EXTRA_AUDIO_CODEC = "com.tv.overlay.extra.AUDIO_CODEC";
    static final String EXTRA_AUDIO_CHANNELS = "com.tv.overlay.extra.AUDIO_CHANNELS";
    static final String EXTRA_AUDIO_BITRATE = "com.tv.overlay.extra.AUDIO_BITRATE";
    static final String EXTRA_AUDIO_SAMPLE_RATE = "com.tv.overlay.extra.AUDIO_SAMPLE_RATE";
    /** 可选来源标记：便于调试区分不同播放器上报来源 */
    static final String EXTRA_ORIGIN = "com.tv.overlay.extra.REPORT_ORIGIN";

    /** 广播上报无心跳时的过期时间；播放器应每 2~5 秒发一次心跳 */
    static final long BROADCAST_TTL_MS = 10000L;

    private static final String P_AT = "at";
    private static final String P_PLAYING = "playing";
    private static final String P_MODE = "mode";
    private static final String P_WIDTH = "width";
    private static final String P_HEIGHT = "height";
    private static final String P_REFRESH = "refresh";
    private static final String P_BITRATE = "bitrate";
    private static final String P_VIDEO_CODEC = "video_codec";
    private static final String P_BIT_DEPTH = "bit_depth";
    private static final String P_PIXEL_FORMAT = "pixel_format";
    private static final String P_CONTAINER = "container";
    private static final String P_PLAYBACK_TYPE = "playback_type";
    private static final String P_PLAYBACK_BITRATE = "playback_bitrate";
    private static final String P_BUFFER_MS = "buffer_ms";
    private static final String P_FILE_SIZE = "file_size";
    private static final String P_AUDIO_CODEC = "audio_codec";
    private static final String P_AUDIO_CHANNELS = "audio_channels";
    private static final String P_AUDIO_BITRATE = "audio_bitrate";
    private static final String P_AUDIO_SAMPLE_RATE = "audio_sample_rate";
    private static final String PLAYER_PREFIX = "player_bcast_";

    private PlayerInfo() {
    }

    static final class Result {
        final String mode;
        final int width;
        final int height;
        final float refreshRate;
        /** 视频码率 bit/s；未知为 -1 */
        final long bitrateBps;
        /** 上报来源标记；null 表示普通广播/MediaSession 上报 */
        final String origin;
        final String videoCodec;
        final int bitDepth;
        final String pixelFormat;
        final String container;
        /** 例如「STRM 直连播放（客户端硬解码）」或「硬解」 */
        final String playbackType;
        /** 播放信息里的总码率 bit/s；未知为 -1 */
        final long playbackBitrateBps;
        /** 缓冲时长毫秒；未知为 -1 */
        final long bufferDurationMs;
        /** 媒体文件大小字节；未知为 -1 */
        final long fileSizeBytes;
        final String audioCodec;
        final int audioChannels;
        final long audioBitrateBps;
        final int audioSampleRate;

        Result(String mode, int width, int height, float refreshRate, long bitrateBps) {
            this(mode, width, height, refreshRate, bitrateBps, null);
        }

        Result(String mode, int width, int height, float refreshRate, long bitrateBps, String origin) {
            this(mode, width, height, refreshRate, bitrateBps, origin,
                    null, 0, null, null, null, -1L, -1L, -1L,
                    null, 0, -1L, 0);
        }

        Result(String mode, int width, int height, float refreshRate, long bitrateBps,
               String origin, String videoCodec, int bitDepth, String pixelFormat,
               String container, String playbackType, long playbackBitrateBps,
               long bufferDurationMs, long fileSizeBytes, String audioCodec,
               int audioChannels, long audioBitrateBps, int audioSampleRate) {
            this.mode = mode;
            this.width = width;
            this.height = height;
            this.refreshRate = refreshRate;
            this.bitrateBps = bitrateBps;
            this.origin = origin;
            this.videoCodec = videoCodec;
            this.bitDepth = bitDepth;
            this.pixelFormat = pixelFormat;
            this.container = container;
            this.playbackType = playbackType;
            this.playbackBitrateBps = playbackBitrateBps;
            this.bufferDurationMs = bufferDurationMs;
            this.fileSizeBytes = fileSizeBytes;
            this.audioCodec = audioCodec;
            this.audioChannels = audioChannels;
            this.audioBitrateBps = audioBitrateBps;
            this.audioSampleRate = audioSampleRate;
        }

        /** 至少要上报模式、分辨率或刷新率之一，才算有效的画面信息 */
        boolean hasSpec() {
            return (mode != null && mode.length() > 0)
                    || (width > 0 && height > 0)
                    || refreshRate > 0f;
        }

        boolean hasDetails() {
            return nonEmpty(videoCodec) || bitDepth > 0 || nonEmpty(pixelFormat)
                    || nonEmpty(container) || nonEmpty(playbackType)
                    || playbackBitrateBps > 0L || bufferDurationMs >= 0L
                    || fileSizeBytes > 0L || nonEmpty(audioCodec) || audioChannels > 0
                    || audioBitrateBps > 0L || audioSampleRate > 0;
        }

        Builder buildUpon() {
            return new Builder(this);
        }
    }

    /** 复制并补全 Result 的字段；只填缺失项，不覆盖已有值。 */
    static final class Builder {
        private String mode;
        private int width;
        private int height;
        private float refreshRate;
        private long bitrateBps = -1L;
        private String origin;
        private String videoCodec;
        private int bitDepth;
        private String pixelFormat;
        private String container;
        private String playbackType;
        private long playbackBitrateBps = -1L;
        private long bufferDurationMs = -1L;
        private long fileSizeBytes = -1L;
        private String audioCodec;
        private int audioChannels;
        private long audioBitrateBps = -1L;
        private int audioSampleRate;

        Builder() {
        }

        Builder(Result r) {
            if (r == null) return;
            this.mode = r.mode;
            this.width = r.width;
            this.height = r.height;
            this.refreshRate = r.refreshRate;
            this.bitrateBps = r.bitrateBps;
            this.origin = r.origin;
            this.videoCodec = r.videoCodec;
            this.bitDepth = r.bitDepth;
            this.pixelFormat = r.pixelFormat;
            this.container = r.container;
            this.playbackType = r.playbackType;
            this.playbackBitrateBps = r.playbackBitrateBps;
            this.bufferDurationMs = r.bufferDurationMs;
            this.fileSizeBytes = r.fileSizeBytes;
            this.audioCodec = r.audioCodec;
            this.audioChannels = r.audioChannels;
            this.audioBitrateBps = r.audioBitrateBps;
            this.audioSampleRate = r.audioSampleRate;
        }

        Builder mode(String v) {
            if (!nonEmpty(mode) && nonEmpty(v)) mode = normalizeMode(v);
            return this;
        }

        /** 用系统实际画面模式覆盖已有模式（播放器上报的模式不再采用） */
        Builder forceMode(String v) {
            if (nonEmpty(v)) mode = normalizeMode(v);
            return this;
        }

        /** 丢弃播放器上报的模式：实际画面尚未已知时保持空，等待系统值 */
        Builder clearMode() {
            this.mode = null;
            return this;
        }

        Builder size(int w, int h) {
            if ((width <= 0 || height <= 0) && w > 0 && h > 0) {
                width = w;
                height = h;
            }
            return this;
        }

        /** 用系统实际画面的源裁剪分辨率覆盖播放器上报的分辨率 */
        Builder forceSize(int w, int h) {
            if (w > 0 && h > 0) {
                width = w;
                height = h;
            }
            return this;
        }

        Builder fps(float v) {
            if (!(refreshRate > 0f) && v > 0f && !Float.isNaN(v) && !Float.isInfinite(v)) {
                refreshRate = v;
            }
            return this;
        }

        Builder videoBitrate(long v) {
            if (bitrateBps <= 0L && v > 0L) bitrateBps = v;
            return this;
        }

        Builder videoCodec(String v) {
            if (!nonEmpty(videoCodec) && nonEmpty(v)) videoCodec = normalizeVideoCodec(v);
            return this;
        }

        /** 用系统实际解码器覆盖播放器上报值 */
        Builder forceVideoCodec(String v) {
            if (nonEmpty(v)) videoCodec = normalizeVideoCodec(v);
            return this;
        }

        Builder bitDepth(int v) {
            if (bitDepth <= 0 && v > 0) bitDepth = v;
            return this;
        }

        Builder pixelFormat(String v) {
            if (!nonEmpty(pixelFormat) && nonEmpty(v)) pixelFormat = normalizePixelFormat(v);
            return this;
        }

        Builder container(String v) {
            if (!nonEmpty(container) && nonEmpty(v)) container = normalizeContainer(v);
            return this;
        }

        Builder playbackType(String v) {
            if (!nonEmpty(playbackType) && nonEmpty(v)) playbackType = sanitize(v, 48);
            return this;
        }

        /** 面板里的完整播放类型比通用的「硬解/软解」更具体时覆盖它 */
        Builder preferPlaybackType(String v) {
            if (!nonEmpty(v)) return this;
            String s = sanitize(v, 48);
            if (!nonEmpty(playbackType) || isGenericDecodeType(playbackType)) {
                playbackType = s;
            }
            return this;
        }

        Builder playbackBitrate(long v) {
            if (playbackBitrateBps <= 0L && v > 0L) playbackBitrateBps = v;
            return this;
        }

        Builder bufferMs(long v) {
            if (bufferDurationMs < 0L && v >= 0L) bufferDurationMs = v;
            return this;
        }

        Builder fileSize(long v) {
            if (fileSizeBytes <= 0L && v > 0L) fileSizeBytes = v;
            return this;
        }

        Builder audioCodec(String v) {
            if (!nonEmpty(audioCodec) && nonEmpty(v)) audioCodec = normalizeAudioCodec(v);
            return this;
        }

        Builder audioChannels(int v) {
            if (audioChannels <= 0 && v > 0) audioChannels = v;
            return this;
        }

        Builder audioBitrate(long v) {
            if (audioBitrateBps <= 0L && v > 0L) audioBitrateBps = v;
            return this;
        }

        Builder audioSampleRate(int v) {
            if (audioSampleRate <= 0 && v > 0) audioSampleRate = v;
            return this;
        }

        Builder origin(String v) {
            if (!nonEmpty(origin) && nonEmpty(v)) origin = v;
            return this;
        }

        Result build() {
            return new Result(mode, width, height, refreshRate, bitrateBps, origin,
                    videoCodec, bitDepth, pixelFormat, container, playbackType,
                    playbackBitrateBps, bufferDurationMs, fileSizeBytes,
                    audioCodec, audioChannels, audioBitrateBps, audioSampleRate);
        }
    }

    static boolean isGenericDecodeType(String s) {
        if (s == null) return false;
        String t = s.trim();
        return "硬解".equals(t) || "软解".equals(t)
                || "hardware".equalsIgnoreCase(t) || "software".equalsIgnoreCase(t);
    }

    static Result parse(Bundle b) {
        if (b == null) return null;
        Builder x = new Builder();
        x.mode(asString(b.get(EXTRA_MODE)));
        int w = asInt(b.get(EXTRA_WIDTH), 0);
        int h = asInt(b.get(EXTRA_HEIGHT), 0);
        if (w > 0 && h > 0) x.size(w, h);
        x.fps(asFloat(b.get(EXTRA_REFRESH_RATE), 0f));
        x.videoBitrate(asLong(b.get(EXTRA_BITRATE), -1L));
        x.videoCodec(asString(b.get(EXTRA_VIDEO_CODEC)));
        x.bitDepth(asInt(b.get(EXTRA_BIT_DEPTH), 0));
        x.pixelFormat(asString(b.get(EXTRA_PIXEL_FORMAT)));
        x.container(asString(b.get(EXTRA_CONTAINER)));
        x.playbackType(asString(b.get(EXTRA_PLAYBACK_TYPE)));
        x.playbackBitrate(asLong(b.get(EXTRA_PLAYBACK_BITRATE), -1L));
        x.bufferMs(asLong(b.get(EXTRA_BUFFER_MS), -1L));
        x.fileSize(asLong(b.get(EXTRA_FILE_SIZE), -1L));
        x.audioCodec(asString(b.get(EXTRA_AUDIO_CODEC)));
        x.audioChannels(asInt(b.get(EXTRA_AUDIO_CHANNELS), 0));
        x.audioBitrate(asLong(b.get(EXTRA_AUDIO_BITRATE), -1L));
        x.audioSampleRate(asInt(b.get(EXTRA_AUDIO_SAMPLE_RATE), 0));
        x.origin(originOf(b));
        Result r = x.build();
        return r.hasSpec() ? r : null;
    }

    static String originOf(Bundle b) {
        if (b == null) return null;
        String origin = asString(b.get(EXTRA_ORIGIN));
        if (origin == null) return null;
        origin = origin.trim();
        if (origin.length() == 0) return null;
        return origin.length() > 20 ? origin.substring(0, 20) : origin;
    }

    static boolean readPlaying(Bundle b, boolean defaultValue) {
        if (b == null) return defaultValue;
        Object v = b.get(EXTRA_PLAYING);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).trim();
            if ("false".equalsIgnoreCase(s) || "0".equals(s) || "no".equalsIgnoreCase(s)) {
                return false;
            }
            if ("true".equalsIgnoreCase(s) || "1".equals(s) || "yes".equalsIgnoreCase(s)) {
                return true;
            }
        }
        return defaultValue;
    }

    /**
     * 统一常见 HDR 别名，多类型以 / 拼接：DV/HDR10+/HDR10/HLG/HDR/SDR。
     * 未知值保留播放器原文（压缩空白并限制长度），不擅自猜测。
     */
    static String normalizeMode(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.length() == 0) return null;

        String[] parts = s.split("[/,|]");
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            String t = part.trim();
            if (t.length() == 0) continue;
            String upper = t.toUpperCase(Locale.US).replace('_', ' ');
            String token;
            if ("DV".equals(upper)
                    || "DOVI".equals(upper)
                    || "DOLBY VISION".equals(upper)
                    || "DOLBYVISION".equals(upper)) {
                token = "DV";
            } else if ("HDR10+".equals(upper)
                    || "HDR10 PLUS".equals(upper)
                    || "HDR10+".equals(upper.replace(" ", ""))
                    || "HDR10PLUS".equals(upper.replace(" ", ""))) {
                token = "HDR10+";
            } else if ("HDR10".equals(upper)) {
                token = "HDR10";
            } else if ("HLG".equals(upper)) {
                token = "HLG";
            } else if ("SDR".equals(upper)) {
                token = "SDR";
            } else if ("HDR".equals(upper)) {
                token = "HDR";
            } else {
                token = collapseWhitespace(t);
                if (token.length() > 20) token = token.substring(0, 20);
            }
            if (!containsIgnoreCase(out, token)) out.add(token);
        }
        if (out.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(out.get(i));
        }
        return sb.toString();
    }

    static String normalizeVideoCodec(String raw) {
        if (raw == null) return null;
        String s = sanitize(raw, 24);
        if (s == null) return null;
        String label = FormatLabels.videoCodecLabel(s, s);
        return label != null ? label : s;
    }

    static String normalizeAudioCodec(String raw) {
        if (raw == null) return null;
        String s = sanitize(raw, 24);
        if (s == null) return null;
        String label = FormatLabels.audioCodecLabel(s, s);
        return label != null ? label : s;
    }

    static String normalizeContainer(String raw) {
        if (raw == null) return null;
        String s = sanitize(raw, 24);
        if (s == null) return null;
        if (s.indexOf('/') >= 0) {
            String label = FormatLabels.containerLabel(s);
            if (label != null) return label;
        }
        return s.toUpperCase(Locale.US);
    }

    static String normalizePixelFormat(String raw) {
        if (raw == null) return null;
        String s = sanitize(raw, 24);
        return s == null ? null : s.toLowerCase(Locale.US);
    }

    static String sanitize(String raw, int max) {
        if (raw == null) return null;
        String s = collapseWhitespace(raw.trim());
        if (s.length() == 0) return null;
        if (s.length() > max) s = s.substring(0, max).trim();
        return s.length() == 0 ? null : s;
    }

    private static boolean nonEmpty(String s) {
        return s != null && s.length() > 0;
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String s : list) {
            if (s.equalsIgnoreCase(value)) return true;
        }
        return false;
    }

    private static String collapseWhitespace(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        boolean lastSpace = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!lastSpace && sb.length() > 0) sb.append(' ');
                lastSpace = true;
            } else {
                sb.append(c);
                lastSpace = false;
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == ' ') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    private static String asString(Object v) {
        if (v == null) return null;
        if (v instanceof String) return (String) v;
        return String.valueOf(v);
    }

    private static int asInt(Object v, int def) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try {
                String s = ((String) v).trim();
                int dot = s.indexOf('.');
                if (dot >= 0) s = s.substring(0, dot);
                return Integer.parseInt(s);
            } catch (Throwable ignored) {
            }
        }
        return def;
    }

    private static long asLong(Object v, long def) {
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            try {
                String s = ((String) v).trim();
                if (s.indexOf('.') >= 0) return Math.round(Double.parseDouble(s));
                return Long.parseLong(s);
            } catch (Throwable ignored) {
            }
        }
        return def;
    }

    private static float asFloat(Object v, float def) {
        if (v instanceof Number) return ((Number) v).floatValue();
        if (v instanceof String) {
            try {
                String s = ((String) v).trim().toLowerCase(Locale.US);
                if (s.endsWith("hz")) s = s.substring(0, s.length() - 2).trim();
                if (s.endsWith("fps")) s = s.substring(0, s.length() - 3).trim();
                return Float.parseFloat(s);
            } catch (Throwable ignored) {
            }
        }
        return def;
    }

    // ------------------------------------------------------------ 广播上报存储

    static void saveBroadcastReport(Context ctx, boolean playing, Result r) {
        saveBroadcastReport(ctx, playing, r, r == null ? null : r.origin);
    }

    static void saveBroadcastReport(Context ctx, boolean playing, Result r, String origin) {
        saveSlot(ctx, PLAYER_PREFIX, playing, r);
    }

    private static void saveSlot(Context ctx, String prefix, boolean playing, Result r) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getApplicationContext()
                .getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        SharedPreferences.Editor e = sp.edit();
        e.putLong(prefix + P_AT, now);
        e.putBoolean(prefix + P_PLAYING, playing);
        if (playing && r != null) {
            putStringOrRemove(e, prefix + P_MODE, r.mode);
            e.putInt(prefix + P_WIDTH, Math.max(0, r.width));
            e.putInt(prefix + P_HEIGHT, Math.max(0, r.height));
            e.putFloat(prefix + P_REFRESH, Math.max(0f, r.refreshRate));
            e.putLong(prefix + P_BITRATE, r.bitrateBps);
            putStringOrRemove(e, prefix + P_VIDEO_CODEC, r.videoCodec);
            e.putInt(prefix + P_BIT_DEPTH, Math.max(0, r.bitDepth));
            putStringOrRemove(e, prefix + P_PIXEL_FORMAT, r.pixelFormat);
            putStringOrRemove(e, prefix + P_CONTAINER, r.container);
            putStringOrRemove(e, prefix + P_PLAYBACK_TYPE, r.playbackType);
            e.putLong(prefix + P_PLAYBACK_BITRATE, r.playbackBitrateBps);
            e.putLong(prefix + P_BUFFER_MS, r.bufferDurationMs);
            e.putLong(prefix + P_FILE_SIZE, r.fileSizeBytes);
            putStringOrRemove(e, prefix + P_AUDIO_CODEC, r.audioCodec);
            e.putInt(prefix + P_AUDIO_CHANNELS, Math.max(0, r.audioChannels));
            e.putLong(prefix + P_AUDIO_BITRATE, r.audioBitrateBps);
            e.putInt(prefix + P_AUDIO_SAMPLE_RATE, Math.max(0, r.audioSampleRate));
        } else {
            removeSlotValues(e, prefix);
        }
        e.apply();
    }

    private static void putStringOrRemove(SharedPreferences.Editor e, String key, String v) {
        if (nonEmpty(v)) e.putString(key, v);
        else e.remove(key);
    }

    private static void removeSlotValues(SharedPreferences.Editor e, String prefix) {
        e.remove(prefix + P_MODE);
        e.remove(prefix + P_WIDTH);
        e.remove(prefix + P_HEIGHT);
        e.remove(prefix + P_REFRESH);
        e.remove(prefix + P_BITRATE);
        e.remove(prefix + P_VIDEO_CODEC);
        e.remove(prefix + P_BIT_DEPTH);
        e.remove(prefix + P_PIXEL_FORMAT);
        e.remove(prefix + P_CONTAINER);
        e.remove(prefix + P_PLAYBACK_TYPE);
        e.remove(prefix + P_PLAYBACK_BITRATE);
        e.remove(prefix + P_BUFFER_MS);
        e.remove(prefix + P_FILE_SIZE);
        e.remove(prefix + P_AUDIO_CODEC);
        e.remove(prefix + P_AUDIO_CHANNELS);
        e.remove(prefix + P_AUDIO_BITRATE);
        e.remove(prefix + P_AUDIO_SAMPLE_RATE);
    }

    /** 普通播放器上报（显式广播） */
    static Result readBroadcastReport(Context ctx) {
        return readSlot(ctx, PLAYER_PREFIX, BROADCAST_TTL_MS, null);
    }

    private static Result readSlot(Context ctx, String prefix, long ttlMs, String origin) {
        try {
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE);
            if (!sp.getBoolean(prefix + P_PLAYING, false)) return null;
            long at = sp.getLong(prefix + P_AT, 0L);
            long age = System.currentTimeMillis() - at;
            if (at <= 0L || age < 0L || age > ttlMs) return null;
            Builder x = new Builder();
            x.mode(sp.getString(prefix + P_MODE, null));
            int w = sp.getInt(prefix + P_WIDTH, 0);
            int h = sp.getInt(prefix + P_HEIGHT, 0);
            if (w > 0 && h > 0) x.size(w, h);
            x.fps(sp.getFloat(prefix + P_REFRESH, 0f));
            x.videoBitrate(sp.getLong(prefix + P_BITRATE, -1L));
            x.videoCodec(sp.getString(prefix + P_VIDEO_CODEC, null));
            x.bitDepth(sp.getInt(prefix + P_BIT_DEPTH, 0));
            x.pixelFormat(sp.getString(prefix + P_PIXEL_FORMAT, null));
            x.container(sp.getString(prefix + P_CONTAINER, null));
            x.playbackType(sp.getString(prefix + P_PLAYBACK_TYPE, null));
            x.playbackBitrate(sp.getLong(prefix + P_PLAYBACK_BITRATE, -1L));
            x.bufferMs(sp.getLong(prefix + P_BUFFER_MS, -1L));
            x.fileSize(sp.getLong(prefix + P_FILE_SIZE, -1L));
            x.audioCodec(sp.getString(prefix + P_AUDIO_CODEC, null));
            x.audioChannels(sp.getInt(prefix + P_AUDIO_CHANNELS, 0));
            x.audioBitrate(sp.getLong(prefix + P_AUDIO_BITRATE, -1L));
            x.audioSampleRate(sp.getInt(prefix + P_AUDIO_SAMPLE_RATE, 0));
            x.origin(origin);
            Result r = x.build();
            return r.hasSpec() ? r : null;
        } catch (Throwable t) {
            return null;
        }
    }
}