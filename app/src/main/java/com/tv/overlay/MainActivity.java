package com.tv.overlay;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

public class MainActivity extends Activity {

    /** 四角名称，顺序与 Prefs.CORNER_* 一致 */
    private static final int[] CORNER_LABELS = {
            R.string.corner_tl, R.string.corner_tr,
            R.string.corner_br, R.string.corner_bl
    };

    /** 悬浮窗文字可选颜色 */
    private static final int[] PALETTE = {
            0xFFFFFFFF, // 白
            0xFF4FC3F7, // 青
            0xFF82AAFF, // 蓝
            0xFF6EE7A8, // 绿
            0xFFFFD166, // 黄
            0xFFFFB74D, // 橙
            0xFFFF7B72, // 红
            0xFFC792EA  // 紫
    };

    private static final int PALETTE_DOWN = 0;
    private static final int PALETTE_UP = 1;
    private static final int PALETTE_SPECS = 2;

    /** 米字键盘里会移动悬浮窗的按钮，锁定后统一变淡，点击只提示解锁 */
    private static final int[] KEYPAD_MOVE_IDS = {
            R.id.btn_nw, R.id.btn_up, R.id.btn_ne,
            R.id.btn_left, R.id.btn_center, R.id.btn_right,
            R.id.btn_sw, R.id.btn_down, R.id.btn_se
    };

    private static final int[] SPEC_BTN_IDS = {
            R.id.btn_spec_source, R.id.btn_spec_mode, R.id.btn_spec_res, R.id.btn_spec_fps,
            R.id.btn_spec_total, R.id.btn_spec_video, R.id.btn_spec_audio,
            R.id.btn_spec_decoder, R.id.btn_spec_depth, R.id.btn_spec_pixfmt
    };
    private static final int[] SPEC_BTN_LABELS = {
            R.string.spec_lbl_source, R.string.spec_lbl_mode, R.string.spec_lbl_res,
            R.string.spec_lbl_fps, R.string.spec_lbl_total, R.string.spec_lbl_video,
            R.string.spec_lbl_audio, R.string.spec_lbl_decoder, R.string.spec_lbl_depth,
            R.string.spec_lbl_pixfmt
    };

    private static final int[] PAGE_EYEBROWS = {
            R.string.deck_page_eyebrow_perms, R.string.deck_page_eyebrow_layout,
            R.string.deck_page_eyebrow_style, R.string.deck_page_eyebrow_about
    };
    private static final int[] PAGE_TITLES = {
            R.string.deck_page_title_perms, R.string.deck_page_title_layout,
            R.string.deck_page_title_style, R.string.deck_page_title_about
    };
    private static final int[] PAGE_SUBS = {
            R.string.deck_page_sub_perms, R.string.deck_page_sub_layout,
            R.string.deck_page_sub_style, R.string.deck_page_sub_about
    };
    private static final int[] PAGE_DEFAULT_FOCUS = {
            R.id.btn_autostart, R.id.btn_lock, R.id.btn_bg, R.id.btn_update
    };
    /** 画面信息总开关 DOWN 落到当前页的画面信息控件（样式页直接进右列） */
    private static final int[] PAGE_SPECS_FOCUS = {
            R.id.btn_autostart, R.id.btn_lock, R.id.btn_spec_values_only, R.id.btn_update
    };

    private static final int COLOR_OK = 0xFF63E0B3;
    private static final int COLOR_WARN = 0xFFF3B84B;
    private static final int COLOR_ERR = 0xFFFF6B6B;
    private static final int COLOR_MUTED = 0xFF8D96A3;

    private static final int PILL_OK = 0;
    private static final int PILL_ERR = 1;
    private static final int PILL_WARN = 2;
    private static final int PILL_NEUTRAL = 3;

    private Prefs prefs;
    private TextView tvOverlayPerm;
    private TextView tvUsagePerm;
    private TextView tvAccPerm;
    private TextView tvNotifyPerm;
    private TextView tvVersion;
    private TextView tvHint;
    private View btnToggle;
    private View btnBg;
    private View btnLock;
    private View btnAutoStart;
    private Button btnStep;
    private Button btnKeypadTarget;
    private Button btnUpdate;
    private View btnToggleSpecs;
    private Switch swOverlay;
    private Switch swBg;
    private Switch swLock;
    private Switch swAutoStart;
    private Switch swSpecs;
    private Switch swValuesOnly;
    private Switch swHideEmpty;
    private TextView tvRunStatus;
    private TextView tvLockBadge;
    private TextView tvLockState;
    private TextView tvBgState;
    private TextView tvAutoStartState;
    private TextView tvSpecsState;
    private TextView tvValuesState;
    private TextView tvHideEmptyState;
    private TextView tvPosSummary;
    private View[] tabs;
    private View[] pages;
    private int currentTab = 0;
    private TextView tvSystemStatus;
    private Button btnShizukuAuth;
    private Button btnSystemDiag;
    private boolean diagRunning = false;
    private boolean specsCheckRunning = false;
    private boolean resumed = false;

    private TextView tvPageEyebrow;
    private TextView tvPageTitle;
    private TextView tvPageSubtitle;
    private TextView tvSizeValue;
    private TextView tvSpecsSizeValue;
    private TextView tvPosBadge;
    private TextView tvRailUp;
    private TextView tvRailDown;
    private TextView tvRailSpecs1;
    private TextView tvRailSpecs2;
    private TextView tvRailSpecs3;
    private TextView tvFlowUp;
    private TextView tvFlowDown;
    private TextView tvSpecsPreview1;
    private TextView tvSpecsPreview2;
    private TextView tvSpecsPreview3;
    private View previewFlowBox;
    private View previewSpecsBox;
    private View stagePreview;
    private TextView previewOverlayTarget;
    private TextView tvAboutVersion;
    private TextView tvAboutMeta;
    private TextView tvAboutVersionCode;
    private TextView tvAboutChangesVer;

    /** 打开设置页时静默检查一次更新的节流间隔（12 小时），避免每次进设置页都去拉更新接口 */
    private static final long AUTO_UPDATE_CHECK_INTERVAL_MS = 12L * 60 * 60 * 1000L;
    private boolean checkingUpdate = false;
    private boolean downloadingUpdate = false;
    /** 已经下载好、但需要用户先到系统设置里允许「安装未知应用」 */
    private boolean pendingInstall = false;

    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(UiScale.wrapBaseContext(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        UiScale.applyImmersive(this);
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt("current_tab", 0);
        }
        setContentView(R.layout.activity_main);
        UiScale.applyImmersive(this);
        Compat.setBg(findViewById(R.id.root_scroll), new DeckBackgroundDrawable(this));
        Fonts.apply(this, getWindow().getDecorView());
        TextView tvHintResolution = findViewById(R.id.tv_hint_bar_right);
        if (tvHintResolution != null) {
            tvHintResolution.setText(getString(R.string.deck_hint_bar_res_fmt,
                    getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels));
        }
        prefs = new Prefs(this);
        // v1.10：开启画面信息改为必须 Shizuku 或 root；升级后先关闭旧开关，等用户手动开启并授权
        if (!prefs.specsGateMigrated()) {
            prefs.setShowSpecs(false);
            prefs.setSystemCapture(false);
            prefs.setRootMode(false);
            prefs.setPendingSpecsEnable(false);
            prefs.setSpecsGateMigrated(true);
            RootCaptureProbe.resetSnapshot();
        }

        tvOverlayPerm = findViewById(R.id.tv_perm_overlay);
        tvUsagePerm = findViewById(R.id.tv_perm_usage);
        tvAccPerm = findViewById(R.id.tv_perm_accessibility);
        tvNotifyPerm = findViewById(R.id.tv_perm_notify);
        tvVersion = findViewById(R.id.tv_version);
        tvHint = findViewById(R.id.tv_hint);
        btnToggle = findViewById(R.id.btn_toggle);
        btnBg = findViewById(R.id.btn_bg);
        btnLock = findViewById(R.id.btn_lock);
        btnAutoStart = findViewById(R.id.btn_autostart);
        btnStep = findViewById(R.id.btn_step);
        btnKeypadTarget = findViewById(R.id.btn_keypad_target);
        btnUpdate = findViewById(R.id.btn_update);
        btnToggleSpecs = findViewById(R.id.btn_toggle_specs);
        swOverlay = findViewById(R.id.switch_overlay);
        swBg = findViewById(R.id.switch_bg);
        swLock = findViewById(R.id.switch_lock);
        swAutoStart = findViewById(R.id.switch_autostart);
        swSpecs = findViewById(R.id.switch_specs);
        swValuesOnly = findViewById(R.id.switch_values_only);
        swHideEmpty = findViewById(R.id.switch_hide_empty);
        tvRunStatus = findViewById(R.id.tv_run_status);
        tvLockBadge = findViewById(R.id.tv_lock_badge);
        tvLockState = findViewById(R.id.tv_lock_state);
        tvBgState = findViewById(R.id.tv_bg_state);
        tvAutoStartState = findViewById(R.id.tv_autostart_state);
        tvSpecsState = findViewById(R.id.tv_specs_state);
        tvValuesState = findViewById(R.id.tv_values_state);
        tvHideEmptyState = findViewById(R.id.tv_hide_empty_state);
        tvPosSummary = findViewById(R.id.tv_pos_summary);
        tvPageEyebrow = findViewById(R.id.tv_page_eyebrow);
        tvPageTitle = findViewById(R.id.tv_page_title);
        tvPageSubtitle = findViewById(R.id.tv_page_subtitle);
        tvSizeValue = findViewById(R.id.tv_size_value);
        tvSpecsSizeValue = findViewById(R.id.tv_specs_size_value);
        tvPosBadge = findViewById(R.id.tv_pos_badge);
        tvRailUp = findViewById(R.id.tv_rail_up);
        tvRailDown = findViewById(R.id.tv_rail_down);
        tvRailSpecs1 = findViewById(R.id.tv_rail_specs_1);
        tvRailSpecs2 = findViewById(R.id.tv_rail_specs_2);
        tvRailSpecs3 = findViewById(R.id.tv_rail_specs_3);
        tvFlowUp = findViewById(R.id.tv_flow_up);
        tvFlowDown = findViewById(R.id.tv_flow_down);
        tvSpecsPreview1 = findViewById(R.id.tv_specs_preview_1);
        tvSpecsPreview2 = findViewById(R.id.tv_specs_preview_2);
        tvSpecsPreview3 = findViewById(R.id.tv_specs_preview_3);
        previewFlowBox = findViewById(R.id.preview_flow_box);
        previewSpecsBox = findViewById(R.id.preview_specs_box);
        stagePreview = findViewById(R.id.stage_preview);
        previewOverlayTarget = findViewById(R.id.preview_overlay_target);
        if (stagePreview != null) {
            stagePreview.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                    updatePositionPreview());
        }
        tvAboutVersion = findViewById(R.id.tv_about_version);
        tvAboutMeta = findViewById(R.id.tv_about_meta);
        tvAboutVersionCode = findViewById(R.id.tv_about_version_code);
        tvAboutChangesVer = findViewById(R.id.tv_about_changes_ver);
        int[] gridCanvasIds = {
                R.id.preview_rail_canvas, R.id.stage_preview, R.id.preview_smart_canvas,
                R.id.preview_flow_canvas, R.id.preview_specs_canvas
        };
        for (int id : gridCanvasIds) {
            View canvas = findViewById(id);
            if (canvas != null) Compat.setBg(canvas, new DeckGridDrawable(this));
        }
        initTabs();
        tvSystemStatus = findViewById(R.id.tv_system_status);
        btnShizukuAuth = findViewById(R.id.btn_shizuku_auth);
        btnSystemDiag = findViewById(R.id.btn_system_diag);

        ShizukuController.init(this);

        // Aerial 式保活：进设置页就把同步账号准备好（幂等）
        RevivalSetup.ensureSync(this);
        // 进入设置页时立刻监听并检查一次无障碍守护（进程刚被唤醒时也能补回/重绑）
        OverlayAccessibilityService.watchEnabledList(this);
        OverlayAccessibilityService.guardNow(this);

        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleOverlay();
            }
        });
        if (btnToggleSpecs != null) {
            btnToggleSpecs.setOnClickListener(v -> onSpecsClicked());
            btnToggle.setNextFocusRightId(R.id.btn_toggle_specs);
            btnToggleSpecs.setNextFocusLeftId(R.id.btn_toggle);
        }

        findViewById(R.id.btn_grant_overlay).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverlaySettings();
            }
        });

        findViewById(R.id.btn_grant_usage).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUsageSettings();
            }
        });

        findViewById(R.id.btn_grant_accessibility).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAccessibilitySettings();
            }
        });

        findViewById(R.id.btn_grant_notify).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNotificationSettings();
            }
        });

        btnUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkUpdate(false);
            }
        });
        View btnGithub = findViewById(R.id.btn_github);
        if (btnGithub != null) {
            btnGithub.setOnClickListener(v -> openUpdateChannel());
        }

        if (btnShizukuAuth != null) {
            btnShizukuAuth.setOnClickListener(v -> onShizukuAuthClicked());
        }
        if (btnSystemDiag != null) {
            btnSystemDiag.setOnClickListener(v -> runSystemDiagnostics());
        }

        // 米字键盘：四角吸附到屏幕对应角落，上下左右按步长微调
        bindKeypadButton(R.id.btn_nw, () -> setCorner(Prefs.CORNER_TL));
        bindKeypadButton(R.id.btn_up, () -> nudge(0, -1));
        bindKeypadButton(R.id.btn_ne, () -> setCorner(Prefs.CORNER_TR));
        bindKeypadButton(R.id.btn_left, () -> nudge(-1, 0));
        bindKeypadButton(R.id.btn_center, () -> {
            if (!requireUnlocked()) return;
            if (keypadTargetsSpecs()) {
                if (!OverlayService.moveSpecsToCenter()) toast(R.string.toast_need_specs_overlay);
            } else if (!OverlayService.moveToCenter()) {
                toast(R.string.toast_need_overlay);
            }
            updateUi();
        });
        bindKeypadButton(R.id.btn_right, () -> nudge(1, 0));
        bindKeypadButton(R.id.btn_sw, () -> setCorner(Prefs.CORNER_BL));
        bindKeypadButton(R.id.btn_down, () -> nudge(0, 1));
        bindKeypadButton(R.id.btn_se, () -> setCorner(Prefs.CORNER_BR));
        bindKeypadButton(R.id.btn_keypad_target, () -> toggleKeypadTarget());
        bindKeypadButton(R.id.btn_step, () -> {
            prefs.nextStepDp();
            updateUi();
        });

        findViewById(R.id.btn_size_minus).setOnClickListener(v -> {
            prefs.setTextSizeSp(prefs.textSizeSp() - 1);
            updateUi();
        });
        findViewById(R.id.btn_size_plus).setOnClickListener(v -> {
            prefs.setTextSizeSp(prefs.textSizeSp() + 1);
            updateUi();
        });
        findViewById(R.id.btn_specs_size_minus).setOnClickListener(v -> {
            prefs.setSpecsTextSizeSp(prefs.specsTextSizeSp() - 1);
            OverlayService.requestSpecsRefresh();
            updateUi();
        });
        findViewById(R.id.btn_specs_size_plus).setOnClickListener(v -> {
            prefs.setSpecsTextSizeSp(prefs.specsTextSizeSp() + 1);
            OverlayService.requestSpecsRefresh();
            updateUi();
        });
        findViewById(R.id.btn_specs_layout).setOnClickListener(v -> onSpecsLayoutClicked());

        btnBg.setOnClickListener(v -> {
            prefs.setShowBackground(!prefs.showBackground());
            updateUi();
        });
        btnLock.setOnClickListener(v -> {
            boolean locked = !prefs.locked();
            prefs.setLocked(locked);
            toast(locked ? R.string.toast_locked_on : R.string.toast_locked_off);
            updateUi();
        });
        btnAutoStart.setOnClickListener(v -> {
            prefs.setAutoStart(!prefs.autoStart());
            updateUi();
        });
        for (int i = 0; i < SPEC_BTN_IDS.length; i++) {
            final int field = i;
            Button b = findViewById(SPEC_BTN_IDS[i]);
            if (b == null) continue;
            b.setOnClickListener(v -> {
                prefs.setShowSpecField(field, !prefs.showSpecField(field));
                requestSpecsUi();
                updateUi();
            });
        }
        View btnSpecValuesOnly = findViewById(R.id.btn_spec_values_only);
        if (btnSpecValuesOnly != null) {
            btnSpecValuesOnly.setOnClickListener(v -> {
                prefs.setSpecsValuesOnly(!prefs.specsValuesOnly());
                requestSpecsUi();
                updateUi();
            });
        }
        View btnSpecHideEmpty = findViewById(R.id.btn_spec_hide_empty);
        if (btnSpecHideEmpty != null) {
            btnSpecHideEmpty.setOnClickListener(v -> {
                prefs.setSpecsHideEmpty(!prefs.specsHideEmpty());
                requestSpecsUi();
                updateUi();
            });
        }

        findViewById(R.id.btn_usage).setOnClickListener(v -> {
            if (!hasUsageAccess()) {
                toast(R.string.toast_need_usage);
                return;
            }
            startActivity(new Intent(this, AppUsageActivity.class));
        });

        buildPalette(findViewById(R.id.palette_down), PALETTE_DOWN);
        buildPalette(findViewById(R.id.palette_up), PALETTE_UP);
        buildPalette(findViewById(R.id.palette_specs), PALETTE_SPECS);
        wireFocusGraph();

        tvHint.setText(adbHint());
        btnToggle.post(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && btnToggle != null && btnToggle.isShown()) {
                    btnToggle.requestFocus();
                }
            }
        });
    }

    /** 四个分页 Tab：点按切换，遥控器左右键循环切换，OK 进入当前页第一个控件 */
    private void initTabs() {
        tabs = new View[]{
                findViewById(R.id.tab_perms),
                findViewById(R.id.tab_layout),
                findViewById(R.id.tab_style),
                findViewById(R.id.tab_about)
        };
        pages = new View[]{
                findViewById(R.id.page_perms),
                findViewById(R.id.page_layout),
                findViewById(R.id.page_style),
                findViewById(R.id.page_about)
        };
        for (int i = 0; i < tabs.length; i++) {
            final int idx = i;
            tabs[i].setOnClickListener(v -> {
                showTab(idx);
                focusPage(idx);
            });
            tabs[i].setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        int dir = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                        int next = (idx + dir + tabs.length) % tabs.length;
                        showTab(next);
                        tabs[next].requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                        || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        showTab(idx);
                        focusPage(idx);
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    return true;
                }
                return false;
            });
        }
        showTab(currentTab >= 0 && currentTab < tabs.length ? currentTab : 0);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("current_tab", currentTab);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 分辨率、屏幕比例或折叠形态变化后，按新的物理尺寸重建并重新换算自适应画布
        recreate();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) UiScale.applyImmersive(this);
    }

    private void showTab(int index) {
        if (tabs == null || pages == null) return;
        currentTab = index;
        for (int i = 0; i < tabs.length; i++) {
            boolean active = i == index;
            tabs[i].setSelected(active);
            pages[i].setVisibility(active ? View.VISIBLE : View.GONE);
        }
        if (tvPageEyebrow != null) tvPageEyebrow.setText(PAGE_EYEBROWS[index]);
        if (tvPageTitle != null) tvPageTitle.setText(PAGE_TITLES[index]);
        if (tvPageSubtitle != null) {
            tvPageSubtitle.setText(index == 0 && !RevivalSetup.supportsKeepAlive()
                    ? R.string.deck_page_sub_perms_legacy : PAGE_SUBS[index]);
        }
        View defaultFocus = findViewById(PAGE_DEFAULT_FOCUS[index]);
        if (btnToggle != null) {
            btnToggle.setNextFocusDownId(PAGE_DEFAULT_FOCUS[index]);
            btnToggle.setNextFocusLeftId(tabs[index].getId());
        }
        if (btnToggleSpecs != null) {
            btnToggleSpecs.setNextFocusDownId(PAGE_SPECS_FOCUS[index]);
        }
        if (defaultFocus != null) {
            tabs[index].setNextFocusRightId(PAGE_DEFAULT_FOCUS[index]);
        }
        if (index == 2) updateLivePreview();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int idx = -1;
        if (keyCode >= KeyEvent.KEYCODE_1 && keyCode <= KeyEvent.KEYCODE_4) {
            idx = keyCode - KeyEvent.KEYCODE_1;
        } else if (keyCode >= KeyEvent.KEYCODE_NUMPAD_1 && keyCode <= KeyEvent.KEYCODE_NUMPAD_4) {
            idx = keyCode - KeyEvent.KEYCODE_NUMPAD_1;
        }
        if (idx >= 0 && tabs != null && idx < tabs.length) {
            showTab(idx);
            focusPage(idx);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void focusPage(int index) {
        View target = findViewById(PAGE_DEFAULT_FOCUS[index]);
        if (target != null && target.isShown() && target.isFocusable()) {
            target.requestFocus();
        }
    }

    /** 底部文字刷新任务，连发时只跑最后一次，避免重复重建色板 */
    private final Runnable refreshHintTask = new Runnable() {
        @Override
        public void run() {
            // 排版 / 微调在服务线程里稍后落盘；刷新时一并同步位置标签、键盘摘要和提示
            if (resumed) updateUi();
        }
    };

    private long lastNudgeToastAt = 0L;
    private long lastLockToastAt = 0L;

    private boolean requireUnlocked() {
        if (!prefs.locked()) return true;
        long now = System.currentTimeMillis();
        if (now - lastLockToastAt > 1200L) {
            lastLockToastAt = now;
            toast(R.string.toast_position_locked);
        }
        return false;
    }

    private boolean keypadTargetsSpecs() {
        if (!prefs.showSpecs()) return false;
        // 只开画面信息悬浮窗时，米字键盘自动控制它
        if (!prefs.enabled()) return true;
        return prefs.keypadTarget() == Prefs.KEYPAD_TARGET_SPECS;
    }

    private void toggleKeypadTarget() {
        if (!prefs.showSpecs()) {
            if (prefs.keypadTarget() != Prefs.KEYPAD_TARGET_MAIN) {
                prefs.setKeypadTarget(Prefs.KEYPAD_TARGET_MAIN);
            }
            toast(R.string.toast_need_specs_overlay);
            updateUi();
            return;
        }
        if (!prefs.enabled()) {
            // 只有画面信息悬浮窗时没有可切换的目标
            if (prefs.keypadTarget() != Prefs.KEYPAD_TARGET_SPECS) {
                prefs.setKeypadTarget(Prefs.KEYPAD_TARGET_SPECS);
            }
            toast(R.string.toast_need_overlay);
            updateUi();
            return;
        }
        boolean toSpecs = prefs.keypadTarget() != Prefs.KEYPAD_TARGET_SPECS;
        prefs.setKeypadTarget(toSpecs ? Prefs.KEYPAD_TARGET_SPECS : Prefs.KEYPAD_TARGET_MAIN);
        toast(toSpecs ? R.string.toast_keypad_target_specs : R.string.toast_keypad_target_main);
        updateUi();
    }

    private void setCorner(int corner) {
        if (!requireUnlocked()) return;
        prefs.setStackCorner(-1);
        if (keypadTargetsSpecs()) {
            if (!OverlayService.moveSpecsToCorner(corner)) {
                toast(R.string.toast_need_specs_overlay);
                return;
            }
        } else {
            prefs.setCorner(corner);
            OverlayService.applyCornerNow(corner);
        }
        updateUi();
    }

    /** 遥控器 OK/Enter 与触摸点击统一走 performClick */
    private void bindKeypadButton(int id, final Runnable action) {
        View b = findViewById(id);
        if (b == null) return;
        b.setOnClickListener(v -> action.run());
        b.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER
                    && keyCode != KeyEvent.KEYCODE_ENTER
                    && keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) {
                return false;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                v.performClick();
            }
            return true;
        });
    }

    private void nudge(int dirX, int dirY) {
        if (!requireUnlocked()) return;
        int step = prefs.stepDp();
        boolean specs = keypadTargetsSpecs();
        boolean moved = specs
                ? OverlayService.nudgeSpecsByDp(dirX * step, dirY * step)
                : OverlayService.nudgeByDp(dirX * step, dirY * step);
        if (!moved) {
            long now = System.currentTimeMillis();
            if (now - lastNudgeToastAt > 1500L) {
                lastNudgeToastAt = now;
                toast(specs ? R.string.toast_need_specs_overlay : R.string.toast_need_overlay);
            }
            return;
        }
        scheduleHintRefresh();
    }

    private void onSpecsLayoutClicked() {
        if (!requireUnlocked()) return;
        if (!prefs.showSpecs()) {
            toast(R.string.toast_specs_layout_off);
            return;
        }
        if (!prefs.enabled()) {
            toast(R.string.toast_need_overlay);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.specs_layout_confirm_title)
                .setMessage(R.string.specs_layout_confirm_msg)
                .setPositiveButton(R.string.specs_layout_confirm_ok, (d, w) -> doSpecsLayout())
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void doSpecsLayout() {
        if (!requireUnlocked()) return;
        if (!prefs.showSpecs()) {
            toast(R.string.toast_specs_layout_off);
            return;
        }
        if (!OverlayService.smartArrangeSpecs()) {
            toast(R.string.toast_need_overlay);
            return;
        }
        toast(R.string.toast_specs_layout_done);
        scheduleHintRefresh();
    }

    private void scheduleHintRefresh() {
        if (tvHint == null) return;
        tvHint.removeCallbacks(refreshHintTask);
        tvHint.postDelayed(refreshHintTask, 140);
    }

    private final Runnable livePreviewListener = new Runnable() {
        @Override
        public void run() {
            if (resumed) updateLivePreview();
        }
    };

    @Override
    protected void onPause() {
        OverlayService.setLivePreviewListener(null);
        OverlayService.detachUiHost();
        resumed = false;
        handler.removeCallbacks(systemTick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(systemTick);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        android.view.View decor = getWindow().getDecorView();
        decor.post(() -> {
            if (resumed && !isFinishing()) {
                OverlayService.attachUiHost(getApplicationContext(), getWindowManager(), decor.getWindowToken());
            }
        });
        if (!prefs.showSpecs() && prefs.keypadTarget() != Prefs.KEYPAD_TARGET_MAIN) {
            prefs.setKeypadTarget(Prefs.KEYPAD_TARGET_MAIN);
        }
        updateUi();
        OverlayService.setLivePreviewListener(livePreviewListener);
        handler.removeCallbacks(systemTick);
        handler.postDelayed(systemTick, 1000L);
        healIfNeeded();
        // 从系统无障碍页返回时检查一次：列表若被改写/服务未绑定，立即补回或重绑
        OverlayAccessibilityService.guardNow(this);
        handlePendingInstall();
        // 打开设置页时静默检查一次更新（12 小时最多一次）；失败不打扰，手动点「检查更新」会提示原因
        if (!checkingUpdate && !downloadingUpdate
                && System.currentTimeMillis() - prefs.lastUpdateCheckAt()
                > AUTO_UPDATE_CHECK_INTERVAL_MS) {
            checkUpdate(true);
        }
    }

    /** 从「允许安装未知应用」设置页返回后，若已授权就继续调起安装器 */
    private void handlePendingInstall() {
        if (!pendingInstall) return;
        if (!UpdateInstaller.updateFile(this).exists()) {
            pendingInstall = false;
            return;
        }
        if (UpdateInstaller.canInstall(this)) {
            pendingInstall = false;
            UpdateInstaller.install(this);
        }
    }

    /**
     * 状态是「开启」但服务不在（开机阶段被清、无障碍刚恢复等）：
     * 不用用户手动关一次再开，直接按后台安全的方式重新拉起（延迟 + 失败重试）。
     */
    private void healIfNeeded() {
        if (!prefs.anyOverlayEnabled() || OverlayService.running || OverlayService.hasInstance()) return;
        if (!Compat.canShowOverlay(this)) return;
        OverlayService.start(this, true);
    }

    // ------------------------------------------------------------ 操作

    private void toggleOverlay() {
        if (prefs.enabled()) {
            prefs.setEnabled(false);
            if (prefs.showSpecs()) {
                // 还有画面信息悬浮窗要显示：只移除流量窗，服务继续运行
                requestSpecsUi();
            } else {
                OverlayService.stop(this);
            }
            toast(R.string.toast_overlay_off);
            btnToggle.postDelayed(this::updateUi, 400);
            return;
        }
        if (!Compat.canShowOverlay(this)) {
            toast(R.string.toast_missing_overlay_perm);
            openOverlaySettings();
            return;
        }
        prefs.setEnabled(true);
        startOrRefreshOverlay();
        toast(R.string.toast_overlay_on);
        btnToggle.postDelayed(this::updateUi, 400);
    }

    /** 服务已在运行就通知它同步显隐，没运行才拉起，避免重复 startForegroundService */
    private void startOrRefreshOverlay() {
        if (OverlayService.running || OverlayService.hasInstance()) {
            OverlayService.requestSpecsRefresh();
        } else {
            OverlayService.start(this);
        }
    }

    private void openOverlaySettings() {
        Intent i;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                toast(R.string.toast_open_overlay_page);
            } else {
                // Android 6.0 以下没有悬浮窗授权页，权限在安装时就给了，
                // 设置页只用来提供「强行停止 / 卸载」之类的操作
                i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                toast(R.string.toast_open_app_page);
            }
        } catch (Exception e) {
            toast(R.string.toast_no_settings_page);
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            toast(R.string.toast_open_accessibility_page);
        } catch (Exception e) {
            toast(R.string.toast_no_settings_page);
        }
    }

    private void openUsageSettings() {
        if (Compat.isLegacyUsage()) {
            // 6.0 以下没有这个开关，也用不到它
            toast(R.string.toast_usage_legacy);
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            toast(R.string.toast_open_usage_page);
        } catch (Exception e) {
            toast(R.string.toast_no_settings_page);
        }
    }

    private void openNotificationSettings() {
        if (!RevivalSetup.supportsNotificationListener()) {
            toast(R.string.toast_notify_legacy);
            return;
        }
        try {
            Intent i = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1
                    ? new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    : new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
            startActivity(i);
            toast(R.string.toast_open_notify_page);
        } catch (Exception e) {
            toast(R.string.toast_no_notify_page);
        }
    }

    // ------------------------------------------------------------ 版本更新（GitHub Releases）

    private int currentVersionCode() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return (int) UpdateInstaller.versionCodeOf(pi);
        } catch (Throwable t) {
            return 0;
        }
    }

    private String currentVersionName() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** @param silent true=打开设置页时的静默检查：是最新或失败都不弹窗 */
    private void checkUpdate(final boolean silent) {
        if (checkingUpdate || downloadingUpdate) return;
        checkingUpdate = true;
        prefs.setLastUpdateCheckAt(System.currentTimeMillis());
        if (btnUpdate != null) {
            btnUpdate.setEnabled(false);
            btnUpdate.setText(R.string.btn_update_checking);
        }
        UpdateChecker.check(this, new UpdateChecker.Callback() {
            @Override
            public void onResult(UpdateChecker.Info info, String error) {
                checkingUpdate = false;
                if (isFinishing()) return;
                if (btnUpdate != null) {
                    btnUpdate.setEnabled(true);
                    btnUpdate.setText(R.string.btn_update);
                }
                if (error != null) {
                    if (!silent) showUpdateError(getString(R.string.update_check_failed_fmt, error));
                    return;
                }
                if (info.versionCode <= currentVersionCode()) {
                    if (!silent) {
                        Toast.makeText(MainActivity.this,
                                getString(R.string.update_latest_fmt, currentVersionName()),
                                Toast.LENGTH_SHORT).show();
                    }
                    return;
                }
                showUpdateDialog(info);
            }
        });
    }

    private void showUpdateDialog(final UpdateChecker.Info info) {
        if (isFinishing()) return;
        String log = info.changelog == null || info.changelog.trim().isEmpty()
                ? getString(R.string.update_no_changelog) : info.changelog.trim();
        String msg = getString(R.string.update_available_msg_fmt,
                info.versionName, info.versionCode, currentVersionName(), log);
        try {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.update_available_title)
                    .setMessage(msg)
                    .setPositiveButton(R.string.update_now, (d, w) -> startUpdateDownload(info))
                    .setNegativeButton(R.string.update_later, null)
                    .show();
        } catch (Throwable t) {
            // 极少数精简 ROM 的 AlertDialog 异常时，退回直接用 Toast 提示
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        }
    }

    private void showUpdateError(String detail) {
        if (isFinishing()) return;
        try {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.update_title)
                    .setMessage(detail)
                    .setPositiveButton(R.string.update_open_channel, (d, w) -> openUpdateChannel())
                    .setNegativeButton(R.string.dialog_close, null)
                    .show();
        } catch (Throwable t) {
            Toast.makeText(this, detail, Toast.LENGTH_LONG).show();
        }
    }

    private void openUpdateChannel() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.CHANNEL_URL));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast(R.string.toast_no_browser);
        }
    }

    private void startUpdateDownload(final UpdateChecker.Info info) {
        if (downloadingUpdate) return;
        downloadingUpdate = true;
        if (btnUpdate != null) {
            btnUpdate.setEnabled(false);
            btnUpdate.setText(R.string.btn_update_checking);
        }
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage(getString(R.string.update_downloading));
        pd.setCancelable(false);
        try {
            pd.show();
        } catch (Throwable ignored) {
        }
        UpdateInstaller.download(this, info.apkUrl, info.apkFallbackUrl, new UpdateInstaller.Callback() {
            @Override
            public void onDone(File file, String error) {
                downloadingUpdate = false;
                if (isFinishing()) return;
                if (btnUpdate != null) {
                    btnUpdate.setEnabled(true);
                    btnUpdate.setText(R.string.btn_update);
                }
                try {
                    if (pd.isShowing()) pd.dismiss();
                } catch (Throwable ignored) {
                }
                if (error != null) {
                    showUpdateError(getString(R.string.update_download_failed_fmt, error));
                    return;
                }
                installDownloaded();
            }
        });
    }

    private void installDownloaded() {
        if (!UpdateInstaller.canInstall(this)) {
            pendingInstall = true;
            Toast.makeText(this, R.string.update_need_install_perm, Toast.LENGTH_LONG).show();
            UpdateInstaller.openInstallPermissionSettings(this);
            return;
        }
        UpdateInstaller.install(this);
    }

    // ------------------------------------------------------------ 状态

    /**
     * Android 6.0 以下没有「使用情况访问」，NetworkStatsManager 也不存在，
     * 排行只能用 TrafficStats 的本次开机数据，此时视为「不需要授权」。
     */
    private boolean hasUsageAccess() {
        if (Compat.isLegacyUsage()) return true;
        return UsageAccess.granted(this);
    }

    private void updateUi() {
        boolean overlayOk = Compat.canDrawOverlays(this);
        boolean keepAlive = RevivalSetup.supportsKeepAlive();
        boolean accSupported = OverlayAccessibilityService.supportsAccessibilityOverlay();
        boolean accOk = accSupported && OverlayAccessibilityService.isEnabled(this);
        boolean notifySupported = RevivalSetup.supportsNotificationListener();
        boolean notifyOk = notifySupported && RevivalSetup.isNotificationAccessGranted(this);
        boolean usageOk = hasUsageAccess();

        // 无障碍与小米澎湃OS保活合并在同一张卡片里，旧系统两项都不支持时才隐藏整卡
        View rowGuard = findViewById(R.id.row_guard);
        if (rowGuard != null) {
            rowGuard.setVisibility((accSupported || notifySupported) ? View.VISIBLE : View.GONE);
        }
        View grantAcc = findViewById(R.id.btn_grant_accessibility);
        if (grantAcc != null) grantAcc.setVisibility(accSupported ? View.VISIBLE : View.GONE);
        if (tvAccPerm != null) {
            tvAccPerm.setVisibility(accSupported ? View.VISIBLE : View.GONE);
            if (accSupported) {
                setPill(tvAccPerm, getString(R.string.perm_acc_pill_fmt,
                                getString(accOk ? R.string.status_on : R.string.status_off)),
                        accOk ? PILL_OK : PILL_NEUTRAL);
            }
        }

        if (accOk && !overlayOk) {
            setPill(tvOverlayPerm, getString(R.string.deck_status_via_acc), PILL_OK);
        } else {
            setPill(tvOverlayPerm, grantText(overlayOk), overlayOk ? PILL_OK : PILL_ERR);
        }

        if (tvNotifyPerm != null) {
            tvNotifyPerm.setVisibility(notifySupported ? View.VISIBLE : View.GONE);
        }
        View grantNotify = findViewById(R.id.btn_grant_notify);
        if (grantNotify != null) {
            grantNotify.setVisibility(notifySupported ? View.VISIBLE : View.GONE);
        }
        if (notifySupported) {
            setPill(tvNotifyPerm, getString(R.string.perm_notify_pill_fmt, grantText(notifyOk)),
                    notifyOk ? PILL_OK : PILL_NEUTRAL);
        }
        tvVersion.setText(getString(R.string.version_line_fmt, currentVersionName()));
        if (tvAboutVersion != null) tvAboutVersion.setText("v" + currentVersionName());
        if (tvAboutMeta != null) {
            tvAboutMeta.setText(getString(R.string.deck_about_meta_fmt, currentVersionCode()));
        }
        if (tvAboutVersionCode != null) {
            tvAboutVersionCode.setText(String.valueOf(currentVersionCode()));
        }
        if (tvAboutChangesVer != null) tvAboutChangesVer.setText("v" + currentVersionName());

        boolean usageNeeded = !Compat.isLegacyUsage();
        if (!usageNeeded) {
            setPill(tvUsagePerm, getString(R.string.status_not_needed), PILL_NEUTRAL);
        } else {
            setPill(tvUsagePerm, grantText(usageOk), usageOk ? PILL_OK : PILL_ERR);
        }
        View grantUsage = findViewById(R.id.btn_grant_usage);
        if (grantUsage != null) {
            grantUsage.setVisibility(usageNeeded ? View.VISIBLE : View.GONE);
        }

        boolean on = prefs.enabled();
        swOverlay.setChecked(on);
        tvRunStatus.setText(on ? R.string.deck_status_running_traffic : R.string.status_stopped);
        tvRunStatus.setTextColor(on ? COLOR_OK : COLOR_MUTED);
        tvRunStatus.setSelected(on);

        boolean bgOn = prefs.showBackground();
        swBg.setChecked(bgOn);
        tvBgState.setText(bgOn ? R.string.bg_state_translucent : R.string.bg_state_transparent);
        tvBgState.setTextColor(bgOn ? COLOR_OK : COLOR_MUTED);

        boolean locked = prefs.locked();
        swLock.setChecked(locked);
        tvLockState.setText(locked ? R.string.status_locked : R.string.status_unlocked);
        tvLockBadge.setVisibility(locked ? View.VISIBLE : View.GONE);
        btnLock.setSelected(locked);

        boolean autoStart = prefs.autoStart();
        swAutoStart.setChecked(autoStart);
        tvAutoStartState.setText(autoStart ? R.string.status_on : R.string.status_off);
        tvAutoStartState.setTextColor(autoStart ? COLOR_OK : COLOR_MUTED);
        View arrowGuard = findViewById(R.id.arrow_guard);
        if (arrowGuard != null) {
            arrowGuard.setVisibility(keepAlive ? View.VISIBLE : View.GONE);
        }
        View stepGuard = findViewById(R.id.step_guard);
        if (stepGuard != null) {
            stepGuard.setVisibility(keepAlive ? View.VISIBLE : View.GONE);
        }
        TextView keepAliveNote = findViewById(R.id.tv_keepalive_note);
        if (keepAliveNote != null) {
            keepAliveNote.setText(keepAlive ? R.string.deck_keepalive_note
                    : R.string.deck_keepalive_note_legacy);
        }

        btnStep.setText(getString(R.string.btn_step_fmt, prefs.stepDp()));
        boolean keypadSpecs = keypadTargetsSpecs();
        if (btnKeypadTarget != null) {
            btnKeypadTarget.setText(getString(R.string.btn_keypad_target_fmt,
                    getString(keypadSpecs ? R.string.keypad_target_specs
                            : R.string.keypad_target_main)));
        }
        for (int id : KEYPAD_MOVE_IDS) {
            View b = findViewById(id);
            if (b != null) b.setAlpha(locked ? 0.55f : 1f);
        }

        if (tvPosSummary != null) {
            if (keypadSpecs) {
                tvPosSummary.setText(R.string.keypad_summary_specs);
            } else {
                String posText = prefs.corner() < 0
                        ? getString(R.string.pos_free)
                        : getString(CORNER_LABELS[prefs.corner()]);
                tvPosSummary.setText(getString(R.string.keypad_summary_main_fmt,
                        getString(R.string.keypad_target_main), posText));
            }
        }

        boolean specsOn = prefs.showSpecs();
        swSpecs.setChecked(specsOn);
        tvSpecsState.setText(specsOn ? R.string.deck_status_running_specs : R.string.status_stopped);
        tvSpecsState.setTextColor(specsOn ? COLOR_OK : COLOR_MUTED);
        tvSpecsState.setSelected(specsOn);
        View specsLayout = findViewById(R.id.btn_specs_layout);
        if (specsLayout != null) specsLayout.setAlpha(specsOn && !locked ? 1f : 0.55f);
        View specsMinus = findViewById(R.id.btn_specs_size_minus);
        View specsPlus = findViewById(R.id.btn_specs_size_plus);
        if (specsMinus != null) specsMinus.setAlpha(specsOn ? 1f : 0.55f);
        if (specsPlus != null) specsPlus.setAlpha(specsOn ? 1f : 0.55f);
        for (int i = 0; i < SPEC_BTN_IDS.length; i++) {
            Button b = findViewById(SPEC_BTN_IDS[i]);
            if (b == null) continue;
            boolean fieldOn = prefs.showSpecField(i);
            b.setSelected(fieldOn);
            b.setText(SPEC_BTN_LABELS[i]);
            b.setAlpha(specsOn ? 1f : 0.55f);
        }
        boolean vo = prefs.specsValuesOnly();
        swValuesOnly.setChecked(vo);
        tvValuesState.setText(vo ? R.string.status_on : R.string.status_off);
        tvValuesState.setTextColor(vo ? COLOR_OK : COLOR_MUTED);
        View valuesOnly = findViewById(R.id.btn_spec_values_only);
        if (valuesOnly != null) {
            valuesOnly.setSelected(vo);
            valuesOnly.setAlpha(specsOn ? 1f : 0.55f);
        }
        boolean he = prefs.specsHideEmpty();
        swHideEmpty.setChecked(he);
        tvHideEmptyState.setText(he ? R.string.status_on : R.string.status_off);
        tvHideEmptyState.setTextColor(he ? COLOR_OK : COLOR_MUTED);
        View hideEmpty = findViewById(R.id.btn_spec_hide_empty);
        if (hideEmpty != null) {
            hideEmpty.setSelected(he);
            hideEmpty.setAlpha(specsOn ? 1f : 0.55f);
        }

        updatePreviews();
        updatePositionPreview();
        updateSystemUi();
        updateHint();
    }

    private void setPill(TextView tv, CharSequence text, int state) {
        if (tv == null) return;
        tv.setText(text);
        int textColor, fillColor, strokeColor;
        switch (state) {
            case PILL_OK:
                textColor = COLOR_OK;
                fillColor = 0x1F63E0B3;
                strokeColor = 0x8063E0B3;
                break;
            case PILL_ERR:
                textColor = COLOR_ERR;
                fillColor = 0x1FFF6B6B;
                strokeColor = 0x80FF6B6B;
                break;
            case PILL_WARN:
                textColor = COLOR_WARN;
                fillColor = 0x1FF3B84B;
                strokeColor = 0x80F3B84B;
                break;
            default:
                textColor = 0xFFB8C0CC;
                fillColor = 0x14FFFFFF;
                strokeColor = 0x33FFFFFF;
                break;
        }
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fillColor);
        g.setStroke(Math.max(1, dp(1)), strokeColor);
        g.setCornerRadius(dp(9));
        Compat.setBg(tv, g);
        tv.setTextColor(textColor);
    }

    private Drawable previewBoxBg(boolean translucent, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(4));
        g.setColor(translucent ? 0xCC0B0E12 : 0x00000000);
        if (translucent) g.setStroke(Math.max(1, dp(1)), strokeColor);
        return g;
    }

    private void updatePreviews() {
        if (tvRailUp == null) return;
        int up = prefs.colorUp();
        int down = prefs.colorDown();
        int specs = prefs.specsColor();
        tvRailUp.setTextColor(up);
        tvRailDown.setTextColor(down);
        tvRailSpecs1.setTextColor(specs);
        tvRailSpecs2.setTextColor(specs);
        tvRailSpecs3.setTextColor(specs);
        if (tvFlowUp != null) tvFlowUp.setTextColor(up);
        if (tvFlowDown != null) tvFlowDown.setTextColor(down);
        if (tvSpecsPreview1 != null) tvSpecsPreview1.setTextColor(specs);
        if (tvSpecsPreview2 != null) tvSpecsPreview2.setTextColor(specs);
        if (tvSpecsPreview3 != null) tvSpecsPreview3.setTextColor(specs);
        if (tvSizeValue != null) {
            tvSizeValue.setText(getString(R.string.deck_size_fmt, prefs.textSizeSp()));
        }
        if (tvSpecsSizeValue != null) {
            tvSpecsSizeValue.setText(getString(R.string.deck_size_fmt, prefs.specsTextSizeSp()));
        }
        boolean bg = prefs.showBackground();
        if (previewFlowBox != null) {
            Compat.setBg(previewFlowBox, previewBoxBg(bg, 0x55B8C9DC));
        }
        if (previewSpecsBox != null) {
            Compat.setBg(previewSpecsBox, previewBoxBg(bg, 0x5563E0B3));
        }
        updateLivePreview();
    }

    /** 样式页主预览：使用实时速率和原始画面快照，并按当前字段开关与显示选项即时拼装 */
    private void updateLivePreview() {
        String up = OverlayService.liveUpRate();
        String down = OverlayService.liveDownRate();
        if (tvFlowUp != null) tvFlowUp.setText("↑ " + (up != null ? up : "--"));
        if (tvFlowDown != null) tvFlowDown.setText("↓ " + (down != null ? down : "--"));

        ScreenInfoSampler.SpecsData data = ScreenInfoSampler.buildSpecs(
                this, prefs, OverlayService.liveSpecsSnapshot());
        if (data != null && !data.isEmpty()) {
            setPreviewSpecLine(tvSpecsPreview1, data.line1);
            setPreviewSpecLine(tvSpecsPreview2, data.line2);
            setPreviewSpecLine(tvSpecsPreview3, data.line3);
        } else {
            if (tvSpecsPreview1 != null) {
                tvSpecsPreview1.setVisibility(View.VISIBLE);
                tvSpecsPreview1.setText(R.string.specs_preview_empty);
            }
            setPreviewSpecLine(tvSpecsPreview2, null);
            setPreviewSpecLine(tvSpecsPreview3, null);
        }
    }

    private void setPreviewSpecLine(TextView tv, ScreenInfoSampler.SpecLine line) {
        if (tv == null) return;
        if (line == null || line.isEmpty()) {
            tv.setText("");
            tv.setVisibility(View.GONE);
            return;
        }
        tv.setVisibility(View.VISIBLE);
        tv.setText(line.plain());
    }

    private void updatePositionPreview() {
        if (stagePreview == null || previewOverlayTarget == null) return;
        boolean specsTarget = keypadTargetsSpecs();
        float xr;
        float yr;
        if (specsTarget) {
            xr = prefs.hasSpecsPosition() ? prefs.specsPosXRatio() : 1f;
            yr = prefs.hasSpecsPosition() ? prefs.specsPosYRatio() : 1f;
            previewOverlayTarget.setText(R.string.keypad_target_specs);
            previewOverlayTarget.setBackgroundResource(R.drawable.deck_bg_stage_target_mint);
            previewOverlayTarget.setTextColor(0xFFC9FFF0);
        } else {
            int c = prefs.corner();
            if (c < 0) {
                xr = prefs.posXRatio() < 0 ? 1f : prefs.posXRatio();
                yr = prefs.posYRatio() < 0 ? 1f : prefs.posYRatio();
            } else {
                xr = (c == Prefs.CORNER_TR || c == Prefs.CORNER_BR) ? 1f : 0f;
                yr = (c == Prefs.CORNER_BL || c == Prefs.CORNER_BR) ? 1f : 0f;
            }
            previewOverlayTarget.setText(R.string.row_overlay_label);
            previewOverlayTarget.setBackgroundResource(R.drawable.deck_bg_stage_target_orange);
            previewOverlayTarget.setTextColor(0xFFFFC9B0);
        }
        xr = Math.max(0f, Math.min(1f, xr));
        yr = Math.max(0f, Math.min(1f, yr));
        if (tvPosBadge != null) {
            if (specsTarget) {
                tvPosBadge.setText(R.string.keypad_target_specs);
            } else if (prefs.corner() < 0) {
                tvPosBadge.setText(R.string.pos_free);
            } else {
                tvPosBadge.setText(CORNER_LABELS[prefs.corner()]);
            }
        }
        final float fx = xr;
        final float fy = yr;
        stagePreview.post(new Runnable() {
            @Override
            public void run() {
                int w = stagePreview.getWidth();
                int h = stagePreview.getHeight();
                int cw = previewOverlayTarget.getWidth();
                int ch = previewOverlayTarget.getHeight();
                if (w <= 0 || h <= 0 || cw <= 0 || ch <= 0) return;
                int inset = dp(14);
                float availW = Math.max(0f, w - cw - inset * 2f);
                float availH = Math.max(0f, h - ch - inset * 2f);
                previewOverlayTarget.setTranslationX(inset + availW * fx);
                previewOverlayTarget.setTranslationY(inset + availH * fy);
            }
        });
    }

    private String grantText(boolean granted) {
        return getString(granted ? R.string.status_granted : R.string.status_denied);
    }

    /** 只刷新底部说明文字，微调连发时不重建色板，避免卡顿 */
    private void updateHint() {
        tvHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        String posText = prefs.corner() < 0
                ? getString(R.string.pos_free)
                : getString(CORNER_LABELS[prefs.corner()]);
        String keepHint = RevivalSetup.supportsKeepAlive()
                ? getString(R.string.hint_accessibility, getPackageName())
                    + "\n\n" + getString(R.string.hint_keepalive, getPackageName(),
                            getPackageName() + "/" + RevivalSetup.NOTIFY_SERVICE_CLASS)
                : getString(R.string.hint_legacy_no_keepalive);
        tvHint.setText(adbHint() + "\n\n"
                + getString(R.string.hint_pos_fmt, posText, prefs.textSizeSp(),
                        prefs.specsTextSizeSp()) + "\n"
                + getString(R.string.hint_move) + "\n\n"
                + getString(R.string.hint_no_focus) + "\n"
                + getString(R.string.hint_font) + "\n\n"
                + getString(R.string.hint_specs) + "\n\n"
                + keepHint);
    }

    // ------------------------------------------------------------ 系统级采集（v1.04）

    private final Runnable systemTick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            updateLivePreview();
            updateSystemUi();
            handler.postDelayed(this, 1000L);
        }
    };

    private void requestSpecsUi() {
        try {
            OverlayService.requestSpecsRefresh();
        } catch (Throwable ignored) {
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (resumed) updateLivePreview();
            }
        }, 260L);
    }

    private void onSpecsClicked() {
        if (prefs.showSpecs()) {
            prefs.setShowSpecs(false);
            prefs.setSystemCapture(false);
            prefs.setRootMode(false);
            prefs.setPendingSpecsEnable(false);
            prefs.setKeypadTarget(Prefs.KEYPAD_TARGET_MAIN);
            toast(R.string.toast_specs_off);
            if (prefs.enabled()) {
                requestSpecsUi();
            } else {
                OverlayService.stop(this);
            }
            updateUi();
            return;
        }
        if (!Compat.canShowOverlay(this)) {
            toast(R.string.toast_missing_overlay_perm);
            openOverlaySettings();
            return;
        }
        if (specsCheckRunning) return;
        specsCheckRunning = true;
        toast(R.string.toast_specs_checking_root);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean rootOk = RootCaptureProbe.checkRootAvailable();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        specsCheckRunning = false;
                        if (prefs.showSpecs()) {
                            updateUi();
                            return;
                        }
                        if (rootOk) {
                            prefs.setShowSpecs(true);
                            prefs.setSystemCapture(false);
                            prefs.setRootMode(true);
                            prefs.setPendingSpecsEnable(false);
                            startOrRefreshOverlay();
                            toast(R.string.toast_specs_on_root);
                            updateUi();
                            return;
                        }
                        int st = Build.VERSION.SDK_INT >= 24
                                ? ShizukuController.status(MainActivity.this)
                                : ShizukuController.STATUS_UNSUPPORTED;
                        if (st == ShizukuController.STATUS_GRANTED) {
                            prefs.setShowSpecs(true);
                            prefs.setSystemCapture(true);
                            prefs.setRootMode(false);
                            prefs.setPendingSpecsEnable(false);
                            startOrRefreshOverlay();
                            toast(R.string.toast_specs_on_shizuku);
                            updateUi();
                            return;
                        }
                        // 没有 Shizuku / root 也允许开启：先用系统公开的显示输出信息（来源、模式、分辨率、刷新率）；
                        // 之后可用 Shizuku 授权或 root 升级为系统画面采集。
                        prefs.setShowSpecs(true);
                        prefs.setSystemCapture(false);
                        prefs.setRootMode(false);
                        prefs.setPendingSpecsEnable(Build.VERSION.SDK_INT >= 24);
                        startOrRefreshOverlay();
                        toast(R.string.toast_specs_on_display);
                        updateUi();
                    }
                });
            }
        }, "tvto-specs-enable").start();
    }

    private void updateSystemUi() {
        if (tvSystemStatus == null) return;
        boolean specs = prefs.showSpecs();
        boolean root = prefs.rootMode();
        boolean sys = prefs.systemCapture();
        boolean rootActive = specs && root;
        boolean shizukuActive = specs && !root && sys;

        int st = ShizukuController.STATUS_UNSUPPORTED;
        boolean granted = false;
        if (Build.VERSION.SDK_INT >= 24) {
            st = ShizukuController.status(this);
            granted = st == ShizukuController.STATUS_GRANTED;
        }

        String route;
        if (!specs) {
            route = getString(R.string.specs_route_off);
        } else if (root) {
            route = getString(R.string.specs_route_root);
        } else if (sys) {
            route = getString(R.string.specs_route_shizuku);
        } else {
            route = getString(R.string.specs_route_display);
        }
        StringBuilder text = new StringBuilder(getString(R.string.specs_status_fmt, route));
        if (Build.VERSION.SDK_INT >= 24) {
            text.append('\n').append(getString(R.string.system_status_fmt,
                    SystemDiagnostics.statusName(st),
                    getString(sys ? R.string.status_on : R.string.status_off)));
        } else {
            text.append('\n').append(getString(R.string.system_unsupported));
        }
        if (rootActive) {
            text.append('\n').append(getString(R.string.system_root_probe_fmt,
                    RootCaptureProbe.lastStatusText()));
            try {
                text.append('\n').append(getString(R.string.system_screen_probe_fmt,
                        SystemCaptureProbe.lastStatusText()));
            } catch (Throwable ignored) {
            }
        } else if (shizukuActive) {
            if (granted) {
                try {
                    text.append('\n').append(getString(R.string.system_probe_fmt,
                            SystemCaptureProbe.lastStatusText()));
                } catch (Throwable ignored) {
                }
                text.append('\n').append(getString(R.string.specs_shizuku_partial_hint));
            } else {
                text.append('\n').append(getString(st == ShizukuController.STATUS_NOT_GRANTED
                        ? R.string.system_wait_permission : R.string.system_wait_shizuku));
            }
        } else if (specs && !root) {
            text.append('\n').append(getString(R.string.specs_display_mode_hint));
            if (prefs.pendingSpecsEnable()) {
                text.append('\n').append(getString(R.string.specs_pending_hint));
            }
        }
        tvSystemStatus.setText(text.toString());
        if (rootActive || (shizukuActive && granted)) {
            tvSystemStatus.setTextColor(COLOR_OK);
        } else if (specs || prefs.pendingSpecsEnable()) {
            tvSystemStatus.setTextColor(COLOR_WARN);
        } else {
            tvSystemStatus.setTextColor(COLOR_MUTED);
        }
        if (btnShizukuAuth != null) {
            boolean supported = Build.VERSION.SDK_INT >= 24;
            btnShizukuAuth.setEnabled(supported);
            btnShizukuAuth.setText(granted
                    ? R.string.btn_shizuku_granted
                    : (supported ? R.string.btn_shizuku_auth : R.string.btn_shizuku_unsupported));
        }
    }

    private void onShizukuAuthClicked() {
        if (Build.VERSION.SDK_INT < 24) {
            toast(R.string.toast_shizuku_android7);
            return;
        }
        int st = ShizukuController.status(this);
        if (st == ShizukuController.STATUS_GRANTED) {
            toast(R.string.toast_shizuku_granted);
            updateSystemUi();
            return;
        }
        if (st == ShizukuController.STATUS_NOT_RUNNING) {
            openShizukuGuide();
            return;
        }
        boolean requested = ShizukuController.requestPermission(this);
        toast(requested ? R.string.toast_shizuku_request_permission
                : R.string.toast_shizuku_request_failed);
        updateSystemUi();
    }

    private void openShizukuGuide() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(R.string.shizuku_guide_title);
        b.setMessage(R.string.shizuku_guide_msg);
        b.setPositiveButton(R.string.shizuku_guide_open, (dialog, which) -> {
            try {
                Intent launch = getPackageManager()
                        .getLaunchIntentForPackage("moe.shizuku.privileged.api");
                if (launch != null) {
                    startActivity(launch);
                } else {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://shizuku.rikka.app/guide/setup/")));
                }
            } catch (Throwable t) {
                toast(R.string.toast_no_settings_page);
            }
        });
        b.setNegativeButton(R.string.btn_cancel, null);
        b.show();
    }

    private void runSystemDiagnostics() {
        if (diagRunning) return;
        diagRunning = true;
        if (btnSystemDiag != null) btnSystemDiag.setEnabled(false);
        toast(R.string.toast_system_diag_running);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final SystemDiagnostics.Report report;
                try {
                    report = SystemDiagnostics.run(MainActivity.this);
                } catch (Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            diagRunning = false;
                            if (btnSystemDiag != null) btnSystemDiag.setEnabled(true);
                            toast(R.string.toast_system_diag_failed);
                        }
                    });
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        diagRunning = false;
                        if (btnSystemDiag != null) btnSystemDiag.setEnabled(true);
                        showDiagnostics(report);
                    }
                });
            }
        }, "tvto-diag").start();
    }

    private void showDiagnostics(final SystemDiagnostics.Report report) {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(R.string.system_diag_title);
        b.setMessage(report.summary);
        b.setPositiveButton(R.string.system_diag_copy, (dialog, which) -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("tvto-diag", report.summary));
                    toast(R.string.toast_system_diag_copied);
                }
            } catch (Throwable ignored) {
            }
        });
        b.setNegativeButton(R.string.dialog_close, null);
        b.show();
    }

    // ------------------------------------------------------------ 颜色色板

    /**
     * 遥控器焦点图：为关键控件补上显式四向焦点，避免系统默认焦点搜索跳到
     * 顶部总开关或侧栏别的页签；色板、键盘内部保持网格/行内循环。
     */
    private void wireFocusGraph() {
        // 顶部两个总开关
        wireFocus(R.id.btn_toggle, -1, 0, 0, R.id.btn_toggle_specs);
        wireFocus(R.id.btn_toggle_specs, -1, 0, R.id.btn_toggle, -1);

        // 01 权限与保活
        if (RevivalSetup.supportsKeepAlive()) {
            wireFocus(R.id.btn_grant_overlay, R.id.btn_toggle, R.id.btn_autostart,
                    R.id.tab_perms, R.id.btn_grant_usage);
            wireFocus(R.id.btn_grant_usage, R.id.btn_toggle, R.id.btn_autostart,
                    R.id.btn_grant_overlay, R.id.btn_grant_accessibility);
            wireFocus(R.id.btn_grant_accessibility, R.id.btn_toggle, R.id.btn_shizuku_auth,
                    R.id.btn_grant_usage, R.id.btn_grant_notify);
            wireFocus(R.id.btn_grant_notify, R.id.btn_toggle, R.id.btn_system_diag,
                    R.id.btn_grant_accessibility, -1);
            wireFocus(R.id.btn_autostart, R.id.btn_grant_overlay, R.id.btn_shizuku_auth,
                    R.id.tab_perms, R.id.btn_shizuku_auth);
            wireFocus(R.id.btn_shizuku_auth, R.id.btn_grant_accessibility, -1,
                    R.id.btn_autostart, R.id.btn_system_diag);
            wireFocus(R.id.btn_system_diag, R.id.btn_grant_notify, -1,
                    R.id.btn_shizuku_auth, -1);
        } else {
            // Android 4.0~5.1：没有无障碍与通知使用权卡片，权限页第一排只有悬浮窗、流量统计两项
            wireFocus(R.id.btn_grant_overlay, R.id.btn_toggle, R.id.btn_autostart,
                    R.id.tab_perms, R.id.btn_grant_usage);
            wireFocus(R.id.btn_grant_usage, R.id.btn_toggle, R.id.btn_autostart,
                    R.id.btn_grant_overlay, -1);
            wireFocus(R.id.btn_autostart, R.id.btn_grant_overlay, R.id.btn_shizuku_auth,
                    R.id.tab_perms, R.id.btn_shizuku_auth);
            wireFocus(R.id.btn_shizuku_auth, R.id.btn_grant_usage, -1,
                    R.id.btn_autostart, R.id.btn_system_diag);
            wireFocus(R.id.btn_system_diag, R.id.btn_grant_usage, -1,
                    R.id.btn_shizuku_auth, -1);
        }

        // 02 布局：右列卡片 + 左侧米字键盘
        wireFocus(R.id.btn_lock, R.id.btn_toggle, R.id.btn_specs_layout, R.id.tab_layout, -1);
        wireFocus(R.id.btn_specs_layout, R.id.btn_lock, R.id.btn_usage, R.id.btn_ne, -1);
        wireFocus(R.id.btn_usage, R.id.btn_specs_layout, -1, R.id.btn_right, -1);

        wireFocus(R.id.btn_nw, R.id.btn_lock, R.id.btn_left, R.id.tab_layout, R.id.btn_up);
        wireFocus(R.id.btn_up, R.id.btn_lock, R.id.btn_center, R.id.btn_nw, R.id.btn_ne);
        wireFocus(R.id.btn_ne, R.id.btn_lock, R.id.btn_right, R.id.btn_up, R.id.btn_specs_layout);
        wireFocus(R.id.btn_left, R.id.btn_nw, R.id.btn_sw, R.id.tab_layout, R.id.btn_center);
        wireFocus(R.id.btn_center, R.id.btn_up, R.id.btn_down, R.id.btn_left, R.id.btn_right);
        wireFocus(R.id.btn_right, R.id.btn_ne, R.id.btn_se, R.id.btn_center, R.id.btn_usage);
        wireFocus(R.id.btn_sw, R.id.btn_left, -1, R.id.tab_layout, R.id.btn_down);
        wireFocus(R.id.btn_down, R.id.btn_center, R.id.btn_keypad_target, R.id.btn_sw, R.id.btn_se);
        wireFocus(R.id.btn_se, R.id.btn_right, -1, R.id.btn_down, -1);
        wireFocus(R.id.btn_keypad_target, R.id.btn_down, R.id.btn_step, R.id.tab_layout, -1);
        wireFocus(R.id.btn_step, R.id.btn_keypad_target, -1, R.id.tab_layout, -1);

        // 03 样式与画面：左列流量、右列画面信息
        wireFocus(R.id.btn_bg, R.id.btn_toggle, 0, R.id.tab_style, R.id.btn_size_minus);
        wireFocus(R.id.btn_size_minus, R.id.btn_toggle, -1, R.id.btn_bg, R.id.btn_size_plus);
        wireFocus(R.id.btn_size_plus, R.id.btn_toggle, -1, R.id.btn_size_minus,
                R.id.btn_spec_values_only);

        wireFocus(R.id.btn_spec_values_only, R.id.btn_toggle_specs, R.id.btn_specs_size_minus,
                R.id.btn_size_plus, R.id.btn_spec_hide_empty);
        wireFocus(R.id.btn_spec_hide_empty, R.id.btn_toggle_specs, R.id.btn_specs_size_plus,
                R.id.btn_spec_values_only, -1);
        wireFocus(R.id.btn_specs_size_minus, R.id.btn_spec_values_only, 0,
                R.id.btn_size_plus, R.id.btn_specs_size_plus);
        wireFocus(R.id.btn_specs_size_plus, R.id.btn_spec_hide_empty, 0,
                R.id.btn_specs_size_minus, -1);

        wireFocus(R.id.btn_spec_source, 0, R.id.btn_spec_video, R.id.tab_style, R.id.btn_spec_mode);
        wireFocus(R.id.btn_spec_mode, 0, R.id.btn_spec_audio, R.id.btn_spec_source, R.id.btn_spec_res);
        wireFocus(R.id.btn_spec_res, 0, R.id.btn_spec_decoder, R.id.btn_spec_mode, R.id.btn_spec_fps);
        wireFocus(R.id.btn_spec_fps, 0, R.id.btn_spec_depth, R.id.btn_spec_res, R.id.btn_spec_total);
        wireFocus(R.id.btn_spec_total, 0, R.id.btn_spec_pixfmt, R.id.btn_spec_fps, -1);
        wireFocus(R.id.btn_spec_video, R.id.btn_spec_source, -1, R.id.tab_style, R.id.btn_spec_audio);
        wireFocus(R.id.btn_spec_audio, R.id.btn_spec_mode, -1, R.id.btn_spec_video, R.id.btn_spec_decoder);
        wireFocus(R.id.btn_spec_decoder, R.id.btn_spec_res, -1, R.id.btn_spec_audio, R.id.btn_spec_depth);
        wireFocus(R.id.btn_spec_depth, R.id.btn_spec_fps, -1, R.id.btn_spec_decoder, R.id.btn_spec_pixfmt);
        wireFocus(R.id.btn_spec_pixfmt, R.id.btn_spec_total, -1, R.id.btn_spec_depth, -1);

        // 04 更新与关于
        wireFocus(R.id.btn_update, R.id.btn_toggle, -1, R.id.tab_about, R.id.btn_github);
        wireFocus(R.id.btn_github, R.id.btn_update, R.id.help_scroll, R.id.btn_update, R.id.help_scroll);
        wireFocus(R.id.help_scroll, -1, -1, R.id.btn_github, -1);

        wirePaletteEntryKeys();
    }

    /** 色板与前排控件之间的上下入口（色板行内部由 buildPalette 处理） */
    private void wirePaletteEntryKeys() {
        View bg = findViewById(R.id.btn_bg);
        if (bg != null) {
            bg.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN
                        || keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                focusPaletteDot(R.id.palette_down, 0);
                return true;
            });
        }
        wireSpecSizeDown(R.id.btn_specs_size_minus, 0);
        wireSpecSizeDown(R.id.btn_specs_size_plus, 7);
        wireChipUp(R.id.btn_spec_source, 0);
        wireChipUp(R.id.btn_spec_mode, 1);
        wireChipUp(R.id.btn_spec_res, 3);
        wireChipUp(R.id.btn_spec_fps, 6);
        wireChipUp(R.id.btn_spec_total, 7);

        View help = findViewById(R.id.help_scroll);
        if (help != null) {
            help.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    ((ScrollView) v).smoothScrollBy(0, dp(56));
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    ((ScrollView) v).smoothScrollBy(0, -dp(56));
                    return true;
                }
                return false;
            });
        }
    }

    private void wireSpecSizeDown(int viewId, final int dotIdx) {
        View v = findViewById(viewId);
        if (v == null) return;
        v.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                focusPaletteDot(R.id.palette_specs, dotIdx);
                return true;
            }
            return false;
        });
    }

    private void wireChipUp(int viewId, final int dotIdx) {
        View v = findViewById(viewId);
        if (v == null) return;
        v.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                focusPaletteDot(R.id.palette_specs, dotIdx);
                return true;
            }
            return false;
        });
    }

    private void focusPaletteDot(int rowId, int index) {
        LinearLayout row = findViewById(rowId);
        if (row == null || row.getChildCount() == 0) return;
        if (index < 0) index = 0;
        if (index >= row.getChildCount()) index = row.getChildCount() - 1;
        row.getChildAt(index).requestFocus();
    }

    private void wireFocus(int id, int up, int down, int left, int right) {
        View v = findViewById(id);
        if (v == null) return;
        if (up != 0) v.setNextFocusUpId(up < 0 ? id : up);
        if (down != 0) v.setNextFocusDownId(down < 0 ? id : down);
        if (left != 0) v.setNextFocusLeftId(left < 0 ? id : left);
        if (right != 0) v.setNextFocusRightId(right < 0 ? id : right);
    }

    private void buildPalette(LinearLayout row, final int target) {
        row.removeAllViews();
        final int selected = target == PALETTE_DOWN ? prefs.colorDown()
                : target == PALETTE_UP ? prefs.colorUp() : prefs.specsColor();
        int size = dp(17);
        for (final int color : PALETTE) {
            View dot = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.rightMargin = dp(5);
            dot.setLayoutParams(lp);
            dot.setTag(color);
            dot.setFocusable(true);
            dot.setClickable(true);
            Compat.setBg(dot, dotBackground(color, color == selected));
            dot.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (target == PALETTE_DOWN) {
                        prefs.setColorDown(color);
                    } else if (target == PALETTE_UP) {
                        prefs.setColorUp(color);
                    } else {
                        prefs.setSpecsColor(color);
                        OverlayService.requestSpecsRefresh();
                    }
                    refreshPalette(row, color);
                    updatePreviews();
                }
            });
            row.addView(dot);
        }
        final int count = row.getChildCount();
        for (int i = 0; i < count; i++) {
            final int idx = i;
            row.getChildAt(i).setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                LinearLayout downRow = findViewById(R.id.palette_down);
                LinearLayout upRow = findViewById(R.id.palette_up);
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (idx > 0) row.getChildAt(idx - 1).requestFocus();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (idx < count - 1) row.getChildAt(idx + 1).requestFocus();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (target == PALETTE_DOWN) {
                        focusView(R.id.btn_bg);
                    } else if (target == PALETTE_UP && downRow != null && idx < downRow.getChildCount()) {
                        downRow.getChildAt(idx).requestFocus();
                    } else if (target == PALETTE_SPECS) {
                        focusView(idx < 4 ? R.id.btn_specs_size_minus : R.id.btn_specs_size_plus);
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (target == PALETTE_DOWN && upRow != null && idx < upRow.getChildCount()) {
                        upRow.getChildAt(idx).requestFocus();
                    } else if (target == PALETTE_SPECS) {
                        focusSpecChipForPalette(idx);
                    }
                    return true;
                }
                return false;
            });
        }
    }

    private void focusView(int id) {
        View v = findViewById(id);
        if (v != null) v.requestFocus();
    }

    private void focusSpecChipForPalette(int idx) {
        int[] ids = {
                R.id.btn_spec_source, R.id.btn_spec_mode, R.id.btn_spec_mode,
                R.id.btn_spec_res, R.id.btn_spec_res, R.id.btn_spec_res,
                R.id.btn_spec_fps, R.id.btn_spec_total
        };
        if (idx < 0) idx = 0;
        if (idx >= ids.length) idx = ids.length - 1;
        focusView(ids[idx]);
    }

    private void refreshPalette(LinearLayout row, int selected) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            int color = (Integer) v.getTag();
            Compat.setBg(v, dotBackground(color, color == selected));
        }
    }

    private Drawable dotBackground(int color, boolean selected) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused},
                flatDot(color, 0xFFFF7A45, dp(2), dp(3)));
        sld.addState(new int[]{},
                flatDot(color,
                        selected ? 0xFFFFFFFF : 0x44FFFFFF,
                        selected ? dp(2) : Math.max(1, dp(1)),
                        selected ? dp(3) : dp(2)));
        return sld;
    }

    /** 样式与画面页的实色色板圆点：实色内圆 + 选中白环 / 焦点橙环 */
    private Drawable flatDot(int color, int ringColor, int ringWidth, int inset) {
        GradientDrawable outer = new GradientDrawable();
        outer.setShape(GradientDrawable.OVAL);
        outer.setColor(0x00000000);
        outer.setStroke(Math.max(1, ringWidth), ringColor);

        GradientDrawable inner = new GradientDrawable();
        inner.setShape(GradientDrawable.OVAL);
        inner.setColor(color);

        LayerDrawable ld = new LayerDrawable(new Drawable[]{outer, inner});
        ld.setLayerInset(1, inset, inset, inset, inset);
        return ld;
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private String adbHint() {
        return getString(R.string.adb_hint_fmt, getPackageName());
    }

    private void toast(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }
}
