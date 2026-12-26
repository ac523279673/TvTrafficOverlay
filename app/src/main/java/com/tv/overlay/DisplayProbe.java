package com.tv.overlay;

import android.content.Context;
import android.graphics.Point;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import java.util.Locale;

/**
 * 读取当前显示输出规格（分辨率、刷新率、HDR 类型）。
 *
 * 重要限制：Android 没有向第三方应用公开「当前播放内容正在使用哪一种 HDR 动态元数据」
 * 的 API。这里读取的是系统显示模式的报告：
 *  - Android 14+：Display#getHdrCapabilities() 已改为返回「当前显示模式的 HDR 能力」
 *    （并过滤掉用户在系统里禁用的 HDR 类型），当前模式没有 HDR 类型时为空数组 → SDR
 *  - Android 7~13：Display#getHdrCapabilities() 返回屏幕支持的 HDR 能力
 *    （不是当前激活态，也不是片源的动态 HDR 元数据）
 *  - 更早版本或取不到：按 SDR 显示
 * 若电视在同一种输出模式下同时上报 DV / HDR10 / HLG，这里会一起列出，
 * 并不代表片源此刻一定是其中某一种，最终以电视/功放的 OSD 为准。
 *
 * API 24/34 才有的类各自拆到独立类里，避免 Android 4.x Dalvik 加载到缺失类型。
 */
final class DisplayProbe {

    private DisplayProbe() {
    }

    static final class Result {
        final int width;
        final int height;
        final float refreshRate;
        /** "SDR"、"DV"、"HDR10"、"HLG"、"HDR10+" 或 "DV/HDR10/HLG" */
        final String hdrLabel;

        Result(int width, int height, float refreshRate, String hdrLabel) {
            this.width = width;
            this.height = height;
            this.refreshRate = refreshRate;
            this.hdrLabel = hdrLabel;
        }
    }

    static Result collect(Context ctx) {
        int w = 0;
        int h = 0;
        float rr = 0f;
        int[] types = null;

        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            Display d = wm == null ? null : wm.getDefaultDisplay();
            if (d != null) {
                // 优先读当前显示模式的物理分辨率/刷新率（电视 UI 可能以 1080p 渲染但输出 4K）
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try {
                        int[] mode = DisplayProbe23.mode(d);
                        if (mode != null) {
                            w = mode[0];
                            h = mode[1];
                            if (mode[2] > 0) rr = mode[2] / 1000f;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (w <= 0 || h <= 0) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                        Point p = new Point();
                        d.getRealSize(p);
                        w = p.x;
                        h = p.y;
                    } else {
                        DisplayMetrics dm = new DisplayMetrics();
                        d.getMetrics(dm);
                        w = dm.widthPixels;
                        h = dm.heightPixels;
                    }
                }
                if (rr <= 0f) rr = d.getRefreshRate();
                types = hdrTypes(d);
            }
        } catch (Throwable ignored) {
        }

        return new Result(w, h, rr, labelFor(types));
    }

    private static int[] hdrTypes(Display d) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                // Android 14+ 系统实现会按当前显示模式返回 HDR 类型（并过滤用户禁用的类型），
                // 空数组代表当前模式没有 HDR 类型（SDR）；旧系统这里返回的是屏幕 HDR 能力。
                // 返回 null（接口异常/未上报）时按 SDR 处理。
                return DisplayProbe24.hdrTypes(d);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * HDR 类型常量与 Display.HdrCapabilities 保持一致：
     * 1=DOLBY_VISION，2=HDR10，3=HLG，4=HDR10+。
     * 未知类型不展示具体名称；一个都没有时视为 SDR。
     */
    static String labelFor(int[] types) {
        if (types == null) return "SDR";
        if (types.length == 0) return "SDR";
        // 支持多种 HDR 时无法从能力列表判断当前激活模式；实际画面模式由
        // SurfaceFlinger 显示/合成层 dataspace 判定，这里不再拼接 HDR10+/HDR10/HLG。
        if (types.length > 1) return "";

        boolean dv = false;
        boolean hdr10 = false;
        boolean hdr10Plus = false;
        boolean hlg = false;
        boolean other = false;

        for (int t : types) {
            switch (t) {
                case 1:
                    dv = true;
                    break;
                case 2:
                    hdr10 = true;
                    break;
                case 3:
                    hlg = true;
                    break;
                case 4:
                    hdr10Plus = true;
                    break;
                default:
                    other = true;
                    break;
            }
        }

        StringBuilder sb = new StringBuilder();
        append(sb, dv, "DV");
        append(sb, hdr10Plus, "HDR10+");
        append(sb, hdr10, "HDR10");
        append(sb, hlg, "HLG");
        if (sb.length() == 0) return other ? "HDR" : "SDR";
        return sb.toString();
    }

    private static void append(StringBuilder sb, boolean on, String name) {
        if (!on) return;
        if (sb.length() > 0) sb.append('/');
        sb.append(name);
    }

    /** 59.94 -> "59.94 Hz"，23.976 -> "23.976 Hz"，60.0 -> "60 Hz"；取不到返回空串 */
    static String refreshLabel(float rr) {
        if (rr <= 0f || Float.isNaN(rr) || Float.isInfinite(rr)) return "";
        double v = Math.round(rr * 1000.0) / 1000.0;
        int nearest = (int) Math.round(v);
        if (Math.abs(v - nearest) < 0.0005) return nearest + " Hz";
        String s = String.format(Locale.US, "%.3f", v);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s + " Hz";
    }
}