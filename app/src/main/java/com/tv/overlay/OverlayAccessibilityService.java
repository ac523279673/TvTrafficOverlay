package com.tv.overlay;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import java.util.List;

/**
 * 无障碍悬浮窗宿主。
 *
 * 小米电视（澎湃OS / MIUI TV）的 MitvWindowManager 在应用退出前台或待机时会检查系统窗口，
 * 只要应用仍持有悬浮窗（实测包括 TYPE_ACCESSIBILITY_OVERLAY，logcat 里会出现
 * "has system window, so kill it"），就强停整个应用并把无障碍服务从启用列表里删掉。
 *
 * 因为真正的触发点是「本应用自己的设置页/排行页离开前台」和「待机息屏」，
 * 这些时机先同步摘掉悬浮窗、避开系统检查，稍后再挂回；从其它应用回桌面不受影响。
 *
 * v1.10 起只保留悬浮窗宿主、保活触发和「飞牛TV 播放页是否在前台」的窗口状态判断；
 * 不读取任何窗口文字内容，不发送按键，也不依赖无障碍自动化。
 */
public class OverlayAccessibilityService extends AccessibilityService {

    private static volatile OverlayAccessibilityService sInstance;
    /** 飞牛TV 播放页是否在前台（仅窗口状态事件，不读取界面内容） */
    private static volatile boolean sFntvPlayerForeground = false;

    private String homePackage;

    /** 当前已由系统绑定的服务实例；未开启或尚未连接时为 null */
    public static OverlayAccessibilityService get() {
        return sInstance;
    }

    static boolean isFntvPlayerForeground() {
        return sFntvPlayerForeground;
    }

    private static void setFntvPlayerForeground(boolean fg) {
        if (sFntvPlayerForeground == fg) return;
        sFntvPlayerForeground = fg;
        RootCaptureProbe.setTargetForeground(fg);
        try {
            OverlayService.requestSpecsRefresh();
        } catch (Throwable ignored) {
        }
    }

    /** Android 6.0（API 23）起才提供无障碍悬浮窗与小米电视 / 澎湃 OS 保活 */
    public static boolean supportsAccessibilityOverlay() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
    }

    /**
     * 用户是否已在系统设置里开启本无障碍服务。
     * 直接读 Secure 设置，不依赖 AccessibilityManager 的列表缓存（部分电视 ROM 刷新不及时）。
     */
    public static boolean isEnabled(Context ctx) {
        if (ctx == null || !supportsAccessibilityOverlay()) return false;
        try {
            if (Settings.Secure.getInt(ctx.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                return false;
            }
            String list = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(list)) return false;
            ComponentName me = new ComponentName(ctx.getPackageName(),
                    OverlayAccessibilityService.class.getName());
            String full = me.flattenToString();
            String shortName = me.flattenToShortString();
            for (String item : list.split(":")) {
                if (full.equalsIgnoreCase(item) || shortName.equalsIgnoreCase(item)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static final String TAG = "TVOverlay";
    /** 无障碍启用列表的守护：去抖、最小间隔、重绑节流（参考 Aerial GuardSetup 的节奏） */
    private static final long GUARD_DEBOUNCE_MS = 1200L;
    private static final long GUARD_MIN_INTERVAL_MS = 2500L;
    private static final long GUARD_REBIND_INTERVAL_MS = 30000L;
    private static final long GUARD_REBIND_DELAY_MS = 1500L;
    private static final Object sGuardLock = new Object();
    private static final Handler sGuardHandler = new Handler(Looper.getMainLooper());
    private static ContentObserver sListObserver;
    private static Context sGuardApp;
    private static long sLastGuardAt = 0L;
    private static long sLastRebindAt = 0L;
    private static long sIntentionalRebindUntil = 0L;
    private static boolean sRebindInFlight = false;

    private static final Runnable sGuardCheckTask = new Runnable() {
        @Override
        public void run() {
            Context app;
            synchronized (sGuardLock) {
                app = sGuardApp;
            }
            if (app != null) guardNow(app);
        }
    };

    /**
     * 注册安全设置监听（Aerial GuardSetup.watchEnabledList 同款）：系统/固件把本无障碍服务
     * 从 enabled_accessibility_services 移除，或把 accessibility_enabled 置 0 时，立刻补回。
     */
    static void watchEnabledList(Context ctx) {
        if (ctx == null || !supportsAccessibilityOverlay()) return;
        final Context app = ctx.getApplicationContext();
        synchronized (sGuardLock) {
            if (sListObserver != null) return;
            try {
                ContentObserver observer = new ContentObserver(sGuardHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        scheduleGuardCheck(app);
                    }
                };
                ContentResolver cr = app.getContentResolver();
                cr.registerContentObserver(Settings.Secure.getUriFor(
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer);
                cr.registerContentObserver(Settings.Secure.getUriFor(
                        Settings.Secure.ACCESSIBILITY_ENABLED), false, observer);
                sListObserver = observer;
                sGuardApp = app;
            } catch (Throwable t) {
                Log.w(TAG, "a11y guard: watch failed", t);
            }
        }
    }

    private static void scheduleGuardCheck(Context app) {
        sGuardHandler.removeCallbacks(sGuardCheckTask);
        long delay = GUARD_DEBOUNCE_MS;
        long until = sIntentionalRebindUntil - SystemClock.uptimeMillis();
        if (until > delay) delay = until + 250L;
        sGuardHandler.postDelayed(sGuardCheckTask, Math.max(delay, 200L));
    }

    /**
     * 异步检查一次守护状态：需要时补回启用列表；列表还在但服务没连上则强制重绑。
     * 仅在「悬浮窗开关仍开着」且「此前用户确实开启过无障碍」时执行。
     */
    static void guardNow(Context ctx) {
        if (ctx == null || !supportsAccessibilityOverlay()) return;
        final Context app = ctx.getApplicationContext();
        watchEnabledList(app);
        Prefs prefs = new Prefs(app);
        if (!prefs.anyOverlayEnabled() || !prefs.accessibilityUsed()) return;
        if (!hasWriteSecureSettings(app)) return;
        long now = SystemClock.elapsedRealtime();
        synchronized (sGuardLock) {
            if (now - sLastGuardAt < GUARD_MIN_INTERVAL_MS) return;
            sLastGuardAt = now;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    guardOnce(app);
                } catch (Throwable t) {
                    Log.w(TAG, "a11y guard: check failed", t);
                }
            }
        }, "a11y-guard").start();
    }

    /** 同步适配器本身就在后台线程，直接执行守护检查 */
    static void guardOnBackground(Context ctx) {
        if (ctx == null || !supportsAccessibilityOverlay()) return;
        Context app = ctx.getApplicationContext();
        watchEnabledList(app);
        Prefs prefs = new Prefs(app);
        if (!prefs.anyOverlayEnabled() || !prefs.accessibilityUsed()) return;
        if (!hasWriteSecureSettings(app)) return;
        try {
            guardOnce(app);
        } catch (Throwable t) {
            Log.w(TAG, "a11y guard: background check failed", t);
        }
    }

    private static void guardOnce(Context app) {
        if (ensureEnabledFromSecureSettings(app)) return;
        rebindIfStalled(app);
    }

    /**
     * Aerial 式保活（仅当用户通过 adb 授予了 WRITE_SECURE_SETTINGS 时可用）：
     * 小米/澎湃OS 强停应用时会把本无障碍服务从系统启用列表里删掉。守护被唤醒后调用这里，
     * 把本服务重新写回 enabled_accessibility_services 并打开总开关，系统随即重新绑定本服务。
     *
     * 只在「悬浮窗仍为开启状态」且「此前确实由用户开启过无障碍」时执行，与 Aerial 的 Home Guard
     * 保活一致：只要应用内的悬浮窗开关还开着，系统把无障碍删掉就补回去；要停止请在本应用里关闭悬浮窗。
     * 必须在后台线程调用（内部有短暂 sleep 等系统设置落盘）。
     */
    static boolean ensureEnabledFromSecureSettings(Context ctx) {
        if (ctx == null || !supportsAccessibilityOverlay()) return false;
        try {
            Prefs prefs = new Prefs(ctx);
            if (!prefs.anyOverlayEnabled() || !prefs.accessibilityUsed()) return false;
            if (isEnabled(ctx)) return false;
            if (!hasWriteSecureSettings(ctx)) return false;
            ContentResolver cr = ctx.getContentResolver();
            // 刚被系统改写后立刻读可能拿到旧值，稍等一下
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ignored) {
            }
            String list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            ComponentName me = new ComponentName(ctx.getPackageName(),
                    OverlayAccessibilityService.class.getName());
            String full = me.flattenToString();
            String shortName = me.flattenToShortString();
            boolean present = false;
            if (!TextUtils.isEmpty(list)) {
                for (String item : list.split(":")) {
                    if (full.equalsIgnoreCase(item) || shortName.equalsIgnoreCase(item)) {
                        present = true;
                        break;
                    }
                }
            }
            if (!present) {
                String next = TextUtils.isEmpty(list) ? full : (list + ":" + full);
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next);
            }
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ignored) {
            }
            if (!isEnabled(ctx)) {
                Log.w(TAG, "a11y guard: write-back did not stick");
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Aerial 的 rebindIfStalled：有些电视被杀后系统设置里仍保留本无障碍服务，但不再重新绑定。
     * 此时用 WRITE_SECURE_SETTINGS 把本服务从启用列表摘下，等 1.5 秒再写回，逼系统重新绑定。
     * 两次写入太近会被系统合并成一次、看起来没有变化，所以这里与 Aerial 一样分两次写。
     * 30 秒最多一次，且只在「已开启、此前开过无障碍、当前确实没有绑定」时执行。
     */
    static boolean rebindIfStalled(final Context ctx) {
        if (ctx == null || !supportsAccessibilityOverlay()) return false;
        final Context app = ctx.getApplicationContext();
        try {
            Prefs prefs = new Prefs(app);
            if (!prefs.anyOverlayEnabled() || !prefs.accessibilityUsed()) return false;
            if (sInstance != null || !isEnabled(app)) return false;
            if (!hasWriteSecureSettings(app)) return false;
            long now = SystemClock.elapsedRealtime();
            synchronized (sGuardLock) {
                if (sRebindInFlight) return false;
                if (now - sLastRebindAt < GUARD_REBIND_INTERVAL_MS) return false;
                sLastRebindAt = now;
                sRebindInFlight = true;
                sIntentionalRebindUntil = SystemClock.uptimeMillis()
                        + GUARD_REBIND_DELAY_MS + 2000L;
            }
            final ContentResolver cr = app.getContentResolver();
            final ComponentName me = new ComponentName(app.getPackageName(),
                    OverlayAccessibilityService.class.getName());
            final String full = me.flattenToString();
            final String shortName = me.flattenToShortString();
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    othersWithout(Settings.Secure.getString(cr,
                            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), full, shortName));
            sGuardHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        String nowList = Settings.Secure.getString(cr,
                                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                        String rest = othersWithout(nowList, full, shortName);
                        String next = TextUtils.isEmpty(rest) ? full : (rest + ":" + full);
                        Settings.Secure.putString(cr,
                                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next);
                        Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                    } catch (Throwable t) {
                        Log.w(TAG, "a11y guard: rebind restore failed", t);
                    } finally {
                        synchronized (sGuardLock) {
                            sRebindInFlight = false;
                            sIntentionalRebindUntil = 0L;
                        }
                    }
                }
            }, GUARD_REBIND_DELAY_MS);
            return true;
        } catch (Throwable t) {
            synchronized (sGuardLock) {
                sRebindInFlight = false;
                sIntentionalRebindUntil = 0L;
            }
            return false;
        }
    }

    /** 保留其它应用的无障碍服务，只排除本服务 */
    private static String othersWithout(String list, String full, String shortName) {
        StringBuilder rest = new StringBuilder();
        if (!TextUtils.isEmpty(list)) {
            for (String item : list.split(":")) {
                if (item.isEmpty() || full.equalsIgnoreCase(item) || shortName.equalsIgnoreCase(item)) {
                    continue;
                }
                if (rest.length() > 0) rest.append(':');
                rest.append(item);
            }
        }
        return rest.toString();
    }

    private static boolean hasWriteSecureSettings(Context ctx) {
        try {
            int granted;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                granted = ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS");
            } else {
                granted = ctx.checkPermission("android.permission.WRITE_SECURE_SETTINGS",
                        android.os.Process.myPid(), android.os.Process.myUid());
            }
            return granted == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 供 OverlayService 把悬浮窗挂到无障碍窗口层用的 WindowManager */
    public WindowManager overlayWindowManager() {
        return (WindowManager) getSystemService(Context.WINDOW_SERVICE);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!supportsAccessibilityOverlay()) return;
        // 服务被系统绑定/进程因无障碍被拉起时，第一时间挂上启用列表监听
        watchEnabledList(this);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        if (!supportsAccessibilityOverlay()) return;
        sInstance = this;
        synchronized (sGuardLock) {
            sRebindInFlight = false;
            sIntentionalRebindUntil = 0L;
        }
        watchEnabledList(this);
        try {
            new Prefs(this).setAccessibilityUsed(true);
        } catch (Throwable ignored) {
        }
        resolveHomePackage();
        configureServiceInfo();
        RevivalSetup.ensureSync(this);
        OverlayService.onAccessibilityConnected();
        // 开机时系统可能早于 BOOT_COMPLETED 绑定无障碍服务：这里也兜底拉一次
        OverlayService.reviveIfNeeded(this);
    }

    private void resolveHomePackage() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = getPackageManager()
                    .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) {
                homePackage = ri.activityInfo.packageName;
            }
        } catch (Throwable ignored) {
        }
    }

    private void configureServiceInfo() {
        try {
            // getServiceInfo 是 API 16 才有的；4.0/4.1 上不启用无障碍保活
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                AccessibilityServiceInfo info = getServiceInfo();
                if (info == null) return;
                info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
                info.notificationTimeout = 300;
                info.flags = 0;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!supportsAccessibilityOverlay() || event == null) return;
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        // 兜底拉起：悬浮窗该显示却没在跑时（比如开机广播被 ROM 拦了、进程被清掉），
        // 窗口一变就试着重启悬浮窗服务。
        OverlayService.reviveIfNeeded(this);
        CharSequence pcs = event.getPackageName();
        if (pcs == null) return;
        String pkg = pcs.toString();
        if (pkg.length() == 0 || "com.android.systemui".equals(pkg)) return;
        CharSequence clsCs = event.getClassName();
        String cls = clsCs == null ? "" : clsCs.toString();

        if (RootCaptureProbe.FNTV_PACKAGE.equals(pkg)) {
            if (cls.contains("PlayerActivity")) {
                setFntvPlayerForeground(true);
            } else if (cls.contains("Activity")) {
                // 离开播放页进入飞牛TV其它 Activity（首页/详情/搜索等）
                setFntvPlayerForeground(false);
            }
            // 其它弹窗/过渡窗口不改变播放页判定
            return;
        }
        if (pkg.equals(getPackageName()) || (homePackage != null && pkg.equals(homePackage))) {
            setFntvPlayerForeground(false);
            return;
        }
        // 切到其它 App：离开飞牛TV 播放页
        setFntvPlayerForeground(false);
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (!supportsAccessibilityOverlay()) return super.onUnbind(intent);
        if (sInstance == this) sInstance = null;
        setFntvPlayerForeground(false);
        // 注意：不在这里清掉 accessibilityUsed。小米/澎湃OS 强停应用时可能先把无障碍移出启用列表
        // 再杀进程，若此时清标记，同步保活就无法把无障碍补回去了（与 Aerial 的 Home Guard 行为一致）。
        // 只要应用内的「悬浮窗」开关还开着，保活就有权把之前开过的无障碍补回来。
        OverlayService.onAccessibilityDisconnected();
        // 系统/固件解绑后延迟检查：若只是服务卡住但设置还在，按 Aerial 的方式重绑；
        // 若设置也被删掉，则由内容监听/同步/通知监听在进程存活时补回。
        watchEnabledList(this);
        scheduleGuardCheck(getApplicationContext());
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) sInstance = null;
        setFntvPlayerForeground(false);
        super.onDestroy();
    }
}