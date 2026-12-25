package com.tv.overlay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;

/**
 * 接收 PackageInstaller 安装会话的状态回调（Aerial 同款流程）。
 *  - STATUS_PENDING_USER_ACTION：系统要求确认，打开它给的确认界面；
 *  - STATUS_SUCCESS：安装成功（应用很快会被系统替换重启）；
 *  - 其它失败状态：提示原因，避免静默失败。
 */
public class UpdateInstallReceiver extends BroadcastReceiver {

    public static final String ACTION_INSTALL_RESULT = "com.tv.overlay.INSTALL_RESULT";
    static final String EXTRA_SESSION_ID = "session_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ACTION_INSTALL_RESULT.equals(intent.getAction())) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        Context app = context.getApplicationContext();
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                    return;
                } catch (Throwable t) {
                    // 小米电视等固件没有 CONFIRM_INSTALL 确认页：像 Aerial 一样回退到 ACTION_VIEW 安装器
                    Log.w("TVOverlay", "session confirm UI unavailable; fallback to legacy installer", t);
                    abandonSession(app, intent);
                    UpdateInstaller.openLegacyInstaller(context, UpdateInstaller.updateFile(app));
                    return;
                }
            }
            abandonSession(app, intent);
            UpdateInstaller.openLegacyInstaller(context, UpdateInstaller.updateFile(app));
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(app, R.string.update_installed, Toast.LENGTH_LONG).show();
            return;
        }
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(app, R.string.update_install_aborted, Toast.LENGTH_LONG).show();
            return;
        }
        String detail = (message == null || message.length() == 0)
                ? ("status " + status) : message;
        Toast.makeText(app, app.getString(R.string.update_install_status_failed_fmt, detail),
                Toast.LENGTH_LONG).show();
    }

    /** 会话无法走确认页时放弃它，避免留下待处理会话影响下一次更新 */
    private static void abandonSession(Context app, Intent intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        int id = intent.getIntExtra(EXTRA_SESSION_ID, -1);
        if (id < 0) return;
        try {
            app.getPackageManager().getPackageInstaller().abandonSession(id);
        } catch (Throwable ignored) {
        }
    }
}