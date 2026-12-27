package io.github.devicebridge.android;

import android.app.Activity;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** Shared, local-only remote settings. A session starts only through the supplied connect action. */
public final class RemoteSettingsView extends ScrollView {
    public static final String PREFERENCES = "jinjiachong_remote";
    public static final String CONNECT_IMMEDIATELY = "connect_immediately";
    private static final int[] BIT_RATES = {12000000,8000000,6000000,4000000,2000000,1000000};
    private static final String[] RESOLUTIONS = {"原始分辨率", "自动（最长边 1920）", "1080p（短边）", "720p（短边）", "540p（短边）", "360p（短边）"};
    private static final String[] RATES = {"12Mbps", "8Mbps", "6Mbps", "4Mbps", "2Mbps", "1Mbps"};
    private final Activity activity;
    private final SharedPreferences prefs;
    private final List<Runnable> appearanceUpdates = new ArrayList<>();

    public RemoteSettingsView(Activity activity, Runnable onConnect) {
        super(activity); this.activity = activity; prefs = activity.getSharedPreferences(PREFERENCES, Activity.MODE_PRIVATE);
        setClipToPadding(false); setFillViewport(true);
        LinearLayout body = Ui.col(activity);
        body.setPadding(dp(16), dp(12), dp(16), dp(24));
        Ui.centerColumn(this, body);
        ActionButton connect = Ui.button(activity, "连接", onConnect);
        connect.setContentDescription("连接并开始远程控制");
        appearanceUpdates.add(connect::primary);
        body.addView(connect);
        LinearLayout card = group(body, "画面质量");
        settingChoice(card, "分辨率", RESOLUTIONS, bounded(prefs.getInt("resolution", 0), 5),
                selected -> prefs.edit().putInt("resolution", selected).apply());
        int rateIndex = 1; for (int i = 0; i < BIT_RATES.length; i++) if (BIT_RATES[i] == prefs.getInt("bitrate", 8000000)) rateIndex = i;
        View rate = settingChoice(card, "码率", RATES, rateIndex, selected -> prefs.edit().putInt("bitrate", BIT_RATES[selected]).apply());
        settingChoice(card, "画面比例", new String[]{"保持原始比例", "拉伸填满"}, prefs.getBoolean("stretch", false) ? 1 : 0,
                selected -> prefs.edit().putBoolean("stretch", selected == 1).apply());
        card = group(body, "显示与控制");
        settingChoice(card, "导航栏位置", new String[]{"底部", "悬浮", "不显示"}, bounded(prefs.getInt("navigation", 1), 2),
                selected -> prefs.edit().putInt("navigation", selected).apply());
        settingToggle(card, "全屏显示", prefs.getBoolean("fullscreen", false),
                (b, selected) -> prefs.edit().putBoolean("fullscreen", selected).apply());
        ToggleView off = settingToggle(card, "熄屏控制", prefs.getBoolean("screen_off", false) && !prefs.getBoolean("compatibility", false),
                (b, selected) -> prefs.edit().putBoolean("screen_off", selected).apply());
        View offRow = (View) off.getParent();
        Runnable modeUi = () -> {
            boolean compatible = prefs.getBoolean("compatibility", false);
            rate.setEnabled(!compatible); rate.setAlpha(compatible ? 0.45f : 1f);
            offRow.setEnabled(!compatible); off.setEnabled(!compatible); offRow.setAlpha(compatible ? 0.45f : 1f);
        };
        settingToggle(card, "兼容模式", prefs.getBoolean("compatibility", false), (b, selected) -> {
            SharedPreferences.Editor editor = prefs.edit().putBoolean("compatibility", selected);
            if (selected) editor.putBoolean("screen_off", false); editor.apply();
            if (selected) off.setChecked(false);
            modeUi.run();
        });
        modeUi.run();
        TextView help = Ui.label(activity, "兼容模式通过截图刷新画面，仅支持单指操作，码率和熄屏控制将停用。", 13, Ui.muted(activity));
        help.setPadding(dp(6), 0, dp(6), 0);
        appearanceUpdates.add(() -> help.setTextColor(Ui.muted(activity)));
        Ui.block(body, help, 12);
        applyAppearance();
    }

    void applyAppearance() {
        setBackgroundColor(Ui.page(activity));
        for (Runnable update : appearanceUpdates) update.run();
    }
    private static int bounded(int value, int max) { return Math.max(0, Math.min(max, value)); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout group(LinearLayout body, String label) {
        TextView heading = Ui.heading(activity, label, 15);
        heading.setPadding(dp(4), 0, 0, 0);
        Ui.block(body, heading, 18);
        LinearLayout card = Ui.card(activity, 4);
        Ui.block(body, card, 8);
        appearanceUpdates.add(() -> {
            heading.setTextColor(Ui.ink(activity));
            card.setBackground(Ui.outline(activity, Ui.surface(activity), 18, Ui.line(activity), 1));
        });
        return card;
    }

    private LinearLayout settingRow(LinearLayout card, String title) {
        if (card.getChildCount() > 0) {
            View divider = Ui.divider(activity);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, 1);
            size.leftMargin = size.rightMargin = dp(12);
            card.addView(divider, size);
            appearanceUpdates.add(() -> divider.setBackgroundColor(Ui.line(activity)));
        }
        LinearLayout row = Ui.row(activity);
        row.setMinimumHeight(dp(58));
        row.setPadding(dp(12), dp(5), dp(8), dp(5));
        row.setFocusable(true);
        TextView name = Ui.label(activity, title, 15, Ui.ink(activity));
        appearanceUpdates.add(() -> {
            row.setBackground(Ui.touch(activity, 0, 13));
            name.setTextColor(Ui.ink(activity));
        });
        Ui.expanded(row, name);
        card.addView(row);
        return row;
    }

    private View settingChoice(LinearLayout card, String title, String[] choices, int selected, IntConsumer changed) {
        LinearLayout row = settingRow(card, title);
        TextView value = Ui.label(activity, choices[selected], 14, Ui.accent(activity));
        appearanceUpdates.add(() -> value.setTextColor(Ui.accent(activity)));
        if (Ui.compactText(activity)) {
            View name = row.getChildAt(0);
            row.removeView(name);
            LinearLayout labels = Ui.col(activity);
            labels.setPadding(0, dp(4), dp(6), dp(4));
            labels.addView(name, new LinearLayout.LayoutParams(-1, -2));
            Ui.block(labels, value, 2);
            Ui.expanded(row, labels);
        } else {
            value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            value.setPadding(dp(6), dp(6), dp(6), dp(6));
            row.addView(value, new LinearLayout.LayoutParams(0, -2, 1.45f));
        }
        IconView arrow = new IconView(activity, IconView.Kind.NEXT, Ui.muted(activity), null, null);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(32)));
        appearanceUpdates.add(() -> arrow.tint(Ui.muted(activity)));
        int[] selection = {selected};
        row.setOnClickListener(v -> new AppDialog.Builder(activity).setTitle(title)
                .setSingleChoiceItems(choices, selection[0], (d, which) -> {
                    selection[0] = which;
                    value.setText(choices[which]);
                    changed.accept(which);
                    d.dismiss();
                }).setNegativeButton("取消", null).show());
        return row;
    }

    private ToggleView settingToggle(LinearLayout card, String title, boolean selected, ToggleView.Listener changed) {
        LinearLayout row = settingRow(card, title);
        ToggleView field = new ToggleView(activity, ToggleView.Kind.SWITCH, null);
        field.setContentDescription(title);
        field.setChecked(selected);
        appearanceUpdates.add(field::applyAppearance);
        row.addView(field, new LinearLayout.LayoutParams(dp(48), dp(48)));
        field.setOnCheckedChangeListener(changed);
        row.setOnClickListener(v -> field.toggle());
        return field;
    }

    public static void showAdvanced(Activity activity) {
        SharedPreferences prefs = activity.getSharedPreferences(PREFERENCES, Activity.MODE_PRIVATE);
        LinearLayout layout = new LinearLayout(activity); layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(16 * activity.getResources().getDisplayMetrics().density); layout.setPadding(padding, 0, padding, 0);
        ToggleView all = new ToggleView(activity, ToggleView.Kind.CHECK, "渲染全部帧（可能增加延迟）");
        all.setChecked(prefs.getBoolean("all_frames", false));
        layout.addView(all);
        ToggleView awake = new ToggleView(activity, ToggleView.Kind.CHECK, "会话期间保持目标唤醒");
        awake.setChecked(prefs.getBoolean("awake", false));
        layout.addView(awake);
        String label = "兼容模式刷新间隔";
        Ui.block(layout, Ui.label(activity, label, 14, Ui.muted(activity)), 10);
        int millis = prefs.getInt("interval", 700);
        ChoiceField interval = new ChoiceField(activity, label, new String[]{"0.3 秒", "0.7 秒", "1 秒", "2 秒"},
                millis <= 300 ? 0 : millis <= 700 ? 1 : millis <= 1000 ? 2 : 3);
        Ui.block(layout, interval, 8);
        Ui.own(activity, new AppDialog.Builder(activity).setTitle("高级设置").setView(layout).setNegativeButton("取消", null).setPositiveButton("保存", (d, w) ->
                prefs.edit().putBoolean("all_frames", all.isChecked()).putBoolean("awake", awake.isChecked())
                        .putInt("interval", new int[]{300,700,1000,2000}[interval.getSelectedItemPosition()]).apply()).show());
    }
    public static void showProvenance(Activity activity) {
        Ui.own(activity, new AppDialog.Builder(activity).setTitle("开源组件").setMessage("金甲虫ADB助手使用从 Genymobile 官方公开源码自行构建的 scrcpy 2.4 服务端（Apache-2.0），配套独立实现的 Android 客户端。\n\nhttps://github.com/Genymobile/scrcpy/tree/v2.4\n\n正常模式支持 H.264 视频和多点触控。兼容模式使用截图和 input 指令，仅支持单指操作。完整许可见应用“关于”。")
                .setPositiveButton("知道了", null).show());
    }
    public static void showHelp(Activity activity) {
        Ui.own(activity, new AppDialog.Builder(activity).setTitle("控制帮助").setMessage("悬浮导航：轻点六点手柄可收起或展开导航键，拖动手柄可移动位置。\n\n正常模式使用官方开源 scrcpy 2.4 自行构建的服务端，配套独立 Android 客户端。\n\n正常模式：直接触摸画面，支持多指、长按、拖动。黑边不传递触摸。\n\n兼容模式：抬手后执行单击/滑动；长按通过原地 swipe 实现，不支持多指。\n\n部分品牌需在目标开发者选项开启模拟输入/USB 调试（安全设置）。安全窗口可能黑屏。目标旋转时旧坐标会失效，请抬手再操作。\n\n直接输入受目标键盘映射限制；中文请选择粘贴，该操作会覆盖目标剪贴板。音频不转发。\n\n返回本机后台会停止投屏，回到本页后重新建立会话。")
                .setNeutralButton("开源组件", (d, w) -> showProvenance(activity)).setPositiveButton("知道了", null).show());
    }
}
