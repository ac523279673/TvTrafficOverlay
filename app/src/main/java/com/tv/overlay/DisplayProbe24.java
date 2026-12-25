package com.tv.overlay;

import android.annotation.SuppressLint;
import android.view.Display;

/**
 * Android 7.0+：Display#getHdrCapabilities() 取 HDR 类型。
 *  - Android 14+：该 API 返回当前显示模式的 HDR 类型（空数组 = SDR）；
 *  - Android 7~13：返回屏幕整体 HDR 能力。
 * 只在 API 24+ 调用，避免 Android 4.x Dalvik 加载到缺失的类。
 */
@SuppressLint("NewApi")
final class DisplayProbe24 {

    private DisplayProbe24() {
    }

    static int[] hdrTypes(Display d) {
        try {
            Display.HdrCapabilities caps = d.getHdrCapabilities();
            return caps == null ? null : caps.getSupportedHdrTypes();
        } catch (Throwable t) {
            return null;
        }
    }
}