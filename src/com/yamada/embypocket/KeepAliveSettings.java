package com.yamada.embypocket;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Bottom-sheet editor for one server's automatic keep-alive schedule. */
public final class KeepAliveSettings {
    private static final int SEARCH_LIMIT = 30;

    private KeepAliveSettings() {}

    public static void show(Context context, Server server) {
        KeepAliveJobs.Config saved = KeepAliveJobs.config(context, server);
        Dialog sheet = new Dialog(context);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Context ui = context;

        LinearLayout box = vertical(ui);
        int pad = Ui.dp(ui, 20);
        box.setPadding(pad, Ui.dp(ui, 18), pad, Ui.dp(ui, 14));
        box.setBackground(Ui.round(Ui.CARD, Ui.dp(ui, 24)));

        LinearLayout head = new LinearLayout(ui);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = vertical(ui);
        TextView title = text(ui, "自动保号", 20, Ui.TEXT, true);
        titles.addView(title);
        TextView subtitle = text(ui, server.label() + " · 仅保存在本机", 12, Ui.TEXT_MUTE, false);
        subtitle.setPadding(0, Ui.dp(ui, 4), 0, 0);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(subtitle);
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        TextView close = text(ui, "关闭", 13, Ui.TEXT_DIM, false);
        close.setGravity(Gravity.CENTER);
        close.setMinHeight(Ui.dp(ui, 38));
        close.setPadding(Ui.dp(ui, 12), 0, Ui.dp(ui, 12), 0);
        close.setBackground(Ui.round(Ui.alpha(Ui.TEXT, .07f), Ui.dp(ui, 19)));
        close.setOnClickListener(v -> sheet.dismiss());
        head.addView(close, new LinearLayout.LayoutParams(-2, Ui.dp(ui, 38)));
        box.addView(head);

        ScrollView scroll = new ScrollView(ui);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(false);
        LinearLayout form = vertical(ui);
        form.setPadding(0, Ui.dp(ui, 14), 0, 0);
        scroll.addView(form, new FrameLayout.LayoutParams(-1, -2));

        // ---- enable
        LinearLayout enableCard = card(ui);
        Switch enabled = new Switch(ui);
        enabled.setText("启用自动保号");
        enabled.setTextSize(15);
        enabled.setTextColor(Ui.TEXT);
        enabled.setMinHeight(Ui.dp(ui, 48));
        enabled.setChecked(saved.enabled);
        tint(enabled);
        enableCard.addView(enabled, new LinearLayout.LayoutParams(-1, -2));
        TextView enableHint = text(ui, "到点由系统在后台静音拉流并回传，不打断、不出声。", 11, Ui.TEXT_MUTE, false);
        enableHint.setPadding(0, 0, 0, Ui.dp(ui, 2));
        enableCard.addView(enableHint);
        form.addView(enableCard, full());

        // ---- cycle or calendar-month rule
        section(form, ui, "运行规则");
        final boolean[] monthlyMode = {saved.monthlyMode};
        LinearLayout ruleModes = new LinearLayout(ui);
        ruleModes.setPadding(Ui.dp(ui, 4), Ui.dp(ui, 4), Ui.dp(ui, 4), Ui.dp(ui, 4));
        ruleModes.setBackground(Ui.round(Ui.alpha(Ui.TEXT, .05f), Ui.dp(ui, 15)));
        TextView intervalMode = text(ui, "按距上次观看", 13, Ui.TEXT_DIM, false);
        TextView calendarMode = text(ui, "自然月累计", 13, Ui.TEXT_DIM, false);
        TextView[] ruleModeViews = {intervalMode, calendarMode};
        final Runnable[] paintMonthlyLayoutRef = new Runnable[1];
        Runnable paintRuleModes = () -> {
            for (int i = 0; i < ruleModeViews.length; i++) {
                boolean selected = monthlyMode[0] == (i == 1);
                ruleModeViews[i].setTextColor(selected ? Ui.ACCENT : Ui.TEXT_DIM);
                ruleModeViews[i].setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
                ruleModeViews[i].setBackground(Ui.round(selected ? Ui.alpha(Ui.ACCENT, .16f) : Color.TRANSPARENT,
                        Ui.dp(ui, 12)));
            }
        };
        for (int i = 0; i < ruleModeViews.length; i++) {
            final boolean chooseMonthly = i == 1;
            TextView option = ruleModeViews[i];
            option.setGravity(Gravity.CENTER);
            option.setMinHeight(Ui.dp(ui, 40));
            option.setOnClickListener(v -> {
                monthlyMode[0] = chooseMonthly;
                paintRuleModes.run();
                if (paintMonthlyLayoutRef[0] != null) paintMonthlyLayoutRef[0].run();
            });
            ruleModes.addView(option, new LinearLayout.LayoutParams(0, Ui.dp(ui, 40), 1));
        }
        form.addView(ruleModes, full());
        final int[] monthlyGoalSeed = {saved.monthlyGoalMinutes > 0 ? saved.monthlyGoalMinutes : 360};
        LinearLayout monthlyGoalBox = vertical(ui);
        TextView monthlyGoalLabel = text(ui, "本月累计目标（分钟）", 12, Ui.TEXT_DIM, false);
        monthlyGoalBox.addView(monthlyGoalLabel);
        EditText monthlyGoal = numberField(ui, String.valueOf(monthlyGoalSeed[0]), "分钟");
        monthlyGoal.setContentDescription("本月累计播放目标，分钟");
        monthlyGoalBox.addView(monthlyGoal, full());
        form.addView(monthlyGoalBox, full());

        final int days = saved.days > 0 ? saved.days : 23;
        // An explicitly chosen custom cycle stays selected, even when its number is 23 or 30.
        final int[] preset = {saved.customCycle ? 2 : days == 23 ? 0 : days == 30 ? 1 : 2};
        LinearLayout segments = new LinearLayout(ui);
        segments.setPadding(Ui.dp(ui, 4), Ui.dp(ui, 4), Ui.dp(ui, 4), Ui.dp(ui, 4));
        segments.setBackground(Ui.round(Ui.alpha(Ui.TEXT, .05f), Ui.dp(ui, 15)));
        EditText custom = numberField(ui, String.valueOf(days), "天数");
        final TextView[] customHintRef = new TextView[1];
        String[] segmentLabels = {"23 天", "30 天", "自定义"};
        TextView[] segmentViews = new TextView[3];
        Runnable paint = () -> {
            for (int i = 0; i < 3; i++) {
                boolean on = preset[0] == i;
                segmentViews[i].setTextColor(on ? Ui.ACCENT : Ui.TEXT_DIM);
                segmentViews[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
                segmentViews[i].setBackground(Ui.round(on ? Ui.alpha(Ui.ACCENT, .16f) : Color.TRANSPARENT, Ui.dp(ui, 12)));
            }
            custom.setVisibility(preset[0] == 2 ? View.VISIBLE : View.GONE);
            if (customHintRef[0] != null) customHintRef[0].setVisibility(preset[0] == 2 ? View.VISIBLE : View.GONE);
        };
        for (int i = 0; i < 3; i++) {
            final int index = i;
            TextView segment = text(ui, segmentLabels[i], 13, Ui.TEXT_DIM, false);
            segment.setGravity(Gravity.CENTER);
            segment.setMinHeight(Ui.dp(ui, 40));
            segment.setContentDescription(segmentLabels[i] + (preset[0] == i ? "，已选择" : ""));
            segment.setOnClickListener(v -> {
                preset[0] = index;
                if (index < 2) custom.setText(index == 0 ? "23" : "30");
                paint.run();
            });
            segmentViews[i] = segment;
            segments.addView(segment, new LinearLayout.LayoutParams(0, Ui.dp(ui, 40), 1));
        }
        form.addView(segments, full());
        form.addView(custom, full());
        TextView customHint = text(ui, "自定义周期，天数范围 1–365", 11, Ui.TEXT_MUTE, false);
        customHint.setPadding(Ui.dp(ui, 4), Ui.dp(ui, 2), 0, 0);
        form.addView(customHint);
        customHintRef[0] = customHint;
        paint.run();

        // ---- lead + duration side by side
        section(form, ui, "触发与播放");
        LinearLayout pair = new LinearLayout(ui);
        LinearLayout leadBox = vertical(ui);
        TextView leadLabel = text(ui, "提前开始（天）", 12, Ui.TEXT_DIM, false);
        leadBox.addView(leadLabel);
        EditText lead = numberField(ui, String.valueOf(Math.min(saved.leadDays, saved.days - 1)), "");
        lead.setContentDescription("提前开始天数");
        leadBox.addView(lead, full());
        LinearLayout durationBox = vertical(ui);
        TextView durationLabel = text(ui, "最少播放（分钟）", 12, Ui.TEXT_DIM, false);
        durationBox.addView(durationLabel);
        EditText minutes = numberField(ui, String.valueOf(saved.minutes > 0 ? saved.minutes : 10), "");
        minutes.setContentDescription("最少实际播放时长，分钟");
        durationBox.addView(minutes, full());
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -2, 1);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -2, 1);
        rightLp.leftMargin = Ui.dp(ui, 10);
        pair.addView(leadBox, leftLp);
        pair.addView(durationBox, rightLp);
        form.addView(pair, full());
        TextView explain = text(ui, "周期 23 天、提前 3 天：成功后第 20 天起开始尝试。播放时长按真实推进计，不足会重试。",
                11, Ui.TEXT_MUTE, false);
        explain.setPadding(Ui.dp(ui, 2), Ui.dp(ui, 8), 0, 0);
        form.addView(explain);
        paintMonthlyLayoutRef[0] = () -> {
            boolean monthly = monthlyMode[0];
            if (monthly) {
                segments.setVisibility(View.GONE);custom.setVisibility(View.GONE);
                customHint.setVisibility(View.GONE);monthlyGoalBox.setVisibility(View.VISIBLE);
                leadBox.setVisibility(View.GONE);durationLabel.setText("单次播放（分钟）");
                explain.setText("按手机本地自然月累计；每段播放回传成功后计入，前台观影也计入。未达目标时每小时继续补足。最大单次播放 120 分钟。");
            } else {
                segments.setVisibility(View.VISIBLE);monthlyGoalBox.setVisibility(View.GONE);
                leadBox.setVisibility(View.VISIBLE);durationLabel.setText("最少播放（分钟）");
                paint.run();
                explain.setText("周期 23 天、提前 3 天：成功后第 20 天起开始尝试。播放时长按真实推进计，不足会重试。");
            }
        };
        paintRuleModes.run();paintMonthlyLayoutRef[0].run();

        // ---- network
        LinearLayout network = card(ui);
        Switch wifiOnly = new Switch(ui);
        wifiOnly.setText("仅不计费网络");
        wifiOnly.setTextSize(14);
        wifiOnly.setTextColor(Ui.TEXT);
        wifiOnly.setMinHeight(Ui.dp(ui, 46));
        wifiOnly.setChecked(saved.wifiOnly);
        tint(wifiOnly);
        network.addView(wifiOnly, new LinearLayout.LayoutParams(-1, -2));
        TextView netHint = text(ui, "通常为 Wi‑Fi；关闭后移动数据也会运行。", 11, Ui.TEXT_MUTE, false);
        network.addView(netHint);
        form.addView(network, full());

        // ---- item or full series
        section(form, ui, "保号内容");
        final boolean[] seriesMode = {saved.seriesMode};
        final Item[] picked = {new Item(clean(saved.itemId), clean(saved.itemName), saved.seriesMode)};
        final EditText itemId = numberlessField(ui);
        itemId.setText(picked[0].id);
        itemId.setHint("项目 ID");
        itemId.setVisibility(View.GONE);
        LinearLayout sourceModes = new LinearLayout(ui);
        sourceModes.setPadding(Ui.dp(ui, 4), Ui.dp(ui, 4), Ui.dp(ui, 4), Ui.dp(ui, 4));
        sourceModes.setBackground(Ui.round(Ui.alpha(Ui.TEXT, .05f), Ui.dp(ui, 15)));
        TextView singleMode = text(ui, "影片 / 单集", 13, Ui.TEXT_DIM, false);
        TextView seriesModeButton = text(ui, "整部剧", 13, Ui.TEXT_DIM, false);
        TextView[] sourceModeViews = {singleMode, seriesModeButton};
        final TextView[] itemTitleRef = new TextView[1];
        final TextView[] itemMetaRef = new TextView[1];
        Runnable paintSourceMode = () -> {
            for (int i = 0; i < sourceModeViews.length; i++) {
                boolean selected = seriesMode[0] == (i == 1);
                sourceModeViews[i].setTextColor(selected ? Ui.ACCENT : Ui.TEXT_DIM);
                sourceModeViews[i].setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
                sourceModeViews[i].setBackground(Ui.round(selected ? Ui.alpha(Ui.ACCENT, .16f) : Color.TRANSPARENT,
                        Ui.dp(ui, 12)));
            }
        };
        for (int i = 0; i < sourceModeViews.length; i++) {
            final boolean chooseSeries = i == 1;
            TextView option = sourceModeViews[i];
            option.setGravity(Gravity.CENTER);
            option.setMinHeight(Ui.dp(ui, 40));
            option.setOnClickListener(v -> {
                if (seriesMode[0] == chooseSeries) return;
                seriesMode[0] = chooseSeries;
                picked[0] = new Item("", "", chooseSeries);
                itemId.setText("");
                paintSourceMode.run();
                paintItem(itemTitleRef[0], itemMetaRef[0], picked[0]);
            });
            sourceModes.addView(option, new LinearLayout.LayoutParams(0, Ui.dp(ui, 40), 1));
        }
        form.addView(sourceModes, full());
        paintSourceMode.run();
        LinearLayout itemCard = card(ui);
        TextView itemTitle = text(ui, "", 15, Ui.TEXT, true);
        itemTitleRef[0] = itemTitle;
        itemTitle.setMaxLines(2);
        itemTitle.setEllipsize(TextUtils.TruncateAt.END);
        itemCard.addView(itemTitle);
        TextView itemMeta = text(ui, "", 11, Ui.TEXT_MUTE, false);
        itemMetaRef[0] = itemMeta;
        itemMeta.setPadding(0, Ui.dp(ui, 4), 0, 0);
        itemMeta.setMaxLines(1);
        itemMeta.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        itemCard.addView(itemMeta);
        LinearLayout itemTools = new LinearLayout(ui);
        itemTools.setPadding(0, Ui.dp(ui, 10), 0, 0);
        TextView pick = pill(ui, "选择影片或整部剧", false);
        pick.setOnClickListener(v -> showPicker(ui, server, item -> {
            picked[0] = item;
            seriesMode[0] = item.series;
            itemId.setText(item.id);
            itemId.setError(null);
            paintSourceMode.run();
            paintItem(itemTitle, itemMeta, picked[0]);
        }));
        itemTools.addView(pick, new LinearLayout.LayoutParams(0, Ui.dp(ui, 40), 1));
        TextView manual = pill(ui, "手填 ID", false);
        LinearLayout.LayoutParams manualLp = new LinearLayout.LayoutParams(0, Ui.dp(ui, 40), 1);
        manualLp.leftMargin = Ui.dp(ui, 8);
        itemTools.addView(manual, manualLp);
        itemCard.addView(itemTools);
        LinearLayout.LayoutParams idLp = full();
        idLp.topMargin = Ui.dp(ui, 8);
        itemCard.addView(itemId, idLp);
        manual.setOnClickListener(v -> {
            boolean show = itemId.getVisibility() != View.VISIBLE;
            itemId.setVisibility(show ? View.VISIBLE : View.GONE);
            manual.setText(show ? "收起 ID" : "手填 ID");
            if (show) {
                itemId.requestFocus();
                itemId.setSelection(itemId.getText().length());
            }
        });
        itemId.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String value = clean(s);
                if (!value.equals(picked[0].id)) picked[0] = new Item(value, "", seriesMode[0]);
                paintItem(itemTitle, itemMeta, picked[0]);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        paintItem(itemTitle, itemMeta, picked[0]);
        form.addView(itemCard, full());

        // ---- status
        section(form, ui, "运行状态");
        LinearLayout statusCard = card(ui);
        final TextView statusValue = text(ui, clean(saved.status).isEmpty() ? "暂无记录" : clean(saved.status), 12, Ui.TEXT, false);
        statusValue.setGravity(Gravity.END);
        LinearLayout statusLine = new LinearLayout(ui);
        statusLine.setGravity(Gravity.CENTER_VERTICAL);
        statusLine.setPadding(0, Ui.dp(ui, 5), 0, Ui.dp(ui, 5));
        statusLine.addView(text(ui, "状态", 12, Ui.TEXT_MUTE, false), new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(0, -2, 1);
        svLp.leftMargin = Ui.dp(ui, 12);
        statusLine.addView(statusValue, svLp);
        statusCard.addView(statusLine);
        final android.widget.ProgressBar bar = new android.widget.ProgressBar(ui, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.alpha(Ui.TEXT, .12f)));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, Ui.dp(ui, 5));
        barLp.topMargin = Ui.dp(ui, 2);
        barLp.bottomMargin = Ui.dp(ui, 6);
        statusCard.addView(bar, barLp);
        final LinearLayout cycleStatusRow = statusRow(ui, "周期", saved.days + " 天 · 提前 " + Math.min(saved.leadDays, saved.days - 1) + " 天", Ui.TEXT_DIM);
        statusCard.addView(cycleStatusRow);
        LinearLayout monthlyStatusRow = new LinearLayout(ui);
        monthlyStatusRow.setGravity(Gravity.CENTER_VERTICAL);
        monthlyStatusRow.setPadding(0, Ui.dp(ui, 5), 0, Ui.dp(ui, 5));
        monthlyStatusRow.addView(text(ui, "本月累计", 12, Ui.TEXT_MUTE, false), new LinearLayout.LayoutParams(-2, -2));
        final TextView monthlyStatusValue = text(ui, "", 12, Ui.TEXT_DIM, false);
        monthlyStatusValue.setGravity(Gravity.END);
        monthlyStatusRow.addView(monthlyStatusValue, new LinearLayout.LayoutParams(0, -2, 1));
        statusCard.addView(monthlyStatusRow);
        final LinearLayout lastRow = statusRow(ui, "上次成功", date(ui, saved.lastSuccess), Ui.TEXT_DIM);
        statusCard.addView(lastRow);
        final LinearLayout nextRow = statusRow(ui, "下次计划", saved.enabled ? date(ui, saved.nextDue) : "未启用", Ui.TEXT_DIM);
        statusCard.addView(nextRow);
        final TextView diag = text(ui, "", 11, Ui.TEXT_MUTE, false);
        diag.setVisibility(View.GONE);
        diag.setPadding(0, Ui.dp(ui, 6), 0, 0);
        statusCard.addView(diag);
        final TextView interrupt = pill(ui, "中断保号", false);
        interrupt.setTextColor(Ui.errorText(ui));
        interrupt.setBackground(Ui.round(Ui.alpha(Ui.errorText(ui), .14f), Ui.dp(ui, 15)));
        LinearLayout.LayoutParams intLp = new LinearLayout.LayoutParams(-1, Ui.dp(ui, 42));
        intLp.topMargin = Ui.dp(ui, 10);
        interrupt.setVisibility(KeepAliveJobs.running(server) ? View.VISIBLE : View.GONE);
        interrupt.setOnClickListener(v -> {
            boolean stopped = KeepAliveJobs.stop(ui, server);
            interrupt.setVisibility(View.GONE);
            toast(ui, stopped ? "已中断，本周期稍后重试" : "当前没有在运行");
        });
        TextView probe = pill(ui, "检测这个服务器能否播放", false);
        LinearLayout.LayoutParams probeLp = new LinearLayout.LayoutParams(-1, Ui.dp(ui, 42));
        probeLp.topMargin = Ui.dp(ui, 8);
        probe.setOnClickListener(v -> {
            diag.setVisibility(View.VISIBLE);
            diag.setText("正在向服务器查询…");
            new Thread(() -> {
                String result = KeepAliveProbe.inspect(server, clean(itemId.getText()), seriesMode[0]);
                diag.post(() -> diag.setText(result));
            }, "keep-alive-probe").start();
        });
        statusCard.addView(probe, probeLp);
        statusCard.addView(interrupt, intLp);
        form.addView(statusCard, full());

        final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable refresh = new Runnable() {
            @Override public void run() {
                if (!sheet.isShowing()) return;
                String live = KeepAliveJobs.liveStatus(server);
                KeepAliveJobs.Config currentConfig = KeepAliveJobs.config(ui, server);
                long[] p = currentConfig.monthlyMode
                        ? KeepAliveJobs.monthlyProgress(ui, server) : KeepAliveJobs.progress(ui, server);
                if (!live.isEmpty()) {
                    statusValue.setText(live);
                    statusValue.setTextColor(Ui.TEXT);
                } else {
                    statusValue.setText(clean(KeepAliveJobs.config(ui, server).status));
                    statusValue.setTextColor(Ui.TEXT);
                }
                cycleStatusRow.setVisibility(currentConfig.monthlyMode ? View.GONE : View.VISIBLE);
                monthlyStatusRow.setVisibility(currentConfig.monthlyMode ? View.VISIBLE : View.GONE);
                if (currentConfig.monthlyMode)
                    monthlyStatusValue.setText((p[0] / 60_000L) + " / " + (p[1] / 60_000L) + " 分钟");
                ((TextView) lastRow.getChildAt(1)).setText(date(ui, currentConfig.lastSuccess));
                ((TextView) nextRow.getChildAt(1)).setText(currentConfig.enabled
                        ? date(ui, currentConfig.nextDue) : "未启用");
                bar.setVisibility(p[2] > 0 ? View.VISIBLE : View.GONE);
                if (p[1] > 0) bar.setProgress((int) Math.min(1000, p[0] * 1000 / p[1]));
                interrupt.setVisibility(KeepAliveJobs.running(server) ? View.VISIBLE : View.GONE);
                ticker.postDelayed(this, 1000);
            }
        };
        ticker.post(refresh);
        sheet.setOnDismissListener(d -> ticker.removeCallbacksAndMessages(null));
        TextView note = text(ui, "自然月目标按手机本地月份累计，只统计本 App 内已获服务器确认的实际播放；其他客户端的观看时长不会自动同步。"
                + "整部剧会按季、集顺序续播，播到最后一集后从第一集循环；每次到期播放设定时长后暂停，下一周期接着播。"
                + "月度模式遇到前台播放时会暂缓后台任务。系统可能延后执行；"
                + "播放成功只代表回传被接受，续期以服务器为准，可能更新该条目的观看记录。",
                11, Ui.TEXT_MUTE, false);
        note.setPadding(Ui.dp(ui, 2), Ui.dp(ui, 10), 0, Ui.dp(ui, 2));
        form.addView(note);

        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        box.addView(scroll, scrollLp);

        // ---- actions
        LinearLayout actions = new LinearLayout(ui);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, Ui.dp(ui, 12), 0, 0);
        TextView run = pill(ui, "立即运行", false);
        run.setOnClickListener(v -> {
            if (clean(itemId.getText()).isEmpty() && clean(picked[0].id).isEmpty()) {
                itemId.setVisibility(View.VISIBLE);
                itemId.requestFocus();
                itemId.setError(seriesMode[0] ? "先选择要播放的剧集" : "先选择要播放的影片");
                return;
            }
            confirmRun(ui, sheet, () -> save(context, server, sheet, enabled, wifiOnly, preset[0], custom,
                    lead, minutes, monthlyGoal, monthlyMode[0], itemId, picked[0], seriesMode[0], true));
        });
        actions.addView(run, new LinearLayout.LayoutParams(0, Ui.dp(ui, 46), 1));
        TextView cancel = pill(ui, "取消", false);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(0, Ui.dp(ui, 46), 1);
        cancelLp.leftMargin = Ui.dp(ui, 8);
        cancel.setOnClickListener(v -> sheet.dismiss());
        actions.addView(cancel, cancelLp);
        TextView save = pill(ui, "保存", true);
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(0, Ui.dp(ui, 46), 1);
        saveLp.leftMargin = Ui.dp(ui, 8);
        save.setOnClickListener(v -> save(context, server, sheet, enabled, wifiOnly, preset[0], custom,
                lead, minutes, monthlyGoal, monthlyMode[0], itemId, picked[0], seriesMode[0], false));
        actions.addView(save, saveLp);
        box.addView(actions);

        sheet.setContentView(box);
        Window window = sheet.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        sheet.show();
        if (window != null) {
            int width = Math.min(Ui.dp(ui, 480), ui.getResources().getDisplayMetrics().widthPixels - Ui.dp(ui, 20));
            int height = Math.min(Ui.dp(ui, 620), Math.round(ui.getResources().getDisplayMetrics().heightPixels * 0.9f));
            window.setLayout(width, height);
        }
    }

    private static void paintItem(TextView title, TextView meta, Item item) {
        if (item == null || clean(item.id).isEmpty()) {
            title.setText(item != null && item.series ? "尚未选择剧集" : "尚未选择影片");
            title.setTextColor(Ui.TEXT_MUTE);
            meta.setText("选择影片、单集或整部剧");
            return;
        }
        title.setTextColor(Ui.TEXT);
        title.setText(clean(item.name).isEmpty() ? (item.series ? "已填写剧集 ID" : "已填写项目 ID") : item.name);
        meta.setText(clean(item.name).isEmpty() ? item.id : "ID " + item.id);
    }

    private static void confirmRun(Context ui, Dialog parent, Runnable action) {
        new AlertDialog.Builder(ui, Ui.alertTheme(ui))
                .setTitle("立即运行一次？")
                .setMessage("会保存当前设置并马上开始静音拉流，可能更新该条目的观看记录与播放进度。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始", (d, which) -> {
                    parent.dismiss();
                    action.run();
                }).show();
    }

    private static void save(Context context, Server server, Dialog sheet, Switch enabled, Switch wifiOnly,
                             int preset, EditText custom, EditText lead, EditText minutes,
                             EditText monthlyGoal, boolean monthlyMode, EditText itemId,
                             Item picked, boolean seriesMode, boolean run) {
        if (enabled.isChecked() && (!server.signedIn() || clean(server.userId).isEmpty())) {
            toast(context, "请先登录此服务器再启用保号");
            return;
        }
        KeepAliveJobs.Config config = KeepAliveJobs.config(context, server);
        int days = monthlyMode ? config.days : preset == 0 ? 23 : preset == 1 ? 30 : positive(custom, 365);
        if (days == 0) return;
        int leadDays=config.leadDays;
        if(!monthlyMode){
            leadDays=-1;
            try{leadDays=Integer.parseInt(clean(lead.getText()));}catch(NumberFormatException ignored){}
            if(leadDays<0||leadDays>=days){
                lead.requestFocus();lead.setError("请输入 0–"+(days-1));return;
            }
        }
        int duration = positive(minutes, 120);
        if (duration == 0) return;
        int goal=monthlyMode?positive(monthlyGoal,44640):config.monthlyGoalMinutes;
        if(goal==0)return;
        String id = clean(itemId.getText());
        if (id.isEmpty()) id = clean(picked.id);
        if (enabled.isChecked() && id.isEmpty()) {
            itemId.setVisibility(View.VISIBLE);
            itemId.requestFocus();
            itemId.setError(seriesMode ? "请选择整部剧或填写剧集 ID" : "请选择影片、单集或填写项目 ID");
            return;
        }
        config.enabled = enabled.isChecked();
        config.wifiOnly = wifiOnly.isChecked();
        config.days = days;
        config.customCycle = monthlyMode ? config.customCycle : preset == 2;
        config.leadDays = leadDays;
        config.minutes = duration;
        config.monthlyMode = monthlyMode;
        config.monthlyGoalMinutes = goal;
        config.itemId = id;
        config.itemName = id.equals(picked.id) ? picked.name : "";
        config.seriesMode = seriesMode;
        KeepAliveJobs.save(context, server, config, !run);
        sheet.dismiss();
        if (run) {
            boolean started = KeepAliveJobs.runNow(context, server);
            KeepAliveJobs.Config now=KeepAliveJobs.config(context,server);
            toast(context, started ? "已开始后台播放，可在保号设置里中断"
                    : monthlyMode&&now.monthlyCreditedMs>=now.monthlyGoalMinutes*60_000L
                        ? "本月累计目标已完成，下月继续"
                        : "无法立即开始：请检查登录、片源和网络");
            return;
        }
        KeepAliveJobs.Config now = KeepAliveJobs.config(context, server);
        toast(context, !now.enabled ? "已关闭自动保号"
                : now.nextDue > System.currentTimeMillis()
                    ? "已保存 · 下次 " + date(context, now.nextDue)
                    : "已保存，正在后台执行");
    }

    // ------------------------------------------------------------------ building blocks

    private static LinearLayout vertical(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    private static LinearLayout.LayoutParams full() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = 0;
        return lp;
    }

    private static TextView text(Context c, String value, float size, int color, boolean bold) {
        TextView v = new TextView(c);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setIncludeFontPadding(false);
        if (bold) v.setTypeface(null, Typeface.BOLD);
        return v;
    }

    private static void section(LinearLayout form, Context c, String label) {
        TextView view = text(c, label, 12, Ui.TEXT_MUTE, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(c, 18);
        lp.bottomMargin = Ui.dp(c, 8);
        lp.leftMargin = Ui.dp(c, 2);
        form.addView(view, lp);
    }

    private static LinearLayout card(Context c) {
        LinearLayout box = vertical(c);
        int pad = Ui.dp(c, 14);
        box.setPadding(pad, Ui.dp(c, 12), pad, Ui.dp(c, 12));
        box.setBackground(Ui.round(Ui.alpha(Ui.TEXT, .05f), Ui.dp(c, 18)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(c, 4);
        box.setLayoutParams(lp);
        return box;
    }

    private static TextView pill(Context c, String label, boolean primary) {
        TextView v = text(c, label, 14, primary ? Ui.ACCENT : Ui.TEXT, primary);
        v.setGravity(Gravity.CENTER);
        v.setMinHeight(Ui.dp(c, 44));
        v.setBackground(Ui.round(primary ? Ui.alpha(Ui.ACCENT, .16f) : Ui.alpha(Ui.TEXT, .07f), Ui.dp(c, 15)));
        v.setContentDescription(label);
        return v;
    }

    private static LinearLayout statusRow(Context c, String label, String value, int color) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(c, 5), 0, Ui.dp(c, 5));
        TextView left = text(c, label, 12, Ui.TEXT_MUTE, false);
        TextView right = text(c, value, 12, color, false);
        right.setGravity(Gravity.END);
        right.setSingleLine(true);
        right.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(left, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(0, -2, 1);
        valueLp.leftMargin = Ui.dp(c, 12);
        row.addView(right, valueLp);
        return row;
    }

    private static void tint(Switch toggle) {
        android.content.res.ColorStateList colors = new android.content.res.ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{Ui.ACCENT, Ui.TEXT_MUTE});
        toggle.setThumbTintList(colors);
        toggle.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{Ui.alpha(Ui.ACCENT, .45f), Ui.alpha(Ui.TEXT, .14f)}));
    }

    private static EditText numberField(Context c, String value, String hint) {
        EditText input = new EditText(c);
        input.setTextSize(15);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.TEXT_MUTE);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(value);
        int pad = Ui.dp(c, 12);
        input.setPadding(pad, Ui.dp(c, 10), pad, Ui.dp(c, 10));
        input.setBackground(Ui.roundStroke(Ui.alpha(Ui.TEXT, .06f), Ui.dp(c, 12), Ui.dp(c, 1), Ui.alpha(Ui.TEXT, .18f)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(c, 6);
        input.setLayoutParams(lp);
        return input;
    }

    private static EditText numberlessField(Context c) {
        EditText input = new EditText(c);
        input.setTextSize(13);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.TEXT_MUTE);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        int pad = Ui.dp(c, 12);
        input.setPadding(pad, Ui.dp(c, 9), pad, Ui.dp(c, 9));
        input.setBackground(Ui.roundStroke(Ui.alpha(Ui.TEXT, .06f), Ui.dp(c, 12), Ui.dp(c, 1), Ui.alpha(Ui.TEXT, .18f)));
        return input;
    }

    private static int positive(EditText field, int maximum) {
        try {
            int value = Integer.parseInt(clean(field.getText()));
            if (value >= 1 && value <= maximum) return value;
        } catch (NumberFormatException ignored) {}
        field.requestFocus();
        field.setError("请输入 1–" + maximum + " 的整数");
        return 0;
    }

    private static String date(Context context, long millis) {
        if (millis <= 0) return "—";
        Date date = new Date(millis);
        return DateFormat.getDateFormat(context).format(date) + " "
                + DateFormat.getTimeFormat(context).format(date);
    }

    private static String clean(CharSequence text) {
        return text == null ? "" : text.toString().trim();
    }

    private static void toast(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ library picker

    private interface ItemSelection {
        void select(Item item);
    }

    private static final class Item {
        final String id;
        final String name;
        final boolean series;

        Item(String id, String name, boolean series) {
            this.id = id;
            this.name = name;
            this.series = series;
        }
    }

    private static void showPicker(Context context, Server server, ItemSelection selection) {
        if (!server.signedIn() || clean(server.userId).isEmpty()) {
            toast(context, "请先登录此服务器，或手填项目 ID");
            return;
        }
        Server snapshot = Server.fromJson(server.toJson());
        Dialog sheet = new Dialog(context);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = vertical(context);
        int pad = Ui.dp(context, 18);
        box.setPadding(pad, Ui.dp(context, 16), pad, Ui.dp(context, 14));
        box.setBackground(Ui.round(Ui.CARD, Ui.dp(context, 24)));
        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(context, "选择影片或整部剧", 19, Ui.TEXT, true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView close = pill(context, "返回", false);
        close.setOnClickListener(v -> sheet.dismiss());
        head.addView(close, new LinearLayout.LayoutParams(Ui.dp(context, 76), Ui.dp(context, 36)));
        box.addView(head);

        EditText query = numberlessField(context);
        query.setHint("搜索电影、单集或剧名");
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        LinearLayout.LayoutParams qp = full();
        qp.topMargin = Ui.dp(context, 12);
        box.addView(query, qp);
        TextView searchButton = pill(context, "搜索", true);
        LinearLayout.LayoutParams sp = full();
        sp.topMargin = Ui.dp(context, 8);
        box.addView(searchButton, sp);
        TextView message = text(context, "搜索不到时，回到上一层手填项目 ID。", 11, Ui.TEXT_MUTE, false);
        message.setPadding(Ui.dp(context, 2), Ui.dp(context, 10), 0, Ui.dp(context, 6));
        box.addView(message);
        ListView results = new ListView(context);
        results.setDivider(null);
        results.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        box.addView(results, new LinearLayout.LayoutParams(-1, Ui.dp(context, 250)));

        final List<Item> matches = new ArrayList<>();
        final ArrayAdapter<Item> adapter = new ArrayAdapter<Item>(context, android.R.layout.simple_list_item_1, matches) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView row = (TextView) super.getView(position, recycled, parent);
                Item item = getItem(position);
                row.setText(item == null ? "" : item.name);
                row.setTextColor(Ui.TEXT);
                row.setTextSize(14);
                row.setSingleLine(true);
                row.setEllipsize(TextUtils.TruncateAt.END);
                row.setMinHeight(Ui.dp(context, 44));
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10));
                return row;
            }
        };
        results.setAdapter(adapter);
        results.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= matches.size()) return;
            selection.select(matches.get(position));
            sheet.dismiss();
        });

        Runnable search = () -> {
            String term = clean(query.getText());
            if (term.isEmpty()) {
                query.setError("请输入关键词");
                query.requestFocus();
                return;
            }
            query.setError(null);
            InputMethodManager keyboard = context.getSystemService(InputMethodManager.class);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
            searchButton.setEnabled(false);
            query.setEnabled(false);
            matches.clear();
            adapter.notifyDataSetChanged();
            message.setText("正在搜索此服务器的媒体库…");
            new Thread(() -> {
                JSONObject response = EmbyApi.items(snapshot, null, "Movie,Episode,Series", SEARCH_LIMIT,
                        0, "SortName", term, "Type,ProductionYear,SeriesName,IndexNumber,ParentIndexNumber",
                        true, "Ascending");
                JSONObject data = response.optBoolean("ok") ? response.optJSONObject("json") : null;
                JSONArray rows = data == null ? null : data.optJSONArray("Items");
                List<Item> found = parseItems(rows);
                results.post(() -> {
                    if (!sheet.isShowing()) return;
                    searchButton.setEnabled(true);
                    query.setEnabled(true);
                    if (rows == null) {
                        message.setText("搜索失败，请检查连接或登录状态。");
                        return;
                    }
                    if (found.isEmpty()) {
                        message.setText("没有找到结果，换个关键词试试。");
                        return;
                    }
                    matches.clear();
                    matches.addAll(found);
                    adapter.notifyDataSetChanged();
                    message.setText(rows.length() >= SEARCH_LIMIT ? "结果较多，缩小关键词更准。" : "点选后自动填入。");
                });
            }, "keep-alive-library-search").start();
        };
        searchButton.setOnClickListener(v -> search.run());
        query.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            search.run();
            return true;
        });

        sheet.setContentView(box);
        Window window = sheet.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        sheet.show();
        if (window != null) {
            window.setLayout(Math.min(Ui.dp(context, 480), context.getResources().getDisplayMetrics().widthPixels - Ui.dp(context, 20)),
                    Math.min(Ui.dp(context, 560), Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.8f)));
        }
    }

    private static List<Item> parseItems(JSONArray rows) {
        List<Item> items = new ArrayList<>();
        if (rows == null) return items;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String id = clean(row.optString("Id"));
            String type = row.optString("Type");
            if (id.isEmpty() || row.isNull("Id") || !("Movie".equals(type) || "Episode".equals(type)
                    || "Series".equals(type))) continue;
            String name = row.isNull("Name") ? id : row.optString("Name", id);
            boolean seriesMode = "Series".equals(type);
            if (seriesMode) {
                name = "整部剧 · " + name;
            } else if ("Episode".equals(type)) {
                String series = row.isNull("SeriesName") ? "" : clean(row.optString("SeriesName"));
                int season = row.optInt("ParentIndexNumber", -1);
                int episode = row.optInt("IndexNumber", -1);
                String number = season >= 0 && episode >= 0
                        ? String.format(Locale.ROOT, "S%02dE%02d · ", season, episode) : "";
                name = "单集 · " + (series.isEmpty() ? "" : series + " · ") + number + name;
            } else {
                int year = row.optInt("ProductionYear", 0);
                name = "电影 · " + name + (year > 0 ? "（" + year + "）" : "");
            }
            items.add(new Item(id, name, seriesMode));
        }
        return items;
    }
}
