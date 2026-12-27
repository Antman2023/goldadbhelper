package io.github.devicebridge.android;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.concurrent.FutureTask;

/** Runs in the test APK against the actual views. No ADB session or USB device is used. */
public final class WidgetTests extends Instrumentation {
    private Activity host;
    private AppDialog dialog;
    private int assertions;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            host = startActivitySync(new Intent(getTargetContext(), SettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            ui(this::contrast);
            ui(this::controls);
            ui(this::addressHistory);
            ui(this::layout);
            ui(this::menus);
            ui(this::shortWindow);
            ui(this::pickerWindow);
            ui(this::longContent);
            waitForIdleSync();
            ui(() -> {
                View confirm = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
                Rect visible = new Rect();
                check(confirm.getGlobalVisibleRect(visible) && visible.height() == confirm.getHeight(),
                        "long content keeps the entire confirmation target visible");
                confirm.performClick();
                check(!dialog.isShowing(), "confirmation closes the dialog");
            });
            code = Activity.RESULT_OK;
            result.putString("result", "WIDGETS_PASSED " + assertions);
        } catch (Throwable failure) {
            result.putString("failure", Log.getStackTraceString(failure));
        } finally {
            if (host != null) runOnMainSync(() -> host.finish());
            finish(code, result);
        }
    }

    private void ui(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        runOnMainSync(task);
        task.get();
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        assertions++;
    }

    private int dp(int value) { return Ui.dp(host, value); }

    private static float contrast(int foreground, int background) {
        float a = Color.luminance(foreground), b = Color.luminance(background);
        return (Math.max(a, b) + .05f) / (Math.min(a, b) + .05f);
    }

    private void contrast() {
        for (int mode : new int[]{Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES}) {
            Configuration configuration = new Configuration(host.getResources().getConfiguration());
            configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
            Context c = host.createConfigurationContext(configuration);
            check(Ui.dark(c) == (mode == Configuration.UI_MODE_NIGHT_YES), "palette mode");
            check(contrast(Ui.ink(c), Ui.surface(c)) >= 4.5f, "card body");
            check(contrast(Ui.muted(c), Ui.page(c)) >= 4.5f, "secondary label");
            check(contrast(Ui.accent(c), Ui.selected(c)) >= 4.5f, "active destination");
            check(contrast(Ui.color(c, R.color.ui_on_accent), Ui.accent(c)) >= 4.5f, "primary button");
            check(contrast(Ui.color(c, R.color.ui_danger), Ui.color(c, R.color.ui_danger_container)) >= 4.5f,
                    "destructive button");
            check(contrast(Ui.color(c, R.color.ui_track), Ui.surface(c)) >= 3, "inactive switch");
        }
    }

    private void controls() {
        int[] count = {0};
        ToggleView toggle = new ToggleView(host, ToggleView.Kind.SWITCH, "");
        toggle.setOnCheckedChangeListener((v, checked) -> count[0]++);
        toggle.performClick();
        toggle.setChecked(true);
        check(toggle.isChecked() && count[0] == 1, "one callback per changed value");
        AccessibilityNodeInfo info = toggle.createAccessibilityNodeInfo();
        check(info.isCheckable() && info.isChecked(), "spoken switch state");
        toggle.setEnabled(false);
        toggle.performClick();
        check(toggle.isChecked() && count[0] == 1, "disabled switch ignores clicks");

        MeterView meter = new MeterView(host);
        meter.setMax(250);
        meter.setProgress(300);
        meter.setIndeterminate(false);
        check(meter.getProgress() == 250, "bounded progress");
        info = meter.createAccessibilityNodeInfo();
        check(info.getRangeInfo().getCurrent() == 250 && info.getRangeInfo().getMax() == 250,
                "progress range for accessibility");

        LinearLayout form = Ui.col(host);
        InputField input = Ui.edit(host, "地址");
        form.addView(input);
        input.invalid("不能为空");
        input.invalid("请检查地址");
        check(form.getChildCount() == 2 && input.createAccessibilityNodeInfo().isContentInvalid(),
                "only one inline validation message");
        input.setText("example.test");
        check(form.getChildCount() == 1 && !input.createAccessibilityNodeInfo().isContentInvalid(),
                "editing removes the error");
    }

    private void addressHistory() {
        String[] connected = {null};
        ConnectionForm form = new ConnectionForm(host,
                java.util.Arrays.asList("demo1", "demo2", "demo3", "demo4"),
                value -> connected[0] = value, ConnectionForm::clearHistory, () -> {});
        InputField input = form.findViewById(R.id.connection_address);
        input.setText("de");
        LinearLayout suggestions = (LinearLayout) form.getChildAt(form.indexOfChild(input) + 1);
        check(suggestions.getChildCount() == 3, "limit suggestions to three rows");
        suggestions.getChildAt(1).performClick();
        check("demo2".contentEquals(input.getText()) && connected[0] == null, "completion does not auto-connect");
        input.setText("de");
        form.clearHistory();
        check(suggestions.getChildCount() == 0 && "de".contentEquals(input.getText()), "keep the draft after clearing");
        input.setText("dem");
        check(suggestions.getChildCount() == 0, "cleared entries cannot reappear");
    }

    private void measure(View view, int widthDp) {
        if (view.getLayoutParams() == null) view.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(widthDp), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    private void layout() {
        TextView title = Ui.toolbarTitle(host, "应用管理", "应用", 19);
        measure(title, 63);
        check(title.getText().toString().equals("应用") &&
                title.getContentDescription().toString().equals("应用管理"), "short title, full accessible name");
        measure(title, 240);
        check(title.getText().toString().equals("应用管理"), "wide title restored");
        ActionStrip actions = new ActionStrip(host);
        View cancel = Ui.button(host, "取消", () -> {});
        View confirm = Ui.button(host, "确认继续安装", () -> {});
        actions.addView(cancel);
        actions.addView(confirm);
        measure(actions, 155);
        check(actions.getOrientation() == LinearLayout.VERTICAL && confirm.getTop() > cancel.getBottom(),
                "stack actions instead of overlapping");
        measure(actions, 420);
        check(actions.getOrientation() == LinearLayout.HORIZONTAL && cancel.getRight() < confirm.getLeft(),
                "restore horizontal actions and keep a gap");
        ModuleIconView.Strip strip = new ModuleIconView.Strip(host);
        LinearLayout cells = Ui.row(host);
        strip.addView(cells);
        for (int i = 0; i < 7; i++) cells.addView(new ModuleIconView(host, i, i == 0, null),
                new LinearLayout.LayoutParams(dp(72), dp(56)));
        measure(strip, 240);
        check(cells.getChildAt(4).getRight() == dp(240), "five complete tabs on a narrow display");
        measure(strip, 360);
        check(cells.getChildAt(6).getRight() == dp(360), "seven complete tabs at regular width");
        for (int i = 0; i < 7; i++) check(cells.getChildAt(i).getWidth() >= dp(48), "minimum tab width");
    }

    private static ListView list(View view) {
        if (view instanceof ListView) return (ListView)view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ListView child = list(group.getChildAt(i));
                if (child != null) return child;
            }
        }
        return null;
    }

    private void menus() {
        boolean[] marked = {false, true};
        String[] entries = {"甲", "乙"};
        dialog = new AppDialog.Builder(host).setMultiChoiceItems(entries, marked, null)
                .setPositiveButton("确定", null).show();
        ListView rows = list(dialog.getWindow().getDecorView());
        rows.performItemClick(null, 0, 0);
        check(marked[0] && marked[1] && dialog.isShowing(), "multiple selection remains open");
        dialog.cancel();
        int[] chosen = {-1};
        dialog = new AppDialog.Builder(host).enabledWhen(i -> i != 0)
                .setItems(entries, (d, i) -> chosen[0] = i).show();
        rows = list(dialog.getWindow().getDecorView());
        rows.performItemClick(null, 0, 0);
        check(chosen[0] == -1 && dialog.isShowing(), "unavailable menu action cannot fire");
        rows.performItemClick(null, 1, 1);
        check(chosen[0] == 1 && !dialog.isShowing(), "enabled item dispatches and dismisses");
    }

    private void shortWindow() {
        LinearLayout form = Ui.col(host);
        InputField address = Ui.edit(host, "配对地址");
        form.addView(Ui.edit(host, "配对码"));
        form.addView(address);
        dialog = new AppDialog.Builder(host).setTitle("无线调试配对").setView(form)
                .setNegativeButton("取消", null).setPositiveButton("配对", null).show();
        ViewGroup content = dialog.findViewById(android.R.id.content);
        ViewGroup card = (ViewGroup) content.getChildAt(0);
        card.measure(View.MeasureSpec.makeMeasureSpec(dp(320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(134), View.MeasureSpec.AT_MOST));
        card.layout(0, 0, card.getMeasuredWidth(), card.getMeasuredHeight());
        View confirm = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        View footer = (View) confirm.getParent().getParent();
        check(footer.getHeight() - footer.getPaddingTop() - footer.getPaddingBottom() >= confirm.getHeight(),
                "IME-sized window fits full actions");
        check(card.getChildAt(0).getHeight() >= address.getHeight(), "IME-sized window fits a whole input");
        dialog.dismiss();
    }

    private static View visibleAction(View view) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof ActionButton && "准备安装".equals(view.getContentDescription())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = visibleAction(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }

    private void pickerWindow() {
        LocalAppPickerDialog picker = new LocalAppPickerDialog(host, () -> true, pkg -> {}, () -> {});
        picker.show();
        try {
            ViewGroup content = picker.findViewById(android.R.id.content);
            ViewGroup root = (ViewGroup) content.getChildAt(0);
            View results = (View) list(root).getParent();
            root.setPadding(0, 0, 0, 0);
            for (int[] size : new int[][]{{640, 134}, {240, 240}, {360, 600}}) {
                root.measure(View.MeasureSpec.makeMeasureSpec(dp(size[0]), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(dp(size[1]), View.MeasureSpec.EXACTLY));
                root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
                check(results.getHeight() >= dp(48), "picker has space for results when searching");
                View action = visibleAction(root);
                check(action != null && action.getHeight() >= dp(48), "picker has a visible install action");
            }
        } finally {
            picker.dismiss();
        }
    }

    private void longContent() {
        StringBuilder message = new StringBuilder();
        for (int i = 0; i < 90; i++) message.append("文件 ").append(i).append('\n');
        dialog = new AppDialog.Builder(host).setTitle("文件传输").setMessage(message)
                .setNegativeButton("取消", null).setPositiveButton("确定", null).show();
    }
}
