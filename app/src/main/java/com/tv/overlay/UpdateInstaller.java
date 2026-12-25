package com.tv.overlay;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * 版本更新的下载与安装：
 *  - APK 下载到应用内部缓存 getCacheDir()/update/，不需要存储权限；
 *  - 校验包名、versionCode（必须比当前新）与签名（必须与当前应用一致，否则系统也不允许覆盖安装）；
 *  - Android 8.0+ 需要「安装未知应用」授权，没授权时先跳到系统授权页；
 *  - Android 7.0+ 通过自带的 ApkFileProvider 提供 content:// URI 给系统安装器。
 */
final class UpdateInstaller {

    static final String AUTHORITY = "com.tv.overlay.apkprovider";
    static final String APK_NAME = "TVOverlay-update.apk";

    private UpdateInstaller() {
    }

    static File updateFile(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "update");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, APK_NAME);
    }

    /** Android 8.0+ 是否需要先去系统设置里允许本应用安装 APK */
    static boolean canInstall(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                return ctx.getPackageManager().canRequestPackageInstalls();
            } catch (Throwable t) {
                return false;
            }
        }
        return true;
    }

    static void openInstallPermissionSettings(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(Settings.ACTION_SECURITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    interface Callback {
        /** 失败时 file 为 null，error 为原因；回调在主线程 */
        void onDone(File file, String error);
    }

    static void download(final Context ctx, final String url, final String fallbackUrl,
                         final Callback cb) {
        final Context app = ctx.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                File dst = updateFile(app);
                Throwable firstError;
                try {
                    // GitHub Release 附件在部分网络下可能连接超时；先试主地址，再试 Release 指定的备用源
                    fetchAndVerify(app, url, dst, 8000, 15000);
                    postDone(main, cb, dst, null);
                    return;
                } catch (Throwable t) {
                    firstError = t;
                }
                String fallback = fallbackUrl == null ? null : fallbackUrl.trim();
                if (fallback != null && !fallback.isEmpty() && !fallback.equals(url)) {
                    try {
                        fetchAndVerify(app, fallback, dst, 15000, 30000);
                        postDone(main, cb, dst, null);
                        return;
                    } catch (Throwable t) {
                        postDone(main, cb, null,
                                describe(firstError) + "；备用源：" + describe(t));
                        return;
                    }
                }
                postDone(main, cb, null, describe(firstError));
            }
        }, "update-download").start();
    }

    private static String describe(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private static void postDone(Handler main, final Callback cb, final File file, final String error) {
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.onDone(file, error);
            }
        });
    }

    /** 下载到 dst 并校验；失败抛出异常，临时文件会清理 */
    private static void fetchAndVerify(Context app, String url, File dst,
                                       int connectTimeout, int readTimeout) throws Exception {
        File tmp = new File(dst.getAbsolutePath() + ".part");
        if (tmp.exists()) tmp.delete();
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Mobile Safari/537.36");
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IllegalStateException("HTTP " + code);
            }
            in = conn.getInputStream();
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total > 100L * 1024 * 1024) {
                    throw new IllegalStateException("安装包过大");
                }
            }
            out.flush();
            out.close();
            out = null;
            in.close();
            in = null;
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) throw new IllegalStateException("保存安装包失败");
            String err = verify(app, dst);
            if (err != null) {
                dst.delete();
                throw new IllegalStateException(err);
            }
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (conn != null) conn.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }

    /** 校验下载的 APK，通过返回 null，否则返回原因 */
    static String verify(Context ctx, File file) {
        try {
            PackageManager pm = ctx.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo info = pm.getPackageArchiveInfo(file.getAbsolutePath(), flags);
            if (info == null) return "安装包无法解析";
            if (!ctx.getPackageName().equals(info.packageName)) return "安装包包名不匹配";
            PackageInfo cur;
            try {
                cur = pm.getPackageInfo(ctx.getPackageName(), flags);
            } catch (Throwable t) {
                return "读取当前版本信息失败";
            }
            long curCode = versionCodeOf(cur);
            long newCode = versionCodeOf(info);
            if (newCode <= curCode) return "安装包版本不比当前新";
            byte[] a = firstCert(cur);
            byte[] b = firstCert(info);
            if (a == null || b == null) return "安装包缺少签名信息";
            if (!MessageDigest.isEqual(a, b)) {
                return "安装包签名与当前应用不一致，无法直接覆盖更新";
            }
            return null;
        } catch (Throwable t) {
            return "校验安装包失败：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }

    /** 当前安装包 versionCode；API 28+ 用 getLongVersionCode，低版本隔离在 Api28 里 */
    static long versionCodeOf(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return Api28.versionCode(info);
        }
        return info.versionCode;
    }

    @SuppressWarnings("deprecation")
    private static byte[] firstCert(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return Api28.firstCert(info);
        }
        return (info.signatures != null && info.signatures.length > 0)
                ? info.signatures[0].toByteArray() : null;
    }

    /**
     * API 28+ 的方法单独成类：minSdk 14 的 Dalvik 在加载外层类时不会解析这里的新类型，
     * 避免低版本电视出现 VerifyError。
     */
    @TargetApi(Build.VERSION_CODES.P)
    private static final class Api28 {
        private Api28() {
        }

        static long versionCode(PackageInfo info) {
            return info.getLongVersionCode();
        }

        static byte[] firstCert(PackageInfo info) {
            android.content.pm.SigningInfo si = info.signingInfo;
            if (si == null) return null;
            Signature[] arr = si.hasMultipleSigners()
                    ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
            return (arr != null && arr.length > 0) ? arr[0].toByteArray() : null;
        }
    }

    /** 调起系统安装器：Android 9+ 优先走 PackageInstaller 会话，失败才回退 ACTION_VIEW */
    static void install(Context ctx) {
        File file = updateFile(ctx);
        if (!file.exists()) {
            Toast.makeText(ctx, R.string.update_file_missing, Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (Api28Install.install(ctx)) {
                Toast.makeText(ctx, R.string.update_installing, Toast.LENGTH_LONG).show();
                return;
            }
        }
        openLegacyInstaller(ctx, file);
    }

    /**
     * 旧版路径：用 ApkFileProvider 的 content:// URI 调 ACTION_VIEW。
     * 部分 Android 14 电视的 InstallStart 在转交时丢临时授权导致崩溃，所以新系统优先走上面的安装会话。
     */
    static void openLegacyInstaller(Context ctx, File file) {
        Uri uri;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            uri = new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(APK_NAME).build();
        } else {
            uri = Uri.fromFile(file);
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            ctx.startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(ctx, ctx.getString(R.string.update_install_failed_fmt,
                    t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Android 9+ 通过 PackageInstaller 会话安装：系统直接从本应用的会话流读取 APK，
     * 不需要把 content:// URI 交给外部安装器，彻底避开 InstallStart 的 URI 授权崩溃。
     * 与 Aerial 的做法一致：Android 12+ 申请免二次确认（应用更新自身），
     * 若系统仍要求确认，会回调 STATUS_PENDING_USER_ACTION 并由 UpdateInstallReceiver 打开确认页。
     */
    @TargetApi(Build.VERSION_CODES.P)
    private static final class Api28Install {
        private Api28Install() {
        }

        static boolean install(Context ctx) {
            File file = updateFile(ctx);
            if (!file.exists()) return false;
            PackageInstaller installer = null;
            PackageInstaller.Session session = null;
            int id = -1;
            try {
                installer = ctx.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(ctx.getPackageName());
                if (Build.VERSION.SDK_INT >= 33) {
                    params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_OTHER);
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                }
                id = installer.createSession(params);
                session = installer.openSession(id);
                InputStream in = new FileInputStream(file);
                OutputStream out = null;
                try {
                    out = session.openWrite(APK_NAME, 0, file.length());
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    session.fsync(out);
                } finally {
                    if (out != null) {
                        try {
                            out.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
                Intent result = new Intent(ctx, UpdateInstallReceiver.class);
                result.setAction(UpdateInstallReceiver.ACTION_INSTALL_RESULT);
                result.putExtra(UpdateInstallReceiver.EXTRA_SESSION_ID, id);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) {
                    flags |= PendingIntent.FLAG_MUTABLE;
                }
                PendingIntent pi = PendingIntent.getBroadcast(ctx, id, result, flags);
                session.commit(pi.getIntentSender());
                return true;
            } catch (Throwable t) {
                Log.w("TVOverlay", "session install failed; fallback to installer", t);
                if (installer != null && id >= 0) {
                    try {
                        installer.abandonSession(id);
                    } catch (Throwable ignored) {
                    }
                }
                return false;
            } finally {
                if (session != null) {
                    try {
                        session.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }
}