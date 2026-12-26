package com.tv.overlay;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/**
 * 设置页与流量排行的自适应画布。
 *
 * 布局按 960×540dp（1920×1080 @ 320dpi）的基准画布编写，但不再只适用于 1920×1080：
 * 1. 通过 attachBaseContext 给当前 Activity 创建独立的缩放配置上下文，按真实屏幕像素
 *    等比换算密度，使 dp/sp 随分辨率整体缩放；只影响该 Activity，不改服务/悬浮窗的密度；
 * 2. 窗口铺进状态栏、导航栏与刘海区域，避免其它分辨率或模拟屏幕被系统留出黑边；
 * 3. 多出来的宽或高由根布局的 weight/match_parent 自动吸收。
 */
final class UiScale {

    /** 基准设计画布（dp） */
    private static final float DESIGN_WIDTH_DP = 960f;
    private static final float DESIGN_HEIGHT_DP = 540f;

    private UiScale() {
    }

    /** 在 Activity.attachBaseContext 中调用，返回带自适应密度的 Context。 */
    static Context wrapBaseContext(Context base) {
        try {
            if (base == null || Build.VERSION.SDK_INT < 17) return base;
            return Api17.wrap(base);
        } catch (Throwable t) {
            return base;
        }
    }

    /** 隐藏系统栏并把内容铺到整块屏幕（含刘海/状态栏区域）。 */
    static void applyImmersive(android.app.Activity activity) {
        if (activity == null) return;
        try {
            Window window = activity.getWindow();
            if (window == null) return;
            if (Build.VERSION.SDK_INT >= 28) {
                Api28.applyCutout(window);
            }
            if (Build.VERSION.SDK_INT >= 30) {
                Api30.apply(window);
            } else {
                Legacy.hideSystemBars(window);
            }
            if (Build.VERSION.SDK_INT >= 21) {
                Api21.transparentBars(window);
            }
        } catch (Throwable ignored) {
        }
    }

    /** API 17+：读取真实屏幕像素并按 960×540dp 基准换算独立 Resources 的密度。 */
    @TargetApi(17)
    private static final class Api17 {
        static Context wrap(Context base) {
            Resources baseRes = base.getResources();
            DisplayMetrics baseDm = baseRes.getDisplayMetrics();
            DisplayMetrics real = new DisplayMetrics();
            WindowManager wm = (WindowManager) base.getSystemService(Context.WINDOW_SERVICE);
            Display display = wm == null ? null : wm.getDefaultDisplay();
            if (display != null) {
                display.getRealMetrics(real);
            } else {
                real.setTo(baseDm);
            }
            int longSide = Math.max(real.widthPixels, real.heightPixels);
            int shortSide = Math.min(real.widthPixels, real.heightPixels);
            if (longSide <= 0 || shortSide <= 0) return base;

            float scale = Math.min(longSide / DESIGN_WIDTH_DP, shortSide / DESIGN_HEIGHT_DP);
            if (scale < 0.1f || scale > 8f) return base;

            float fontScale = baseDm.density > 0f ? baseDm.scaledDensity / baseDm.density : 1f;
            // 向下取整，保证 960×540dp 基准画布不会因密度取整而超出真实像素边缘
            int targetDpi = Math.max(1, (int) Math.floor(scale * 160f));
            float targetDensity = targetDpi / 160f;

            Configuration override = new Configuration(baseRes.getConfiguration());
            override.densityDpi = targetDpi;
            override.screenWidthDp = Math.round(longSide / targetDensity);
            override.screenHeightDp = Math.round(shortSide / targetDensity);
            override.smallestScreenWidthDp = Math.min(override.screenWidthDp, override.screenHeightDp);

            Context scaled = base.createConfigurationContext(override);
            if (scaled == null) return base;
            // 该 Context 拥有独立 Resources；重新固定物理像素与字体缩放，保证内部尺寸一致
            Resources res = scaled.getResources();
            DisplayMetrics dm = res.getDisplayMetrics();
            dm.widthPixels = longSide;
            dm.heightPixels = shortSide;
            dm.densityDpi = targetDpi;
            dm.density = targetDensity;
            dm.scaledDensity = targetDensity * fontScale;
            return scaled;
        }
    }

    /** API 21+ 把状态栏、导航栏设为透明，避免残存色带。 */
    @TargetApi(21)
    private static final class Api21 {
        static void transparentBars(Window window) {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        }
    }

    /** API 28+ 允许内容绘制到刘海区域。 */
    @TargetApi(28)
    private static final class Api28 {
        static void applyCutout(Window window) {
            WindowManager.LayoutParams lp = window.getAttributes();
            if (Build.VERSION.SDK_INT >= 30) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            } else {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            window.setAttributes(lp);
        }
    }

    /** API 30+：内容延展到系统栏区域，并沉浸式隐藏状态栏、导航栏。 */
    @TargetApi(30)
    private static final class Api30 {
        static void apply(Window window) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        }
    }

    /** API 30 以下的沉浸式全屏。 */
    private static final class Legacy {
        static void hideSystemBars(Window window) {
            window.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                    WindowManager.LayoutParams.FLAG_FULLSCREEN);
            View decor = window.getDecorView();
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            if (Build.VERSION.SDK_INT >= 16) {
                flags |= View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
            }
            if (Build.VERSION.SDK_INT >= 19) {
                flags |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            }
            decor.setSystemUiVisibility(flags);
        }
    }
}