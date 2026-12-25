package com.tv.overlay;

import android.annotation.TargetApi;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.view.Display;

/**
 * Android 4.2+：监听系统显示模式变化（分辨率/刷新率/HDR 输出切换），
 * 切换发生时立即通知悬浮窗刷新第二行，不再等下一次轮询。
 */
@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
final class DisplayWatcher17 {

    private final DisplayManager dm;
    private final DisplayManager.DisplayListener listener;

    DisplayWatcher17(Context ctx, Handler handler, final Runnable onChange) {
        dm = (DisplayManager) ctx.getApplicationContext()
                .getSystemService(Context.DISPLAY_SERVICE);
        listener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {
            }

            @Override
            public void onDisplayRemoved(int displayId) {
            }

            @Override
            public void onDisplayChanged(int displayId) {
                if (displayId == Display.DEFAULT_DISPLAY && onChange != null) {
                    onChange.run();
                }
            }
        };
        if (dm != null) {
            try {
                dm.registerDisplayListener(listener, handler);
            } catch (Throwable ignored) {
            }
        }
    }

    void stop() {
        if (dm == null) return;
        try {
            dm.unregisterDisplayListener(listener);
        } catch (Throwable ignored) {
        }
    }
}