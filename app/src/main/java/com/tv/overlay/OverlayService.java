package com.tv.overlay;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;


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

    public static final String ACTION_START = "com.tv.overlay.START";
    public static final String ACTION_STOP = "com.tv.overlay.STOP";

    private static final String CHANNEL_ID = "overlay_channel";
    private static final int NOTI_ID = 1001;
    private static final String EXTRA_DELAY = "delay_start";
    private static final String EXTRA_FROM_USER = "from_user";

    /** 开机场景首次挂窗的延迟：等 Launcher / 窗口服务就绪 */
    private static final long BOOT_FIRST_DELAY_MS = 8000L;
    /** 开机阶段挂窗失败后的退避重试：4s 起步，每次 +1s，封顶 15s，最多 40 次（约 8 分钟） */
    private static final long RETRY_MIN_DELAY_MS = 4000L;
    private static final long RETRY_MAX_DELAY_MS = 15000L;
    private static final int MAX_RETRY = 40;
    /** 无障碍兜底拉起的节流间隔，避免窗口切换频繁时反复 startService */
    private static final long REVIVE_INTERVAL_MS = 8000L;
    /** 开机阶段的时间窗口：这段时间内的自动拉起要遵守「开机自启」开关 */
    private static final long BOOT_WINDOW_MS = 180000L;

    public static volatile boolean running = false;

    /** 供设置页的位置微调直接驱动当前正在运行的悬浮窗 */
    private static OverlayService sInstance;
    private static long sLastReviveAt = 0L;

    /**
     * 小米电视（澎湃OS）的 MitvWindowManager 只要在回桌面/待机时发现某个应用还持有系统窗口
     * （包括 TYPE_ACCESSIBILITY_OVERLAY），就会直接强停该应用，系统随即把它的无障碍服务从启用列表里删掉。
     * 因此在屏幕关闭 / 待机时必须先拆掉窗口、避开系统检查，稍后再挂回。
     * 这些状态只影响窗口显隐，不停止前台服务和无障碍绑定，所以无障碍服务不会被系统移除。
     * 设置页 / 排行页不再摘窗，方便边调设置边看悬浮窗效果。
     */
    private static final long UI_LEAVE_GRACE_MS = 1200L;
    private static final long SCREEN_ON_GRACE_MS = 450L;
    private static final Handler sSuppressHandler = new Handler(Looper.getMainLooper());
    private static boolean sScreenOffHold = false;
    private static long sSuppressGraceUntil = 0L;

    /** 设置页 / 排行页在前台时，把悬浮窗临时挂到 Activity 自己的子窗口层（TYPE_APPLICATION_PANEL）。
     *  这种窗口属于普通应用窗口而不是系统悬浮窗，既能保持可见、可拖动，又不会在返回桌面时
     *  触发小米电视 MitvWindowManager 的「持有系统窗口就强停」逻辑。 */
    private static WindowManager sUiHostWm;
    private static IBinder sUiHostToken;

    private static final Runnable sRestoreAfterSuppressTask = new Runnable() {
        @Override
        public void run() {
            if (isWindowSuppressed()) return;
            restoreAfterSuppressNow();
        }
    };

    private static boolean hasUiHost() {
        return sUiHostWm != null && sUiHostToken != null && sUiHostToken.isBinderAlive();
    }

    /** 设置页 / 排行页进入前台：将实际悬浮窗切到 Activity 子窗口宿主，保持可见 */
    static void attachUiHost(Context ctx, WindowManager hostWm, IBinder token) {
        if (hostWm == null || token == null) return;
        sUiHostWm = hostWm;
        sUiHostToken = token;
        sSuppressHandler.removeCallbacks(sRestoreAfterSuppressTask);
        sSuppressGraceUntil = 0L;
        OverlayService s = sInstance;
        if (s != null) {
            if (s.prefs == null || !s.prefs.anyOverlayEnabled()) return;
            if (s.running) {
                if (isWindowSuppressed()) return;
                if (s.usingUiHost && s.hostWm == hostWm && s.hostToken == token) return;
                s.rebuildOverlay();
                Log.d("TVOverlay", "attachUiHost rebuild as panel");
                return;
            }
            // 失败后处于退避重试中：取消等待，交给 start 意图立即以子窗口宿主重试
            s.handler.removeCallbacks(s.startOverlayTask);
            s.startPending = false;
            s.retryCount = 0;
            s.permissionGraceRetries = 0;
        } else if (ctx == null
                || !new Prefs(ctx.getApplicationContext()).anyOverlayEnabled()) {
            return;
        }
        // 服务不在或尚未运行时也能直接以 Activity 子窗口恢复，不依赖系统悬浮窗权限
        if (ctx != null) start(ctx);
    }

    /** 设置页 / 排行页离开前台：清掉 Activity 宿主并按原逻辑摘窗过渡，延迟挂回系统悬浮窗 */
    static void detachUiHost() {
        sUiHostWm = null;
        sUiHostToken = null;
        OverlayService s = sInstance;
        if (s == null || !s.running) return;
        sSuppressHandler.removeCallbacks(sRestoreAfterSuppressTask);
        detachForSuppressionNow();
        scheduleSuppressRestore(UI_LEAVE_GRACE_MS);
        Log.d("TVOverlay", "detachUiHost restore after grace");
    }

    static boolean isWindowSuppressed() {
        return sScreenOffHold
                || SystemClock.uptimeMillis() < sSuppressGraceUntil;
    }

    private static void scheduleSuppressRestore(long delayMs) {
        sSuppressGraceUntil = SystemClock.uptimeMillis() + Math.max(0L, delayMs);
        sSuppressHandler.removeCallbacks(sRestoreAfterSuppressTask);
        sSuppressHandler.postDelayed(sRestoreAfterSuppressTask, Math.max(0L, delayMs));
    }

    static void onScreenOffForSuppress() {
        sScreenOffHold = true;
        sSuppressHandler.removeCallbacks(sRestoreAfterSuppressTask);
        detachForSuppressionNow();
    }

    static void onScreenOnForSuppress() {
        if (!sScreenOffHold) return;
        sScreenOffHold = false;
        scheduleSuppressRestore(SCREEN_ON_GRACE_MS);
    }

    private static void detachForSuppressionNow() {
        final OverlayService s = sInstance;
        if (s == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            s.detachAllOverlays();
        } else {
            s.handler.post(new Runnable() {
                @Override
                public void run() {
                    if (sInstance == s) s.detachAllOverlays();
                }
            });
        }
    }

    private static void restoreAfterSuppressNow() {
        final OverlayService s = sInstance;
        if (s == null || s.prefs == null) return;
        if (!s.prefs.anyOverlayEnabled()) {
            if (s.running) s.stopSelf();
            return;
        }
        if (!s.running) {
            s.retryCount = 0;
            s.startOverlayTask.run();
            return;
        }
        if (s.hostWm == null
                || (s.prefs.enabled() && s.container == null)
                || (s.prefs.showSpecs() && s.specsContainer == null)) {
            s.rebuildOverlay();
        }
    }

    private WindowManager wm;
    /**
     * 当前真正挂悬浮窗的 WindowManager：
     * 普通模式用 wm（应用自己的），无障碍模式用 OverlayAccessibilityService 的。
     */
    private WindowManager hostWm;
    /** 当前悬浮窗是否挂在无障碍窗口层（TYPE_ACCESSIBILITY_OVERLAY）上 */
    private boolean usingAccessibility = false;
    /** 当前悬浮窗是否挂在设置页 Activity 的子窗口层（TYPE_APPLICATION_PANEL）上 */
    private boolean usingUiHost = false;
    private IBinder hostToken;
    private LinearLayout container;
    private LinearLayout row;
    private WindowManager.LayoutParams lp;
    private TextView tvDown;
    private TextView tvUp;

    /** 画面信息独立悬浮窗：单独窗口、单独位置，可拖动 */
    private LinearLayout specsContainer;
    private WindowManager.LayoutParams specsLp;
    private TextView[] specRows;
    private ScreenInfoSampler.SpecsData lastSpecsData;
    private String lastSpecsKey = "";
    private float specsFreeXR = -1f;
    private float specsFreeYR = -1f;
    private float specsDownRawX, specsDownRawY;
    private int specsDownX, specsDownY;
    private boolean specsDragging;

    /** 画面信息（HDR / 分辨率 / 码率）随机每秒网速一起刷新；模式切换/播放器广播还会立即触发 */
    private ScreenInfoSampler specsSampler;
    private long lastRxRate = -1L;

    /** 给设置页「样式与画面」实时预览用的最新快照；服务停止时清空 */
    private static volatile String sLiveUpRate;
    private static volatile String sLiveDownRate;
    private static volatile ScreenInfoSampler.SpecsData sLiveSpecsData;
    private static volatile ScreenInfoSampler.Snapshot sLiveSnapshot;
    private static volatile Runnable sLivePreviewListener;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TrafficSampler sampler = new TrafficSampler();
    private Prefs prefs;
    private final BroadcastReceiver screenStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                OverlayService.onScreenOffForSuppress();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)
                    || Intent.ACTION_USER_PRESENT.equals(action)) {
                OverlayService.onScreenOnForSuppress();
            }
        }
    };

    private int lastCorner = -999;
    private int lastTextSize = -1;
    private boolean lastShowBg = false;
    private int lastColorDown = 0;
    private int lastColorUp = 0;
    private int lastSpecsTextSize = -1;
    private int lastSpecsColor = 0;
    private boolean lastSpecsShowBg = false;
    /** 默认排版正在推布局，避免布局回调再次排重排任务 */
    private boolean stackReflowing = false;
    /** 流量两列当前锁定的列宽（只扩不缩，字号变化时重置） */
    private int trafficColW = 0;
    private static final int CARD_FILL = 0xCC0B111A;
    private static final int CARD_STROKE = 0x26FFFFFF;
    private static final int CARD_RADIUS_DP = 12;
    private static final int CARD_PAD_H_DP = 12;
    private static final int CARD_PAD_V_DP = 6;

    /** 锁定位置时，拖动任一悬浮窗只提示一次解锁，不跟手 */
    private float lockedDownRawX, lockedDownRawY;
    private boolean lockedTouchHintShown;
    private long lastLockToastAt = 0L;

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

    /** 本次启动是否由用户在设置页主动点开启（只有这种失败才直接回写为关闭） */
    private boolean userStart = false;
    /** startOverlayTask 是否已经排在 handler 里等执行 */
    private boolean startPending = false;
    private int retryCount = 0;
    /** 应用覆盖安装后系统可能延迟恢复无障碍绑定，给权限判定留一小段宽限重试 */
    private int permissionGraceRetries = 0;
    private static final int PERMISSION_GRACE_MAX = 6;
    private static final long PERMISSION_GRACE_DELAY_MS = 2000L;
    /** 已被 WindowManager 摘掉的旧窗口，用于判断是否需要自愈重建 */
    private View detachedView;

    private final Runnable startOverlayTask = new Runnable() {
        @Override
        public void run() {
            startPending = false;
            if (running) return;
            if (!prefs.anyOverlayEnabled()) {
                stopSelf();
                return;
            }
            if (!Compat.canShowOverlay(OverlayService.this) && !hasUiHost()) {
                if (!userStart && OverlayAccessibilityService.supportsAccessibilityOverlay()
                        && prefs.accessibilityUsed()
                        && permissionGraceRetries < PERMISSION_GRACE_MAX) {
                    permissionGraceRetries++;
                    scheduleStart(PERMISSION_GRACE_DELAY_MS);
                    return;
                }
                prefs.setEnabled(false);
                prefs.setShowSpecs(false);
                stopSelf();
                return;
            }
            permissionGraceRetries = 0;
            if (addOverlay()) {
                running = true;
                userStart = false;
                retryCount = 0;
                if (prefs.enabled()) sampler.reset();
                handler.removeCallbacks(ticker);
                handler.postDelayed(ticker, 1000L);
                return;
            }
            // 挂窗失败：开机阶段窗口服务/桌面可能还没就绪，退避重试，
            // 不能像以前那样直接把开关清掉，否则这次开机就再也不会自动重试了。
            if (!userStart) {
                handleStartFailure();
                return;
            }
            // 用户在设置页主动开启时失败：保持旧行为直接回写关闭；
            // 无障碍已开启但服务还没连上属于例外，等它连接后的回调再重试
            if (!hasAccessibilityHost()) {
                prefs.setEnabled(false);
                prefs.setShowSpecs(false);
                stopSelf();
            }
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            if (!prefs.anyOverlayEnabled()) {
                stopSelf();
                return;
            }
            if (isWindowSuppressed()) {
                if (container != null || specsContainer != null || hostWm != null) {
                    detachAllOverlays();
                }
            } else if (hostWm == null) {
                rebuildOverlay();
            } else {
                syncAllNow();
            }
            if (!running) return;
            handler.removeCallbacks(this);
            handler.postDelayed(this, 1000L);
        }
    };

    /** 悬浮窗被系统/ROM 摘掉（进程还在）时，1 秒后检查并按需重建 */
    private final Runnable reattachTask = new Runnable() {
        @Override
        public void run() {
            if (!running || detachedView == null) return;
            if (detachedView.getWindowToken() != null) {
                detachedView = null;
                return;
            }
            detachedView = null;
            rebuildOverlay();
        }
    };

    /** 默认排版后窗宽高变化（字号、开关项、占位隐藏等）时保持右下角居中排版 */
    private final Runnable stackReflowTask = new Runnable() {
        @Override
        public void run() {
            if (prefs == null || !running || stackReflowing) return;
            int corner = prefs.stackCorner();
            if (corner < 0) return;
            if (container == null || lp == null || specsContainer == null || specsLp == null) return;
            layoutStackedBlock(corner, false);
        }
    };

    private void scheduleStackReflow() {
        if (prefs == null || prefs.stackCorner() < 0) return;
        if (container == null || lp == null || specsContainer == null || specsLp == null) return;
        handler.removeCallbacks(stackReflowTask);
        handler.postDelayed(stackReflowTask, 40L);
    }

    /** 用户手动拖动/微调/换角时退出默认排版联动 */
    private void clearStackMode() {
        if (prefs != null && prefs.stackCorner() >= 0) {
            prefs.setStackCorner(-1);
            handler.removeCallbacks(stackReflowTask);
        }
    }

    // ---------------------------------------------------------------- 生命周期

    /** 用户在设置页主动开启：失败会直接回写为关闭，不做后台重试 */
    public static void start(Context ctx) {
        startInternal(ctx, false, true);
    }

    /**
     * @param delayAfterBoot 开机 / 系统兜底拉起：延迟 8 秒等窗口服务就绪，失败自动退避重试
     */
    public static void start(Context ctx, boolean delayAfterBoot) {
        startInternal(ctx, delayAfterBoot, false);
    }

    private static void startInternal(Context ctx, boolean delayAfterBoot, boolean fromUser) {
        Intent i = new Intent(ctx, OverlayService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_DELAY, delayAfterBoot);
        i.putExtra(EXTRA_FROM_USER, fromUser);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                ctx.startForegroundService(i);
                return;
            } catch (Throwable t) {
                // 个别 ROM 会拦后台启动前台服务；退回普通 startService 再试一次，
                // 成不成由系统决定，失败时由调用方静默处理
            }
        }
        try {
            ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void stop(Context ctx) {
        // 开机重试等待期间 running 还是 false，但服务实例还在，也要把 STOP 发进去
        if (!running && sInstance == null) return;
        Intent i = new Intent(ctx, OverlayService.class);
        i.setAction(ACTION_STOP);
        ctx.startService(i);
    }

    /** 服务实例是否还在（运行中或正在等待重试） */
    static boolean hasInstance() {
        return sInstance != null;
    }

    static String liveUpRate() { return sLiveUpRate; }
    static String liveDownRate() { return sLiveDownRate; }
    static ScreenInfoSampler.SpecsData liveSpecsData() { return sLiveSpecsData; }
    static ScreenInfoSampler.Snapshot liveSpecsSnapshot() { return sLiveSnapshot; }

    /** 设置页在前台时注册，悬浮窗每次刷新快照后立即同步主预览，避免两边各自计时错开 */
    static void setLivePreviewListener(Runnable listener) {
        sLivePreviewListener = listener;
    }

    private static void notifyLivePreview() {
        Runnable listener = sLivePreviewListener;
        if (listener != null) listener.run();
    }

    /**
     * 兜底拉起：无障碍服务在系统窗口变化 / 连接成功时调用。
     * 开机广播被 ROM 拦截、或应用在开机阶段被清掉时，只要无障碍服务还活着，
     * 等桌面或任意窗口出现就把悬浮窗服务重新拉起来。
     * 用户手动关闭的不会拉（prefs.enabled() 为 false）。
     */
    static void reviveIfNeeded(Context ctx) {
        if (ctx == null || !RevivalSetup.supportsKeepAlive()
                || running || sInstance != null) return;
        long now = SystemClock.elapsedRealtime();
        if (now - sLastReviveAt < REVIVE_INTERVAL_MS) return;
        Prefs p = new Prefs(ctx);
        if (!p.anyOverlayEnabled() || !Compat.canShowOverlay(ctx)) return;
        // 刚开机时尊重「开机自启」开关；过了开机阶段的中断恢复不受它限制
        if (!p.autoStart() && now < BOOT_WINDOW_MS) return;
        sLastReviveAt = now;
        try {
            start(ctx, true);
        } catch (Throwable ignored) {
            // 后台启动前台服务被 ROM 拦截时忽略，下次窗口变化还会再试
        }
    }

    /** 无障碍服务在系统里是开启状态，且当前系统版本支持无障碍悬浮窗层 */
    private boolean hasAccessibilityHost() {
        return OverlayAccessibilityService.isEnabled(this)
                && OverlayAccessibilityService.supportsAccessibilityOverlay();
    }

    /**
     * 后台/开机场景挂窗失败后的统一处理：
     * 退避重试（4s 起步、每次 +1s、封顶 15s，共 40 次约 8 分钟）；
     * 重试用完后不再死循环——没有无障碍兜底时回写关闭并停止，
     * 无障碍开着但服务一直没连上时保留 enabled 停掉，等窗口事件/重新打开 App 再拉起。
     */
    private void handleStartFailure() {
        if (!prefs.anyOverlayEnabled()) {
            stopSelf();
            return;
        }
        if (retryCount < MAX_RETRY) {
            retryCount++;
            scheduleStart(Math.min(RETRY_MAX_DELAY_MS,
                    RETRY_MIN_DELAY_MS + (retryCount - 1) * 1000L));
            return;
        }
        if (!hasAccessibilityHost()) {
            prefs.setEnabled(false);
            prefs.setShowSpecs(false);
        }
        stopSelf();
    }

    private void scheduleStart(long delayMs) {
        handler.removeCallbacks(startOverlayTask);
        startPending = true;
        handler.postDelayed(startOverlayTask, delayMs);
    }

    // ---------------------------------------------------------------- 设置页联动

    /** 设置页方向微调，返回 false 表示悬浮窗没在运行 */
    public static boolean nudgeByDp(int dxDp, int dyDp) {
        final OverlayService s = sInstance;
        if (s == null || s.container == null) return false;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (s.prefs == null || s.prefs.locked()) return;
                s.moveBy(s.dp(dxDp), s.dp(dyDp));
            }
        });
        return true;
    }

    /** 设置页四角按钮：立即套用对应角落，不等 1 秒轮询 */
    static void applyCornerNow(final int corner) {
        final OverlayService s = sInstance;
        if (s == null || s.container == null) return;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (s.container == null || s.prefs == null || s.prefs.locked()) return;
                s.clearStackMode();
                s.lastCorner = corner;
                s.applyPositionParams();
                s.pushLayout();
            }
        });
    }

    /** 设置页「居中」，返回 false 表示悬浮窗没在运行 */
    public static boolean moveToCenter() {
        final OverlayService s = sInstance;
        if (s == null || s.container == null) return false;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (s.prefs == null || s.prefs.locked()) return;
                s.centerOnScreen();
            }
        });
        return true;
    }

    /** 设置页方向微调（画面信息悬浮窗），返回 false 表示画面信息窗未开启 */
    public static boolean nudgeSpecsByDp(int dxDp, int dyDp) {
        final OverlayService s = sInstance;
        if (s == null || s.specsContainer == null || s.specsLp == null) return false;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (s.specsContainer == null || s.specsLp == null
                        || s.prefs == null || s.prefs.locked()) return;
                s.moveSpecsBy(s.dp(dxDp), s.dp(dyDp));
            }
        });
        return true;
    }

    /** 设置页四角按钮（画面信息悬浮窗），返回 false 表示画面信息窗未开启 */
    public static boolean moveSpecsToCorner(final int corner) {
        final OverlayService s = sInstance;
        if (s == null || s.specsContainer == null || s.specsLp == null) return false;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (s.specsContainer == null || s.specsLp == null
                        || s.prefs == null || s.prefs.locked()) return;
                s.snapSpecsToCorner(corner);
            }
        });
        return true;
    }

    /** 设置页「居中」（画面信息悬浮窗），返回 false 表示画面信息窗未开启 */
    public static boolean moveSpecsToCenter() {
        final OverlayService s = sInstance;
        if (s == null || s.specsContainer == null || s.specsLp == null) return false;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (s.specsContainer == null || s.specsLp == null
                        || s.prefs == null || s.prefs.locked()) return;
                s.centerSpecsOnScreen();
            }
        });
        return true;
    }

    /**
     * 一键默认排版：按默认合并样式把流量悬浮窗和画面信息悬浮窗排到右下角，
     * 两窗以共同中心线水平居中对齐；窗口宽度或内容变化时自动重排并保持居中。
     */
    public static boolean smartArrangeSpecs() {
        final OverlayService s = sInstance;
        if (s == null || s.container == null || s.specsContainer == null) return false;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (s.container == null || s.specsContainer == null
                        || s.specsLp == null || s.prefs == null) return;
                if (s.prefs.locked()) return;
                s.arrangeSpecsSmart();
            }
        });
        return true;
    }

    /** 外部事件（显示模式切换、播放器广播/会话变化）触发的立即刷新 */
    static void requestSpecsRefresh() {
        final OverlayService s = sInstance;
        if (s == null) return;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (sInstance != s || s.prefs == null) return;
                s.syncAllNow();
                if (s.running && s.specsContainer != null && s.prefs.showSpecs()) {
                    s.applySpecsStyle();
                    if (s.prefs.stackCorner() >= 0) {
                        s.scheduleStackReflow();
                    } else {
                        s.applySpecsPosition();
                        s.pushSpecsLayout();
                    }
                    s.updateSpecs();
                }
            }
        });
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        prefs = new Prefs(this);
        ShizukuController.init(this);
        TrafficSplitTracker.ensureStarted(this);
        specsSampler = new ScreenInfoSampler(this);
        specsSampler.start(handler, new Runnable() {
            @Override
            public void run() {
                requestSpecsRefresh();
            }
        });
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        refreshScreenSize();
        startAsForeground();
        // 确保同步保活账号已注册（Android 6.0+）；旧系统同时清理遗留账号
        RevivalSetup.ensureSync(this);
        // 后台进程存活期间持续监听无障碍启用列表（仅 Android 6.0+）
        OverlayAccessibilityService.watchEnabledList(this);
        // 待机/息屏时先摘掉窗口，避免被小米电视当作“后台系统窗口”强停
        try {
            IntentFilter sf = new IntentFilter();
            sf.addAction(Intent.ACTION_SCREEN_OFF);
            sf.addAction(Intent.ACTION_SCREEN_ON);
            sf.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, sf, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenStateReceiver, sf);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            // 开关状态由设置页写入；这里只负责停掉服务，避免误关另一个悬浮窗
            startPending = false;
            handler.removeCallbacks(startOverlayTask);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!prefs.anyOverlayEnabled()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        boolean delayed = intent != null && intent.getBooleanExtra(EXTRA_DELAY, false);
        userStart = intent != null && intent.getBooleanExtra(EXTRA_FROM_USER, false);
        if (!running) {
            if (userStart) {
                // 用户主动开启：立刻尝试，不受开机重试计时影响
                handler.removeCallbacks(startOverlayTask);
                startPending = false;
                retryCount = 0;
                startOverlayTask.run();
                if (!running && !startPending) return START_NOT_STICKY;
            } else if (delayed) {
                // 已经在等开机首启/重试就不要重置计时器，避免把马上要成功的尝试又往后推
                if (!startPending) {
                    retryCount = 0;
                    scheduleStart(BOOT_FIRST_DELAY_MS);
                }
            } else if (!startPending) {
                // START_STICKY 被系统重建（intent 为 null）等情况：立即尝试，失败会进入退避重试
                startOverlayTask.run();
                if (!running && !startPending) return START_NOT_STICKY;
            }
        } else {
            syncAllNow();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        startPending = false;
        detachedView = null;
        if (specsSampler != null) specsSampler.stop();
        if (!AppUsageActivity.isActive) TrafficSplitTracker.stop();
        try {
            unregisterReceiver(screenStateReceiver);
        } catch (Throwable ignored) {
        }
        handler.removeCallbacksAndMessages(null);
        if (sInstance == this) sInstance = null;
        WindowManager w = hostWm != null ? hostWm : wm;
        if (container != null && w != null) {
            try {
                w.removeView(container);
            } catch (Throwable ignored) {
            }
            container = null;
        }
        if (specsContainer != null && w != null) {
            try {
                w.removeView(specsContainer);
            } catch (Throwable ignored) {
            }
        }
        specsContainer = null;
        specsLp = null;
        specRows = null;
        lastSpecsData = null;
        lastSpecsKey = "";
        sLiveUpRate = null;
        sLiveDownRate = null;
        sLiveSpecsData = null;
        sLiveSnapshot = null;
        hostWm = null;
        usingAccessibility = false;
        super.onDestroy();
    }

    // ---------------------------------------------------------------- 无障碍宿主联动

    /**
     * 无障碍服务已连接。如果悬浮窗已经在跑但还挂在普通窗口层上，拆掉重建到
     * 无障碍窗口层；之前因为等连接没起来的，这里再拉一次。
     */
    static void onAccessibilityConnected() {
        final OverlayService s = sInstance;
        if (s == null) return;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (sInstance != s) return;
                if (!s.running) {
                    if (s.prefs.anyOverlayEnabled()) {
                        // 无障碍刚连上：不管之前是在等开机首启还是退避重试，都尽快再挂一次
                        s.retryCount = 0;
                        s.scheduleStart(300L);
                    }
                    return;
                }
                if ((s.container != null || s.specsContainer != null) && !s.usingAccessibility) {
                    s.rebuildOverlay();
                }
            }
        });
    }

    /**
     * 无障碍服务被关闭或断开。还在无障碍层上的悬浮窗回落到普通悬浮窗；
     * 没有普通悬浮窗权限就只能停掉（保留 enabled 状态，方便重新开启无障碍后恢复）。
     */
    static void onAccessibilityDisconnected() {
        final OverlayService s = sInstance;
        if (s == null) return;
        s.handler.post(new Runnable() {
            @Override
            public void run() {
                if (sInstance != s || !s.running) return;
                if (s.container == null && s.specsContainer == null) return;
                if (!s.usingAccessibility) return;
                if (!Compat.canDrawOverlays(s)) {
                    // 没有普通悬浮窗权限（澎湃OS 推荐把 SYSTEM_ALERT_WINDOW 设为 default）：
                    // 只能先停掉，但保留 enabled —— 用户重新开启无障碍服务、或系统重新绑定后，
                    // onServiceConnected 会自动把悬浮窗拉回来，不用再去设置页手动开关一次
                    s.stopSelf();
                    return;
                }
                s.rebuildOverlay();
            }
        });
    }

    /** 换一个窗口宿主重建悬浮窗（普通窗口 <-> 无障碍窗口） */
    private void rebuildOverlay() {
        WindowManager w = hostWm != null ? hostWm : wm;
        if (container != null && w != null) {
            removeViewNow(w, container);
        }
        if (specsContainer != null && w != null) {
            removeViewNow(w, specsContainer);
        }
        handler.removeCallbacks(reattachTask);
        detachedView = null;
        container = null;
        row = null;
        lp = null;
        tvDown = null;
        tvUp = null;
        specsContainer = null;
        specsLp = null;
        specRows = null;
        lastSpecsData = null;
        lastSpecsKey = "";
        hostWm = null;
        usingAccessibility = false;
        usingUiHost = false;
        hostToken = null;
        if (!addOverlay()) {
            // 重建失败：先标记为未运行，再按启动失败处理（开机阶段退避重试，否则回写关闭）
            running = false;
            handler.removeCallbacks(ticker);
            handleStartFailure();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshScreenSize();
        forceRefresh();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (prefs == null) return;
                boolean stacked = prefs.stackCorner() >= 0 && container != null && lp != null
                        && specsContainer != null && specsLp != null;
                if (stacked) {
                    scheduleStackReflow();
                    return;
                }
                if (prefs.enabled() && container != null && lp != null) {
                    applyPositionParams();
                    pushLayout();
                }
                if (prefs.showSpecs() && specsContainer != null && specsLp != null) {
                    applySpecsPosition();
                    pushSpecsLayout();
                }
            }
        }, 200L);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------------------------------------------------------- 屏幕尺寸

    /**
     * 取整块屏幕的真实像素尺寸。
     * 悬浮窗是 FLAG_LAYOUT_IN_SCREEN 的 overlay，坐标系就是整个 display，
     * 用应用可用区域去夹取会让右下角差出系统装饰那一截。
     */
    private void refreshScreenSize() {
        DisplayMetrics dm = new DisplayMetrics();
        boolean ok = false;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            try {
                Rect b = wm.getMaximumWindowMetrics().getBounds();
                if (b.width() > 0 && b.height() > 0) {
                    dm.widthPixels = b.width();
                    dm.heightPixels = b.height();
                    ok = true;
                }
            } catch (Throwable ignored) {
            }
        }

        if (!ok && wm != null) {
            try {
                Display d = wm.getDefaultDisplay();
                if (d != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                        d.getRealMetrics(dm);   // API 17+：含状态栏/导航栏的整块屏幕
                    } else {
                        d.getMetrics(dm);       // 4.0~4.2 只有这个，电视上一般就是全屏
                    }
                    ok = dm.widthPixels > 0 && dm.heightPixels > 0;
                }
            } catch (Throwable ignored) {
            }
        }

        if (!ok) {
            dm = getResources().getDisplayMetrics();
        }
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
    }

    private int screenWidth() {
        if (screenW <= 0) refreshScreenSize();
        if (screenW <= 0) screenW = getResources().getDisplayMetrics().widthPixels;
        return screenW;
    }

    private int screenHeight() {
        if (screenH <= 0) refreshScreenSize();
        if (screenH <= 0) screenH = getResources().getDisplayMetrics().heightPixels;
        return screenH;
    }

    // ---------------------------------------------------------------- 悬浮窗构建

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    /** 普通悬浮窗（非无障碍）的窗口类型：Android 8+ 用 APPLICATION_OVERLAY，更早用 PHONE */
    private static int applicationOverlayType() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
    }

    private boolean addOverlay() {
        if (isWindowSuppressed()) {
            // 受抑制（离开设置页过渡 / 息屏）：服务保持运行，窗口等到抑制结束后重建
            hostWm = null;
            usingAccessibility = false;
            usingUiHost = false;
            hostToken = null;
            return prefs.enabled() || prefs.showSpecs();
        }
        // 设置页/排行页在前台：挂到 Activity 的 TYPE_APPLICATION_PANEL 子窗口，避免被小米电视当成系统窗口强停
        if (hasUiHost()) {
            if (addOverlayOn(sUiHostWm, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    false, true, sUiHostToken)) {
                return true;
            }
            sUiHostWm = null;
            sUiHostToken = null;
        }
        // 无障碍服务在线就用无障碍窗口层：小米电视/澎湃OS 会强停后台持有普通悬浮窗
        // 的应用，但并不动无障碍窗口，而且无障碍层在系统桌面之上。
        OverlayAccessibilityService acc = OverlayAccessibilityService.get();
        boolean accMode = acc != null && OverlayAccessibilityService.supportsAccessibilityOverlay();
        WindowManager target = accMode ? acc.overlayWindowManager() : wm;
        if (target == null) return false;
        int type = accMode
                ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                : applicationOverlayType();
        return addOverlayOn(target, type, accMode, false, null);
    }

    private boolean addOverlayOn(WindowManager target, int type, boolean accMode,
                                 boolean uiHost, IBinder token) {
        hostWm = target;
        usingAccessibility = accMode;
        usingUiHost = uiHost;
        hostToken = token;
        boolean added = false;
        if (prefs.enabled()) {
            added |= addTrafficOverlay(type);
        }
        if (prefs.showSpecs()) {
            added |= addSpecsOverlay(type);
        }
        if (!added) {
            hostWm = null;
            usingAccessibility = false;
            usingUiHost = false;
            hostToken = null;
            return false;
        }
        if (container != null) {
            lastCorner = prefs.corner();
            lastTextSize = prefs.textSizeSp();
            lastShowBg = prefs.showBackground();
            updateRates();
        }
        if (prefs.showSpecs()) updateSpecs();
        return true;
    }

    /** 挂载流量悬浮窗；hostWm / usingAccessibility 由 addOverlay 或运行中的 host 提供 */
    private boolean addTrafficOverlay(int type) {
        WindowManager target = hostWm != null ? hostWm : wm;
        if (target == null || container != null) return false;

        container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);
        container.setPadding(dp(10), dp(6), dp(10), dp(6));

        row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        tvDown = buildTextView();
        tvUp = buildTextView();
        trafficColW = 0;

        // 上行在左、下行在右
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        LinearLayout.LayoutParams downLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        downLp.leftMargin = dp(10);
        row.addView(tvUp, upLp);
        row.addView(tvDown, downLp);

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        container.addView(row, rowLp);

        // 恒定不可聚焦：不接管遥控器，下层应用按键照常可用
        lp = newOverlayLayoutParams(type);

        container.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return handleTouch(event);
            }
        });

        // 字号 / 内边距变化会改变窗口宽高，自由模式下要重新贴边收敛，
        // 否则贴着右边缘的悬浮窗会因变宽而部分跑出屏幕
        container.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if (container == null || lp == null) return;
                if (prefs != null && prefs.stackCorner() >= 0) {
                    if (!stackReflowing) scheduleStackReflow();
                    return;
                }
                boolean sizeChanged = (r - l) != (or - ol) || (b - t) != (ob - ot);
                if (prefs.corner() != Prefs.CORNER_FREE) {
                    if (sizeChanged) {
                        applyPositionParams();
                        pushLayout();
                    }
                    return;
                }
                int nx = clampX(lp.x);
                int ny = clampY(lp.y);
                if (nx != lp.x || ny != lp.y) {
                    lp.x = nx;
                    lp.y = ny;
                    syncFreeRatioFromLp();
                    pushLayout();
                }
            }
        });

        // 窗口被系统/ROM 从 WindowManager 里摘掉时（进程还活着）自动重建
        container.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (v == detachedView) detachedView = null;
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                if (v != container || !running || !prefs.enabled()) return;
                detachedView = v;
                handler.removeCallbacks(reattachTask);
                handler.postDelayed(reattachTask, 1000L);
            }
        });

        // 恢复上次保存的自由位置
        freeXR = prefs.posXRatio();
        freeYR = prefs.posYRatio();

        refreshScreenSize();
        applyPositionParams();
        applyStyleParams();

        try {
            target.addView(container, lp);
        } catch (Throwable t) {
            Log.d("TVOverlay", "traffic add failed type=" + type + " uiHost=" + usingUiHost + ": " + t);
            container = null;
            row = null;
            lp = null;
            tvDown = null;
            tvUp = null;
            detachedView = null;
            return false;
        }

        sampler.reset();
        // 视图量出宽高后重新套用位置：四角贴边、自由位置再夹一次，避免超出屏幕
        container.post(new Runnable() {
            @Override
            public void run() {
                if (container == null) return;
                if (prefs != null && prefs.stackCorner() >= 0
                        && specsContainer != null && specsLp != null) {
                    scheduleStackReflow();
                    return;
                }
                applyPositionParams();
                pushLayout();
                if (specsContainer != null) {
                    applySpecsPosition();
                    pushSpecsLayout();
                }
            }
        });
        return true;
    }

    private WindowManager.LayoutParams newOverlayLayoutParams(int type) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        if (usingUiHost && hostToken != null) {
            p.token = hostToken;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            p.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            p.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            p.setFitInsetsTypes(0);
        }
        return p;
    }

    /** 画面信息独立悬浮窗：自己的容器、自己的位置，不再挂在网速窗下面 */
    private boolean addSpecsOverlay(int type) {
        WindowManager target = hostWm != null ? hostWm : wm;
        if (target == null || specsContainer != null) return false;

        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);

        final TextView[] rows = new TextView[3];
        for (int i = 0; i < rows.length; i++) {
            TextView tv = buildTextView();
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) rowLp.topMargin = dp(4);
            if (i == 0) tv.setText(R.string.specs_placeholder);
            else tv.setVisibility(View.GONE);
            c.addView(tv, rowLp);
            rows[i] = tv;
        }
        specRows = rows;

        c.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return handleSpecsTouch(event);
            }
        });
        c.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if (v != specsContainer || specsLp == null) return;
                if (prefs != null && prefs.stackCorner() >= 0) {
                    if (!stackReflowing) scheduleStackReflow();
                    return;
                }
                int nx = clampSpecsX(specsLp.x);
                int ny = clampSpecsY(specsLp.y);
                if (nx != specsLp.x || ny != specsLp.y) {
                    specsLp.x = nx;
                    specsLp.y = ny;
                    syncSpecsRatioFromLp();
                    pushSpecsLayout();
                }
                updateSpecsAlignment();
            }
        });

        c.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (v == detachedView) detachedView = null;
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                if (v != specsContainer || !running || !prefs.showSpecs()) return;
                detachedView = v;
                handler.removeCallbacks(reattachTask);
                handler.postDelayed(reattachTask, 1000L);
            }
        });

        specsContainer = c;
        lastSpecsData = null;
        lastSpecsKey = "";
        final boolean firstPlacement = !prefs.hasSpecsPosition();
        specsFreeXR = prefs.specsPosXRatio();
        specsFreeYR = prefs.specsPosYRatio();
        specsLp = newOverlayLayoutParams(type);
        applySpecsStyle();
        applySpecsPosition();
        try {
            target.addView(c, specsLp);
        } catch (Throwable t) {
            Log.d("TVOverlay", "specs add failed type=" + type + " uiHost=" + usingUiHost + ": " + t);
            specsContainer = null;
            specsLp = null;
            specRows = null;
            lastSpecsData = null;
            lastSpecsKey = "";
            return false;
        }
        c.post(new Runnable() {
            @Override
            public void run() {
                if (specsContainer == null) return;
                applySpecsStyle();
                if (firstPlacement && container != null && lp != null) {
                    // 首次默认：两个窗一起按默认合并样式贴到主窗所在角落（默认右下角）；
                    // 主窗处于自由位置时不强行搬动它，画面信息窗保持默认右下角
                    int corner = prefs.corner();
                    if (corner != Prefs.CORNER_FREE) {
                        boolean laidOut = layoutStackedBlock(corner, true);
                        prefs.setStackCorner(corner);
                        handler.removeCallbacks(stackReflowTask);
                        if (laidOut) return;
                        scheduleStackReflow();
                        return;
                    }
                }
                if (prefs.stackCorner() >= 0 && container != null && lp != null) {
                    scheduleStackReflow();
                    return;
                }
                applySpecsPosition();
                pushSpecsLayout();
            }
        });
        return true;
    }

    private static void removeViewNow(WindowManager w, View v) {
        if (w == null || v == null) return;
        try {
            w.removeViewImmediate(v);
        } catch (Throwable t) {
            try {
                w.removeView(v);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 只摘掉窗口、不停止服务、不改变 running/prefs：
     * 留在后台的无障碍服务依然绑定，稍后可按需重建。
     */
    private void detachAllOverlays() {
        removeTrafficOverlay();
        removeSpecsOverlay();
        handler.removeCallbacks(reattachTask);
        handler.removeCallbacks(stackReflowTask);
        detachedView = null;
        container = null;
        row = null;
        lp = null;
        tvDown = null;
        tvUp = null;
        specsContainer = null;
        specsLp = null;
        specRows = null;
        lastSpecsData = null;
        lastSpecsKey = "";
        hostWm = null;
        usingAccessibility = false;
        usingUiHost = false;
        hostToken = null;
    }

    private void removeSpecsOverlay() {
        View old = specsContainer;
        if (old == null) return;
        boolean keepStack = prefs != null && prefs.stackCorner() >= 0;
        // 先清字段再 removeView，避免挂载状态回调把它误判成被 ROM 摘掉而触发重建
        specsContainer = null;
        specsLp = null;
        specRows = null;
        lastSpecsData = null;
        lastSpecsKey = "";
        if (detachedView == old) {
            detachedView = null;
            handler.removeCallbacks(reattachTask);
        }
        WindowManager w = hostWm != null ? hostWm : wm;
        if (w != null) {
            removeViewNow(w, old);
        }
        if (keepStack && container != null && lp != null) {
            // 保留默认排版状态：关掉画面信息窗时流量窗先回到自己的角落，
            // 再次打开画面信息窗后继续按默认合并样式排到右下角居中。
            applyPositionParams();
            pushLayout();
        }
    }

    private void removeTrafficOverlay() {
        View old = container;
        if (old == null) return;
        container = null;
        row = null;
        lp = null;
        tvDown = null;
        tvUp = null;
        trafficColW = 0;
        if (detachedView == old) {
            detachedView = null;
            handler.removeCallbacks(reattachTask);
        }
        WindowManager w = hostWm != null ? hostWm : wm;
        if (w != null) {
            removeViewNow(w, old);
        }
    }

    /** 两个悬浮窗各自按自己的开关显隐；任一变化都在运行中的服务里即时生效 */
    private void syncVisibility() {
        if (prefs == null || !running) return;
        if (isWindowSuppressed()) {
            // 小米电视在回桌面/待机时会强停持有系统窗口的应用：受抑制期间只拆不挂
            if (container != null || specsContainer != null || hostWm != null) {
                detachAllOverlays();
            }
            return;
        }
        if (hostWm == null) return;
        int type;
        if (usingUiHost && hostWm != null) {
            type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL;
        } else if (usingAccessibility) {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        } else {
            type = applicationOverlayType();
        }
        if (prefs.enabled()) {
            if (container == null) addTrafficOverlay(type);
        } else {
            removeTrafficOverlay();
        }
        if (prefs.showSpecs()) {
            if (specsContainer == null) addSpecsOverlay(type);
        } else {
            removeSpecsOverlay();
        }
    }

    private void syncAllNow() {
        if (!running || prefs == null) return;
        syncVisibility();
        syncIfChanged();
        if (prefs.enabled()) {
            updateRates();
        } else if (sLiveUpRate != null || sLiveDownRate != null) {
            sLiveUpRate = null;
            sLiveDownRate = null;
            notifyLivePreview();
        }
        if (prefs.showSpecs()) {
            updateSpecs();
        } else if (sLiveSpecsData != null || sLiveSnapshot != null) {
            sLiveSpecsData = null;
            sLiveSnapshot = null;
            notifyLivePreview();
        }
    }

    private void applySpecsStyle() {
        int specSize = prefs.specsTextSizeSp();
        int color = prefs.specsColor();
        lastSpecsTextSize = specSize;
        lastSpecsColor = color;
        if (specsContainer == null || specRows == null) return;
        int maxWidth = Math.max(dp(120), screenWidth() - dp(48));
        for (int i = 0; i < specRows.length; i++) {
            TextView row = specRows[i];
            if (row == null) continue;
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, rowTextSizeSp(specSize, i));
            row.setTextColor(color);
            row.setShadowLayer(dp(3), 0f, dp(1), shadowFor(color));
            row.setGravity(Gravity.CENTER);
            row.setMaxWidth(maxWidth);
        }
        lastSpecsShowBg = prefs.showBackground();
        applyOverlayChrome(specsContainer.getVisibility() == View.VISIBLE);
        updateSpecsAlignment();
        if (lastSpecsData != null) renderSpecsRows(lastSpecsData, true);
    }

    /** 第一行主参数最大，码率行略收，编码参数行再收一点 */
    private static int rowTextSizeSp(int baseSizeSp, int rowIndex) {
        float scale = rowIndex == 0 ? 1f : (rowIndex == 1 ? 0.94f : 0.86f);
        return Math.max(8, Math.round(baseSizeSp * scale));
    }

    /** 画面信息窗各行的宽度不同，统一相对最宽行水平居中，不再随靠左/靠右位置切换对齐方向 */
    private void updateSpecsAlignment() {
        if (specsContainer == null) return;
        specsContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        if (specRows == null) return;
        for (TextView row : specRows) {
            if (row != null) row.setGravity(Gravity.CENTER);
        }
    }

    /** 三行分层绘制：分隔符和标签缩小降透明度，数值高亮；编码参数行略小 */
    private void renderSpecsRows(ScreenInfoSampler.SpecsData data, boolean force) {
        if (specRows == null || data == null) return;
        renderSpecRow(specRows[0], data.line1, 0, force);
        renderSpecRow(specRows[1], data.line2, 1, force);
        renderSpecRow(specRows[2], data.line3, 2, force);
    }

    private void renderSpecRow(TextView tv, ScreenInfoSampler.SpecLine line,
                               int rowIndex, boolean force) {
        if (tv == null) return;
        if (line == null || line.isEmpty()) {
            tv.setVisibility(View.GONE);
            if (tv.getText() != null && tv.getText().length() > 0) tv.setText("");
            return;
        }
        String plain = line.plain();
        tv.setVisibility(View.VISIBLE);
        if (!force && tv.getText() != null && plain.equals(tv.getText().toString())) return;
        tv.setText(buildSpecRow(line, rowIndex));
    }

    private CharSequence buildSpecRow(ScreenInfoSampler.SpecLine line, int rowIndex) {
        int baseSize = prefs.specsTextSizeSp();
        int baseColor = prefs.specsColor();
        float rowBaseSp = rowTextSizeSp(baseSize, rowIndex);
        float basePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, rowBaseSp,
                getResources().getDisplayMetrics());
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int n = line.tokens.size();
        for (int i = 0; i < n; i++) {
            ScreenInfoSampler.SpecToken token = line.tokens.get(i);
            if (i > 0) {
                int s = sb.length();
                sb.append("  ·  ");
                int e = sb.length();
                sb.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(basePx * 0.78f))),
                        s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(withAlpha(baseColor, 0.34f)),
                        s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (token.label != null && token.label.length() > 0) {
                int s = sb.length();
                sb.append(token.label).append(' ');
                int e = sb.length();
                sb.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(basePx * 0.78f))),
                        s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(withAlpha(baseColor, 0.62f)),
                        s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            int s = sb.length();
            sb.append(token.value);
            int e = sb.length();
            float scale = 1f;
            float alpha = 1f;
            if (token.tone == ScreenInfoSampler.TONE_SECONDARY) {
                scale = 0.90f;
                alpha = 0.72f;
            } else if (rowIndex == 2) {
                alpha = 0.88f;
            } else if (rowIndex == 1) {
                alpha = 0.96f;
            }
            if (scale < 0.999f) {
                sb.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(basePx * scale))),
                        s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (alpha < 0.999f) {
                sb.setSpan(new ForegroundColorSpan(withAlpha(baseColor, alpha)),
                        s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    /** 只改 alpha，保留 RGB；用于把标签、分隔符和次要数值压暗 */
    private static int withAlpha(int color, float alpha) {
        int a = Math.round(((color >>> 24) & 0xFF) * alpha);
        return (a << 24) | (color & 0x00FFFFFF);
    }

    private void applySpecsPosition() {
        if (specsContainer == null || specsLp == null) return;
        float xr = specsFreeXR >= 0f ? specsFreeXR : prefs.specsPosXRatio();
        float yr = specsFreeYR >= 0f ? specsFreeYR : prefs.specsPosYRatio();
        specsFreeXR = clamp01(xr);
        specsFreeYR = clamp01(yr);
        specsLp.gravity = Gravity.TOP | Gravity.START;
        specsLp.x = clampSpecsX(Math.round(specsFreeXR * screenWidth()));
        specsLp.y = clampSpecsY(Math.round(specsFreeYR * screenHeight()));
        updateSpecsAlignment();
    }

    /**
     * 默认排版：还原默认合并样式「流量在上、画面信息在下」的两窗排列。
     *
     * 以默认合并样式为基准：块宽取两窗最大宽度，两窗共用同一条水平中心线，
     * 整体固定在屏幕右下角；窗口宽度或内容变化时由 stackReflowTask 自动重排并保持居中。
     */
    private void arrangeSpecsSmart() {
        if (container == null || lp == null || specsContainer == null || specsLp == null) return;
        // 默认排版始终以右下角为基准，不受主窗当前所在角落或自由位置影响
        int corner = Prefs.CORNER_BR;
        if (!layoutStackedBlock(corner, true)) return;
        prefs.setCorner(corner);
        lastCorner = corner;
        prefs.setStackCorner(corner);
        handler.removeCallbacks(stackReflowTask);
    }

    /**
     * 把两个独立悬浮窗按默认合并容器的排版规则一次性摆好。
     * 返回 false 表示窗口还没量出宽高或屏幕尺寸无效。
     */
    private boolean layoutStackedBlock(int corner, boolean save) {
        if (container == null || lp == null || specsContainer == null || specsLp == null) return false;
        int mainW = container.getWidth();
        int mainH = container.getHeight();
        if (mainW <= 0 || mainH <= 0) {
            mainW = container.getMeasuredWidth();
            mainH = container.getMeasuredHeight();
        }
        boolean specVisible = specsContainer.getVisibility() == View.VISIBLE;
        int specW = specVisible ? specsContainer.getWidth() : 0;
        int specH = specVisible ? specsContainer.getHeight() : 0;
        if (specVisible && (specW <= 0 || specH <= 0)) {
            specW = specsContainer.getMeasuredWidth();
            specH = specsContainer.getMeasuredHeight();
        }
        if (mainW <= 0 || mainH <= 0 || (specVisible && (specW <= 0 || specH <= 0))) return false;

        int sw = screenWidth();
        int sh = screenHeight();
        if (sw <= 0 || sh <= 0) return false;

        // 默认合并容器：透明底时外层内边距 2dp，画面信息 topMargin 2dp。
        // 两个独立窗口各自已带 2dp 透明内边距，所以窗口顶边要重叠 2dp 才能还原同样的 2dp 文字间距；
        // 有背景时各自是圆角卡片，保留 2dp 窗口间距避免两张卡片叠在一起。
        int gap = specVisible ? (prefs.showBackground() ? dp(2) : -dp(2)) : 0;
        int blockW = Math.max(mainW, specW);
        int blockH = mainH + (specVisible ? gap + specH : 0);
        int blockLeft;
        int blockTop;
        switch (corner) {
            case Prefs.CORNER_TL:
                blockLeft = 0;
                blockTop = 0;
                break;
            case Prefs.CORNER_TR:
                blockLeft = sw - blockW;
                blockTop = 0;
                break;
            case Prefs.CORNER_BL:
                blockLeft = 0;
                blockTop = sh - blockH;
                break;
            case Prefs.CORNER_BR:
            default:
                blockLeft = sw - blockW;
                blockTop = sh - blockH;
                break;
        }
        blockLeft = Math.max(0, Math.min(blockLeft, Math.max(0, sw - blockW)));
        blockTop = Math.max(0, Math.min(blockTop, Math.max(0, sh - blockH)));

        // 两窗以共同块的中心线居中对齐，不再按左右角落贴同一边
        int blockCenter = blockLeft + blockW / 2;
        int mainX = blockCenter - mainW / 2;
        int mainY = blockTop;
        int specX = blockCenter - specW / 2;
        int specY = blockTop + mainH + gap;
        updateTrafficAlignment();

        int[] mainLoc = new int[2];
        container.getLocationOnScreen(mainLoc);
        int mainOriginX = mainLoc[0] - lp.x;
        int mainOriginY = mainLoc[1] - lp.y;
        int newMainX = mainX - mainOriginX;
        int newMainY = mainY - mainOriginY;
        boolean mainChanged = lp.gravity != (Gravity.TOP | Gravity.START)
                || lp.x != newMainX || lp.y != newMainY;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = newMainX;
        lp.y = newMainY;

        boolean specChanged = false;
        if (specVisible) {
            int[] specLoc = new int[2];
            specsContainer.getLocationOnScreen(specLoc);
            int specOriginX = specLoc[0] - specsLp.x;
            int specOriginY = specLoc[1] - specsLp.y;
            int newSpecX = specX - specOriginX;
            int newSpecY = specY - specOriginY;
            specChanged = specsLp.gravity != (Gravity.TOP | Gravity.START)
                    || specsLp.x != newSpecX || specsLp.y != newSpecY;
            specsLp.gravity = Gravity.TOP | Gravity.START;
            specsLp.x = newSpecX;
            specsLp.y = newSpecY;
            specsFreeXR = clamp01((float) specX / sw);
            specsFreeYR = clamp01((float) specY / sh);
            updateSpecsAlignment();
        }

        stackReflowing = true;
        try {
            if (mainChanged) pushLayout();
            if (specVisible && (specChanged || save)) {
                prefs.setSpecsPosition(specsFreeXR, specsFreeYR);
                pushSpecsLayout();
            }
        } finally {
            stackReflowing = false;
        }
        return true;
    }

    private int clampSpecsX(int x) {
        int w = specsContainer == null ? 0 : specsContainer.getWidth();
        int max = Math.max(0, screenWidth() - w);
        return Math.max(0, Math.min(x, max));
    }

    private int clampSpecsY(int y) {
        int h = specsContainer == null ? 0 : specsContainer.getHeight();
        int max = Math.max(0, screenHeight() - h);
        return Math.max(0, Math.min(y, max));
    }

    private void syncSpecsRatioFromLp() {
        if (specsLp == null) return;
        int w = screenWidth();
        int h = screenHeight();
        if (w <= 0 || h <= 0) return;
        specsFreeXR = clamp01((float) specsLp.x / w);
        specsFreeYR = clamp01((float) specsLp.y / h);
    }

    private void pushSpecsLayout() {
        WindowManager w = hostWm != null ? hostWm : wm;
        if (specsContainer == null || specsLp == null || w == null) return;
        try {
            w.updateViewLayout(specsContainer, specsLp);
        } catch (Throwable ignored) {
        }
    }

    private int specsWidthPx() {
        if (specsContainer == null) return 0;
        int w = specsContainer.getWidth();
        if (w <= 0) w = specsContainer.getMeasuredWidth();
        return w;
    }

    private int specsHeightPx() {
        if (specsContainer == null) return 0;
        int h = specsContainer.getHeight();
        if (h <= 0) h = specsContainer.getMeasuredHeight();
        return h;
    }

    /** 按步长微调画面信息悬浮窗，并把新位置按屏幕比例写回配置 */
    private void moveSpecsBy(int dx, int dy) {
        if (specsLp == null) return;
        clearStackMode();
        int w = specsWidthPx();
        int h = specsHeightPx();
        int sw = screenWidth();
        int sh = screenHeight();
        if (w <= 0 || h <= 0 || sw <= 0 || sh <= 0) return;
        specsLp.gravity = Gravity.TOP | Gravity.START;
        specsLp.x = Math.max(0, Math.min(specsLp.x + dx, Math.max(0, sw - w)));
        specsLp.y = Math.max(0, Math.min(specsLp.y + dy, Math.max(0, sh - h)));
        syncSpecsRatioFromLp();
        prefs.setSpecsPosition(specsFreeXR, specsFreeYR);
        updateSpecsAlignment();
        pushSpecsLayout();
    }

    /** 把画面信息悬浮窗移动到屏幕绝对坐标 (x, y)，自动夹回屏内并保存相对位置 */
    private void placeSpecsOnScreen(int x, int y) {
        if (specsContainer == null || specsLp == null) return;
        clearStackMode();
        int w = specsWidthPx();
        int h = specsHeightPx();
        int sw = screenWidth();
        int sh = screenHeight();
        if (w <= 0 || h <= 0 || sw <= 0 || sh <= 0) return;
        x = Math.max(0, Math.min(x, Math.max(0, sw - w)));
        y = Math.max(0, Math.min(y, Math.max(0, sh - h)));
        int[] loc = new int[2];
        specsContainer.getLocationOnScreen(loc);
        int originX = loc[0] - specsLp.x;
        int originY = loc[1] - specsLp.y;
        specsLp.gravity = Gravity.TOP | Gravity.START;
        specsLp.x = x - originX;
        specsLp.y = y - originY;
        specsFreeXR = clamp01((float) x / sw);
        specsFreeYR = clamp01((float) y / sh);
        prefs.setSpecsPosition(specsFreeXR, specsFreeYR);
        updateSpecsAlignment();
        pushSpecsLayout();
    }

    private void snapSpecsToCorner(int corner) {
        int w = specsWidthPx();
        int h = specsHeightPx();
        int sw = screenWidth();
        int sh = screenHeight();
        if (w <= 0 || h <= 0 || sw <= 0 || sh <= 0) return;
        int maxX = Math.max(0, sw - w);
        int maxY = Math.max(0, sh - h);
        int x;
        int y;
        switch (corner) {
            case Prefs.CORNER_TL:
                x = 0;
                y = 0;
                break;
            case Prefs.CORNER_TR:
                x = maxX;
                y = 0;
                break;
            case Prefs.CORNER_BL:
                x = 0;
                y = maxY;
                break;
            case Prefs.CORNER_BR:
            default:
                x = maxX;
                y = maxY;
                break;
        }
        placeSpecsOnScreen(x, y);
    }

    private void centerSpecsOnScreen() {
        int w = specsWidthPx();
        int h = specsHeightPx();
        int sw = screenWidth();
        int sh = screenHeight();
        if (w <= 0 || h <= 0 || sw <= 0 || sh <= 0) return;
        placeSpecsOnScreen((sw - w) / 2, (sh - h) / 2);
    }

    private boolean handleSpecsTouch(MotionEvent event) {
        if (specsContainer == null || specsLp == null) return false;
        if (prefs.locked()) return handleLockedTouch(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                specsDownRawX = event.getRawX();
                specsDownRawY = event.getRawY();
                specsDownX = specsLp.x;
                specsDownY = specsLp.y;
                specsDragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - specsDownRawX;
                float dy = event.getRawY() - specsDownRawY;
                if (!specsDragging && Math.hypot(dx, dy) > touchSlop) {
                    specsDragging = true;
                    clearStackMode();
                }
                if (specsDragging) {
                    specsLp.gravity = Gravity.TOP | Gravity.START;
                    specsLp.x = clampSpecsX(specsDownX + (int) dx);
                    specsLp.y = clampSpecsY(specsDownY + (int) dy);
                    syncSpecsRatioFromLp();
                    updateSpecsAlignment();
                    pushSpecsLayout();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (specsDragging) {
                    syncSpecsRatioFromLp();
                    prefs.setSpecsPosition(specsFreeXR, specsFreeYR);
                }
                specsDragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (specsDragging) {
                    syncSpecsRatioFromLp();
                    prefs.setSpecsPosition(specsFreeXR, specsFreeYR);
                }
                specsDragging = false;
                return true;
            default:
                return false;
        }
    }

    private TextView buildTextView() {
        TextView tv = new TextView(this);
        tv.setText("--");
        tv.setTypeface(Fonts.bold(this));
        tv.setIncludeFontPadding(false);
        tv.setSingleLine(true);
        return tv;
    }

    /** 根据配置计算窗口位置（不推送到 WindowManager） */
    private void applyPositionParams() {
        if (lp == null) return;
        int corner = prefs.corner();

        if (corner == Prefs.CORNER_FREE) {
            lp.gravity = Gravity.TOP | Gravity.START;
            float xr = freeXR >= 0f ? freeXR : prefs.posXRatio();
            float yr = freeYR >= 0f ? freeYR : prefs.posYRatio();
            if (xr >= 0f && yr >= 0f) {
                freeXR = xr;
                freeYR = yr;
                lp.x = clampX(Math.round(xr * screenWidth()));
                lp.y = clampY(Math.round(yr * screenHeight()));
            } else {
                // 没有比例记录就沿用当前坐标，绝不回落到某个角落
                lp.x = clampX(lp.x);
                lp.y = clampY(lp.y);
            }
            updateTrafficAlignment();
            return;
        }

        // 四角位置按当前屏幕尺寸和悬浮窗实际宽高计算，分辨率/方向变化后自动贴边。
        // lp.x/y 的原点可能被系统状态栏或挖孔安全区偏移，先量出该偏移再修正，
        // 这样不同电视 UI 布局下都能真正贴到屏幕四角。
        int w = container == null ? 0 : container.getWidth();
        int h = container == null ? 0 : container.getHeight();
        int maxX = Math.max(0, screenWidth() - w);
        int maxY = Math.max(0, screenHeight() - h);
        int originX = 0;
        int originY = 0;
        if (isLaidOutCompat(container)) {
            int[] loc = new int[2];
            container.getLocationOnScreen(loc);
            originX = loc[0] - lp.x;
            originY = loc[1] - lp.y;
        }
        int targetX;
        int targetY;
        switch (corner) {
            case Prefs.CORNER_TL:
                targetX = 0;
                targetY = 0;
                break;
            case Prefs.CORNER_BL:
                targetX = 0;
                targetY = maxY;
                break;
            case Prefs.CORNER_BR:
                targetX = maxX;
                targetY = maxY;
                break;
            case Prefs.CORNER_TR:
            default:
                targetX = maxX;
                targetY = 0;
                break;
        }
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = targetX - originX;
        lp.y = targetY - originY;
        updateTrafficAlignment();
    }

    /** 左边界 0，右边界 = 屏幕宽 - 窗口宽，这样能真正贴到屏幕最右侧 */
    private int clampX(int x) {
        int w = container == null ? 0 : container.getWidth();
        int max = Math.max(0, screenWidth() - w);
        return Math.max(0, Math.min(x, max));
    }

    private int clampY(int y) {
        int h = container == null ? 0 : container.getHeight();
        int max = Math.max(0, screenHeight() - h);
        return Math.max(0, Math.min(y, max));
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    /** 字号 / 颜色 / 背景，变化时才重建（仅流量悬浮窗） */
    private void applyStyleParams() {
        if (container == null) return;
        int size = prefs.textSizeSp();
        boolean showBg = prefs.showBackground();
        boolean sizeChanged = size != lastTextSize;

        tvDown.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        tvUp.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        lastTextSize = size;
        if (sizeChanged) trafficColW = 0;

        tvDown.setVisibility(prefs.showDown() ? View.VISIBLE : View.GONE);
        tvUp.setVisibility(prefs.showUp() ? View.VISIBLE : View.GONE);

        int colorDown = prefs.colorDown();
        int colorUp = prefs.colorUp();
        tvDown.setTextColor(colorDown);
        tvUp.setTextColor(colorUp);
        tvDown.setShadowLayer(dp(3), 0f, dp(1), shadowFor(colorDown));
        tvUp.setShadowLayer(dp(3), 0f, dp(1), shadowFor(colorUp));
        lastColorDown = colorDown;
        lastColorUp = colorUp;

        lockWidth();

        // 无背景时把内边距收到最小，否则文字永远离屏幕边差 10dp，
        // 看起来就像「挪不到边缘」；有背景时才留出描边需要的空间
        if (showBg) {
            container.setPadding(dp(10), dp(6), dp(10), dp(6));
        } else {
            container.setPadding(dp(2), dp(2), dp(2), dp(2));
        }

        if (showBg) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(0x8C000000);
            g.setCornerRadius(dp(8));
            Compat.setBg(container, g);
        } else {
            Compat.setBg(container, null);
        }
        lastShowBg = showBg;
    }

    /** 画面信息悬浮窗的卡片外观；流量悬浮窗保持旧版内边距与圆角 */
    private void applyOverlayChrome(boolean specVisible) {
        if (prefs == null) return;
        if (specVisible && specsContainer != null) {
            styleOverlayChrome(specsContainer, prefs.showBackground());
        }
    }

    private void styleOverlayChrome(View v, boolean showBg) {
        if (v == null) return;
        if (!showBg) {
            Compat.setBg(v, null);
            v.setPadding(dp(2), dp(2), dp(2), dp(2));
            return;
        }
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD_FILL);
        g.setCornerRadius(dp(CARD_RADIUS_DP));
        g.setStroke(Math.max(1, dp(1)), CARD_STROKE);
        // 旧系统 setBackgroundDrawable 可能按背景 padding 重算内边距，先换背景再显式设 padding
        Compat.setBg(v, g);
        v.setPadding(dp(CARD_PAD_H_DP), dp(CARD_PAD_V_DP),
                dp(CARD_PAD_H_DP), dp(CARD_PAD_V_DP));
    }

    /** 深色文字配浅色阴影，浅色文字配深色阴影，任何背景都看得清 */
    private int shadowFor(int color) {
        int r = (color >> 16) & 0xFF;
        int g = (color >> 8) & 0xFF;
        int b = color & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        return lum < 0.35 ? 0xE6FFFFFF : 0xE6000000;
    }

    /**
     * 流量两列使用紧凑固定宽列：列宽取本次运行中已出现的最宽读数，只扩不缩；
     * 同一字号下读数跳动时列宽保持不变，又不会像按 999.9GB/s 预留那样留下大片空白。
     */
    private void lockWidth() {
        if (tvDown == null || tvUp == null) return;
        int w = trafficColW;
        if (tvUp.getVisibility() == View.VISIBLE) {
            w = Math.max(w, measureTrafficWidth(tvUp));
        }
        if (tvDown.getVisibility() == View.VISIBLE) {
            w = Math.max(w, measureTrafficWidth(tvDown));
        }
        if (w <= 0) w = dp(24);
        trafficColW = w;
        LinearLayout.LayoutParams p1 = (LinearLayout.LayoutParams) tvUp.getLayoutParams();
        if (p1 != null && p1.width != w) {
            p1.width = w;
            tvUp.setLayoutParams(p1);
        }
        LinearLayout.LayoutParams p2 = (LinearLayout.LayoutParams) tvDown.getLayoutParams();
        if (p2 != null && p2.width != w) {
            p2.width = w;
            tvDown.setLayoutParams(p2);
        }
        updateTrafficAlignment();
    }

    private int measureTrafficWidth(TextView tv) {
        CharSequence text = tv.getText();
        if (text == null || text.length() == 0) return 0;
        float width = android.text.Layout.getDesiredWidth(text, tv.getPaint());
        return (int) Math.ceil(width) + dp(1);
    }

    /** 流量两列各自在固定列宽内水平居中，与画面信息窗的居中对齐保持一致 */
    private void updateTrafficAlignment() {
        if (prefs == null || container == null || row == null || tvUp == null || tvDown == null) return;
        tvUp.setGravity(Gravity.CENTER);
        tvDown.setGravity(Gravity.CENTER);
        row.setGravity(Gravity.CENTER_VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);
    }

    private void pushLayout() {
        WindowManager w = hostWm != null ? hostWm : wm;
        if (container == null || lp == null || w == null) return;
        try {
            w.updateViewLayout(container, lp);
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 拖动

    /** 锁定后仍吃掉触摸，拖动超过阈值时提示先解锁，避免手指穿透点到下层应用 */
    private boolean handleLockedTouch(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lockedDownRawX = event.getRawX();
                lockedDownRawY = event.getRawY();
                lockedTouchHintShown = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!lockedTouchHintShown && Math.hypot(
                        event.getRawX() - lockedDownRawX,
                        event.getRawY() - lockedDownRawY) > touchSlop) {
                    lockedTouchHintShown = true;
                    toastPositionLocked();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                lockedTouchHintShown = false;
                return true;
            default:
                return false;
        }
    }

    private void toastPositionLocked() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastLockToastAt < 900L) return;
        lastLockToastAt = now;
        Toast.makeText(getApplicationContext(), R.string.toast_position_locked,
                Toast.LENGTH_SHORT).show();
    }

    private boolean handleTouch(MotionEvent event) {
        if (container == null || lp == null) return false;
        if (prefs.locked()) return handleLockedTouch(event);

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                downX = lp.x;
                downY = lp.y;
                dragging = false;
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                if (!dragging && Math.hypot(dx, dy) > touchSlop) {
                    dragging = true;
                    clearStackMode();
                    // 第一次真正拖动才切到自由模式，并以当前手指为新基准，
                    // 避免四角 gravity 换算成绝对坐标时画面跳一下
                    ensureFreePosition();
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    downX = lp.x;
                    downY = lp.y;
                    dx = 0f;
                    dy = 0f;
                }
                if (dragging) {
                    lp.x = clampX(downX + (int) dx);
                    lp.y = clampY(downY + (int) dy);
                    // 只更新内存比例，逐帧写盘会卡
                    syncFreeRatioFromLp();
                    pushLayout();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
                // 轻点不做任何事：位置只由设置页的四角按钮和方向微调决定
                if (dragging) saveFreePosition();
                dragging = false;
                return true;

            case MotionEvent.ACTION_CANCEL:
                if (dragging) saveFreePosition();
                dragging = false;
                return true;

            default:
                return false;
        }
    }

    // ---------------------------------------------------------------- 位置计算

    /** 从四角模式切到自由模式：把当前实际屏幕坐标取出来继续用 */
    private void ensureFreePosition() {
        if (container == null || lp == null) return;

        if (prefs.corner() == Prefs.CORNER_FREE) {
            // 已是自由模式：内存里没比例就从配置补，再没有就用当前真实坐标兜底，
            // 否则会沿着某个残留的 gravity 跳到屏幕角落
            if (freeXR < 0f || freeYR < 0f) {
                freeXR = prefs.posXRatio();
                freeYR = prefs.posYRatio();
            }
            if (freeXR < 0f || freeYR < 0f) {
                captureCurrentLocation();
            }
            return;
        }

        captureCurrentLocation();
        prefs.setFreePosition(freeXR, freeYR);
        lastCorner = Prefs.CORNER_FREE;
    }

    /** 把窗口此刻在屏幕上的绝对位置取出来，转成 TOP|START 坐标并记录比例 */
    private void captureCurrentLocation() {
        int[] loc = new int[2];
        container.getLocationOnScreen(loc);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = clampX(loc[0]);
        lp.y = clampY(loc[1]);
        syncFreeRatioFromLp();
    }

    private void moveBy(int dx, int dy) {
        if (container == null || lp == null || prefs.locked()) return;
        clearStackMode();
        ensureFreePosition();
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = clampX(lp.x + dx);
        lp.y = clampY(lp.y + dy);
        syncFreeRatioFromLp();
        pushLayout();
        prefs.setFreePosition(freeXR, freeYR);
        lastCorner = Prefs.CORNER_FREE;
    }

    private void centerOnScreen() {
        if (container == null || lp == null || prefs.locked()) return;
        clearStackMode();
        int w = container.getWidth();
        int h = container.getHeight();
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = Math.max(0, (screenWidth() - w) / 2);
        lp.y = Math.max(0, (screenHeight() - h) / 2);
        syncFreeRatioFromLp();
        prefs.setFreePosition(freeXR, freeYR);
        lastCorner = Prefs.CORNER_FREE;
        pushLayout();
    }

    /** 用当前 lp 的像素坐标换算比例，只写内存 */
    private void syncFreeRatioFromLp() {
        if (lp == null) return;
        int w = screenWidth();
        int h = screenHeight();
        if (w <= 0 || h <= 0) return;
        freeXR = clamp01((float) lp.x / w);
        freeYR = clamp01((float) lp.y / h);
    }

    private void saveFreePosition() {
        if (lp == null) return;
        syncFreeRatioFromLp();
        if (freeXR < 0f || freeYR < 0f) return;
        prefs.setFreePosition(freeXR, freeYR);
        lastCorner = Prefs.CORNER_FREE;
    }

    private void forceRefresh() {
        if (prefs == null) return;
        boolean stacked = prefs.stackCorner() >= 0 && container != null && lp != null
                && specsContainer != null && specsLp != null;
        if (prefs.enabled() && container != null && lp != null) {
            if (!stacked) {
                applyPositionParams();
                pushLayout();
            }
            applyStyleParams();
        }
        if (specsContainer != null && specsLp != null) {
            applySpecsStyle();
            if (!stacked) {
                applySpecsPosition();
                pushSpecsLayout();
            }
        }
        if (prefs.showSpecs()) updateSpecs();
        if (stacked) scheduleStackReflow();
    }

    /** 主界面改完配置后同步（每秒顺带检查一次）；两个悬浮窗各自检查，互不依赖 */
    private void syncIfChanged() {
        if (prefs == null) return;
        boolean stacked = prefs.stackCorner() >= 0 && container != null && lp != null
                && specsContainer != null && specsLp != null;

        if (prefs.enabled() && container != null && lp != null) {
            if (prefs.corner() != lastCorner) {
                lastCorner = prefs.corner();
                if (prefs.corner() == Prefs.CORNER_FREE) {
                    freeXR = prefs.posXRatio();
                    freeYR = prefs.posYRatio();
                }
                if (!stacked) {
                    applyPositionParams();
                    pushLayout();
                }
            }
            if (prefs.textSizeSp() != lastTextSize
                    || prefs.showBackground() != lastShowBg
                    || prefs.colorDown() != lastColorDown
                    || prefs.colorUp() != lastColorUp) {
                applyStyleParams();
                if (stacked) scheduleStackReflow();
                else pushLayout();
            }
        }

        if (prefs.showSpecs() && specsContainer != null) {
            if (prefs.specsTextSizeSp() != lastSpecsTextSize
                    || prefs.specsColor() != lastSpecsColor
                    || prefs.showBackground() != lastSpecsShowBg) {
                applySpecsStyle();
                if (stacked) {
                    scheduleStackReflow();
                } else {
                    applySpecsPosition();
                    pushSpecsLayout();
                }
            }
        }
    }

    private void updateRates() {
        if (container == null) return;
        long[] r = sampler.sample();
        lastRxRate = r[0];
        String down = Fmt.speedForOverlay(r[0]);
        String up = Fmt.speedForOverlay(r[1]);
        sLiveDownRate = down;
        sLiveUpRate = up;
        tvDown.setText(buildTrafficText("↓", down, prefs.colorDown()));
        tvUp.setText(buildTrafficText("↑", up, prefs.colorUp()));
        lockWidth();
        notifyLivePreview();
    }

    /** 箭头略小并降低透明度，数值保持主色主字号，弱化方向符号的抢眼程度 */
    private CharSequence buildTrafficText(String arrow, String value, int color) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(arrow);
        int end = sb.length();
        float basePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                prefs.textSizeSp(), getResources().getDisplayMetrics());
        sb.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(basePx * 0.82f))), 0, end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(withAlpha(color, 0.62f)), 0, end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append(' ').append(value);
        return sb;
    }

    /** 刷新独立画面信息悬浮窗；关闭显示或未挂窗时直接跳过，不做任何采集 */
    private void updateSpecs() {
        if (!prefs.showSpecs()) {
            if (sLiveSpecsData != null || sLiveSnapshot != null) {
                sLiveSpecsData = null;
                sLiveSnapshot = null;
                notifyLivePreview();
            }
            return;
        }
        if (specsContainer == null || specRows == null || specsSampler == null) return;
        ScreenInfoSampler.SpecsData data;
        try {
            data = specsSampler.sampleData(lastRxRate);
        } catch (Throwable t) {
            data = null;
        }
        if (data == null) data = new ScreenInfoSampler.SpecsData();
        sLiveSnapshot = specsSampler.lastSnapshot();
        sLiveSpecsData = data;
        notifyLivePreview();
        boolean hideEmpty = prefs.specsHideEmpty();
        if (data.isEmpty()) {
            if (hideEmpty) {
                boolean visibilityChanged = specsContainer.getVisibility() != View.GONE;
                if (visibilityChanged) specsContainer.setVisibility(View.GONE);
                if (specRows[0] != null && specRows[0].getText().length() > 0) {
                    for (TextView row : specRows) {
                        if (row == null) continue;
                        row.setText("");
                        row.setVisibility(View.GONE);
                    }
                }
                lastSpecsData = null;
                lastSpecsKey = "";
                if (visibilityChanged) scheduleStackReflow();
                return;
            }
            boolean visibilityChanged = specsContainer.getVisibility() != View.VISIBLE;
            if (visibilityChanged) {
                specsContainer.setVisibility(View.VISIBLE);
                scheduleStackReflow();
            }
            lastSpecsData = null;
            lastSpecsKey = "";
            TextView first = specRows[0];
            if (first != null) {
                first.setVisibility(View.VISIBLE);
                String ph = getString(R.string.specs_placeholder);
                if (first.getText() == null || !ph.equals(first.getText().toString())) {
                    first.setText(ph);
                }
            }
            for (int i = 1; i < specRows.length; i++) {
                TextView row = specRows[i];
                if (row == null) continue;
                row.setVisibility(View.GONE);
                if (row.getText() != null && row.getText().length() > 0) row.setText("");
            }
            return;
        }
        if (specsContainer.getVisibility() != View.VISIBLE) {
            specsContainer.setVisibility(View.VISIBLE);
            scheduleStackReflow();
        }
        String key = data.plain();
        if (lastSpecsData != null && key.equals(lastSpecsKey)) return;
        lastSpecsKey = key;
        lastSpecsData = data;
        renderSpecsRows(data, false);
    }

    // ---------------------------------------------------------------- 前台通知

    private void startAsForeground() {
        // 渠道只在 8.0+ 需要。除了内部判版本，这里也挡一道，
        // 让 4.x/5.x 上根本不加载 NotiCompat（Dalvik 对引用缺失类的类很敏感）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotiCompat.ensure(this, CHANNEL_ID, getString(R.string.noti_channel));
        }

        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                        ? PendingIntent.FLAG_IMMUTABLE : 0);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.noti_text))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(pi)
                .setOngoing(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            b.setPriority(Notification.PRIORITY_MIN);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            b.setShowWhen(false);   // API 17+
        }

        try {
            // Notification.Builder#build 是 API 16 才有的，4.0/4.1 只能走 getNotification
            Notification n = Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN
                    ? b.build() : b.getNotification();
            startForeground(NOTI_ID, n);
        } catch (Throwable ignored) {
            // 极少数 ROM 对通知有限制；服务若是被 startForegroundService 拉起的，
            // 没有成功 startForeground 会被系统判为超时并崩溃，干脆自己停掉，靠重试逻辑再拉
            stopSelf();
        }
    }

    /** View.isLaidOut 是 API 19 才有的，Android 4.0~4.3 用宽高判断。 */
    private static boolean isLaidOutCompat(View v) {
        if (v == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            return Api19.isLaidOut(v);
        }
        return v.getWidth() > 0 && v.getHeight() > 0;
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.KITKAT)
    private static final class Api19 {
        static boolean isLaidOut(View v) {
            return v.isLaidOut();
        }
    }
}
