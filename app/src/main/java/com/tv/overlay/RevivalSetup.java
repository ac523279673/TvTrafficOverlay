package com.tv.overlay;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.os.Build;
import android.os.UserManager;
import android.provider.Settings;

/**
 * 参考 Aerial（pengchujin/aerial-tv）的保活方式，给悬浮窗多留两条「系统来叫醒我」的通道：
 *
 * 1) 通知监听服务（OverlayNotificationListenerService）：
 *    小米/澎湃OS 待机时会强停第三方应用，系统同时会把应用的无障碍服务从启用列表里永久移除；
 *    但通知监听授权会保留，进程死后系统还会重新绑定监听服务，于是借这个绑定时机把悬浮窗服务拉回来。
 *    本应用不读取、不处理任何通知内容。
 *
 * 2) 同步适配器（OverlaySyncService + OverlayAccountService）：
 *    部分 Android 9 低内存电视会禁止所有通知监听；系统同步框架在任意设置写入后约 30 秒会跑一次本地同步，
 *    而「系统把本应用的无障碍服务移出启用列表」本身就是一次设置写入；同步任务属于系统，应用被强停后仍会触发。
 *    同步线程里尝试恢复无障碍服务并拉起悬浮窗服务，不真正上传或下载任何数据。
 *
 * 如果用户通过 adb 授予了 WRITE_SECURE_SETTINGS，同步保活还能把被系统删掉的无障碍服务重新写回启用列表。
 */
final class RevivalSetup {

    static final String NOTIFY_SERVICE_CLASS = "com.tv.overlay.OverlayNotificationListenerService";
    static final String ACCOUNT_TYPE = "com.tv.overlay";
    static final String ACCOUNT_NAME = "TV Overlay";
    static final String LEGACY_ACCOUNT_NAME = "TvTrafficOverlay";
    static final String SYNC_AUTHORITY = "settings";

    private RevivalSetup() {
    }

    /** Android 7.0+ 有直接启动（未解锁）阶段，此时不能读取凭据加密存储里的 SharedPreferences */
    static boolean isUserUnlocked(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return true;
        try {
            UserManager um = (UserManager) ctx.getSystemService(Context.USER_SERVICE);
            return um == null || um.isUserUnlocked();
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * Android 6.0（API 23）起才提供小米电视 / 澎湃 OS 保活：
     * 无障碍悬浮窗托管与守护、通知使用权保活、同步账号保活都只在这个版本以上启用。
     */
    static boolean supportsKeepAlive() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
    }

    /** 注册同步账号并打开 settings 授权下的自动同步（幂等） */
    @SuppressLint("MissingPermission")
    static void ensureSync(Context ctx) {
        if (ctx == null || !isUserUnlocked(ctx)) return;
        if (!supportsKeepAlive()) {
            // Android 4.0~5.1 不提供同步保活，同时清掉旧版本可能留下的同步账号
            clearSyncAccounts(ctx);
            return;
        }
        try {
            AccountManager am = AccountManager.get(ctx);
            Account account = null;
            Account[] list = am.getAccountsByType(ACCOUNT_TYPE);
            if (list != null) {
                for (Account a : list) {
                    if (a != null && ACCOUNT_NAME.equals(a.name)) {
                        account = a;
                        break;
                    }
                }
                // v1.24 及以前的旧安装用的是旧账号名，升级后删掉重建，避免系统账户列表里留着旧名字
                if (account == null) {
                    for (Account a : list) {
                        if (a == null) continue;
                        if (LEGACY_ACCOUNT_NAME.equals(a.name)) {
                            try {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                                    am.removeAccountExplicitly(a);
                                } else {
                                    am.removeAccount(a, null, null);
                                }
                            } catch (Throwable ignored) {
                            }
                        } else {
                            account = a;
                            break;
                        }
                    }
                }
            }
            if (account == null) {
                Account fresh = new Account(ACCOUNT_NAME, ACCOUNT_TYPE);
                if (!am.addAccountExplicitly(fresh, null, null)) {
                    list = am.getAccountsByType(ACCOUNT_TYPE);
                    if (list != null) {
                        for (Account a : list) {
                            if (a != null && ACCOUNT_NAME.equals(a.name)) {
                                account = a;
                                break;
                            }
                        }
                    }
                } else {
                    account = fresh;
                }
            }
            if (account == null) return;
            if (ContentResolver.getIsSyncable(account, SYNC_AUTHORITY) <= 0) {
                ContentResolver.setIsSyncable(account, SYNC_AUTHORITY, 1);
            }
            if (!ContentResolver.getSyncAutomatically(account, SYNC_AUTHORITY)) {
                ContentResolver.setSyncAutomatically(account, SYNC_AUTHORITY, true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 清理本应用注册的同步账号（仅旧系统关闭保活时调用） */
    @SuppressLint("MissingPermission")
    private static void clearSyncAccounts(Context ctx) {
        try {
            AccountManager am = AccountManager.get(ctx);
            Account[] list = am.getAccountsByType(ACCOUNT_TYPE);
            if (list == null) return;
            for (Account a : list) {
                if (a == null) continue;
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                        am.removeAccountExplicitly(a);
                    } else {
                        am.removeAccount(a, null, null);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 通知监听使用权是否已授予（直接读系统设置，不依赖系统缓存） */
    static boolean isNotificationAccessGranted(Context ctx) {
        if (ctx == null || !supportsNotificationListener()) return false;
        try {
            String flat = Settings.Secure.getString(ctx.getContentResolver(),
                    "enabled_notification_listeners");
            if (flat == null || flat.isEmpty()) return false;
            String full = ctx.getPackageName() + "/" + NOTIFY_SERVICE_CLASS;
            String shortName = ctx.getPackageName() + "/.OverlayNotificationListenerService";
            for (String item : flat.split(":")) {
                if (full.equalsIgnoreCase(item) || shortName.equalsIgnoreCase(item)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean supportsNotificationListener() {
        return supportsKeepAlive();
    }

    /**
     * 请求系统重新绑定通知监听服务（Android 7.0+）。
     * 某些电视开机只绑定服务但不上报 onListenerConnected，主动重绑可以逼系统回调一次。
     */
    static void requestNotificationRebind(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        try {
            // 用扁平化 ComponentName，避免在低版本系统上提前解析 NotificationListenerService 类
            ComponentName cn = ComponentName.unflattenFromString(
                    ctx.getPackageName() + "/" + NOTIFY_SERVICE_CLASS);
            if (cn == null) return;
            android.service.notification.NotificationListenerService.requestRebind(cn);
        } catch (Throwable ignored) {
        }
    }
}