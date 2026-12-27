package io.github.devicebridge.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/** Time-based animation. No queued animator or activity reference survives a detached view. */
final class MeterView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bar = new RectF();
    private int value, limit = 100, tint;
    private boolean indeterminate = true;

    MeterView(Context context) {
        super(context);
        tint = Ui.accent(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void setTint(int color) { tint = color; invalidate(); }
    void setMax(int max) { limit = Math.max(1, max); setProgress(value); }
    void setProgress(int progress) {
        value = Math.max(0, Math.min(limit, progress));
        invalidate();
    }
    int getProgress() { return value; }
    boolean isIndeterminate() { return indeterminate; }
    void setIndeterminate(boolean busy) {
        if (indeterminate == busy) return;
        indeterminate = busy;
        invalidate();
    }

    @Override protected void onMeasure(int width, int height) {
        setMeasuredDimension(resolveSize(Ui.dp(getContext(), 120), width),
                resolveSize(Ui.dp(getContext(), 10), height));
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), y = getHeight() / 2f, r = Math.min(y, Ui.dp(getContext(), 3));
        bar.set(0, y - r, w, y + r);
        paint.setColor(Ui.line(getContext()));
        canvas.drawRoundRect(bar, r, r, paint);
        if (indeterminate) {
            double phase = (SystemClock.uptimeMillis() % 1700) * 2 * Math.PI / 1700;
            bar.left = (float) ((1 - Math.cos(phase)) * .34 * w);
            bar.right = bar.left + .32f * w;
            if (isShown() && getWindowVisibility() == VISIBLE) postInvalidateOnAnimation();
        } else {
            bar.right = w * value / limit;
        }
        paint.setColor(tint);
        canvas.drawRoundRect(bar, r, r, paint);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.ProgressBar");
        if (indeterminate) info.setContentDescription("处理中");
        else {
            if (getContentDescription() == null) info.setContentDescription(Math.round(100f * value / limit) + "%");
            info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, limit, value));
        }
    }
}
