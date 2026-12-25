package com.tv.overlay;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 全局配置。主界面写入，悬浮窗服务读取（每次刷新时重新读取，改完立即生效）。
 */
public final class Prefs {

    public static final String NAME = "tv_traffic_prefs";

    /** 自由位置（拖动过），其余为四角预设 */
    public static final int CORNER_FREE = -1;
    public static final int CORNER_TL = 0;
    public static final int CORNER_TR = 1;
    public static final int CORNER_BR = 2;
    public static final int CORNER_BL = 3;

    /** 米字键盘控制目标：0=流量悬浮窗 1=画面信息悬浮窗 */
    public static final int KEYPAD_TARGET_MAIN = 0;
    public static final int KEYPAD_TARGET_SPECS = 1;

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public boolean enabled() {
        return sp.getBoolean("enabled", false);
    }

    public void setEnabled(boolean v) {
        sp.edit().putBoolean("enabled", v).apply();
    }

    /** 流量悬浮窗或画面信息悬浮窗任一开启时，悬浮窗服务都需要保持运行 */
    public boolean anyOverlayEnabled() {
        return enabled() || showSpecs();
    }

    /** -1=自由位置 0=左上 1=右上 2=右下 3=左下；默认右下 */
    public int corner() {
        int v = sp.getInt("corner", CORNER_BR);
        if (v < CORNER_FREE || v > 3) v = CORNER_BR;
        return v;
    }

    public void setCorner(int v) {
        if (v < 0) v = CORNER_FREE;
        else v = v % 4;
        sp.edit().putInt("corner", v).apply();
    }

    /** 米字键盘当前控制哪个悬浮窗（默认流量窗） */
    public int keypadTarget() {
        return sp.getInt("keypad_target", KEYPAD_TARGET_MAIN) == KEYPAD_TARGET_SPECS
                ? KEYPAD_TARGET_SPECS : KEYPAD_TARGET_MAIN;
    }

    public void setKeypadTarget(int v) {
        sp.edit().putInt("keypad_target",
                v == KEYPAD_TARGET_SPECS ? KEYPAD_TARGET_SPECS : KEYPAD_TARGET_MAIN).apply();
    }

    /** 自由位置以屏幕宽高的比例保存，换分辨率也保持相对位置 */
    public float posXRatio() {
        return sp.getFloat("pos_x_ratio", -1f);
    }

    public float posYRatio() {
        return sp.getFloat("pos_y_ratio", -1f);
    }

    public void setFreePosition(float xr, float yr) {
        float x = Math.max(0f, Math.min(1f, xr));
        float y = Math.max(0f, Math.min(1f, yr));
        sp.edit()
                .putFloat("pos_x_ratio", x)
                .putFloat("pos_y_ratio", y)
                .putInt("corner", CORNER_FREE)
                .apply();
    }

    public int colorDown() {
        return sp.getInt("color_down", 0xFF4FC3F7);
    }

    public void setColorDown(int c) {
        sp.edit().putInt("color_down", c | 0xFF000000).apply();
    }

    public int colorUp() {
        return sp.getInt("color_up", 0xFFFFB74D);
    }

    public void setColorUp(int c) {
        sp.edit().putInt("color_up", c | 0xFF000000).apply();
    }

    public int textSizeSp() {
        return sp.getInt("text_size", 20);
    }

    public void setTextSizeSp(int v) {
        sp.edit().putInt("text_size", Math.max(9, Math.min(40, v))).apply();
    }

    public boolean showBackground() {
        return sp.getBoolean("show_bg", false);
    }

    public void setShowBackground(boolean v) {
        sp.edit().putBoolean("show_bg", v).apply();
    }

    public boolean locked() {
        return sp.getBoolean("locked", false);
    }

    public void setLocked(boolean v) {
        sp.edit().putBoolean("locked", v).apply();
    }

    public boolean showUp() {
        return sp.getBoolean("show_up", true);
    }

    public void setShowUp(boolean v) {
        sp.edit().putBoolean("show_up", v).apply();
    }

    public boolean showDown() {
        return sp.getBoolean("show_down", true);
    }

    public void setShowDown(boolean v) {
        sp.edit().putBoolean("show_down", v).apply();
    }

    /** 是否显示画面信息；无 Shizuku / root 时也可开启（显示输出模式），默认关闭 */
    public boolean showSpecs() {
        return sp.getBoolean("show_specs", false);
    }

    public void setShowSpecs(boolean v) {
        sp.edit().putBoolean("show_specs", v).apply();
    }

    // ------------------------------------------------------------ 画面信息悬浮窗

    public static final int SPEC_FIELD_SOURCE = 0;
    public static final int SPEC_FIELD_MODE = 1;
    public static final int SPEC_FIELD_RES = 2;
    public static final int SPEC_FIELD_FPS = 3;
    public static final int SPEC_FIELD_TOTAL_BITRATE = 4;
    public static final int SPEC_FIELD_VIDEO_BITRATE = 5;
    public static final int SPEC_FIELD_AUDIO_BITRATE = 6;
    public static final int SPEC_FIELD_DECODER = 7;
    public static final int SPEC_FIELD_DEPTH = 8;
    public static final int SPEC_FIELD_PIXEL_FORMAT = 9;
    public static final int SPEC_FIELD_COUNT = 10;

    private static final String[] SPEC_FIELD_KEYS = {
            "source", "mode", "res", "fps",
            "bitrate_total", "bitrate_video", "bitrate_audio",
            "decoder", "depth", "pixfmt"
    };

    /** 画面信息每项参数是否显示；默认全开，可在「悬浮窗设置」里逐项切换 */
    public boolean showSpecField(int field) {
        if (field < 0 || field >= SPEC_FIELD_KEYS.length) return true;
        return sp.getBoolean("spec_show_" + SPEC_FIELD_KEYS[field], true);
    }

    public void setShowSpecField(int field, boolean v) {
        if (field < 0 || field >= SPEC_FIELD_KEYS.length) return;
        sp.edit().putBoolean("spec_show_" + SPEC_FIELD_KEYS[field], v).apply();
    }

    /** 画面信息只显示数值，不显示「总码率 / 视频码率 / 解码器」等名称标签；默认关闭 */
    public boolean specsValuesOnly() {
        return sp.getBoolean("specs_values_only", false);
    }

    public void setSpecsValuesOnly(boolean v) {
        sp.edit().putBoolean("specs_values_only", v).apply();
    }

    /** 画面信息中没有数值的项目直接隐藏，不再显示 -- 占位；默认开启 */
    public boolean specsHideEmpty() {
        return sp.getBoolean("specs_hide_empty", true);
    }

    public void setSpecsHideEmpty(boolean v) {
        sp.edit().putBoolean("specs_hide_empty", v).apply();
    }

    /** 画面信息悬浮窗的独立字号，不再按流量字号换算；默认 12sp */
    public int specsTextSizeSp() {
        return Math.max(8, Math.min(32, sp.getInt("specs_text_size", 12)));
    }

    public void setSpecsTextSizeSp(int v) {
        sp.edit().putInt("specs_text_size", Math.max(8, Math.min(32, v))).apply();
    }

    /** 画面信息悬浮窗的独立颜色，默认沿用初版青色，不随流量文字颜色变化 */
    public int specsColor() {
        return sp.getInt("specs_color", 0xFF4FC3F7);
    }

    public void setSpecsColor(int c) {
        sp.edit().putInt("specs_color", c | 0xFF000000).apply();
    }

    /** 画面信息独立悬浮窗的位置，同样以屏幕宽高比例保存；默认右下角 */
    public float specsPosXRatio() {
        return sp.getFloat("specs_pos_x_ratio", 1f);
    }

    public float specsPosYRatio() {
        return sp.getFloat("specs_pos_y_ratio", 1f);
    }

    /** 是否已经保存过画面信息窗位置（区分首次默认排版和用户自己摆的位置） */
    public boolean hasSpecsPosition() {
        return sp.contains("specs_pos_x_ratio") && sp.contains("specs_pos_y_ratio");
    }

    public void setSpecsPosition(float xr, float yr) {
        float x = Math.max(0f, Math.min(1f, xr));
        float y = Math.max(0f, Math.min(1f, yr));
        sp.edit()
                .putFloat("specs_pos_x_ratio", x)
                .putFloat("specs_pos_y_ratio", y)
                .apply();
    }

    /** 智能排版（旧版合并悬浮窗样式）当前吸附的角落；-1 表示未启用或已手动拆开 */
    public int stackCorner() {
        int v = sp.getInt("stack_corner", -1);
        if (v < 0 || v > 3) return -1;
        return v;
    }

    public void setStackCorner(int corner) {
        if (corner < 0 || corner > 3) {
            sp.edit().remove("stack_corner").apply();
        } else {
            sp.edit().putInt("stack_corner", corner).apply();
        }
    }

    /** 位置微调步长，点一下换一档 */
    private static final int[] STEPS = {2, 8, 24, 48, 120};

    public int stepDp() {
        int v = sp.getInt("step_dp", 8);
        for (int s : STEPS) {
            if (s == v) return v;
        }
        return 8;
    }

    public void setStepDp(int v) {
        sp.edit().putInt("step_dp", v).apply();
    }

    public int nextStepDp() {
        int cur = stepDp();
        int idx = 0;
        for (int i = 0; i < STEPS.length; i++) {
            if (STEPS[i] == cur) idx = i;
        }
        int next = STEPS[(idx + 1) % STEPS.length];
        setStepDp(next);
        return next;
    }

    /** 开机自启（默认开：只要上次退出时悬浮窗是开着的，开机就自动恢复） */
    public boolean autoStart() {
        return sp.getBoolean("auto_start", true);
    }

    public void setAutoStart(boolean v) {
        sp.edit().putBoolean("auto_start", v).apply();
    }

    /**
     * 设置页「悬浮窗位置」区按钮的自定义排列，值为按钮 tag 以逗号拼接的顺序。
     * 每行单独保存，序列长度或内容对不上时由界面回落到默认顺序。
     */
    public String buttonOrder(String row) {
        return sp.getString("order_" + row, "");
    }

    public void setButtonOrder(String row, String order) {
        sp.edit().putString("order_" + row, order).apply();
    }

    // ------------------------------------------------------------ 排行榜视图偏好

    /** 0=流量降 1=流量升 2=名称 A→Z 3=名称 Z→A */
    public int usageSort() {
        int v = sp.getInt("usage_sort", 0);
        return (v < 0 || v > 3) ? 0 : v;
    }

    public void setUsageSort(int v) {
        sp.edit().putInt("usage_sort", Math.max(0, Math.min(3, v))).apply();
    }

    // ------------------------------------------------------------ 保活 / 版本更新

    /** 上次检查更新时间（毫秒），用于打开设置页时静默检查更新的节流 */
    public long lastUpdateCheckAt() {
        return sp.getLong("last_update_check_at", 0L);
    }

    public void setLastUpdateCheckAt(long v) {
        sp.edit().putLong("last_update_check_at", v).apply();
    }

    /**
     * 用户是否确实开启过无障碍服务（无障碍服务连接时置 true，之后一直保留）。
     * 同步保活只在「之前开过 + 悬浮窗开关仍为开启」时才尝试用 WRITE_SECURE_SETTINGS 自动恢复无障碍，
     * 与 Aerial 的 Home Guard 一致：要停止保活就在应用内关闭悬浮窗。
     */
    public boolean accessibilityUsed() {
        return sp.getBoolean("accessibility_used", false);
    }

    public void setAccessibilityUsed(boolean v) {
        sp.edit().putBoolean("accessibility_used", v).apply();
    }

    // ------------------------------------------------------------ 系统级采集（v1.04）

    /** 是否启用系统级采集（Shizuku 系统 dump） */
    public boolean systemCapture() {
        return sp.getBoolean("system_capture", false);
    }

    public void setSystemCapture(boolean v) {
        sp.edit().putBoolean("system_capture", v).apply();
    }

    /** 通过 root 直读开启画面信息（root 路径提供完整参数） */
    public boolean rootMode() {
        return sp.getBoolean("root_capture", false);
    }

    public void setRootMode(boolean v) {
        sp.edit().putBoolean("root_capture", v).apply();
    }

    /** 用户点开画面信息但还没拿到 Shizuku 授权，授权成功后自动开启 */
    public boolean pendingSpecsEnable() {
        return sp.getBoolean("specs_enable_pending", false);
    }

    public void setPendingSpecsEnable(boolean v) {
        sp.edit().putBoolean("specs_enable_pending", v).apply();
    }

    /** v1.10 权限门槛迁移标记：升级后首次启动关闭旧的画面信息开关 */
    public boolean specsGateMigrated() {
        return sp.getBoolean("specs_gate_v110", false);
    }

    public void setSpecsGateMigrated(boolean v) {
        sp.edit().putBoolean("specs_gate_v110", v).apply();
    }
}
