package com.tv.overlay;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/**
 * All direct Shizuku API references live here, and entry points are only
 * called on API 24+ by ShizukuController. The class itself has no static
 * initializer touching Shizuku, so older Android 4.x devices can keep using
 * the normal overlay without loading the Shizuku runtime.
 */
final class ShizukuBridge {

    static final int REQUEST_CODE = 20261224;

    private static boolean initialized;

    private ShizukuBridge() {}

    static void init(Context context) {
        if (Build.VERSION.SDK_INT < 24 || initialized) return;
        initialized = true;
        try {
            Shizuku.addBinderReceivedListenerSticky(new Shizuku.OnBinderReceivedListener() {
                @Override
                public void onBinderReceived() {
                    ShizukuController.onBinderChanged();
                }
            });
            Shizuku.addBinderDeadListener(new Shizuku.OnBinderDeadListener() {
                @Override
                public void onBinderDead() {
                    ShizukuController.onBinderChanged();
                }
            });
            Shizuku.addRequestPermissionResultListener(
                    new Shizuku.OnRequestPermissionResultListener() {
                        @Override
                        public void onRequestPermissionResult(int requestCode, int grantResult) {
                            if (requestCode == REQUEST_CODE) {
                                ShizukuController.onPermissionResult(
                                        grantResult == PackageManager.PERMISSION_GRANTED);
                            }
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    static int status() {
        try {
            if (!Shizuku.pingBinder()) return ShizukuController.STATUS_NOT_RUNNING;
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                    ? ShizukuController.STATUS_GRANTED
                    : ShizukuController.STATUS_NOT_GRANTED;
        } catch (Throwable t) {
            return ShizukuController.STATUS_NOT_RUNNING;
        }
    }

    static void requestPermission() {
        Shizuku.requestPermission(REQUEST_CODE);
    }

    static String info() {
        try {
            if (!Shizuku.pingBinder()) return "binder=dead";
            return "binder=alive uid=" + Shizuku.getUid()
                    + " serviceVersion=" + Shizuku.getVersion()
                    + " clientApi=13.1.5";
        } catch (Throwable t) {
            return "error=" + t;
        }
    }

    static String exec(String script, int timeoutMs) {
        try {
            if (!Shizuku.pingBinder()
                    || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return null;
            }
            IBinder binder = Shizuku.getBinder();
            if (binder == null) return null;
            IShizukuService service = IShizukuService.Stub.asInterface(
                    new ShizukuBinderWrapper(binder));
            if (service == null) return null;
            final IRemoteProcess p = service.newProcess(
                    new String[]{"sh", "-c", script}, null, "/");
            if (p == null) return null;
            final ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
            final InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(
                    p.getInputStream());
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    drain(in, out);
                }
            }, "tvto-shizuku-reader");
            reader.setDaemon(true);
            reader.start();
            // Drain stderr as well so a chatty command can never block on a full pipe.
            try {
                final InputStream err = new ParcelFileDescriptor.AutoCloseInputStream(
                        p.getErrorStream());
                Thread errReader = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        drain(err, null);
                    }
                }, "tvto-shizuku-err");
                errReader.setDaemon(true);
                errReader.start();
            } catch (Throwable ignored) {
            }
            boolean finished = false;
            try {
                finished = p.waitForTimeout(Math.max(500, timeoutMs), "MILLISECONDS");
            } catch (Throwable ignored) {
            }
            if (!finished) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
                reader.join(400);
                return null;
            }
            reader.join(800);
            byte[] data;
            synchronized (out) {
                data = out.toByteArray();
            }
            if (data.length == 0) return "";
            return new String(data, Charset.forName("UTF-8"));
        } catch (Throwable t) {
            return null;
        }
    }

    private static void drain(InputStream in, ByteArrayOutputStream out) {
        byte[] buf = new byte[8192];
        int total = 0;
        int maxBytes = 4 * 1024 * 1024;
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out != null && total < maxBytes) {
                    int keep = Math.min(n, maxBytes - total);
                    synchronized (out) {
                        out.write(buf, 0, keep);
                    }
                    total += keep;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
