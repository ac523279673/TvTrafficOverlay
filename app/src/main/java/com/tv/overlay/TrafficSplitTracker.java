package com.tv.overlay;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 应用流量内外网拆分（近似统计）。
 *
 * Android 的 NetworkStatsManager / TrafficStats 只按 UID 汇总字节数，不提供对端 IP。
 * 这里经 Shizuku 读取 /proc/net/{tcp,tcp6,udp,udp6} 的当前连接，按对端地址判断内外网，
 * 再把 NetworkStatsManager 的逐 UID 流量增量按活跃连接归类；因此短连接、未连接 UDP 和
 * 应用启动前的历史流量只能做近似归属，且只覆盖本次开机。
 */
final class TrafficSplitTracker {

    static final int STATUS_IDLE = 0;
    static final int STATUS_OK = 1;
    static final int STATUS_NEED_SHIZUKU = 2;
    static final int STATUS_WAIT = 3;

    private static final int CLASS_LAN = 0;
    private static final int CLASS_WAN = 1;

    private static final long SAMPLE_INTERVAL_MS = 2000L;
    private static final long SAVE_INTERVAL_MS = 5000L;
    private static final String FILE_NAME = "usage_split.txt";

    private static final String SOCKET_SCRIPT =
            "echo @@tcp; cat /proc/net/tcp 2>/dev/null; "
                    + "echo @@tcp6; cat /proc/net/tcp6 2>/dev/null; "
                    + "echo @@udp; cat /proc/net/udp 2>/dev/null; "
                    + "echo @@udp6; cat /proc/net/udp6 2>/dev/null";

    static final class Split {
        public long lanRx;
        public long lanTx;
        public long wanRx;
        public long wanTx;

        public long lanTotal() {
            return lanRx + lanTx;
        }

        public long wanTotal() {
            return wanRx + wanTx;
        }
    }

    private static final class Entry {
        long lanRx;
        long lanTx;
        long wanRx;
        long wanTx;
        long lastRx;
        long lastTx;
        int lastClass = CLASS_WAN;
        boolean hasLast;
    }

    private static final Object LOCK = new Object();
    private static final Map<Integer, Entry> ENTRIES = new HashMap<>();

    private static Context appContext;
    private static boolean loaded;
    private static boolean running;
    private static Thread worker;
    private static volatile int status = STATUS_IDLE;
    private static long lastSaveAt;
    private static boolean dirty;

    private TrafficSplitTracker() {
    }

    static void ensureStarted(Context ctx) {
        if (ctx == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        synchronized (LOCK) {
            appContext = ctx.getApplicationContext();
            if (!loaded) ensureLoadedLocked();
            if (running && worker != null && worker.isAlive()) return;
            running = true;
            worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "tvto-split-tracker");
            worker.setDaemon(true);
            worker.start();
        }
    }

    static void stop() {
        synchronized (LOCK) {
            running = false;
            if (worker != null) worker.interrupt();
            worker = null;
            status = STATUS_IDLE;
        }
    }

    static int status() {
        return status;
    }

    static Split getSplit(Context ctx, int uid) {
        if (ctx == null) return null;
        synchronized (LOCK) {
            appContext = ctx.getApplicationContext();
            if (!loaded) ensureLoadedLocked();
            Entry e = ENTRIES.get(uid);
            if (e == null) return null;
            Split s = new Split();
            s.lanRx = e.lanRx;
            s.lanTx = e.lanTx;
            s.wanRx = e.wanRx;
            s.wanTx = e.wanTx;
            return s;
        }
    }

    static boolean hasData(Context ctx) {
        if (ctx == null) return false;
        synchronized (LOCK) {
            appContext = ctx.getApplicationContext();
            if (!loaded) ensureLoadedLocked();
            return !ENTRIES.isEmpty();
        }
    }

    // ------------------------------------------------------------ 后台采样

    private static void loop() {
        while (true) {
            synchronized (LOCK) {
                if (!running) return;
            }
            long t0 = SystemClock.elapsedRealtime();
            try {
                sampleOnce();
            } catch (Throwable t) {
                status = STATUS_WAIT;
            }
            long elapsed = SystemClock.elapsedRealtime() - t0;
            long sleep = SAMPLE_INTERVAL_MS - elapsed;
            if (sleep < 400L) sleep = 400L;
            try {
                Thread.sleep(sleep);
            } catch (InterruptedException e) {
                synchronized (LOCK) {
                    if (!running) return;
                }
            }
        }
    }

    private static void sampleOnce() {
        final Context ctx;
        synchronized (LOCK) {
            ctx = appContext;
        }
        if (ctx == null) return;
        if (!ShizukuController.isGranted(ctx)) {
            status = STATUS_NEED_SHIZUKU;
            return;
        }
        String out = ShizukuController.exec(ctx, SOCKET_SCRIPT, 1800);
        if (out == null || out.indexOf("@@tcp") < 0) {
            status = STATUS_WAIT;
            return;
        }
        final Map<Integer, int[]> socketCounts = parseSockets(out);
        long now = System.currentTimeMillis();
        final Map<Integer, long[]> totals = NetworkStatsQuery.query(ctx,
                now - SystemClock.elapsedRealtime() - 2000L, now);
        if (totals.isEmpty()) {
            // 没有「使用情况访问」权限时拿不到逐 UID 系统统计，保持等待状态
            status = STATUS_WAIT;
            return;
        }

        synchronized (LOCK) {
            if (!loaded) ensureLoadedLocked();
            boolean changed = false;
            for (Map.Entry<Integer, long[]> te : totals.entrySet()) {
                int uid = te.getKey();
                long[] tv = te.getValue();
                if (tv == null) continue;
                long rx = tv[0];
                long tx = tv[1];
                if (rx < 0 || tx < 0) continue;
                int[] c = socketCounts.get(uid);
                int lanC = c == null ? 0 : c[0];
                int wanC = c == null ? 0 : c[1];

                Entry e = ENTRIES.get(uid);
                if (e == null) {
                    if (rx == 0 && tx == 0 && lanC == 0 && wanC == 0) continue;
                    e = new Entry();
                    attribute(e, rx, tx, lanC, wanC);
                    e.lastRx = rx;
                    e.lastTx = tx;
                    e.hasLast = true;
                    ENTRIES.put(uid, e);
                    changed = true;
                    continue;
                }
                if (!e.hasLast) {
                    attribute(e, rx, tx, lanC, wanC);
                    e.lastRx = rx;
                    e.lastTx = tx;
                    e.hasLast = true;
                    changed = true;
                    continue;
                }
                if (rx < e.lastRx || tx < e.lastTx) {
                    // 计数器被重置（异常重启等）：按当前活跃连接重新归属已有累计
                    e.lanRx = e.lanTx = e.wanRx = e.wanTx = 0;
                    attribute(e, rx, tx, lanC, wanC);
                    e.lastRx = rx;
                    e.lastTx = tx;
                    changed = true;
                    continue;
                }
                long dRx = rx - e.lastRx;
                long dTx = tx - e.lastTx;
                if (dRx > 0 || dTx > 0) {
                    attribute(e, dRx, dTx, lanC, wanC);
                    e.lastRx = rx;
                    e.lastTx = tx;
                    changed = true;
                } else if (lanC + wanC > 0) {
                    // 没有字节增量时也记住最近观察到的网络类别，供短连接回落使用
                    int cls = lanC >= wanC ? CLASS_LAN : CLASS_WAN;
                    if (e.lastClass != cls) {
                        e.lastClass = cls;
                        changed = true;
                    }
                }
            }
            status = STATUS_OK;
            if (changed) dirty = true;
            long mono = SystemClock.elapsedRealtime();
            if (dirty && (lastSaveAt == 0 || mono - lastSaveAt >= SAVE_INTERVAL_MS)) {
                saveLocked();
            }
        }
    }

    private static void attribute(Entry e, long rx, long tx, int lanC, int wanC) {
        if (rx < 0) rx = 0;
        if (tx < 0) tx = 0;
        if (lanC > 0 && wanC <= 0) {
            e.lanRx += rx;
            e.lanTx += tx;
            e.lastClass = CLASS_LAN;
        } else if (wanC > 0 && lanC <= 0) {
            e.wanRx += rx;
            e.wanTx += tx;
            e.lastClass = CLASS_WAN;
        } else if (lanC > 0 && wanC > 0) {
            long total = (long) lanC + wanC;
            long lrx = rx * lanC / total;
            long ltx = tx * lanC / total;
            e.lanRx += lrx;
            e.lanTx += ltx;
            e.wanRx += rx - lrx;
            e.wanTx += tx - ltx;
            e.lastClass = lanC >= wanC ? CLASS_LAN : CLASS_WAN;
        } else {
            if (e.lastClass == CLASS_LAN) {
                e.lanRx += rx;
                e.lanTx += tx;
            } else {
                e.wanRx += rx;
                e.wanTx += tx;
            }
        }
    }

    private static Map<Integer, int[]> parseSockets(String output) {
        Map<Integer, int[]> counts = new HashMap<>();
        boolean ipv6 = false;
        int start = 0;
        int len = output.length();
        while (start <= len) {
            int nl = output.indexOf('\n', start);
            int end = nl < 0 ? len : nl;
            String line = output.substring(start, end).trim();
            start = nl < 0 ? len + 1 : nl + 1;
            if (line.isEmpty()) continue;
            if (line.charAt(0) == '@') {
                ipv6 = line.indexOf('6') >= 0;
                continue;
            }
            if (line.startsWith("sl")) continue;
            String[] p = line.split("\\s+");
            if (p.length < 8) continue;
            int uid;
            try {
                uid = Integer.parseInt(p[7]);
            } catch (Throwable t) {
                continue;
            }
            int cls = TrafficClassifier.classifyProcNetRemote(p[2], ipv6);
            if (cls == TrafficClassifier.CLASS_INVALID) continue;
            int[] c = counts.get(uid);
            if (c == null) {
                c = new int[2];
                counts.put(uid, c);
            }
            c[cls]++;
        }
        return counts;
    }

    // ------------------------------------------------------------ 持久化

    private static File storeFile(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    private static String currentBootIdentity(Context ctx) {
        // 通过反射访问 Settings.Global，避免 Android 4.x 加载本类时解析 API 17 的类失败
        try {
            Class<?> sg = Class.forName("android.provider.Settings$Global");
            Method getInt = sg.getMethod("getInt", android.content.ContentResolver.class,
                    String.class, int.class);
            Object value = getInt.invoke(null, ctx.getContentResolver(), "boot_count", -1);
            if (value instanceof Integer) {
                int count = (Integer) value;
                if (count >= 0) return "bc:" + count;
            }
        } catch (Throwable ignored) {
        }
        long base = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        return "tb:" + base;
    }

    private static boolean sameBoot(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        if (a.startsWith("tb:") && b.startsWith("tb:")) {
            try {
                long x = Long.parseLong(a.substring(3));
                long y = Long.parseLong(b.substring(3));
                return Math.abs(x - y) <= 15L * 60L * 1000L;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static void ensureLoadedLocked() {
        loaded = true;
        ENTRIES.clear();
        if (appContext == null) return;
        File f = storeFile(appContext);
        if (!f.exists()) return;
        String currentBoot = currentBootIdentity(appContext);
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String header = br.readLine();
            if (header == null || !header.startsWith("#key ")) return;
            String storedBoot = header.substring(5).trim();
            if (!sameBoot(storedBoot, currentBoot)) return;
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                String[] p = line.split("\\s+");
                if (p.length < 7) continue;
                try {
                    int uid = Integer.parseInt(p[0]);
                    Entry e = new Entry();
                    e.lanRx = Long.parseLong(p[1]);
                    e.lanTx = Long.parseLong(p[2]);
                    e.wanRx = Long.parseLong(p[3]);
                    e.wanTx = Long.parseLong(p[4]);
                    e.lastRx = Long.parseLong(p[5]);
                    e.lastTx = Long.parseLong(p[6]);
                    e.lastClass = p.length >= 8 ? Integer.parseInt(p[7]) : CLASS_WAN;
                    e.hasLast = true;
                    ENTRIES.put(uid, e);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
            ENTRIES.clear();
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void saveLocked() {
        if (appContext == null) return;
        File f = storeFile(appContext);
        File tmp = new File(appContext.getFilesDir(), FILE_NAME + ".tmp");
        OutputStreamWriter w = null;
        try {
            w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            w.write("#key " + currentBootIdentity(appContext) + "\n");
            Set<Integer> keys = new HashSet<>(ENTRIES.keySet());
            for (Integer uid : keys) {
                Entry e = ENTRIES.get(uid);
                if (e == null) continue;
                w.write(uid + " " + e.lanRx + " " + e.lanTx + " " + e.wanRx + " " + e.wanTx
                        + " " + e.lastRx + " " + e.lastTx + " " + e.lastClass + "\n");
            }
            w.flush();
            w.close();
            w = null;
            if (f.exists()) {
                // Android 的 File.renameTo 在目标已存在时行为不一致，直接覆盖目标
                FileInputStream in = null;
                FileOutputStream out = null;
                try {
                    in = new FileInputStream(tmp);
                    out = new FileOutputStream(f, false);
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.flush();
                } finally {
                    if (in != null) {
                        try {
                            in.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (out != null) {
                        try {
                            out.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            } else {
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(f);
            }
            dirty = false;
            lastSaveAt = SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            if (w != null) {
                try {
                    w.close();
                } catch (Throwable ignored2) {
                }
            }
        }
    }
}