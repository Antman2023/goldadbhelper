package io.github.devicebridge.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import java.util.function.IntConsumer;

/** A selection opens the same keyboard-accessible choice sheet as the settings page. */
final class ChoiceField extends TextView {
    private final String title;
    private final String[] choices;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int selected;
    private IntConsumer listener;

    ChoiceField(Context c, String title, String[] choices, int initial) {
        super(c, null, 0);
        this.title = title;
        this.choices = choices;
        setMinHeight(Ui.dp(c, 48));
        setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        setTextSize(15);
        applyAppearance();
        setPaddingRelative(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 36), Ui.dp(c, 10));
        setFocusable(true);
        select(initial);
        setOnClickListener(v -> new AppDialog.Builder(c).setTitle(title)
                .setSingleChoiceItems(choices, selected, (dialog, index) -> {
                    dialog.dismiss();
                    if (index == selected) return;
                    select(index);
                    if (listener != null) listener.accept(index);
                }).setNegativeButton("取消", null).show());
    }

    void applyAppearance() {
        Context c = getContext();
        setTextColor(Ui.accent(c));
        setBackground(Ui.touch(c, Ui.selected(c), 12));
        setAlpha(isEnabled() ? 1f : .55f);
    }

    @Override public void setEnabled(boolean value) {
        super.setEnabled(value);
        setAlpha(value ? 1f : .55f);
    }

    void onSelection(IntConsumer changed) { listener = changed; }
    int getSelectedItemPosition() { return selected; }

    void select(int index) {
        selected = Math.min(choices.length - 1, Math.max(0, index));
        setText(choices[selected]);
        setContentDescription(title + "，" + choices[selected]);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float x = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? Ui.dp(getContext(), 20) :
                getWidth() - Ui.dp(getContext(), 20);
        float y = getHeight() / 2f, size = Ui.dp(getContext(), 4);
        paint.setColor(getCurrentTextColor());
        paint.setStrokeWidth(Ui.dp(getContext(), 2));
        paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(x - size, y - size / 2, x, y + size / 2, paint);
        canvas.drawLine(x, y + size / 2, x + size, y - size / 2, paint);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.Spinner");
    }
}
