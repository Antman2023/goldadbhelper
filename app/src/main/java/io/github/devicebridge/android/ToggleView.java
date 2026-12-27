package io.github.devicebridge.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Checkable;
import android.widget.TextView;

/** The same check mark is used on standalone controls and on recycled choice rows. */
final class ToggleView extends TextView implements Checkable {
    enum Kind { CHECK, RADIO, SWITCH }
    interface Listener { void changed(ToggleView view, boolean checked); }

    private final Kind kind;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final boolean indicatorOnly;
    private Listener listener;
    private boolean checked, notifying;

    ToggleView(Context c, Kind kind, String label) {
        super(c, null, 0);
        this.kind = kind;
        indicatorOnly = TextUtils.isEmpty(label);
        setText(label);
        setTextSize(15);
        setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        setMinHeight(Ui.dp(c, 48));
        setMinimumWidth(Ui.dp(c, 48));
        if (!indicatorOnly) setPaddingRelative(Ui.dp(c, 40), Ui.dp(c, 10), Ui.dp(c, 8), Ui.dp(c, 10));
        setFocusable(true);
        setClickable(true);
        applyAppearance();
    }

    void applyAppearance() {
        Context c = getContext();
        setTextColor(Ui.ink(c));
        setBackground(Ui.touch(c, 0, 12));
        invalidate();
    }

    void setOnCheckedChangeListener(Listener listener) { this.listener = listener; }

    @Override public boolean performClick() {
        if (!isEnabled()) return false;
        toggle();
        super.performClick();
        return true;
    }

    @Override public void toggle() { setChecked(!checked); }
    @Override public boolean isChecked() { return checked; }
    @Override public void setChecked(boolean value) {
        if (checked == value) return;
        checked = value;
        invalidate();
        if (listener != null && !notifying) {
            notifying = true;
            try { listener.changed(this, value); }
            finally { notifying = false; }
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        Context c = getContext();
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        float center = indicatorOnly ? getWidth() / 2f : rtl ? getWidth() - Ui.dp(c, 18) : Ui.dp(c, 18);
        float unit = getResources().getDisplayMetrics().density;
        canvas.save();
        canvas.translate(center, getHeight() / 2f);
        canvas.scale(unit, unit);
        pen.setStrokeWidth(2);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setColor(checked ? Ui.accent(c) : Ui.muted(c));
        pen.setStyle(Paint.Style.STROKE);
        if (kind == Kind.SWITCH) {
            bounds.set(-21, -12, 21, 12);
            pen.setStyle(Paint.Style.FILL);
            if (!checked) pen.setColor(Ui.color(c, R.color.ui_track));
            canvas.drawRoundRect(bounds, 12, 12, pen);
            pen.setColor(checked ? Ui.color(c, R.color.ui_on_accent) : Ui.surface(c));
            canvas.drawCircle(checked != rtl ? 9 : -9, 0, 9, pen);
        } else if (kind == Kind.RADIO) {
            canvas.drawCircle(0, 0, 9, pen);
            if (checked) {
                pen.setStyle(Paint.Style.FILL);
                canvas.drawCircle(0, 0, 5, pen);
            }
        } else {
            bounds.set(-9, -9, 9, 9);
            if (checked) pen.setStyle(Paint.Style.FILL_AND_STROKE);
            canvas.drawRoundRect(bounds, 5, 5, pen);
            if (checked) {
                pen.setStyle(Paint.Style.STROKE);
                pen.setColor(Ui.color(c, R.color.ui_on_accent));
                canvas.drawLine(-5, 0, -1.5f, 3.5f, pen);
                canvas.drawLine(-1.5f, 3.5f, 5, -3.5f, pen);
            }
        }
        canvas.restore();
    }

    private String role() {
        return kind == Kind.SWITCH ? "android.widget.Switch" :
                kind == Kind.RADIO ? "android.widget.RadioButton" : "android.widget.CheckBox";
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(role());
        info.setCheckable(true);
        info.setChecked(checked);
    }

    @Override public void onInitializeAccessibilityEvent(AccessibilityEvent event) {
        super.onInitializeAccessibilityEvent(event);
        event.setClassName(role());
        event.setChecked(checked);
    }
}
