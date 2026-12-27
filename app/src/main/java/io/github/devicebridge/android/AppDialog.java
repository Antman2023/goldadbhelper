package io.github.devicebridge.android;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.IntPredicate;

/** Android owns the window, IME and Back dispatch. All visible content belongs to the app. */
final class AppDialog extends Dialog {
    private final Context host;
    private final TextView title, message;
    private final ActionButton[] actions = new ActionButton[3];
    private View custom;
    private ListView choices;
    private ScrollView footer;
    private int previousInk, previousMuted;

    private AppDialog(Context context) {
        super(context, R.style.AppModal);
        host = context;
        previousInk = Ui.ink(context);
        previousMuted = Ui.muted(context);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(0));
        window.setDimAmount(.48f);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        title = Ui.text(host, "", 19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(20), dp(12), dp(20), dp(10));
        title.setVisibility(View.GONE);
        message = Ui.text(host, "", 15);
        message.setLineSpacing(dp(3), 1);
        message.setPadding(dp(20), dp(6), dp(20), dp(12));
        message.setVisibility(View.GONE);
    }

    static AppDialog busy(Context host, String status) {
        AppDialog dialog = new AppDialog(host);
        dialog.setMessage(status);
        dialog.setCancelable(false);
        LinearLayout body = Ui.col(host);
        body.setPadding(dialog.dp(20), 0, dialog.dp(20), dialog.dp(8));
        body.addView(new MeterView(host));
        dialog.custom = body;
        return dialog;
    }

    private int dp(float value) { return Ui.dp(host, value); }

    @Override public void setTitle(CharSequence value) {
        super.setTitle(value);
        title.setText(value);
        title.setVisibility(TextUtils.isEmpty(value) ? View.GONE : View.VISIBLE);
    }

    void setMessage(CharSequence value) {
        message.setText(value);
        message.setVisibility(TextUtils.isEmpty(value) ? View.GONE : View.VISIBLE);
    }

    void setButton(int which, String label, DialogInterface.OnClickListener click) {
        ActionButton button = new ActionButton(host, label, () -> {
            if (!isShowing()) return;
            dismiss();
            if (click != null) click.onClick(this, which);
        });
        if (which == BUTTON_POSITIVE) button.primary();
        if (which == BUTTON_NEUTRAL) button.quiet();
        actions[-which - 1] = button;
    }

    ActionButton getButton(int which) { return actions[-which - 1]; }

    // Rebind visible controls in place so the IME, selection and in-flight callbacks survive.
    private void updateContent(View view) {
        if (view instanceof ListView) ((ListView) view).invalidateViews();
        else if (view instanceof ToggleView) ((ToggleView) view).applyAppearance();
        else if (view instanceof ChoiceField) ((ChoiceField) view).applyAppearance();
        else if (view instanceof InputField) ((InputField) view).applyAppearance();
        else if (view instanceof MeterView) ((MeterView) view).setTint(Ui.accent(host));
        else if (view instanceof TextView) {
            TextView label = (TextView) view;
            int color = label.getCurrentTextColor();
            if (color == previousMuted) label.setTextColor(Ui.muted(host));
            else if (color == previousInk) label.setTextColor(Ui.ink(host));
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) updateContent(group.getChildAt(i));
        }
    }

    private void updateAppearance(View card) {
        if (previousInk == Ui.ink(host)) return;
        card.setBackground(Ui.rounded(Ui.surface(host), dp(22)));
        title.setTextColor(Ui.ink(host));
        message.setTextColor(Ui.ink(host));
        if (choices != null) choices.invalidateViews();
        if (custom != null) updateContent(custom);
        if (getButton(BUTTON_POSITIVE) != null) getButton(BUTTON_POSITIVE).primary();
        if (getButton(BUTTON_NEGATIVE) != null) getButton(BUTTON_NEGATIVE).colors(Ui.accent(host), Ui.selected(host));
        if (getButton(BUTTON_NEUTRAL) != null) getButton(BUTTON_NEUTRAL).quiet();
        previousInk = Ui.ink(host);
        previousMuted = Ui.muted(host);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout card = new LinearLayout(host) {
            @Override protected void onConfigurationChanged(Configuration configuration) {
                super.onConfigurationChanged(configuration);
                updateAppearance(this);
                requestLayout();
            }

            @Override protected void onMeasure(int width, int height) {
                int target = Math.min(dp(440), host.getResources().getDisplayMetrics().widthPixels - dp(28));
                int w = Math.min(target, MeasureSpec.getSize(width));
                int available = MeasureSpec.getSize(height);
                boolean compact = available < dp(220);
                int inset = dp(compact ? 4 : 10);
                setPadding(0, inset, 0, inset);
                if (footer != null) footer.setPadding(dp(16), dp(compact ? 4 : 10), dp(16), dp(compact ? 2 : 6));
                int h = available - dp(compact ? 6 : 20);
                super.onMeasure(MeasureSpec.makeMeasureSpec(Math.max(1, w), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(Math.max(1, h), MeasureSpec.AT_MOST));
            }
        };
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.rounded(Ui.surface(host), dp(22)));
        Compatibility.clipToOutline(card, true);
        View content;
        if (choices != null || custom instanceof ListView || custom instanceof ScrollView) {
            // Keep long virtualized lists as the only scroller in their region.
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(title);
            card.addView(message);
            content = choices == null ? custom : choices;
        } else {
            LinearLayout body = Ui.col(host);
            body.addView(title);
            body.addView(message);
            if (custom != null) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
                if (custom instanceof ToggleView) params.leftMargin = params.rightMargin = dp(12);
                body.addView(custom, params);
            }
            ScrollView scroll = new ScrollView(host) {
                @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
                    super.onSizeChanged(w, h, oldWidth, oldHeight);
                    View field = findFocus();
                    if (h < dp(120) && field instanceof InputField) post(() -> {
                        if (!field.hasFocus()) return;
                        // Android only guarantees visibility of the cursor, not the field outline.
                        int gap = Math.min(dp(6), Math.max(0, (getHeight() - field.getHeight()) / 2));
                        field.requestRectangleOnScreen(new android.graphics.Rect(0, -gap,
                                field.getWidth(), field.getHeight() + gap), true);
                    });
                }
            };
            scroll.addView(body);
            content = scroll;
        }
        card.addView(content, new LinearLayout.LayoutParams(-1, -2, 1));
        ActionStrip strip = new ActionStrip(host);
        for (int i = actions.length - 1; i >= 0; i--) if (actions[i] != null) strip.addView(actions[i]);
        if (strip.getChildCount() != 0) {
            // Reserve one whole action even when an IME leaves less than 140dp of height.
            // Extra rows can scroll independently of the focused input.
            footer = new ScrollView(host) {
                @Override protected void onMeasure(int width, int height) {
                    int available = MeasureSpec.getSize(height);
                    int oneRow = dp(48) + getPaddingTop() + getPaddingBottom();
                    int limit = Math.min(available, Math.max(available / 2, oneRow));
                    super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
                }
            };
            footer.addView(strip);
            card.addView(footer);
        }
        setContentView(card);
    }

    @Override public void show() {
        super.show();
        Ui.own(host, this);
    }

    static final class Builder {
        private final AppDialog dialog;
        private IntPredicate enabled;

        Builder(Context host) { dialog = new AppDialog(host); }
        Builder setTitle(CharSequence title) { dialog.setTitle(title); return this; }
        Builder setMessage(CharSequence text) { dialog.setMessage(text); return this; }
        Builder setView(View view) { dialog.custom = view; return this; }
        Builder setCancelable(boolean value) { dialog.setCancelable(value); return this; }
        Builder setOnCancelListener(OnCancelListener listener) { dialog.setOnCancelListener(listener); return this; }
        Builder setPositiveButton(String label, OnClickListener listener) {
            dialog.setButton(BUTTON_POSITIVE, label, listener);
            return this;
        }
        Builder setNegativeButton(String label, OnClickListener listener) {
            dialog.setButton(BUTTON_NEGATIVE, label, listener);
            return this;
        }
        Builder setNeutralButton(String label, OnClickListener listener) {
            dialog.setButton(BUTTON_NEUTRAL, label, listener);
            return this;
        }
        Builder enabledWhen(IntPredicate condition) { enabled = condition; return this; }
        Builder setItems(String[] values, OnClickListener listener) {
            return items(values, null, -1, null, listener, null);
        }
        Builder setSingleChoiceItems(String[] values, int index, OnClickListener listener) {
            return items(values, ToggleView.Kind.RADIO, index, null, listener, null);
        }
        Builder setMultiChoiceItems(String[] values, boolean[] checks, OnMultiChoiceClickListener listener) {
            return items(values, ToggleView.Kind.CHECK, -1, checks, null, listener);
        }
        private Builder items(String[] values, ToggleView.Kind mark, int initial, boolean[] checks,
                              OnClickListener click, OnMultiChoiceClickListener change) {
            if (values.length == 0) return setMessage("暂无可选项");
            int[] current = {initial};
            MenuRows rows = new MenuRows(values, mark, i -> checks == null ? i == current[0] : checks[i], enabled);
            ListView list = MenuRows.list(dialog.host);
            list.setAdapter(rows);
            if (initial >= 0 && initial < values.length) list.setSelection(initial);
            list.setOnItemClickListener((parent, view, i, id) -> {
                if (!dialog.isShowing() || !rows.isEnabled(i)) return;
                if (checks != null) {
                    checks[i] = !checks[i];
                    rows.notifyDataSetChanged();
                    if (change != null) change.onClick(dialog, i, checks[i]);
                } else {
                    if (mark == null) dialog.dismiss();
                    else {
                        current[0] = i;
                        rows.notifyDataSetChanged();
                    }
                    if (click != null) click.onClick(dialog, i);
                }
            });
            dialog.choices = list;
            return this;
        }
        AppDialog create() { return dialog; }
        AppDialog show() { dialog.show(); return dialog; }
    }
}
