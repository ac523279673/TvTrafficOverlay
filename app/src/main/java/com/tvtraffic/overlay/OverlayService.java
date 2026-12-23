package com.tvtraffic.overlay;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;


/**
 * 前台服务：常驻悬浮窗，每秒刷新一次上下行实时速率。
 *
 * 位置支持两种模式：
 *  - 四角预设（gravity 对齐，窗口宽度变化也能贴边）
 *  - 自由位置（拖动过、或用设置页「左移 / 右移 / 上移 / 下移」微调过），以屏幕比例保存
 *
 * 悬浮窗始终 FLAG_NOT_FOCUSABLE，不接管遥控器，也不影响任何下层应用的按键。
 *
 * 关于边界：窗口带 FLAG_LAYOUT_IN_SCREEN，lp.x / lp.y 是**整块屏幕**坐标，
 * 所以必须用真实屏幕尺寸（getMaximumWindowMetrics / getRealMetrics）来夹取，
 * 不能用 getResources().getDisplayMetrics()——后者是应用可用区域，
 * 扣掉了系统装饰，会导致右下角永远差一截、到不了屏幕边缘。
 */
public class OverlayService extends Service {

    public static final String ACTION_START = "com.tvtraffic.overlay.START";
    public static final String ACTION_STOP = "com.tvtraffic.overlay.STOP";

    private static final String CHANNEL_ID = "overlay_channel";
    private static final int NOTI_ID = 1001;
    private static final String EXTRA_DELAY = "delay_start";

    public static volatile boolean running = false;

    /** 供设置页的位置微调直接驱动当前正在运行的悬浮窗 */
    private static OverlayService sInstance;

    private WindowManager wm;
    private LinearLayout container;
    private LinearLayout row;
    private WindowManager.LayoutParams lp;
    private TextView tvDown;
    private TextView tvUp;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TrafficSampler sampler = new TrafficSampler();
    private Prefs prefs;

    /** 看门狗：检测悬浮窗被系统/桌面层收走（isAttachedToWindow 变 false）后自动重新挂载 */
    private static final long WATCHDOG_INTERVAL_MS = 2000L;
    private static final int WATCHDOG_MAX_RETRY = 10;
    private int watchdogRetry = 0;

    private final Runnable watchdogTask = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            if (container != null) {
                boolean attached;
                try {
                    attached = container.isAttachedToWindow();
                } catch (Throwable t) {
                    attached = false;
                }
                if (attached) {
                    watchdogRetry = 0;
                    scheduleWatchdog();
                    return;
                }
                // 窗口已脱离：进程活着但窗口被桌面层/系统收走，摘掉旧视图后重建
                detachContainer();
            }
            if (!Compat.canDrawOverlays(OverlayService.this)) {
                prefs.setEnabled(false);
                stopSelf();
                return;
            }
            if (addOverlay()) {
                watchdogRetry = 0;
                sampler.reset();
                updateRates();
            } else {
                watchdogRetry++;
                if (watchdogRetry >= WATCHDOG_MAX_RETRY) {
                    // 连续重挂失败（权限被撤、窗口服务异常等），不再空跑，交回前台服务 sticky 重启
                    running = false;
                    prefs.setEnabled(false);
                    stopSelf();
                    return;
                }
            }
            scheduleWatchdog();
        }
    };

    /** 把旧容器从 WindowManager 摘掉并释放引用，供重建与 onDestroy 复用 */
    private void detachContainer() {
        if (container != null && wm != null) {
            try {
                wm.removeView(container);
            } catch (Throwable ignored) {
            }
        }
        container = null;
        row = null;
        tvDown = null;
        tvUp = null;
        lp = null;
    }

    private int lastCorner = -999;
    private int lastTextSize = -1;
    private boolean lastShowBg = false;
    private int lastColorDown = 0;
    private int lastColorUp = 0;

    /** 真实屏幕尺寸（供 lp 坐标夹取），配置变化时刷新 */
    private int screenW = 0;
    private int screenH = 0;

    /** 自由位置的内存态比例，避免每帧读写 SharedPreferences 抖动 */
    private float freeXR = -1f;
    private float freeYR = -1f;

    // 拖动状态
    private int touchSlop = 12;
    private float downRawX, downRawY;
    private int downX, downY;
    private boolean dragging;

    private final Runnable startOverlayTask = new Runnable() {
        @Override
        public void run() {
            if (running) return;
            if (!Compat.canDrawOverlays(OverlayService.this)) {
                prefs.setEnabled(false);
                stopSelf();
                return;
            }
            if (!addOverlay()) {
                prefs.setEnabled(false);
                stopSelf();
                return;
            }
            running = true;
            prefs.setEnabled(true);
            sampler.reset();
            watchdogRetry = 0;
            handler.removeCallbacks(watchdogTask);
            handler.postDelayed(watchdogTask, WATCHDOG_INTERVAL_MS);
            handler.postDelayed(ticker, 1000L);
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            updateRates();
            handler.postDelayed(this, 1000L);
        }
    };

    /** 看门狗周期到，且悬浮窗已挂载时才排队下一次；未挂载时由 watchdogTask 自己继续调度 */
    private void scheduleWatchdog() {
        if (!running) return;
        handler.removeCallbacks(watchdogTask);
        if (container != null) {
            handler.postDelayed(watchdogTask, WATCHDOG_INTERVAL_MS);
        }
    }

    // ---------------------------------------------------------------- 生命周期
