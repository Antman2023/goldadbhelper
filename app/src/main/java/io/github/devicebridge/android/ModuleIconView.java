package io.github.devicebridge.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

/** Independently drawn navigation symbols. No reference application artwork is used. */
public final class ModuleIconView extends View {
    private static final String[] LABELS = {"设备信息", "实用工具", "远程控制", "文件管理", "应用管理", "进程管理", "运行命令"};
    private static final String[] SHORT_LABELS = {"信息", "工具", "远控", "文件", "应用", "进程", "终端"};
    static String shortLabel(int index) { return SHORT_LABELS[index]; }

    private final int index;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF chip = new RectF();
    private final Symbol icon = new Symbol();

    public ModuleIconView(Context context, int index, boolean selected, Runnable action) {
        super(context);
        if (index < 0 || index >= LABELS.length) throw new IllegalArgumentException("Invalid module index");
        this.index = index;
        setSelected(selected);
        setContentDescription(LABELS[index]);
        setFocusable(true);
        setClickable(true);
        setMinimumWidth(dp(72));
        setMinimumHeight(dp(48));
        setBackground(Ui.touch(context, 0, 14));
        setOnClickListener(view -> { if (action != null) action.run(); });
    }

    private int dp(float value) { return Ui.dp(getContext(), value); }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize(dp(72), widthMeasureSpec), resolveSize(dp(48), heightMeasureSpec));
    }

    @Override public void setSelected(boolean selected) { super.setSelected(selected); invalidate(); }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.Button");
        info.setSelected(isSelected());
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.FILL);
        if (isSelected()) {
            paint.setColor(Ui.selected(getContext()));
            chip.set(dp(5), dp(2), getWidth()-dp(5), getHeight()-dp(2));
            canvas.drawRoundRect(chip, dp(15), dp(15), paint);
        }
        paint.setColor(isSelected() ? Ui.accent(getContext()) : Ui.muted(getContext()));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(Math.min(dp(15), 12 * getResources().getDisplayMetrics().scaledDensity));
        paint.setFakeBoldText(isSelected());
        canvas.drawText(SHORT_LABELS[index], getWidth()/2f, getHeight()-dp(10), paint);
        canvas.save();
        canvas.translate(getWidth()/2f, dp(19));
        canvas.scale(scale, scale);
        icon.draw(canvas, index, paint.getColor());
        canvas.restore();
    }

    /** Fit whole destinations into the available width, preserving a 48dp hit target. */
    static final class Strip extends HorizontalScrollView {
        Strip(Context c) {
            super(c);
            setHorizontalScrollBarEnabled(false);
            setFillViewport(true);
        }

        @Override protected void onMeasure(int width, int height) {
            LinearLayout tabs = (LinearLayout) getChildAt(0);
            int available = MeasureSpec.getSize(width) - getPaddingLeft() - getPaddingRight();
            if (tabs != null && tabs.getChildCount() > 0 && available > 0) {
                int min = Ui.dp(getContext(), 48);
                int visible = Math.max(1, Math.min(tabs.getChildCount(), available / min));
                int total = Math.max(available, min);
                for (int i = 0; i < tabs.getChildCount(); i++) {
                    tabs.getChildAt(i).getLayoutParams().width = (i + 1) * total / visible - i * total / visible;
                }
            }
            super.onMeasure(width, height);
        }
    }

    /** Shared by the tab and the corresponding item in the drawer. */
    static final class Symbol {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path outline = new Path();
        private final RectF box = new RectF();

        void draw(Canvas canvas, int index, int color) {
            paint.setColor(color);
            outline.rewind();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.9f);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            switch (index) {
                case 0:
                    canvas.drawCircle(0, 0, 9, paint);
                    canvas.drawLine(0, -1, 0, 5, paint);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(0, -5, 1.15f, paint);
                    break;
                case 1:
                    Path wrench = outline;
                    wrench.moveTo(-5.4f, -10); wrench.lineTo(-1.5f, -6.1f);
                    wrench.lineTo(-4.7f, -2.9f); wrench.lineTo(-8.6f, -6.8f);
                    wrench.cubicTo(-10.3f, -2.3f, -6.5f, 1.6f, -2.3f, .1f);
                    wrench.lineTo(7.3f, 9.7f); wrench.lineTo(10, 7);
                    wrench.lineTo(.5f, -2.6f); wrench.cubicTo(2, -7, -1.2f, -10.1f, -5.4f, -10);
                    canvas.drawPath(wrench, paint);
                    break;
                case 2:
                    box.set(-7, -10, 7, 10);
                    canvas.drawRoundRect(box, 7, 7, paint);
                    canvas.drawLine(-7, -2, 7, -2, paint);
                    canvas.drawLine(0, -9, 0, -2, paint);
                    break;
                case 3:
                    Path folder = outline;
                    folder.moveTo(-9, -7); folder.lineTo(-3, -7); folder.lineTo(0, -4);
                    folder.lineTo(9, -4); folder.lineTo(9, 7); folder.lineTo(-9, 7); folder.close();
                    canvas.drawPath(folder, paint);
                    break;
                case 4:
                    paint.setStyle(Paint.Style.FILL);
                    for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++)
                        canvas.drawRect(x * 6 - 2, y * 6 - 2, x * 6 + 2, y * 6 + 2, paint);
                    break;
                case 5:
                    canvas.drawLine(-10, 9, 10, 9, paint);
                    box.set(-8, 0, -5, 7);
                    canvas.drawRoundRect(box, .6f, .6f, paint);
                    box.set(-1.5f, -7, 1.5f, 7);
                    canvas.drawRoundRect(box, .6f, .6f, paint);
                    box.set(5, -3, 8, 7);
                    canvas.drawRoundRect(box, .6f, .6f, paint);
                    break;
                case 6:
                    box.set(-10, -8, 10, 8);
                    canvas.drawRoundRect(box, 1.5f, 1.5f, paint);
                    canvas.drawLine(-6, -3, -2, 0, paint); canvas.drawLine(-2, 0, -6, 3, paint);
                    canvas.drawLine(1, 3, 6, 3, paint);
                    break;
                case 7: // settings
                    for (int row = -1; row <= 1; row++) {
                        float x = row == 0 ? -4 : 4;
                        float y = row * 7;
                        canvas.drawLine(-9, y, x - 2, y, paint);
                        canvas.drawLine(x + 2, y, 9, y, paint);
                        canvas.drawCircle(x, y, 2, paint);
                    }
                    break;
                case 8: // return home, leaving the connection open
                    outline.moveTo(-10, -1); outline.lineTo(0, -10); outline.lineTo(10, -1);
                    outline.moveTo(-8, -2); outline.lineTo(-8, 9); outline.lineTo(-2, 9);
                    outline.lineTo(-2, 2); outline.lineTo(2, 2); outline.lineTo(2, 9);
                    outline.lineTo(8, 9); outline.lineTo(8, -2);
                    canvas.drawPath(outline, paint);
                    break;
                case 9: // disconnect
                    box.set(-9, -9, 9, 9);
                    canvas.drawArc(box, -50, 280, false, paint);
                    canvas.drawLine(0, -10, 0, 0, paint);
                    break;
                default: break;
            }
        }
    }
}
