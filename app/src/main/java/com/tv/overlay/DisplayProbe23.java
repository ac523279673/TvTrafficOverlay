package com.tv.overlay;

import android.annotation.SuppressLint;
import android.view.Display;

/**
 * Android 6.0+：读取当前显示模式的物理分辨率与刷新率。
 *
 * 电视的 UI 逻辑分辨率可能是 1080p，但 HDMI 输出模式可能是 4K；
 * Display.Mode#getPhysicalWidth/Height 才是当前输出模式的像素尺寸。
 * 独立成类，避免 Android 4.x/5.x Dalvik 加载到 API 23 才有的 Display.Mode。
 */
@SuppressLint("NewApi")
final class DisplayProbe23 {

    private DisplayProbe23() {
    }

    /**
     * @return int[]{width, height, refreshMilliHz}；取不到返回 null
     */
    static int[] mode(Display d) {
        try {
            Display.Mode m = d.getMode();
            if (m == null) return null;
            int w = m.getPhysicalWidth();
            int h = m.getPhysicalHeight();
            float rr = m.getRefreshRate();
            if (w <= 0 || h <= 0) return null;
            int milli = rr > 0f ? Math.round(rr * 1000f) : 0;
            return new int[]{w, h, milli};
        } catch (Throwable t) {
            return null;
        }
    }
}