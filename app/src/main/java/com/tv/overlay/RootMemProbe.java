package com.tv.overlay;

import android.annotation.TargetApi;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Build;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Root 直读辅助类（v1.13）。
 *
 * 由宿主 App 通过 `su -c "CLASSPATH=<apk> app_process /system/bin ... --watch <pkg>"`
 * 以 root 身份运行，扫描任意视频应用进程 dalvik-main space：
 *  - Media3/ExoPlayer Format 对象：当前视频轨 + 音频轨码率、分辨率、帧率；
 *  - 飞牛TV 等播放器的媒体元数据/码率字符串；
 *  - 进程打开的本地视频文件：按文件大小 × 8 / 时长求整体码率。
 * 当前轨道通过“对象引用数”区分：正在播放的 Format 被播放器/渲染器引用更多，
 * 预加载的下一集只有解封装/采样队列引用。不操作 UI、不依赖无障碍。
 *
 * 纯 Java，不引用任何 Android UI API，方便 app_process 直接执行。
 */
public final class RootMemProbe {

    private static final int PAGE = 4096;

    /** 注意：DV/DOVI 必须大写匹配，避免命中 dex/资源里大量无关的小写 "dv" 片段。 */
    private static final Pattern P_MODE = Pattern.compile(
            "(?<![A-Za-z0-9_])(SDR|sdr|HDR10\\+|HDR10|hdr10\\+|hdr10|HLG|hlg|HDR|hdr|DV|DOVI|Dolby\\s*Vision|DolbyVision)(?![A-Za-z0-9_])");
    private static final Pattern P_CODEC = Pattern.compile(
            "(?<![A-Za-z0-9_])(HEVC|H265|H\\.265|H264|H\\.264|AVC|AV1|VP9|MPEG4|VP8)(?![A-Za-z0-9_])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern P_RES = Pattern.compile("(\\d{3,5})\\s*[xX]\\s*(\\d{3,5})");
    private static final Pattern P_FPS = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?:fps|FPS)");
    private static final Pattern P_YUV = Pattern.compile(
            "(?<![A-Za-z0-9_])(yuv[A-Za-z0-9_]{2,20}|nv12|nv21|nv16|nv61|p010le|p016le)(?![A-Za-z0-9_])",
            Pattern.CASE_INSENSITIVE);

    private static final class Ctx {
        long off;
        int score;
        String mode;
        String codec;
        String pix;
        String res;
        String fps;
        String bit;
        long bitrateBps = -1L;
    }

    /** Media3/ExoPlayer Format 对象（内存直读候选）：整体视频轨道码率。 */
    private static final class FmtCand {
        long addr;
        int bitrate;
        int width;
        int height;
        float fps;
        int refs;
        boolean audio;
    }

    private static final class FmtGroup {
        int bitrate;
        int width;
        int height;
        float fps;
        int count;
        long maxAddr;
        int refs;
        boolean audio;
    }

    private RootMemProbe() {
    }

    public static void main(String[] args) {
        try {
            if (args != null && args.length > 0 && "--watch".equals(args[0])) {
                if (args.length < 2) {
                    System.out.println("usage: --watch <package> [intervalMs] [--stdin]");
                    return;
                }
                String pkg = args[1];
                long intervalMs = 1500L;
                boolean stdinWatch = false;
                for (int i = 2; i < args.length; i++) {
                    if ("--stdin".equals(args[i])) {
                        stdinWatch = true;
                    } else {
                        try {
                            intervalMs = Math.max(500L, Long.parseLong(args[i]));
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (stdinWatch) startStdinWatchdog();
                watchLoop(pkg, intervalMs);
                return;
            }
            String pkg = null;
            int pid = 0;
            if (args != null && args.length > 0) {
                String a = args[0];
                if ("--once".equals(a) && args.length > 1) {
                    pkg = args[1];
                } else if (a.matches("\\d+")) {
                    pid = Integer.parseInt(a);
                } else {
                    pkg = a;
                }
            }
            if (pid <= 0 && pkg != null) pid = findPid(pkg);
            if (pid <= 0) {
                System.out.println("state=nopid");
                return;
            }
            System.out.println(scanPid(pid));
        } catch (Throwable t) {
            System.out.println("state=error msg=" + sanitize(String.valueOf(t)));
        }
    }

    private static void startStdinWatchdog() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (System.in.read() != -1) {
                        // ignore
                    }
                } catch (Throwable ignored) {
                }
                Runtime.getRuntime().halt(0);
            }
        }, "tvto-root-stdin");
        t.setDaemon(true);
        t.start();
    }

    private static void watchLoop(String pkg, long intervalMs) {
        while (true) {
            long t0 = System.currentTimeMillis();
            try {
                int pid = findPid(pkg);
                if (pid <= 0) {
                    emit("state=nopid");
                } else {
                    emit(scanPid(pid));
                }
            } catch (Throwable t) {
                emit("state=error msg=" + sanitize(String.valueOf(t)));
            }
            long cost = System.currentTimeMillis() - t0;
            long sleep = intervalMs - cost;
            if (sleep > 0L) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
        }
    }

    private static void emit(String line) {
        synchronized (System.out) {
            System.out.println(line);
            System.out.flush();
        }
    }

    private static String scanPid(int pid) throws IOException {
        long t0 = System.currentTimeMillis();
        List<long[]> regions = new ArrayList<long[]>();
        BufferedReader br = new BufferedReader(new FileReader("/proc/" + pid + "/maps"));
        String line;
        try {
            while ((line = br.readLine()) != null) {
                if (!line.contains("dalvik-main space")) continue;
                String[] p = line.split("\\s+");
                if (p.length == 0) continue;
                String[] rng = p[0].split("-");
                if (rng.length != 2) continue;
                regions.add(new long[]{Long.parseLong(rng[0], 16), Long.parseLong(rng[1], 16)});
            }
        } finally {
            try {
                br.close();
            } catch (Throwable ignored) {
            }
        }
        if (regions.isEmpty()) return "state=empty reason=no_heap scanMs=" + (System.currentTimeMillis() - t0);

        List<Ctx> bitCtxs = new ArrayList<Ctx>();
        List<Ctx> pixCtxs = new ArrayList<Ctx>();
        List<Ctx> yuvCtxs = new ArrayList<Ctx>();
        List<FmtCand> fmtCands = new ArrayList<FmtCand>();
        HashSet<Long> fmtSeen = new HashSet<Long>();
        long[] scanStats = new long[4]; // [0]=present bytes read, [1]=run count, [2]=format scan bytes, [3]=present pages
        RandomAccessFile pm = new RandomAccessFile("/proc/" + pid + "/pagemap", "r");
        byte[] pbuf = new byte[64 * 8];
        RandomAccessFile mem = new RandomAccessFile("/proc/" + pid + "/mem", "r");
        List<long[]> presentRuns = new ArrayList<long[]>();
        try {
            for (long[] r : regions) {
                long pstart = r[0] & ~4095L;
                long pend = (r[1] + 4095L) & ~4095L;
                long npages = (pend - pstart) / PAGE;
                long runStart = -1L;
                for (long bpage = 0; bpage < npages; bpage += 64) {
                    int batch = (int) Math.min(64, npages - bpage);
                    long entAddr = (pstart / PAGE + bpage) * 8L;
                    int wantBytes = batch * 8;
                    int got = 0;
                    try {
                        pm.seek(entAddr);
                        while (got < wantBytes) {
                            int rr = pm.read(pbuf, got, wantBytes - got);
                            if (rr <= 0) break;
                            got += rr;
                        }
                    } catch (Throwable t) {
                        break;
                    }
                    if (got <= 0) break;
                    int entries = got / 8;
                    for (int i = 0; i < entries; i++) {
                        long ent = getLongLE(pbuf, i * 8);
                        long pageAddr = pstart + (bpage + i) * PAGE;
                        boolean present = (ent & (1L << 63)) != 0;
                        if (present) {
                            scanStats[3]++;
                            if (runStart < 0) runStart = pageAddr;
                        } else if (runStart >= 0) {
                            scanRun(mem, runStart, pageAddr, bitCtxs, pixCtxs, yuvCtxs, fmtCands, fmtSeen, scanStats);
                            presentRuns.add(new long[]{runStart, pageAddr});
                            runStart = -1L;
                        }
                    }
                }
                if (runStart >= 0) {
                    scanRun(mem, runStart, pend, bitCtxs, pixCtxs, yuvCtxs, fmtCands, fmtSeen, scanStats);
                    presentRuns.add(new long[]{runStart, pend});
                }
            }
        } finally {
            try {
                mem.close();
            } catch (Throwable ignored) {
            }
            try {
                pm.close();
            } catch (Throwable ignored) {
            }
        }

        Ctx bestBit = null;
        for (Ctx c : bitCtxs) {
            int s = 0;
            if (c.codec != null) s += 6;
            if (c.fps != null) s += 4;
            if (c.res != null) s += 2;
            if (c.mode != null) s += 2;
            if (c.bitrateBps > 0L) s += 1;
            c.score = s;
            // 任意应用内存里都可能出现 "100 Mbps" 之类文本；必须有足够强的媒体元数据上下文才算真实码率
            if (s < 10) continue;
            if (bestBit == null || c.score > bestBit.score
                    || (c.score == bestBit.score && c.off > bestBit.off)) {
                bestBit = c;
            }
        }
        // 同一部片源的隐藏面板文本与 VideoStream 元数据块在堆里位置相近；
        // 旧片源残留的字符串通常远在其他区域，用与当前视频码率块的地址距离排除。
        long bitOff = bestBit != null ? bestBit.off : -1L;
        Ctx bestMeta = null;
        Ctx bestPix = null;
        if (bestBit != null) {
            for (Ctx c : yuvCtxs) {
                int s = 0;
                if (c.mode != null) s += 4;
                if (c.codec != null) s += 6;
                if (c.fps != null) s += 2;
                if (bitDepthFromPixelFormat(c.pix) > 8) s += 1;
                if (bitOff > 0L) s += proximityScore(c.off, bitOff);
                c.score = s;
                if (bestMeta == null || c.score > bestMeta.score
                        || (c.score == bestMeta.score && c.off < bestMeta.off)) {
                    bestMeta = c;
                }
            }
            long metaOff = bestMeta != null ? bestMeta.off : bitOff;
            for (Ctx c : pixCtxs) {
                int s = (c.pix != null ? 8 : 0);
                if (bitDepthFromPixelFormat(c.pix) > 8) s += 2;
                if (metaOff > 0L) s += proximityScore(c.off, metaOff);
                c.score = s;
                if (bestPix == null || c.score > bestPix.score
                        || (c.score == bestPix.score && c.off < bestPix.off)) {
                    bestPix = c;
                }
            }
        }

        // 本地播放兜底：从进程打开的 fd 找到正在播放的本地视频文件，按 文件大小/时长 求整体码率。
        long localBps = findLocalBitrate(pid);
        // 当前应用真实接收字节数：Android 15 对其它 uid 隐藏 TrafficStats，改由 root 读 dumpsys netstats。
        long rxBytes = readAppRxBytes(pid);

        // v1.13：Media3/ExoPlayer Format 直读。很多应用（如红果短剧）播放已缓存/预加载的流，
        // 网络字节不增长，但播放器进程内存里有当前轨道 Format（bitrate/width/height/fps）。
        // 结构匹配不依赖固定类地址；按分辨率+帧率+码率聚合，并保留对象地址供上层选择当前轨道。
        List<FmtGroup> fmtGroups = aggregateFormats(fmtCands);
        if (needsRefSelection(fmtGroups)) {
            countFormatRefs(pid, fmtCands, presentRuns);
            fmtGroups = aggregateFormats(fmtCands);
        }
        FmtGroup bestFmt = pickFmtGroup(fmtGroups, 0, 0, false);
        FmtGroup bestAudio = pickFmtGroup(fmtGroups, 0, 0, true);

        // v1.13：没有可信码率时不再输出堆里的旧 fps/位深/像素格式残留，避免把上一部片源当成当前画面。
        if (bestBit == null && localBps <= 0L && bestFmt == null) {
            return "state=empty trafficRxBytes=" + rxBytes
                    + " scanMs=" + (System.currentTimeMillis() - t0);
        }

        String pix = firstNonNull(
                bestMeta != null ? bestMeta.pix : null,
                bestPix != null ? bestPix.pix : null);
        String fps = firstNonNull(
                bestBit != null ? bestBit.fps : null,
                bestMeta != null ? bestMeta.fps : null);
        if (fps == null && bestFmt != null) fps = trimFloat(bestFmt.fps);
        long videoBps = bestFmt != null ? bestFmt.bitrate : -1L;
        long audioBps = bestAudio != null ? bestAudio.bitrate : -1L;
        long bps = bestBit != null ? bestBit.bitrateBps
                : (videoBps > 0L ? videoBps + Math.max(0L, audioBps) : -1L);
        int bitDepth = bitDepthFromPixelFormat(pix);
        StringBuilder sb = new StringBuilder();
        sb.append("state=ok");
        sb.append(" fps=").append(safe(fps));
        sb.append(" bitrateBps=").append(bps);
        sb.append(" videoBitrateBps=").append(videoBps);
        sb.append(" audioBitrateBps=").append(audioBps);
        sb.append(" localBitrateBps=").append(localBps);
        sb.append(" trafficRxBytes=").append(rxBytes);
        sb.append(" bitDepth=").append(bitDepth);
        sb.append(" pix=").append(safe(pix));
        sb.append(" scanMs=").append(System.currentTimeMillis() - t0);
        return sb.toString();
    }

    private static boolean needsRefSelection(List<FmtGroup> groups) {
        if (groups == null || groups.isEmpty()) return false;
        int video = 0;
        int audio = 0;
        for (FmtGroup g : groups) {
            if (g.audio) audio++;
            else video++;
        }
        return video > 1 || audio > 1;
    }

    private static void countFormatRefs(int pid, List<FmtCand> cands, List<long[]> runs) {
        if (cands == null || cands.isEmpty() || runs == null || runs.isEmpty()) return;
        int nc = cands.size();
        int cap = 16;
        while (cap < nc * 4) cap <<= 1;
        int mask = cap - 1;
        int[] keys = new int[cap];
        int[] slots = new int[cap];
        FmtCand[] arr = new FmtCand[nc];
        for (int j = 0; j < nc; j++) {
            FmtCand c = cands.get(j);
            arr[j] = c;
            int v = (int) c.addr;
            int h = (v * 0x9E3779B1) & mask;
            while (keys[h] != 0 && keys[h] != v) h = (h + 1) & mask;
            keys[h] = v;
            slots[h] = j;
        }
        final int CHUNK = 256 * 1024;
        byte[] buf = new byte[CHUNK];
        RandomAccessFile mem = null;
        try {
            mem = new RandomAccessFile("/proc/" + pid + "/mem", "r");
            for (long[] r : runs) {
                long pos = r[0];
                long end = r[1];
                while (pos < end) {
                    int want = (int) Math.min(CHUNK, end - pos);
                    mem.seek(pos);
                    int n = 0;
                    while (n < want) {
                        int got = mem.read(buf, n, want - n);
                        if (got <= 0) break;
                        n += got;
                    }
                    if (n <= 0) break;
                    for (int i = 0; i + 4 <= n; i += 4) {
                        int v = (buf[i] & 0xff) | ((buf[i + 1] & 0xff) << 8)
                                | ((buf[i + 2] & 0xff) << 16) | ((buf[i + 3] & 0xff) << 24);
                        int h = (v * 0x9E3779B1) & mask;
                        while (true) {
                            int k = keys[h];
                            if (k == 0) break;
                            if (k == v) {
                                arr[slots[h]].refs++;
                                break;
                            }
                            h = (h + 1) & mask;
                        }
                    }
                    pos += want;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (mem != null) {
                try { mem.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static List<FmtGroup> aggregateFormats(List<FmtCand> cands) {
        HashMap<String, FmtGroup> map = new HashMap<String, FmtGroup>();
        for (FmtCand c : cands) {
            String key = (c.audio ? "a:" : "v:") + c.width + "x" + c.height
                    + "@" + Math.round(c.fps * 10f) + ":" + c.bitrate;
            FmtGroup g = map.get(key);
            if (g == null) {
                g = new FmtGroup();
                g.bitrate = c.bitrate;
                g.width = c.width;
                g.height = c.height;
                g.fps = c.fps;
                g.count = 0;
                g.maxAddr = 0L;
                g.refs = 0;
                g.audio = c.audio;
                map.put(key, g);
            }
            g.count++;
            g.refs += c.refs;
            if (c.addr > g.maxAddr) g.maxAddr = c.addr;
        }
        List<FmtGroup> out = new ArrayList<FmtGroup>(map.values());
        // 稳定排序：按最大对象地址降序；上层可再按最终显示分辨率筛选
        java.util.Collections.sort(out, new java.util.Comparator<FmtGroup>() {
            @Override
            public int compare(FmtGroup a, FmtGroup b) {
                if (a.audio != b.audio) return a.audio ? 1 : -1;
                if (a.refs != b.refs) return a.refs > b.refs ? -1 : 1;
                if (a.maxAddr != b.maxAddr) return a.maxAddr > b.maxAddr ? -1 : 1;
                if (a.width != b.width) return a.width > b.width ? -1 : 1;
                return a.bitrate > b.bitrate ? -1 : (a.bitrate < b.bitrate ? 1 : 0);
            }
        });
        return out;
    }

    /** 选轨道 Format：优先目标分辨率，其次被播放器/渲染器引用最多（当前播放），最后地址最新。 */
    private static FmtGroup pickFmtGroup(List<FmtGroup> groups, int wantW, int wantH,
                                         boolean audio) {
        if (groups == null || groups.isEmpty()) return null;
        FmtGroup best = null;
        FmtGroup bestRes = null;
        for (FmtGroup g : groups) {
            if (g.audio != audio) continue;
            if (best == null || betterFmt(g, best)) best = g;
            if (wantW > 0 && wantH > 0
                    && ((g.width == wantW && g.height == wantH)
                    || (g.width == wantH && g.height == wantW))) {
                if (bestRes == null || betterFmt(g, bestRes)) bestRes = g;
            }
        }
        return bestRes != null ? bestRes : best;
    }

    private static boolean betterFmt(FmtGroup a, FmtGroup b) {
        if (b == null) return true;
        if (a.refs != b.refs) return a.refs > b.refs;
        if (a.maxAddr != b.maxAddr) return a.maxAddr > b.maxAddr;
        return a.bitrate > b.bitrate;
    }

    private static String trimFloat(float v) {
        if (Math.abs(v - Math.round(v)) < 0.05f) return String.valueOf(Math.round(v));
        return String.format(Locale.US, "%.2f", v);
    }

    /** 读取进程 pid 的 uid，再从 dumpsys netstats 的 mAppUidStatsMap 取该 uid 的累计接收字节。 */
    private static long readAppRxBytes(int pid) {
        try {
            if (pid <= 0) return -1L;
            int uid = -1;
            BufferedReader r = new BufferedReader(new java.io.FileReader("/proc/" + pid + "/status"));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("Uid:")) {
                        String[] parts = line.substring(4).trim().split("\\s+");
                        if (parts.length > 0) uid = parseIntSafe(parts[0], -1);
                        break;
                    }
                }
            } finally {
                r.close();
            }
            if (uid < 0) return -1L;
            Process p = new ProcessBuilder("/system/bin/dumpsys", "netstats")
                    .redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()), 8192);
            long rx = -1L;
            boolean inMap = false;
            String target = String.valueOf(uid);
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    String t = line.trim();
                    if (!inMap) {
                        if (t.equals("mAppUidStatsMap:")) inMap = true;
                        continue;
                    }
                    if (t.length() == 0) continue;
                    if (t.startsWith("uid ") || t.startsWith("m")) continue;
                    String[] parts = t.split("\\s+");
                    if (parts.length >= 2 && target.equals(parts[0])) {
                        rx = parseLongSafe(parts[1], -1L);
                        break;
                    }
                    // 列表每行都是 "uid rx ..."；遇到别的段落就停止
                    if (parts.length < 2 || parseIntSafe(parts[0], -1) < 0) break;
                }
            } finally {
                br.close();
                try {
                    p.waitFor();
                } catch (Throwable ignored) {
                }
            }
            return rx;
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private static long parseLongSafe(String s, long def) {
        try {
            return Long.parseLong(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private static final HashMap<String, long[]> LOCAL_CACHE = new HashMap<String, long[]>();

    /** 扫描进程打开的 fd，读取当前本地视频文件的整体码率（字节数 × 8 / 时长）。 */
    private static long findLocalBitrate(int pid) {
        if (pid <= 0) return -1L;
        File[] fds;
        try {
            fds = new File("/proc/" + pid + "/fd").listFiles();
        } catch (Throwable t) {
            return -1L;
        }
        if (fds == null || fds.length == 0) return -1L;
        HashSet<String> seen = new HashSet<String>();
        File best = null;
        double bestSize = 0;
        for (File fd : fds) {
            try {
                String path = fd.getCanonicalPath();
                if (path == null || path.length() == 0 || !seen.add(path)) continue;
                if (path.endsWith(" (deleted)") || path.startsWith("/proc/")
                        || path.startsWith("/system/") || path.startsWith("/apex/")
                        || path.startsWith("/data/app/") || path.startsWith("/product/")) continue;
                String lower = path.toLowerCase(Locale.US);
                boolean media = lower.endsWith(".mp4") || lower.endsWith(".m4v")
                        || lower.endsWith(".mov") || lower.endsWith(".mkv")
                        || lower.endsWith(".webm") || lower.endsWith(".3gp")
                        || lower.endsWith(".ts") || lower.endsWith(".m2ts")
                        || lower.endsWith(".flv");
                if (!media) continue;
                File f = new File(path);
                if (!f.isFile() || f.length() < 1024L * 1024L) continue;
                if (f.length() > bestSize) {
                    bestSize = f.length();
                    best = f;
                }
            } catch (Throwable ignored) {
            }
        }
        if (best == null) return -1L;
        return fileOverallBitrate(best);
    }

    private static long fileOverallBitrate(File f) {
        try {
            long size = f.length();
            long mtime = f.lastModified();
            String key = f.getAbsolutePath();
            long[] cached = LOCAL_CACHE.get(key);
            if (cached != null && cached[0] == size && cached[1] == mtime) {
                return cached[2];
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN) return -1L;
            long durationUs = Api16.durationUs(f);
            if (durationUs <= 500000L) return -1L;
            long bps = Math.round((double) size * 8.0 * 1000000.0 / durationUs);
            if (bps < 30000L || bps > 500000000L) return -1L;
            long[] val = new long[]{size, mtime, bps};
            if (LOCAL_CACHE.size() > 32) LOCAL_CACHE.clear();
            LOCAL_CACHE.put(key, val);
            return bps;
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static int proximityScore(long a, long b) {
        long d = a > b ? a - b : b - a;
        if (d < 64L * 1024L) return 6;
        if (d < 512L * 1024L) return 4;
        if (d < 2L * 1024L * 1024L) return 2;
        if (d > 4L * 1024L * 1024L) return -4;
        return 0;
    }

    private static String firstNonNull(String a, String b, String c) {
        return a != null ? a : (b != null ? b : c);
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static String normalizeMode(String s) {
        if (s == null) return null;
        String u = s.toUpperCase(Locale.US).replace(" ", "");
        if ("DV".equals(u) || "DOVI".equals(u) || "DOLBYVISION".equals(u)) return "DV";
        if ("HDR10+".equals(u) || "HDR10PLUS".equals(u)) return "HDR10+";
        if ("HDR10".equals(u) || "HDR".equals(u) || "HLG".equals(u) || "SDR".equals(u)) return u;
        return null;
    }

    static int bitDepthFromPixelFormat(String pix) {
        if (pix == null) return 0;
        String p = pix.toLowerCase(Locale.US);
        if (p.contains("p016") || p.contains("16le") || p.contains("16be")) return 16;
        if (p.contains("p012") || p.contains("p12le") || p.contains("p12be")
                || p.contains("12le") || p.contains("12be")) return 12;
        if (p.contains("p010") || p.contains("p10le") || p.contains("p10be")
                || p.contains("10le") || p.contains("10be")) return 10;
        if (p.startsWith("yuv") || p.startsWith("nv") || p.startsWith("p0")
                || p.startsWith("ayuv") || p.startsWith("y_cbcr") || p.startsWith("ycbcr")
                || p.contains("ubwc")) return 8;
        return 0;
    }

    private static String safe(String v) {
        if (v == null || v.length() == 0) return "-";
        return sanitize(v);
    }

    private static String sanitize(String s) {
        if (s == null) return "-";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 240; i++) {
            char c = s.charAt(i);
            if (c > 32 && c < 127 && c != '=') sb.append(c);
            else if (c == ' ' || c == '=') sb.append('_');
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    private static int findPid(String pkg) {
        if (pkg == null || pkg.length() == 0) return 0;
        try {
            Process p = new ProcessBuilder("pidof", pkg).redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            int pid = 0;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.length() == 0) continue;
                String[] parts = t.split("\\s+");
                for (String part : parts) {
                    if (part.matches("\\d+")) {
                        pid = Integer.parseInt(part);
                        break;
                    }
                }
                if (pid > 0) break;
            }
            try {
                p.destroy();
            } catch (Throwable ignored) {
            }
            if (pid > 0) return pid;
        } catch (Throwable ignored) {
        }
        // Fallback: scan /proc/*/cmdline
        try {
            File proc = new File("/proc");
            File[] children = proc.listFiles();
            if (children == null) return 0;
            for (File f : children) {
                String n = f.getName();
                if (!n.matches("\\d+")) continue;
                try {
                    byte[] data = new byte[256];
                    FileInputStream fis = new FileInputStream("/proc/" + n + "/cmdline");
                    int len;
                    try {
                        len = fis.read(data);
                    } finally {
                        try {
                            fis.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (len <= 0) continue;
                    int end = 0;
                    while (end < len && data[end] != 0) end++;
                    String cmd = new String(data, 0, end, Charset.forName("ISO-8859-1"));
                    if (pkg.equals(cmd)) return Integer.parseInt(n);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static void scanRun(RandomAccessFile mem, long start, long end,
                                List<Ctx> bitCtxs, List<Ctx> pixCtxs, List<Ctx> yuvCtxs,
                                List<FmtCand> fmtCands, HashSet<Long> fmtSeen,
                                long[] scanStats)
            throws IOException {
        final int CHUNK = 256 * 1024;
        final int OVERLAP = 256;
        byte[] buf = new byte[CHUNK + OVERLAP];
        long pos = start;
        scanStats[1]++;
        while (pos < end) {
            int want = (int) Math.min(CHUNK, end - pos);
            int readLen = (int) Math.min(buf.length, end - pos);
            mem.seek(pos);
            int n = 0;
            while (n < readLen) {
                int got = mem.read(buf, n, readLen - n);
                if (got <= 0) break;
                n += got;
            }
            if (n <= 0) break;
            scanStats[0] += n;
            int scanLen = Math.min(n, want);
            if (containsMbps(buf, scanLen)) {
                String s = new String(buf, 0, scanLen, Charset.forName("ISO-8859-1"));
                scanChunk(s, pos, bitCtxs, pixCtxs, yuvCtxs);
            }
            scanFormatObjects(buf, n, pos, fmtCands, fmtSeen);
            pos += want;
        }
    }

    private static boolean containsMbps(byte[] b, int n) {
        int m = n - 3;
        for (int i = 0; i < m; i++) {
            if (b[i] == 'M' && b[i + 1] == 'b' && b[i + 2] == 'p' && b[i + 3] == 's') return true;
        }
        return false;
    }

    private static long getLongLE(byte[] b, int o) {
        return (b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8) | ((b[o + 2] & 0xffL) << 16)
                | ((b[o + 3] & 0xffL) << 24) | ((b[o + 4] & 0xffL) << 32)
                | ((b[o + 5] & 0xffL) << 40) | ((b[o + 6] & 0xffL) << 48)
                | ((b[o + 7] & 0xffL) << 56);
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8)
                | ((b[o + 2] & 0xff) << 16) | ((b[o + 3] & 0xff) << 24);
    }

    /**
     * 扫描 ART main space 中的 Media3 Format 对象（Android 15 实测字段布局）：
     *   +0x4c averageBitrate; +0x50 bitrate; +0x88 peakBitrate;
     *   +0x60 decodedHeight; +0x64 decodedWidth; +0x74 height;
     *   +0xa8 width; +0xac frameRate(float); +0xb0 pixelWidthHeightRatio(float)。
     * 只匹配视频 Format（宽高有效、fps>0），音频 Format 宽高为 -1 会被跳过。
     */
    private static void scanFormatObjects(byte[] buf, int n, long base,
                                          List<FmtCand> out, HashSet<Long> seen) {
        int start = (int) ((8L - (base & 7L)) & 7L);
        for (int i = start; i + 0xb4 <= n; i += 8) {
            int br = le32(buf, i + 0x50);
            if (br < 4000 || br > 200000000) continue;
            int avg = le32(buf, i + 0x4c);
            if (avg != br && avg != br + 1 && avg != -1) continue;
            int peak = le32(buf, i + 0x88);
            if (peak != br && peak != -1 && peak != 0) continue;
            int w = le32(buf, i + 0xa8);
            int h = le32(buf, i + 0x74);
            boolean audio = false;
            float fps = 0f;
            if (w == -1 && h == -1) {
                // Media3 音频轨 Format：宽高与帧率均为 -1，仍有单独音频码率。
                int fpsBits = le32(buf, i + 0xac);
                if (fpsBits != 0xbf800000) continue;
                float ratio = Float.intBitsToFloat(le32(buf, i + 0xb0));
                if (!(ratio >= 0.2f && ratio <= 5f)) continue;
                if (br < 4000 || br > 10000000) continue;
                audio = true;
            } else {
                if (w <= 0 || h <= 0 || w > 10000 || h > 10000) continue;
                int dw = le32(buf, i + 0x64);
                int dh = le32(buf, i + 0x60);
                if (dw > 0 || dh > 0) {
                    if (dw != w || dh != h) continue;
                }
                fps = Float.intBitsToFloat(le32(buf, i + 0xac));
                if (!(fps >= 1f && fps <= 240f)) continue;
                float ratio = Float.intBitsToFloat(le32(buf, i + 0xb0));
                if (!(ratio >= 0.2f && ratio <= 5f)) continue;
            }
            int cp = le32(buf, i);
            if (cp < 0x100000) continue;
            long addr = base + i;
            if (!seen.add(addr)) continue;
            FmtCand c = new FmtCand();
            c.addr = addr;
            c.bitrate = br;
            c.width = w;
            c.height = h;
            c.fps = fps;
            c.audio = audio;
            out.add(c);
        }
    }

    private static String window(String s, int idx, int before, int after) {
        int a = Math.max(0, idx - before);
        int b = Math.min(s.length(), idx + after);
        while (a < idx && !isPrint(s.charAt(a))) a++;
        while (b > idx && !isPrint(s.charAt(b - 1))) b--;
        return s.substring(a, b);
    }

    private static boolean isPrint(char c) {
        return c >= 32 && c < 127;
    }

    private static Ctx parseCtx(String w, long off) {
        Ctx c = new Ctx();
        c.off = off;
        Matcher m = P_CODEC.matcher(w);
        if (m.find()) {
            String codec = m.group(1).toUpperCase(Locale.US);
            if ("H265".equals(codec) || "H.265".equals(codec)) codec = "HEVC";
            else if ("H264".equals(codec) || "H.264".equals(codec)) codec = "H.264";
            c.codec = codec;
        }
        m = P_MODE.matcher(w);
        if (m.find()) c.mode = normalizeMode(m.group(1));
        m = P_RES.matcher(w);
        if (m.find()) c.res = m.group(1) + "x" + m.group(2);
        m = P_FPS.matcher(w);
        if (m.find()) c.fps = m.group(1);
        m = P_YUV.matcher(w);
        if (m.find()) c.pix = m.group(1).toLowerCase(Locale.US);
        return c;
    }

    private static void scanChunk(String s, long base, List<Ctx> bitCtxs,
                                  List<Ctx> pixCtxs, List<Ctx> yuvCtxs) {
        int idx = 0;
        while ((idx = s.indexOf("Mbps", idx)) >= 0) {
            // Parse number immediately preceding this Mbps occurrence.
            int p = idx - 1;
            while (p >= 0 && s.charAt(p) == ' ') p--;
            int endNum = p + 1;
            while (p >= 0 && ((s.charAt(p) >= '0' && s.charAt(p) <= '9') || s.charAt(p) == '.')) p--;
            String num = (endNum > p + 1) ? s.substring(p + 1, endNum) : null;
            String w = window(s, idx, 260, 160);
            Ctx c = parseCtx(w, base + idx);
            if (num != null) {
                try {
                    c.bitrateBps = Math.round(Double.parseDouble(num) * 1000000d);
                    c.bit = num + " Mbps";
                } catch (Throwable ignored) {
                }
            }
            if (c.bitrateBps > 0L) bitCtxs.add(c);
            idx += 4;
        }
        idx = 0;
        while ((idx = s.indexOf("pix_fmt", idx)) >= 0) {
            String w = window(s, idx, 200, 1400);
            Ctx c = parseCtx(w, base + idx);
            if (c.pix != null) pixCtxs.add(c);
            idx += 7;
        }
        idx = 0;
        while ((idx = s.indexOf("yuv", idx)) >= 0) {
            String w = window(s, idx, 600, 700);
            Matcher ym = P_YUV.matcher(w);
            if (ym.find()) {
                Ctx c = parseCtx(w, base + idx);
                c.pix = ym.group(1).toLowerCase(Locale.US);
                yuvCtxs.add(c);
            }
            idx += 3;
        }
    }

    /** MediaExtractor 是 API 16 才有的，单独放到低版本不会加载的类里。 */
    @TargetApi(16)
    private static final class Api16 {
        static long durationUs(File f) {
            long durationUs = 0L;
            MediaExtractor ex = new MediaExtractor();
            try {
                ex.setDataSource(f.getAbsolutePath());
                int tracks = ex.getTrackCount();
                for (int i = 0; i < tracks; i++) {
                    try {
                        MediaFormat mf = ex.getTrackFormat(i);
                        long d = mf.getLong(MediaFormat.KEY_DURATION);
                        if (d > durationUs) durationUs = d;
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    ex.release();
                } catch (Throwable ignored) {
                }
            }
            return durationUs;
        }
    }
}
