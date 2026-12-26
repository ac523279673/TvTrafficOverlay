package com.tv.overlay;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 应用流量排行。
 *
 * 顶部提供搜索框与两个排序按钮（名称 / 流量），点击切换排序条件和升/降序。
 * 每行显示总流量、上下行细分以及本次开机的内外网拆分。
 * 选中某个应用按 OK 键可查看详情。
 */
public class AppUsageActivity extends Activity {

    static volatile boolean isActive = false;

    private static final int MODE_BOOT = 0;
    private static final int MODE_7D = 1;
    private static final int MODE_30D = 2;

    private static final int SORT_TRAFFIC_DESC = 0;
    private static final int SORT_TRAFFIC_ASC = 1;
    private static final int SORT_NAME_ASC = 2;
    private static final int SORT_NAME_DESC = 3;

    private int mode = MODE_BOOT;
    private int sort = SORT_TRAFFIC_DESC;
    private boolean nameDesc = false;
    private boolean trafficDesc = true;

    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(UiScale.wrapBaseContext(base));
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) UiScale.applyImmersive(this);
    }

    /** 全部查询结果（排序后作为筛选源） */
    private final List<AppUsageRepository.AppUsage> allData = new ArrayList<>();
    /** 当前展示（经过搜索筛选与排序） */
    private final List<AppUsageRepository.AppUsage> data = new ArrayList<>();

    private Adapter adapter;
    private TextView tvEmpty;
    private TextView tvSummaryHead;
    private TextView tvSummarySource;
    private TextView tvSummaryTotal;
    private TextView tvSummaryRx;
    private TextView tvSummaryTx;
    private TextView tvSummarySplit;
    private EditText searchBox;
    private ListView list;
    private Button btnRange;
    private TextView sortNameChip;
    private TextView sortTrafficChip;
    private Prefs prefs;

    private long rangeStart;
    private String selectedPkg;
    private String query = "";
    private boolean firstLoad = true;
    private volatile boolean loading = false;
    private volatile boolean alive = true;
    private boolean uiResumed = false;

    private final Collator collator = Collator.getInstance(Locale.getDefault());

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            reload();
            if (alive) handler.postDelayed(this, 10000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        UiScale.applyImmersive(this);
        super.onCreate(savedInstanceState);
        isActive = true;
        setContentView(R.layout.activity_app_usage);
        UiScale.applyImmersive(this);
        Compat.setBg(findViewById(R.id.usage_root), new DeckBackgroundDrawable(this));
        Fonts.apply(this, getWindow().getDecorView());

        ShizukuController.init(this);
        TrafficSplitTracker.ensureStarted(this);

        prefs = new Prefs(this);
        sort = prefs.usageSort();
        nameDesc = sort == SORT_NAME_DESC;
        trafficDesc = sort != SORT_TRAFFIC_ASC;

        tvSummaryHead = findViewById(R.id.tv_summary_head);
        tvSummarySource = findViewById(R.id.tv_summary_source);
        tvSummaryTotal = findViewById(R.id.tv_summary_total);
        tvSummaryRx = findViewById(R.id.tv_summary_rx);
        tvSummaryTx = findViewById(R.id.tv_summary_tx);
        tvSummarySplit = findViewById(R.id.tv_summary_split);
        tvEmpty = findViewById(R.id.tv_empty);
        searchBox = findViewById(R.id.et_search);
        btnRange = findViewById(R.id.btn_range);
        list = findViewById(R.id.list);

        searchBox.setCompoundDrawablesWithIntrinsicBounds(
                new UsageGlyphDrawable(this, UsageGlyphDrawable.SEARCH, 0xFF8D96A3),
                null, null, null);
        searchBox.setCompoundDrawablePadding(dp(10));
        btnRange.setCompoundDrawablesWithIntrinsicBounds(
                new UsageGlyphDrawable(this, UsageGlyphDrawable.CLOCK, 0xFF63E0B3),
                null, null, null);
        btnRange.setCompoundDrawablePadding(dp(7));
        Button btnBack = findViewById(R.id.btn_back);
        btnBack.setCompoundDrawablesWithIntrinsicBounds(
                new UsageGlyphDrawable(this, UsageGlyphDrawable.BACK, 0xFFB8C0CC),
                null, null, null);
        btnBack.setCompoundDrawablePadding(dp(7));

        sortNameChip = findViewById(R.id.sort_name);
        sortTrafficChip = findViewById(R.id.sort_traffic);
        sortNameChip.setOnClickListener(v -> onSortChipClick(true));
        sortTrafficChip.setOnClickListener(v -> onSortChipClick(false));

        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setItemsCanFocus(false);
        list.setEmptyView(tvEmpty);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < data.size()) showAppDialog(data.get(position));
        });

        searchBox.setOnClickListener(v -> {
            searchBox.requestFocus();
            showIme();
        });
        searchBox.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO) {
                hideIme();
                if (!data.isEmpty()) {
                    list.requestFocus();
                    if (list.getSelectedItemPosition() < 0) list.setSelection(0);
                } else {
                    sortNameChip.requestFocus();
                }
                return true;
            }
            return false;
        });
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString();
                if (!q.equals(query)) {
                    query = q;
                    applyView();
                }
            }
        });

        btnRange.setOnClickListener(v -> {
            if (Compat.isLegacyUsage()) {
                // 4.x 没有 NetworkStatsManager，切范围也查不出东西
                toastLegacy();
                return;
            }
            mode = (mode + 1) % 3;
            updateRangeButton();
            reload();
        });
        if (Compat.isLegacyUsage()) {
            mode = MODE_BOOT;
            btnRange.setEnabled(false);
            btnRange.setAlpha(0.6f);
        }
        btnBack.setOnClickListener(v -> finish());

        updateRangeButton();
        updateSortChips();
        reload();
        // 进页先让列表拿焦点，避免搜索框一进页面就抢焦点把输入法弹出来
        list.postDelayed(() -> {
            if (!alive) return;
            searchBox.setFocusable(true);
            searchBox.setFocusableInTouchMode(true);
            if (!searchBox.hasFocus()) {
                list.requestFocus();
                if (list.getSelectedItemPosition() < 0 && !data.isEmpty()) list.setSelection(0);
            }
        }, 500L);
        // 内外网采样线程首次出数后补刷一次，不必等 10 秒周期
        handler.postDelayed(() -> {
            if (alive && mode == MODE_BOOT) reload();
        }, 2800L);
        handler.postDelayed(refreshTask, 10000L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        uiResumed = true;
        android.view.View decor = getWindow().getDecorView();
        decor.post(() -> {
            if (uiResumed && !isFinishing()) {
                OverlayService.attachUiHost(getApplicationContext(), getWindowManager(), decor.getWindowToken());
            }
        });
    }

    @Override
    protected void onPause() {
        uiResumed = false;
        OverlayService.detachUiHost();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        isActive = false;
        if (!OverlayService.running) TrafficSplitTracker.stop();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void showIme() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(searchBox, InputMethodManager.SHOW_IMPLICIT);
        } catch (Throwable ignored) {
        }
    }

    private void hideIme() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(searchBox.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ 顶栏状态

    private void updateRangeButton() {
        switch (mode) {
            case MODE_7D:
                btnRange.setText(R.string.btn_range_7d);
                break;
            case MODE_30D:
                btnRange.setText(R.string.btn_range_30d);
                break;
            case MODE_BOOT:
            default:
                btnRange.setText(R.string.btn_range_boot);
                break;
        }
    }

    private void onSortChipClick(boolean byName) {
        if (byName) {
            if (sort == SORT_NAME_ASC || sort == SORT_NAME_DESC) {
                nameDesc = !nameDesc;
            }
            sort = nameDesc ? SORT_NAME_DESC : SORT_NAME_ASC;
        } else {
            if (sort == SORT_TRAFFIC_ASC || sort == SORT_TRAFFIC_DESC) {
                trafficDesc = !trafficDesc;
            }
            sort = trafficDesc ? SORT_TRAFFIC_DESC : SORT_TRAFFIC_ASC;
        }
        prefs.setUsageSort(sort);
        updateSortChips();
        applyView();
    }

    private void updateSortChips() {
        if (sortNameChip != null) {
            boolean active = sort == SORT_NAME_ASC || sort == SORT_NAME_DESC;
            sortNameChip.setSelected(active);
            sortNameChip.setText(nameDesc ? R.string.sort_name_desc : R.string.sort_name_asc);
            sortNameChip.setTextColor(active ? 0xFFE9FFF8 : 0xFFC9D1DB);
        }
        if (sortTrafficChip != null) {
            boolean active = sort == SORT_TRAFFIC_ASC || sort == SORT_TRAFFIC_DESC;
            sortTrafficChip.setSelected(active);
            sortTrafficChip.setText(trafficDesc ? R.string.sort_traffic_desc : R.string.sort_traffic_asc);
            sortTrafficChip.setTextColor(active ? 0xFFE9FFF8 : 0xFFC9D1DB);
        }
    }

    private long startTime() {
        long now = System.currentTimeMillis();
        switch (mode) {
            case MODE_7D:
                return now - 7L * 24 * 3600 * 1000;
            case MODE_30D:
                return now - 30L * 24 * 3600 * 1000;
            case MODE_BOOT:
            default:
                return AppUsageRepository.bootTimeMillis();
        }
    }

    // ------------------------------------------------------------ 数据加载

    private void reload() {
        if (loading) return;
        loading = true;
        final long start = startTime();
        final long end = System.currentTimeMillis();
        rangeStart = start;

        new Thread(() -> {
            final List<AppUsageRepository.AppUsage> result;
            try {
                result = AppUsageRepository.query(getApplicationContext(), start, end);
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    loading = false;
                    tvSummaryHead.setText(getString(R.string.load_failed_fmt, t.getClass().getSimpleName()));
                    tvSummaryHead.setTextColor(0xFFF3B84B);
                    tvSummarySource.setVisibility(View.GONE);
                    tvSummaryTotal.setText("--");
                    tvSummaryRx.setText("--");
                    tvSummaryTx.setText("--");
                    tvSummarySplit.setText("--");
                });
                return;
            }
            runOnUiThread(() -> {
                loading = false;
                if (!alive) return;
                allData.clear();
                allData.addAll(result);
                applyView();
            });
        }, "usage-query").start();
    }

    /** 排序 + 搜索筛选 + 刷新列表，尽量按包名保持遥控器选中项 */
    private void applyView() {
        String keepPkg = selectedPkg;
        int sel = list.getSelectedItemPosition();
        if (sel >= 0 && sel < data.size()) {
            keepPkg = data.get(sel).packageName;
        }

        sortData();
        rebuildVisible();
        adapter.notifyDataSetChanged();
        String q = query.trim();
        tvEmpty.setText(q.isEmpty() ? R.string.usage_empty : R.string.usage_empty_search);
        updateSummary();

        boolean restored = false;
        if (keepPkg != null) {
            selectedPkg = keepPkg;
            for (int i = 0; i < data.size(); i++) {
                if (keepPkg.equals(data.get(i).packageName)) {
                    list.setSelection(i);
                    restored = true;
                    break;
                }
            }
        }
        if (!restored && !data.isEmpty()) list.setSelection(0);

        if (firstLoad && !data.isEmpty()) {
            firstLoad = false;
            list.post(() -> {
                if (!alive) return;
                if (searchBox.hasFocus()) return;
                list.requestFocus();
                list.setSelection(0);
            });
        }
    }

    private void rebuildVisible() {
        data.clear();
        String q = query.trim().toLowerCase(Locale.getDefault());
        if (q.isEmpty()) {
            data.addAll(allData);
            return;
        }
        for (AppUsageRepository.AppUsage u : allData) {
            if (matches(u, q)) data.add(u);
        }
    }

    private boolean matches(AppUsageRepository.AppUsage u, String lowerQuery) {
        String label = nameOf(u).toLowerCase(Locale.getDefault());
        if (label.contains(lowerQuery)) return true;
        return u.packageName != null
                && u.packageName.toLowerCase(Locale.getDefault()).contains(lowerQuery);
    }

    private void sortData() {
        Collections.sort(allData, new Comparator<AppUsageRepository.AppUsage>() {
            @Override
            public int compare(AppUsageRepository.AppUsage a, AppUsageRepository.AppUsage b) {
                // 本期没有流量的应用统一沉底，避免把排行稀释
                boolean at = a.hasTraffic();
                boolean bt = b.hasTraffic();
                if (at != bt) return at ? -1 : 1;
                if (!at) return collator.compare(nameOf(a), nameOf(b));

                switch (sort) {
                    case SORT_TRAFFIC_ASC: {
                        int c = Compat.cmp(a.total(), b.total());
                        return c != 0 ? c : nameOf(a).compareToIgnoreCase(nameOf(b));
                    }
                    case SORT_NAME_ASC: {
                        int c = collator.compare(nameOf(a), nameOf(b));
                        return c != 0 ? c : Compat.cmp(b.total(), a.total());
                    }
                    case SORT_NAME_DESC: {
                        int c = collator.compare(nameOf(b), nameOf(a));
                        return c != 0 ? c : Compat.cmp(b.total(), a.total());
                    }
                    case SORT_TRAFFIC_DESC:
                    default: {
                        int c = Compat.cmp(b.total(), a.total());
                        return c != 0 ? c : collator.compare(nameOf(a), nameOf(b));
                    }
                }
            }
        });
    }

    private String nameOf(AppUsageRepository.AppUsage u) {
        String s = u.label == null ? u.packageName : u.label;
        return s == null ? "" : s;
    }

    private void updateSummary() {
        // 共享 uid 的多个包会各占一行，流量相同，求和时必须按 uid 去重
        java.util.Set<Integer> counted = new java.util.HashSet<>();
        long rx = 0, tx = 0, lan = 0, wan = 0;
        boolean anySplit = false;
        int withTraffic = 0;
        for (AppUsageRepository.AppUsage u : data) {
            if (!u.hasTraffic()) continue;
            withTraffic++;
            if (!counted.add(u.uid)) continue;
            rx += u.rx;
            tx += u.tx;
            if (mode == MODE_BOOT && u.split != null) {
                lan += u.split.lanTotal();
                wan += u.split.wanTotal();
                anySplit = true;
            }
        }
        String from = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                .format(new Date(rangeStart));
        int sourceRes;
        if (AppUsageRepository.lastFromSystemStats) {
            sourceRes = R.string.source_system;
        } else if (Compat.isLegacyUsage()) {
            sourceRes = R.string.source_legacy;
        } else {
            sourceRes = R.string.source_fallback;
        }
        String source = getString(sourceRes);
        String q = query.trim();
        String head;
        if (q.isEmpty()) {
            head = getString(R.string.summary_head_fmt, from, data.size(), withTraffic);
        } else {
            head = getString(R.string.summary_head_filter_fmt, q, data.size(), withTraffic);
        }
        boolean granted = ShizukuController.isGranted(this);
        String splitPart;
        if (mode != MODE_BOOT) {
            splitPart = getString(R.string.summary_split_boot_only);
        } else if (!granted) {
            splitPart = getString(R.string.summary_split_need_shizuku);
        } else if (!anySplit) {
            splitPart = getString(R.string.summary_split_pending);
        } else {
            splitPart = getString(R.string.summary_split_fmt, Fmt.volume(lan), Fmt.volume(wan));
        }
        boolean sourceOk = AppUsageRepository.lastFromSystemStats;
        // 兜底数据明显不全，用琥珀色提示，避免误以为应用真的没跑流量
        tvSummaryHead.setText(head);
        tvSummaryHead.setTextColor(sourceOk ? 0xFFB8C0CC : 0xFFF3B84B);
        tvSummarySource.setVisibility(View.VISIBLE);
        tvSummarySource.setText(source);
        tvSummarySource.setTextColor(sourceOk ? 0xFF8CEFD4 : 0xFFF3B84B);
        tvSummarySource.setBackgroundResource(sourceOk ? R.drawable.bg_usage_tag : R.drawable.bg_usage_tag_warn);
        tvSummaryTotal.setText(Fmt.volume(rx + tx));
        tvSummaryRx.setText(Fmt.volume(rx));
        tvSummaryTx.setText(Fmt.volume(tx));
        tvSummarySplit.setText(splitPart);
        boolean splitReady = mode == MODE_BOOT && granted && anySplit;
        tvSummarySplit.setTextColor(splitReady ? 0xFFC9D1DB : 0xFF8D96A3);
    }

    private void toastLegacy() {
        Toast.makeText(this, R.string.toast_usage_legacy, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------ 应用详情

    private SpannableStringBuilder arrowLine(long rx, long tx) {
        String down = "↓ " + Fmt.volume(rx);
        String up = "↑ " + Fmt.volume(tx);
        String line = down + "　" + up;
        SpannableStringBuilder rich = new SpannableStringBuilder(line);
        rich.setSpan(new ForegroundColorSpan(0xFF8AD4FF), 0, down.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        rich.setSpan(new ForegroundColorSpan(0xFFFFA47C), down.length() + 1, line.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return rich;
    }

    private void showAppDialog(final AppUsageRepository.AppUsage u) {
        selectedPkg = u.packageName;

        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_app_usage);
        dialog.setCanceledOnTouchOutside(true);

        ImageView icon = dialog.findViewById(R.id.dlg_icon);
        if (u.icon != null) {
            icon.setImageDrawable(u.icon);
        } else {
            icon.setImageResource(android.R.drawable.sym_def_app_icon);
        }

        TextView name = dialog.findViewById(R.id.dlg_name);
        name.setText(nameOf(u));

        TextView pkg = dialog.findViewById(R.id.dlg_pkg);
        String pkgText = u.packageName;
        if (u.shared) pkgText = pkgText + " · " + getString(R.string.dialog_uid_shared);
        pkg.setText(pkgText);

        TextView type = dialog.findViewById(R.id.dlg_type);
        if (u.system) {
            type.setText(R.string.type_system);
            type.setBackgroundResource(R.drawable.bg_usage_tag_neutral);
            type.setTextColor(0xFFB8C0CC);
        } else {
            type.setText(R.string.type_user);
            type.setBackgroundResource(R.drawable.bg_usage_tag);
            type.setTextColor(0xFF8CEFD4);
        }

        ((TextView) dialog.findViewById(R.id.dlg_total)).setText(Fmt.volume(u.total()));
        ((TextView) dialog.findViewById(R.id.dlg_rx)).setText(Fmt.volume(u.rx));
        ((TextView) dialog.findViewById(R.id.dlg_tx)).setText(Fmt.volume(u.tx));

        LinearLayout splitBoxes = dialog.findViewById(R.id.dlg_split_boxes);
        TextView splitStatus = dialog.findViewById(R.id.dlg_split_status);
        boolean showSplit = mode == MODE_BOOT && u.split != null;
        if (showSplit) {
            splitBoxes.setVisibility(View.VISIBLE);
            splitStatus.setVisibility(View.GONE);
            ((TextView) dialog.findViewById(R.id.dlg_lan_total))
                    .setText(Fmt.volume(u.split.lanTotal()));
            ((TextView) dialog.findViewById(R.id.dlg_wan_total))
                    .setText(Fmt.volume(u.split.wanTotal()));
            ((TextView) dialog.findViewById(R.id.dlg_lan_detail))
                    .setText(arrowLine(u.split.lanRx, u.split.lanTx));
            ((TextView) dialog.findViewById(R.id.dlg_wan_detail))
                    .setText(arrowLine(u.split.wanRx, u.split.wanTx));
        } else {
            splitBoxes.setVisibility(View.GONE);
            splitStatus.setVisibility(View.VISIBLE);
            String hint;
            if (mode != MODE_BOOT) {
                hint = getString(R.string.dialog_split_boot_only);
            } else if (!ShizukuController.isGranted(this)) {
                hint = getString(R.string.dialog_split_need_shizuku);
            } else {
                hint = getString(R.string.dialog_split_pending);
            }
            splitStatus.setText(hint);
        }

        dialog.findViewById(R.id.dlg_no_traffic)
                .setVisibility(u.hasTraffic() ? View.GONE : View.VISIBLE);

        final Button close = dialog.findViewById(R.id.dlg_close);
        close.setOnClickListener(v -> dialog.dismiss());

        // 关掉弹窗后把焦点还给列表，否则遥控器会失去落点
        dialog.setOnDismissListener(d -> {
            if (list != null) list.requestFocus();
        });

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.66f);
        }
        dialog.show();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int screenW = getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(screenW - (int) (40 * density), (int) (560 * density));
            if (width < (int) (280 * density)) width = screenW - (int) (24 * density);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
        }
        try {
            Fonts.apply(this, dialog.getWindow().getDecorView());
        } catch (Throwable ignored) {
        }
        close.requestFocus();
    }

    // ------------------------------------------------------------ adapter

    private class Adapter extends BaseAdapter {

        @Override
        public int getCount() {
            return data.size();
        }

        @Override
        public Object getItem(int position) {
            return data.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(AppUsageActivity.this)
                        .inflate(R.layout.item_app, parent, false);
            }
            AppUsageRepository.AppUsage u = data.get(position);

            ImageView icon = v.findViewById(R.id.iv_icon);
            TextView name = v.findViewById(R.id.tv_name);
            TextView pkg = v.findViewById(R.id.tv_pkg);
            TextView total = v.findViewById(R.id.tv_total);
            TextView detail = v.findViewById(R.id.tv_detail);
            TextView split = v.findViewById(R.id.tv_split);

            if (u.icon != null) {
                icon.setImageDrawable(u.icon);
            } else {
                icon.setImageResource(android.R.drawable.sym_def_app_icon);
            }
            name.setTypeface(Fonts.bold(AppUsageActivity.this));
            pkg.setTypeface(Fonts.regular(AppUsageActivity.this));
            total.setTypeface(Fonts.bold(AppUsageActivity.this));
            detail.setTypeface(Fonts.regular(AppUsageActivity.this));
            split.setTypeface(Fonts.regular(AppUsageActivity.this));

            name.setText(nameOf(u));
            String pkgText = u.packageName;
            if (u.shared) pkgText = pkgText + getString(R.string.item_shared_suffix);
            pkg.setText(pkgText);

            // 流量总和放主位，上下行细分放次位；本期没流量的应用降低层级但仍保持可读
            boolean has = u.hasTraffic();
            name.setTextColor(has ? 0xFFF4F1EA : 0xFF8F9BA8);
            pkg.setTextColor(has ? 0xFF8D96A3 : 0xFF788491);
            total.setTextColor(has ? 0xFFF4F1EA : 0xFF8793A0);
            detail.setTextColor(has ? 0xFFAAB4C2 : 0xFF8793A0);
            total.setText(has ? Fmt.volume(u.total()) : "0 B");
            if (has) {
                String down = "↓ " + Fmt.volume(u.rx);
                String up = "↑ " + Fmt.volume(u.tx);
                String line = down + "　" + up;
                SpannableStringBuilder rich = new SpannableStringBuilder(line);
                rich.setSpan(new ForegroundColorSpan(0xFF8AD4FF), 0, down.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                rich.setSpan(new ForegroundColorSpan(0xFFFFA47C), down.length() + 1, line.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                detail.setText(rich);
            } else {
                detail.setText(R.string.item_no_traffic);
            }

            if (mode == MODE_BOOT) {
                split.setVisibility(View.VISIBLE);
                if (has && u.split != null) {
                    split.setText(getString(R.string.item_split_fmt,
                            Fmt.volume(u.split.lanTotal()), Fmt.volume(u.split.wanTotal())));
                    split.setTextColor(0xFFAFC3D6);
                } else {
                    split.setText(R.string.item_split_empty);
                    split.setTextColor(has ? 0xFF8C99A7 : 0xFF8793A0);
                }
            } else {
                split.setVisibility(View.GONE);
            }

            return v;
        }
    }
}