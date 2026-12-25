package com.tv.overlay;

import android.content.Context;
import android.os.Build;

/**
 * Low-API-safe facade for the optional Shizuku system capture route.
 * No Shizuku types appear in this class, so it can be loaded on Android 4.x.
 */
final class ShizukuController {

    static final int STATUS_UNSUPPORTED = 0;
    static final int STATUS_NOT_RUNNING = 1;
    static final int STATUS_NOT_GRANTED = 2;
    static final int STATUS_GRANTED = 3;

    private static Context appContext;
    private static boolean initialized;

    private ShizukuController() {}

    static void init(Context ctx) {
        if (ctx != null) appContext = ctx.getApplicationContext();
        if (Build.VERSION.SDK_INT < 24 || initialized) return;
        initialized = true;
        try {
            ShizukuBridge.init(appContext);
        } catch (Throwable ignored) {
        }
    }

    static int status(Context ctx) {
        if (ctx != null && appContext == null) init(ctx);
        if (Build.VERSION.SDK_INT < 24) return STATUS_UNSUPPORTED;
        try {
            return ShizukuBridge.status();
        } catch (Throwable t) {
            return STATUS_NOT_RUNNING;
        }
    }

    static boolean isGranted(Context ctx) {
        return status(ctx) == STATUS_GRANTED;
    }

    static boolean requestPermission(Context ctx) {
        init(ctx);
        if (Build.VERSION.SDK_INT < 24) return false;
        try {
            ShizukuBridge.requestPermission();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static String info(Context ctx) {
        init(ctx);
        if (Build.VERSION.SDK_INT < 24) return "unsupported (Android 7.0+ required)";
        try {
            return ShizukuBridge.info();
        } catch (Throwable t) {
            return "error=" + t;
        }
    }

    /** Throws away caller errors; returns null on timeout/denial/old Android. */
    static String exec(Context ctx, String script, int timeoutMs) {
        init(ctx);
        if (Build.VERSION.SDK_INT < 24) return null;
        try {
            return ShizukuBridge.exec(script, timeoutMs);
        } catch (Throwable t) {
            return null;
        }
    }

    static void onBinderChanged() {
        if (appContext == null) return;
        if (isGranted(appContext)) {
            applyPendingEnable(appContext);
        }
        try {
            OverlayService.requestSpecsRefresh();
        } catch (Throwable ignored) {
        }
    }

    static void onPermissionResult(boolean granted) {
        if (appContext == null) return;
        if (granted) applyPendingEnable(appContext);
        try {
            OverlayService.requestSpecsRefresh();
        } catch (Throwable ignored) {
        }
    }

    private static void applyPendingEnable(Context ctx) {
        try {
            Prefs p = new Prefs(ctx);
            if (p.pendingSpecsEnable()) {
                p.setShowSpecs(true);
                p.setSystemCapture(true);
                p.setRootMode(false);
                p.setPendingSpecsEnable(false);
                // 画面信息悬浮窗现在可以单独开启：授权成功时若服务还没运行，主动拉起
                if (!OverlayService.running && !OverlayService.hasInstance()
                        && Compat.canShowOverlay(ctx)) {
                    OverlayService.start(ctx);
                } else {
                    OverlayService.requestSpecsRefresh();
                }
            }
        } catch (Throwable ignored) {
        }
    }
}