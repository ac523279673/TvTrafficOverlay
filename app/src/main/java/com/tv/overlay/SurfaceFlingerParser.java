package com.tv.overlay;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses `dumpsys SurfaceFlinger` / `dumpsys SurfaceFlinger --list` /
 * `dumpsys SurfaceFlinger --latency <layer>` output to estimate the video
 * stream that is really being rendered.
 *
 * Pure Java on purpose: this class is covered by the offline JVM tests.
 * SurfaceFlinger dump formats differ between Android versions and OEM ROMs,
 * so every field is parsed defensively and missing fields simply stay empty.
 */
final class SurfaceFlingerParser {

    private static final Pattern ACTIVE_BUFFER = Pattern.compile(
            "activeBuffer=\\[\\s*(\\d+)\\s*x\\s*(\\d+)\\s*:\\s*([^,\\]]*),\\s*([^\\]]*)\\]");
    private static final Pattern GEOM_BUFFER = Pattern.compile(
            "geomBufferSize=\\[\\s*(-?\\d+)[\\s,]+(-?\\d+)[\\s,]+(-?\\d+)[\\s,]+(-?\\d+)\\s*\\]");
    private static final Pattern GEOM_CROP = Pattern.compile(
            "geomContentCrop=\\[\\s*(-?\\d+)[\\s,]+(-?\\d+)[\\s,]+(-?\\d+)[\\s,]+(-?\\d+)\\s*\\]");
    /** Android 14/15 Output Layer dump：sourceCrop=[l t r b]（浮点像素坐标） */
    private static final Pattern SOURCE_CROP = Pattern.compile(
            "sourceCrop=\\[\\s*(-?[0-9.]+)\\s+(-?[0-9.]+)\\s+(-?[0-9.]+)\\s+(-?[0-9.]+)\\s*\\]");
    /** HWC 层列表行：layer: 10862 name: SurfaceView[...] z: 0 ... format: Y_CBCR_420_TP10_UBWC */
    private static final Pattern HWC_LAYER_LINE = Pattern.compile(
            "layer:\\s*\\d+\\s+name:\\s+(.*?)\\s+z:.*?\\bformat:\\s+([A-Za-z0-9_]+)");
    private static final Pattern LAYER_SIZE = Pattern.compile("(?<![a-zA-Z])size=\\((\\d+),\\s*(\\d+)\\)");
    private static final Pattern DATASPACE = Pattern.compile(
            "dataspace=([^,\\s]+(?:\\s*\\(\\d+\\))?)");
    private static final Pattern HDR_TYPES = Pattern.compile(
            "hdr\\s+metadata\\s+types\\s*=\\s*(0x[0-9a-fA-F]+|\\d+)");
    private static final Pattern SLOT_BUFFER = Pattern.compile(
            "buffer:\\s*slot=(-?\\d+)\\s+buffer=(0x[0-9a-fA-F]+|\\d+)");
    private static final Pattern LAYER_PACKAGE = Pattern.compile(
            "([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+)/");
    private static final Pattern LIST_REQUESTED = Pattern.compile("RequestedLayerState\\{(.+)\\}");
    private static final Pattern LIST_PAREN = Pattern.compile("Layer\\s+\\S+\\s+\\((.+)\\)");

    private static final double[] COMMON_FPS = {
            23.976, 24.0, 25.0, 29.97, 30.0, 48.0, 50.0, 59.94, 60.0, 100.0, 119.88, 120.0
    };

    private SurfaceFlingerParser() {}

    static final class Layer {
        String name = "";
        String pkg;
        int width;
        int height;
        String dataspace;
        String mode = "SDR";
        int hdrMetadataTypes;
        String format;
        boolean visible = true;
        boolean hasBuffer;
        boolean protectedContent;
        boolean surfaceView;
        boolean yuv;
        boolean hasActiveBufferDims;
        int displayWidth;
        int displayHeight;

        boolean hasAnyInfo() {
            return name.length() > 0 && (width > 0 || height > 0 || surfaceView || protectedContent);
        }
    }

    static final class Latency {
        final boolean valid;
        final boolean fresh;
        final float fps;
        final long frameAgeMs;
        final int sampleCount;

        Latency(boolean valid, boolean fresh, float fps, long frameAgeMs, int sampleCount) {
            this.valid = valid;
            this.fresh = fresh;
            this.fps = fps;
            this.frameAgeMs = frameAgeMs;
            this.sampleCount = sampleCount;
        }

        static final Latency INVALID = new Latency(false, false, 0f, -1, 0);
    }

    static final class Result {
        final String mode;
        final int width;
        final int height;
        final float refreshRate;
        final String layerName;
        final String layerPackage;
        final String foregroundPackage;
        final boolean latencyAvailable;
        final long frameAgeMs;

        Result(String mode, int width, int height, float refreshRate, String layerName,
               String layerPackage, String foregroundPackage, boolean latencyAvailable, long frameAgeMs) {
            this.mode = mode == null ? "SDR" : mode;
            this.width = width;
            this.height = height;
            this.refreshRate = refreshRate;
            this.layerName = layerName;
            this.layerPackage = layerPackage;
            this.foregroundPackage = foregroundPackage;
            this.latencyAvailable = latencyAvailable;
            this.frameAgeMs = frameAgeMs;
        }

        boolean hasSpec() {
            return width > 0 || height > 0 || refreshRate > 0f || (mode != null && mode.length() > 0);
        }
    }

    static boolean isLayerHeader(String line) {
        if (line == null) return false;
        String t = line.trim();
        if (t.length() < 4) return false;
        char c = t.charAt(0);
        if (c != '+' && c != '*' && c != '-') return false;
        if (t.charAt(1) != ' ') return false;
        String rest = t.substring(2).trim();
        return rest.startsWith("Layer ") || rest.startsWith("BufferStateLayer")
                || rest.startsWith("BufferLayer") || rest.startsWith("ContainerLayer")
                || rest.startsWith("EffectLayer") || rest.startsWith("ColorLayer");
    }

    /** Android 14/15 `dumpsys SurfaceFlinger` 的 Output Layer 头。 */
    static boolean isOutputLayerHeader(String line) {
        if (line == null) return false;
        String t = line.trim();
        if (t.startsWith("+ ") || t.startsWith("- ") || t.startsWith("* ")) {
            t = t.substring(2).trim();
        }
        return t.startsWith("Output Layer 0x") || t.startsWith("Output Layer ");
    }

    private static boolean isAnyLayerHeader(String line) {
        return isLayerHeader(line) || isOutputLayerHeader(line);
    }

    private static boolean isOutputBlockBoundary(String line) {
        if (line == null) return false;
        String t = line.trim();
        return t.startsWith("Display ") || t.equals("Layers") || t.matches("\\d+\\s+Layers");
    }

    static List<Layer> parseLayers(String dump) {
        List<Layer> out = new ArrayList<>();
        if (dump == null || dump.length() == 0) return out;
        String[] lines = dump.split("\r?\n", -1);
        int i = 0;
        while (i < lines.length) {
            if (!isAnyLayerHeader(lines[i])) {
                i++;
                continue;
            }
            boolean outputStyle = isOutputLayerHeader(lines[i]);
            String trimmed = lines[i].trim();
            int open = trimmed.indexOf('(');
            if (open < 0) {
                i++;
                continue;
            }
            StringBuilder name = new StringBuilder();
            int depth = 0;
            boolean started = false;
            int closeLine = i;
            int closeCol = -1;
            String cur = trimmed;
            int startPos = open;
            while (true) {
                for (int k = startPos; k < cur.length(); k++) {
                    char ch = cur.charAt(k);
                    if (ch == '(') {
                        depth++;
                        if (started) name.append(ch);
                        started = true;
                    } else if (ch == ')') {
                        depth--;
                        if (depth == 0) {
                            closeCol = k;
                            break;
                        }
                        if (started) name.append(ch);
                    } else if (started) {
                        name.append(ch);
                    }
                }
                if (closeCol >= 0) break;
                closeLine++;
                if (closeLine >= lines.length) break;
                cur = lines[closeLine].trim();
                startPos = 0;
            }
            if (closeCol < 0) {
                i++;
                continue;
            }
            int blockStart = closeLine + 1;
            int j = blockStart;
            while (j < lines.length && !isAnyLayerHeader(lines[j])
                    && !(outputStyle && isOutputBlockBoundary(lines[j]))) {
                j++;
            }
            StringBuilder block = new StringBuilder();
            for (int k = blockStart; k < j; k++) {
                block.append(lines[k]).append('\n');
            }
            Layer layer = new Layer();
            layer.name = name.toString().trim();
            parseLayerBlock(layer, block.toString());
            if (layer.hasAnyInfo()) {
                out.add(layer);
            }
            i = j;
        }
        applyHwcFormats(out, dump);
        return out;
    }

    /** Android 15 HWC 层列表会给出实际像素格式（如 Y_CBCR_420_TP10_UBWC）。 */
    private static void applyHwcFormats(List<Layer> layers, String dump) {
        if (layers == null || layers.isEmpty() || dump == null) return;
        List<String[]> hwc = new ArrayList<>();
        for (String line : dump.split("\r?\n")) {
            if (line.indexOf("name:") < 0 || line.indexOf("format:") < 0) continue;
            Matcher m = HWC_LAYER_LINE.matcher(line);
            if (m.find()) {
                String n = m.group(1) == null ? "" : m.group(1).trim();
                String f = m.group(2) == null ? "" : m.group(2).trim();
                if (n.length() > 0 && f.length() > 0) hwc.add(new String[]{n, f});
            }
        }
        if (hwc.isEmpty()) return;
        for (Layer layer : layers) {
            if (!layer.surfaceView) continue;
            String bestFmt = null;
            for (String[] h : hwc) {
                boolean pkgMatch = layer.pkg != null && h[0].contains(layer.pkg);
                if (pkgMatch || (layer.pkg == null && h[0].toLowerCase(Locale.ROOT).contains("surfaceview"))) {
                    bestFmt = h[1];
                    break;
                }
            }
            if (bestFmt != null) {
                layer.format = bestFmt;
                layer.yuv = isYuvFormat(bestFmt);
            }
        }
    }

    static int bitDepthFromFormat(String fmt) {
        if (fmt == null) return 0;
        String f = fmt.toUpperCase(Locale.ROOT);
        if (f.contains("P016") || f.contains("16BIT") || f.contains("_16")) return 16;
        if (f.contains("P012") || f.contains("12BIT") || f.contains("_12")) return 12;
        if (f.contains("TP10") || f.contains("P010") || f.contains("10BIT")
                || f.contains("_10") || f.contains("101010")) return 10;
        if (f.contains("YUV") || f.contains("YCBCR") || f.contains("Y_CBCR")
                || f.contains("CBCR") || f.contains("CRCB") || f.contains("NV12")
                || f.contains("NV21") || f.contains("I420") || f.contains("RGB")) return 8;
        return 0;
    }

    /** 把 HWC 像素格式归一成常见的像素格式名称；无法识别时返回原始字符串。 */
    static String pixelFormatFromHwc(String fmt) {
        if (fmt == null) return null;
        String f = fmt.toUpperCase(Locale.ROOT);
        int depth = bitDepthFromFormat(f);
        boolean p010 = f.contains("P010") || f.contains("P016") || f.contains("TP10") || f.contains("10BIT");
        if (f.contains("YCBCR") || f.contains("Y_CBCR") || f.contains("CBCR")
                || f.contains("CRCB") || f.contains("YUV") || f.contains("NV12")
                || f.contains("NV21") || f.contains("I420") || p010) {
            if (depth >= 16) return "p016le";
            if (depth == 12) return "p012le";
            if (depth == 10) return "yuv420p10le";
            if (f.contains("422")) return "yuv422";
            if (f.contains("444")) return "yuv444";
            return "yuv420p";
        }
        return fmt;
    }

    private static void parseLayerBlock(Layer layer, String block) {
        if (layer == null || block == null) return;
        String lowerName = layer.name.toLowerCase(Locale.ROOT);
        layer.surfaceView = lowerName.contains("surfaceview") || lowerName.contains("videoview")
                || lowerName.contains("playersurface") || lowerName.contains("video surface");
        Matcher pm = LAYER_PACKAGE.matcher(layer.name);
        if (pm.find()) layer.pkg = pm.group(1);

        Matcher ab = ACTIVE_BUFFER.matcher(block);
        if (ab.find()) {
            int w = parseIntSafe(ab.group(1));
            int h = parseIntSafe(ab.group(2));
            String fmt = ab.group(4) == null ? "" : ab.group(4).trim();
            layer.format = fmt;
            if (w > 0 && h > 0) {
                layer.width = w;
                layer.height = normalizeHeight(h);
                layer.hasActiveBufferDims = true;
                layer.hasBuffer = true;
            }
            layer.yuv = isYuvFormat(fmt);
        }

        if (!layer.hasActiveBufferDims) {
            int[] srcCrop = matchFloatRect(SOURCE_CROP, block);
            if (srcCrop != null && srcCrop[0] > 0 && srcCrop[1] > 0) {
                // Android 15 Output Layer：可见源裁剪区域（像素）
                layer.width = srcCrop[0];
                layer.height = normalizeHeight(srcCrop[1]);
                layer.hasBuffer = true;
            } else {
                int[] geom = matchRect(GEOM_BUFFER, block);
                if (geom != null) {
                    layer.width = geom[0];
                    layer.height = normalizeHeight(geom[1]);
                    layer.hasBuffer = layer.width > 0 && layer.height > 0;
                } else {
                    int[] crop = matchRect(GEOM_CROP, block);
                    if (crop != null) {
                        layer.width = crop[0];
                        layer.height = normalizeHeight(crop[1]);
                        layer.hasBuffer = layer.width > 0 && layer.height > 0;
                    }
                }
            }
        }

        // Newer Android 14 composition-state dumps expose the visible layer
        // geometry separately from the buffer geometry.
        Matcher sm = LAYER_SIZE.matcher(block);
        if (sm.find()) {
            layer.displayWidth = parseIntSafe(sm.group(1));
            layer.displayHeight = parseIntSafe(sm.group(2));
        }

        Matcher dm = DATASPACE.matcher(block);
        if (dm.find()) {
            layer.dataspace = dm.group(1).trim();
        }

        Matcher hm = HDR_TYPES.matcher(block);
        if (hm.find()) {
            layer.hdrMetadataTypes = (int) parseLongSafe(hm.group(1));
        }

        String lowerBlock = block.toLowerCase(Locale.ROOT);
        layer.protectedContent = lowerBlock.contains("hasprotectedcontent=true")
                || lowerBlock.contains("isprotected=1") || lowerBlock.contains("isprotected=true");

        if (lowerBlock.contains("isvisible=false") || lowerBlock.contains("isvisible=0")) {
            layer.visible = false;
        }
        if (lowerBlock.contains("alpha=0.000000")) {
            layer.visible = false;
        }

        Matcher sb = SLOT_BUFFER.matcher(block);
        if (sb.find()) {
            int slot = parseIntSafe(sb.group(1));
            long addr = parseLongSafe(sb.group(2));
            if (slot < 0 || addr == 0) {
                if (!layer.hasActiveBufferDims) layer.hasBuffer = false;
            } else {
                layer.hasBuffer = true;
            }
        }
        if (layer.width <= 0 && layer.surfaceView && layer.displayWidth > 0 && layer.displayHeight > 0) {
            // Last-resort fallback for OEM dumps that omit buffer geometry.
            layer.width = layer.displayWidth;
            layer.height = normalizeHeight(layer.displayHeight);
            layer.hasBuffer = true;
        }
        if (!layer.hasBuffer) layer.visible = false;

        layer.mode = deriveMode(layer.dataspace, layer.hdrMetadataTypes, block);
    }

    private static int[] matchRect(Pattern p, String block) {
        Matcher m = p.matcher(block);
        if (!m.find()) return null;
        int l = parseIntSafe(m.group(1));
        int t = parseIntSafe(m.group(2));
        int r = parseIntSafe(m.group(3));
        int b = parseIntSafe(m.group(4));
        int w;
        int h;
        if (r > l && b > t) {
            w = r - l;
            h = b - t;
        } else {
            w = r;
            h = b;
        }
        if (w <= 0 || h <= 0) return null;
        return new int[]{w, h};
    }

    private static int[] matchFloatRect(Pattern p, String block) {
        Matcher m = p.matcher(block);
        if (!m.find()) return null;
        try {
            double l = Double.parseDouble(m.group(1));
            double t = Double.parseDouble(m.group(2));
            double r = Double.parseDouble(m.group(3));
            double b = Double.parseDouble(m.group(4));
            int w = (int) Math.round(r - l);
            int h = (int) Math.round(b - t);
            if (w <= 0 || h <= 0) return null;
            return new int[]{w, h};
        } catch (Throwable ignored) {
            return null;
        }
    }

    static int normalizeHeight(int h) {
        // Decoders commonly align 1080 to 1088; SurfaceFlinger may expose the
        // aligned buffer height instead of the visible height.
        if (h == 1088) return 1080;
        if (h == 544) return 540;
        return h;
    }

    static boolean isYuvFormat(String fmt) {
        if (fmt == null) return false;
        String f = fmt.toUpperCase(Locale.ROOT);
        return f.contains("YUV") || f.contains("YCBCR") || f.contains("Y_CBCR") || f.contains("NV12") || f.contains("NV21")
                || f.contains("YV12") || f.contains("I420") || f.contains("P010") || f.contains("P016")
                || f.contains("420_888") || f.contains("422") || f.contains("444");
    }

    /** 当前实际显示输出（无视频层时用于显示电视/屏幕此刻的真实模式与分辨率）。 */
    static final class DisplayOutput {
        String id = "";
        String name = "";
        boolean external;
        boolean enabled;
        int width;
        int height;
        float refreshRate;
        String dataspace = "";
        String mode = "SDR";
    }

    /**
     * 解析 `dumpsys SurfaceFlinger` 中启用的物理显示输出（优先 HDMI/外部显示），
     * 读取 activeMode 的当前分辨率/刷新率与显示级 dataspace（实际输出模式，不是 HDR 能力列表）。
     */
    static DisplayOutput pickDisplayOutput(String dump) {
        if (dump == null || dump.length() == 0) return null;
        String[] lines = dump.split("\r?\n", -1);
        // 1) Display <id> 段里的 activeMode（当前模式，不是 displayModes 支持列表）
        java.util.Map<String, int[]> sizes = new java.util.HashMap<>();
        java.util.Map<String, Float> rates = new java.util.HashMap<>();
        java.util.regex.Pattern idLine = java.util.regex.Pattern.compile("^Display (\\d+)\\s*$");
        java.util.regex.Pattern activeMode = java.util.regex.Pattern.compile(
                "activeMode=\\{[^}]*resolution=(\\d+)x(\\d+),\\s*(?:vsyncRate|refreshRate)=([0-9.]+)\\s*Hz");
        // Android 14 部分 ROM（如小米盒子）只打印 activeMode=60.00 Hz (60.00 Hz)，分辨率在别处；
        // 旧正则匹配不到会把刷新率丢成 0，画面信息里的帧率就变成 --。
        java.util.regex.Pattern activeHz = java.util.regex.Pattern.compile(
                "^\\s*activeMode=([0-9.]+)\\s*Hz\\b");
        for (int i = 0; i < lines.length; i++) {
            Matcher im = idLine.matcher(lines[i]);
            if (!im.find()) continue;
            String id = im.group(1);
            for (int k = i + 1; k < lines.length && k <= i + 80; k++) {
                String line = lines[k];
                if (idLine.matcher(line).find()) break;
                Matcher am = activeMode.matcher(line);
                if (am.find()) {
                    try {
                        sizes.put(id, new int[]{Integer.parseInt(am.group(1)), Integer.parseInt(am.group(2))});
                        rates.put(id, Float.parseFloat(am.group(3)));
                    } catch (Throwable ignored) {
                    }
                    break;
                }
                Matcher hm = activeHz.matcher(line);
                if (hm.find()) {
                    try {
                        rates.put(id, Float.parseFloat(hm.group(1)));
                    } catch (Throwable ignored) {
                    }
                    break;
                }
            }
        }
        // 2) 物理显示块：连接类型、开关、当前 dataspace
        java.util.regex.Pattern phys = java.util.regex.Pattern.compile(
                "^Display (\\d+) \\(physical, \"([^\"]*)\"\\)");
        java.util.regex.Pattern dsLine = java.util.regex.Pattern.compile(
                "(?m)^\\s*colorMode=.*?\\bdataspace=([^\\n]+)");
        DisplayOutput fallback = null;
        for (int i = 0; i < lines.length; i++) {
            Matcher pm = phys.matcher(lines[i]);
            if (!pm.find()) continue;
            int end = lines.length;
            for (int k = i + 1; k < lines.length; k++) {
                if (phys.matcher(lines[k]).find()) {
                    end = k;
                    break;
                }
            }
            StringBuilder block = new StringBuilder();
            for (int k = i; k < end; k++) block.append(lines[k]).append('\n');
            String b = block.toString();
            DisplayOutput out = new DisplayOutput();
            out.id = pm.group(1);
            String pname = pm.group(2) == null ? "" : pm.group(2).trim();
            out.name = pname.length() > 0 ? pname : out.id;
            out.external = b.contains("connectionType:External") || pname.equalsIgnoreCase("HDMI");
            out.enabled = !b.contains("isEnabled=false");
            int[] sz = sizes.get(out.id);
            if (sz != null) {
                out.width = sz[0];
                out.height = sz[1];
            }
            Float rr = rates.get(out.id);
            if (rr != null) out.refreshRate = rr;
            if (out.width <= 0 || out.height <= 0) {
                Matcher fb = java.util.regex.Pattern.compile(
                        "framebufferSpace=ProjectionSpace\\{bounds=Rect\\(0, 0, (\\d+), (\\d+)\\)").matcher(b);
                if (fb.find()) {
                    try {
                        out.width = Integer.parseInt(fb.group(1));
                        out.height = Integer.parseInt(fb.group(2));
                    } catch (Throwable ignored) {
                    }
                }
            }
            Matcher dm = dsLine.matcher(b);
            if (dm.find()) {
                out.dataspace = dm.group(1).trim();
                // 有些 ROM 显示级 dataspace 为 UNKNOWN(0)，退回第一层 Output Layer 的 dataspace
                if (out.dataspace.startsWith("UNKNOWN") || out.dataspace.startsWith("0x00000000")) {
                    Matcher lm = DATASPACE.matcher(b);
                    if (lm.find()) out.dataspace = lm.group(1).trim();
                }
            } else {
                Matcher lm = DATASPACE.matcher(b);
                if (lm.find()) out.dataspace = lm.group(1).trim();
            }
            out.mode = deriveMode(out.dataspace, 0, "");
            if (out.width <= 0 || out.height <= 0) continue;
            if (out.enabled && out.external) return out;
            if (out.enabled && fallback == null) fallback = out;
        }
        return fallback;
    }

    /**
     * 按实际合成层的 dataspace / HDR 元数据判定画面模式。
     *
     * Android 15 的 Output Layer 常把 dataspace 打成数值（如 0x10810000），
     * 不能只匹配 PQ/HLG 文本；按 libui::Dataspace 位布局解码：
     *   standard = (v >> 16) & 0x3F，transfer = (v >> 22) & 0x1F，range = (v >> 27) & 0x7
     * transfer: 7 = ST2084/PQ(HDR10)，8 = HLG；Dolby Vision 由元数据/块内标记判定。
     */
    static String deriveMode(String dataspace, int hdrTypes, String block) {
        String dsRaw = dataspace == null ? "" : dataspace.trim();
        String all = (dsRaw + " " + (block == null ? "" : block)).toLowerCase(Locale.ROOT);
        if (all.contains("dolby") || all.contains("dovi") || (hdrTypes & 1) != 0) {
            return "DV";
        }
        boolean plus = all.contains("hdr10+") || all.contains("hdr10plus")
                || all.contains("hdr10_plus") || all.contains("hdr10 plus")
                || (hdrTypes & 8) != 0;
        Integer value = parseDataspaceValue(dsRaw);
        if (value != null) {
            int transfer = (value >> 22) & 0x1F;
            if (transfer == 7) return plus ? "HDR10+" : "HDR10";
            if (transfer == 8) return "HLG";
            // 1..6 是 LINEAR/sRGB/SMPTE170M/Gamma：明确是 SDR 传输。
            // transfer=0（UNKNOWN）才继续看 symbolic 名称与 hdrTypes。
            if (transfer >= 1 && transfer <= 6) return "SDR";
        }
        String ds = dsRaw.toUpperCase(Locale.ROOT);
        boolean pq = ds.contains("PQ") || ds.contains("ST2084") || ds.contains("SMPTE_2084")
                || ds.contains("2084") || ds.contains("HDR10");
        boolean hlg = ds.contains("HLG");
        if (pq) return plus ? "HDR10+" : "HDR10";
        if (hlg) return "HLG";
        if ((hdrTypes & 8) != 0) return "HDR10+";
        if ((hdrTypes & 2) != 0) return "HDR10";
        if ((hdrTypes & 4) != 0) return "HLG";
        return "SDR";
    }

    /** 从 dataspace 文本里解析数值；支持 0x... 与 "V0_SRGB (142671872)" 这类十进制括号。 */
    private static Integer parseDataspaceValue(String ds) {
        if (ds == null || ds.length() == 0) return null;
        Matcher hex = Pattern.compile("0x([0-9a-fA-F]{1,8})").matcher(ds);
        if (hex.find()) {
            try {
                long v = Long.parseLong(hex.group(1), 16);
                if (v >= 0 && v <= 0xFFFFFFFFL) return (int) v;
            } catch (Throwable ignored) {
            }
        }
        Matcher dec = Pattern.compile("\\((\\d{1,10})\\)").matcher(ds);
        if (dec.find()) {
            try {
                long v = Long.parseLong(dec.group(1));
                if (v >= 0 && v <= 0xFFFFFFFFL) return (int) v;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static Layer pickBest(List<Layer> layers, String foregroundPkg, String homePkg, String selfPkg) {
        if (layers == null || layers.isEmpty()) return null;
        if (foregroundPkg != null && foregroundPkg.length() > 0) {
            if (foregroundPkg.equals(selfPkg) || foregroundPkg.equals(homePkg)
                    || foregroundPkg.startsWith("com.android.systemui")) {
                return null;
            }
        }
        Layer best = null;
        int bestScore = Integer.MIN_VALUE;
        long bestArea = -1;
        for (Layer layer : layers) {
            if (layer == null || !layer.visible || !layer.hasBuffer) continue;
            if (layer.width <= 0 || layer.height <= 0) continue;
            if (layer.width < 320 || layer.height < 180) continue;
            String lower = layer.name.toLowerCase(Locale.ROOT);
            if (isExcludedLayer(lower, layer.pkg, homePkg, selfPkg)) continue;

            boolean videoEvidence = layer.surfaceView || layer.protectedContent || layer.yuv
                    || lower.contains("videoview") || lower.contains("video surface")
                    || lower.contains("playersurface");
            if (!videoEvidence) continue;

            int score = 0;
            if (layer.surfaceView) score += 60;
            if (layer.protectedContent) score += 50;
            if (layer.yuv) score += 35;
            if (foregroundPkg != null && foregroundPkg.length() > 0) {
                if (layer.name.contains(foregroundPkg)
                        || (layer.pkg != null && layer.pkg.equals(foregroundPkg))) {
                    score += 90;
                } else if (layer.pkg != null && !layer.pkg.equals(foregroundPkg)) {
                    score -= 25;
                }
            }
            if (lower.contains("video") || lower.contains("player")) score += 15;
            double aspect = layer.height > 0 ? (double) layer.width / (double) layer.height : 0;
            if ((aspect >= 1.2 && aspect <= 2.4) || (aspect >= 0.5 && aspect <= 0.85)) {
                score += 10;
            }
            long area = (long) layer.width * (long) layer.height;
            if (area >= 1920L * 1080L) score += 20;
            else if (area >= 1280L * 720L) score += 12;
            else score += 4;

            if (score > bestScore || (score == bestScore && area > bestArea)) {
                bestScore = score;
                bestArea = area;
                best = layer;
            }
        }
        return bestScore >= 50 ? best : null;
    }

    private static boolean isExcludedLayer(String lowerName, String pkg, String homePkg, String selfPkg) {
        if (pkg != null) {
            if (pkg.startsWith("com.android.systemui")) return true;
            if (selfPkg != null && pkg.equals(selfPkg)) return true;
            if (homePkg != null && pkg.equals(homePkg)) return true;
        }
        if (lowerName.contains("statusbar") || lowerName.contains("navigationbar")
                || lowerName.contains("wallpaper") || lowerName.contains("inputmethod")
                || lowerName.contains("screendecor") || lowerName.contains("dimlayer")) {
            return true;
        }
        return false;
    }

    static List<String> parseLayerList(String listText) {
        List<String> names = new ArrayList<>();
        if (listText == null || listText.length() == 0) return names;
        String[] lines = listText.split("\r?\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.length() == 0) continue;
            String n = null;
            Matcher m = LIST_REQUESTED.matcher(t);
            if (m.find()) {
                n = m.group(1);
                int parent = n.indexOf(" parentId=");
                if (parent >= 0) n = n.substring(0, parent);
                n = n.trim();
            } else {
                Matcher p = LIST_PAREN.matcher(t);
                if (p.find()) {
                    n = p.group(1).trim();
                } else if (!t.startsWith("Layer ") && !t.startsWith("RequestedLayerState")) {
                    n = t;
                }
            }
            if (n != null && n.length() > 0) names.add(n);
        }
        return names;
    }

    static String pickLatencyName(String dumpLayerName, String listText) {
        if (dumpLayerName == null) return "";
        List<String> names = parseLayerList(listText);
        if (names.isEmpty()) return dumpLayerName;
        for (String n : names) {
            if (n.equals(dumpLayerName)) return n;
        }
        for (String n : names) {
            if (n.contains(dumpLayerName) || dumpLayerName.contains(n)) return n;
        }
        String core = stripBlastSuffix(dumpLayerName);
        for (String n : names) {
            if (stripBlastSuffix(n).equals(core)) return n;
        }
        return dumpLayerName;
    }

    private static String stripBlastSuffix(String name) {
        if (name == null) return "";
        return name.replaceAll("\\(BLAST\\)#\\d+$", "").trim();
    }

    static Latency parseLatency(String text, long nowNs) {
        if (text == null || text.length() == 0) return Latency.INVALID;
        List<Long> present = new ArrayList<>();
        String[] lines = text.split("\r?\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.length() == 0) continue;
            String[] parts = t.split("\\s+");
            if (parts.length < 3) continue;
            try {
                long desired = Long.parseLong(parts[0]);
                long actual = Long.parseLong(parts[1]);
                long ready = Long.parseLong(parts[2]);
                if (desired == Long.MAX_VALUE || actual == Long.MAX_VALUE || ready == Long.MAX_VALUE) continue;
                if (actual <= 0) continue;
                present.add(actual);
            } catch (NumberFormatException ignored) {
                // header / free-form line
            }
        }
        if (present.size() < 2) return Latency.INVALID;
        Collections.sort(present);
        long latest = present.get(present.size() - 1);
        long ageMs = (nowNs - latest) / 1000000L;
        boolean fresh = ageMs >= -5000L && ageMs <= 3500L;

        List<Long> diffs = new ArrayList<>();
        int start = Math.max(1, present.size() - 40);
        for (int i = start; i < present.size(); i++) {
            long d = present.get(i) - present.get(i - 1);
            if (d >= 3000000L && d <= 250000000L) {
                diffs.add(d);
            }
        }
        if (diffs.size() < 2) {
            return new Latency(false, fresh, 0f, ageMs, present.size());
        }
        Collections.sort(diffs);
        long median;
        int n = diffs.size();
        if (n % 2 == 1) median = diffs.get(n / 2);
        else median = (diffs.get(n / 2 - 1) + diffs.get(n / 2)) / 2L;
        if (median <= 0) return new Latency(false, fresh, 0f, ageMs, present.size());
        double fps = 1000000000.0d / (double) median;
        if (fps < 5.0d || fps > 240.0d) {
            return new Latency(false, fresh, 0f, ageMs, present.size());
        }
        return new Latency(true, fresh, snapFps(fps), ageMs, present.size());
    }

    static float snapFps(double fps) {
        double best = -1d;
        double bestDiff = 1d;
        for (double c : COMMON_FPS) {
            double diff = Math.abs(fps - c) / c;
            if (diff < bestDiff) {
                bestDiff = diff;
                best = c;
            }
        }
        if (best > 0d && bestDiff <= 0.025d) {
            return (float) best;
        }
        return Math.round(fps * 100.0d) / 100.0f;
    }

    private static int parseIntSafe(String s) {
        return (int) parseLongSafe(s);
    }

    private static long parseLongSafe(String s) {
        if (s == null) return 0;
        try {
            String t = s.trim();
            if (t.startsWith("0x") || t.startsWith("0X")) {
                return Long.parseLong(t.substring(2), 16);
            }
            return Long.parseLong(t);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}