package com.tv.overlay;

import java.util.Locale;

/** Pure helper for turning player / decoder metadata into overlay fields. */
final class FormatLabels {

    private FormatLabels() {}

    static String deriveMode(String mime, int colorTransfer, boolean hdrStaticInfo,
                             boolean hdr10Plus, boolean dolbyKey, String debugText) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        String d = debugText == null ? "" : debugText.toLowerCase(Locale.ROOT);
        if (dolbyKey || m.contains("dolby") || m.contains("dovi")
                || d.contains("dolby-vision") || d.contains("dovi")
                || d.contains("dvhe") || d.contains("dvh1")
                || d.contains("dav1") || d.contains("dva1")) {
            return "DV";
        }
        if (hdr10Plus) return "HDR10+";
        // MediaFormat / ColorInfo COLOR_TRANSFER_ST2084 = 6, COLOR_TRANSFER_HLG = 7
        if (colorTransfer == 6) return "HDR10";
        if (colorTransfer == 7) return "HLG";
        if (hdrStaticInfo) return "HDR10";
        return "SDR";
    }

    static int normalizeHeight(int h) {
        if (h == 1088) return 1080;
        if (h == 544) return 540;
        return h;
    }

    /** Human codec label for the video track (HEVC / H.264 / AV1 / VP9 ...). */
    static String videoCodecLabel(String mime, String codecs) {
        String m = lower(mime);
        String c = lower(codecs);
        if (m.contains("hevc") || m.contains("h265") || m.contains("h.265")
                || c.startsWith("hev1") || c.startsWith("hvc1")
                || c.startsWith("dvhe") || c.startsWith("dvh1")) {
            return "HEVC";
        }
        if (m.contains("avc") || m.contains("h264") || m.contains("h.264")
                || c.startsWith("avc1") || c.startsWith("avc3")) {
            return "H.264";
        }
        if (m.contains("av01") || m.contains("av1") || c.startsWith("dav1") || c.startsWith("dva1")) {
            return "AV1";
        }
        if (m.contains("vp9") || m.contains("vp09") || c.startsWith("vp09")) return "VP9";
        if (m.contains("vp8") || m.contains("vp08")) return "VP8";
        if (m.contains("mp4v")) return "MPEG-4";
        if (m.contains("mpeg2")) return "MPEG-2";
        if (m.startsWith("video/")) {
            String tail = m.substring("video/".length());
            if (tail.length() > 0) return tail.toUpperCase(Locale.US);
        }
        return null;
    }

    /** Human codec label for the audio track. */
    static String audioCodecLabel(String mime, String codecs) {
        String m = lower(mime);
        String c = lower(codecs);
        if (m.contains("mp4a") || m.contains("aac") || c.startsWith("mp4a")) return "AAC";
        if (m.contains("eac3") || m.contains("ec-3")) return "E-AC-3";
        if (m.contains("ac3") || m.contains("ac-3")) return "AC-3";
        if (m.contains("dts")) return "DTS";
        if (m.contains("opus")) return "Opus";
        if (m.contains("flac")) return "FLAC";
        if (m.contains("vorbis")) return "Vorbis";
        if (m.contains("mpeg") || m.contains("mp3")) return "MP3";
        if (m.contains("pcm") || m.contains("raw")) return "PCM";
        if (m.contains("alac")) return "ALAC";
        if (m.startsWith("audio/")) {
            String tail = m.substring("audio/".length());
            if (tail.length() > 0) return tail.toUpperCase(Locale.US);
        }
        return null;
    }

    /** Container label from a MIME type such as video/mp4 or application/x-matroska. */
    static String containerLabel(String mime) {
        String m = lower(mime);
        if (m.length() == 0) return null;
        if (m.contains("matroska")) return "MKV";
        if (m.contains("webm")) return "WebM";
        if (m.contains("quicktime")) return "MOV";
        if (m.contains("mp4")) return "MP4";
        if (m.contains("mp2t") || m.contains("mpegts")) return "TS";
        if (m.contains("mpegurl") || m.contains("m3u8")) return "HLS";
        if (m.contains("flv")) return "FLV";
        if (m.contains("avi")) return "AVI";
        if (m.contains("asf")) return "ASF";
        if (m.contains("ogg")) return "OGG";
        if (m.contains("mpeg")) return "MPEG";
        return null;
    }

    /**
     * Parse codec string (RFC 6381 style) for common 8/10/12-bit profiles.
     * Returns 0 when the codec string does not unambiguously encode bit depth.
     */
    static int bitDepthFromCodec(String mime, String codecs) {
        String m = lower(mime);
        String c = lower(codecs);
        if (c.length() == 0) return 0;
        try {
            if (m.contains("hevc") || m.contains("h265")
                    || c.startsWith("hev1") || c.startsWith("hvc1")
                    || c.startsWith("dvhe") || c.startsWith("dvh1")) {
                String[] p = c.split("\\.");
                if (p.length >= 2) {
                    int profile = parseInt(p[1]);
                    if (profile == 1 || profile == 3) return 8;
                    if (profile == 2) return 10;
                }
                return 0;
            }
            if (m.contains("av1") || m.contains("av01")
                    || c.startsWith("av01") || c.startsWith("dav1") || c.startsWith("dva1")) {
                String[] p = c.split("\\.");
                // av01.P.LLT.DD... -> component 3 starts with two-digit bit depth
                if (p.length >= 4) {
                    String depth = p[3];
                    if (depth.startsWith("12")) return 12;
                    if (depth.startsWith("10")) return 10;
                    if (depth.startsWith("08") || depth.startsWith("8")) return 8;
                }
                return 0;
            }
            if (m.contains("vp9") || m.contains("vp09") || c.startsWith("vp09")) {
                String[] p = c.split("\\.");
                if (p.length >= 4) {
                    String depth = p[3];
                    if (depth.startsWith("12")) return 12;
                    if (depth.startsWith("10")) return 10;
                    if (depth.startsWith("08") || depth.startsWith("8")) return 8;
                }
                if (p.length >= 2) {
                    int profile = parseInt(p[1]);
                    if (profile == 2 || profile == 3) return 10;
                    if (profile == 0 || profile == 1) return 8;
                }
                return 0;
            }
            if (m.contains("avc") || c.startsWith("avc1") || c.startsWith("avc3")) {
                String hex = c.startsWith("avc1.") || c.startsWith("avc3.")
                        ? c.substring(5) : "";
                if (hex.length() >= 2) {
                    int profile = Integer.parseInt(hex.substring(0, 2), 16);
                    if (profile == 0x6E || profile == 0x7A) return 10;
                    if (profile == 0x64 || profile == 0x4D || profile == 0x58
                            || profile == 0x42) return 8;
                }
                return 0;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** Bit depth from Android MediaCodecInfo.CodecProfileLevel profile constant. */
    static int bitDepthFromProfile(String mime, int profile) {
        if (profile <= 0) return 0;
        String m = lower(mime);
        if (m.contains("hevc") || m.contains("h265") || m.contains("dolby")) {
            if (profile == 2 || profile == 4096 || profile == 8192) return 10;
            if (profile == 1) return 8;
            return 0;
        }
        if (m.contains("av1")) {
            if (profile == 2 || profile == 4096 || profile == 8192) return 10;
            if (profile == 1) return 8;
            return 0;
        }
        if (m.contains("vp9")) {
            if (profile == 4 || profile == 4096 || profile == 16384
                    || profile == 8 || profile == 8192 || profile == 32768) return 10;
            if (profile == 1 || profile == 2) return 8;
            return 0;
        }
        if (m.contains("avc") || m.contains("h264")) {
            if (profile == 16 || profile == 32 || profile == 64) return 10;
            if (profile == 1 || profile == 2 || profile == 4 || profile == 8
                    || profile == 65536 || profile == 524288) return 8;
            return 0;
        }
        return 0;
    }

    /** Best-effort pixel format label (4:2:0 assumed for common 8/10/12-bit profiles). */
    static String pixelFormat(int bitDepth) {
        if (bitDepth == 10) return "yuv420p10le";
        if (bitDepth == 12) return "yuv420p12le";
        if (bitDepth == 8) return "yuv420p";
        return null;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return -1;
        }
    }
}