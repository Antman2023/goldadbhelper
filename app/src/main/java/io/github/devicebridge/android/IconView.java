package io.github.devicebridge.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/** Geometric icons on a shared 24dp grid. A null action creates a decorative icon. */
final class IconView extends View {
    enum Kind {
        HELP, LINK, BOLT, MORE, HISTORY, SEARCH, MENU, FILTER, SORT, BOOKMARK, BACK, NEXT,
        USB, DEVICE, SIGNAL, CAMERA, POWER, GRID, EXPAND, MOTION, MOON, PAUSE, PLUS, CLOSE, UP
    }

    private final Kind kind;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final Path path = new Path();
    private int color;

    IconView(Context c, Kind kind, int color, String description, Runnable action) {
        super(c);
        this.kind = kind;
        this.color = color;
        setContentDescription(description);
        if (action != null) {
            setFocusable(true);
            setOnClickListener(v -> action.run());
            setMinimumHeight(Ui.dp(c, 48));
            setMinimumWidth(Ui.dp(c, 48));
            setBackground(Ui.touch(c, 0, 24));
        } else setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void tint(int color) { this.color = color; invalidate(); }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (isClickable()) info.setClassName("android.widget.Button");
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.save();
        float density = getResources().getDisplayMetrics().density;
        float scale = Math.min(density, Math.min(getWidth(), getHeight()) / 24f);
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(scale, scale);
        p.setColor(color);
        p.setStrokeWidth(1.85f);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        path.rewind();
        switch (kind) {
            case MENU:
                for (int i = -1; i <= 1; i++) canvas.drawLine(-8, i*5, 8, i*5, p);
                break;
            case HELP:
                canvas.drawCircle(0, 0, 9, p);
                p.setStyle(Paint.Style.FILL);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextSize(15);
                canvas.drawText("?", 0, 5.5f, p);
                break;
            case NEXT:
                canvas.drawLine(-2, -5, 3, 0, p);
                canvas.drawLine(3, 0, -2, 5, p);
                break;
            case UP:
            case BACK:
                if (kind == Kind.UP) canvas.rotate(90);
                canvas.drawLine(-8, 0, 8, 0, p);
                canvas.drawLine(-8, 0, -1, -7, p);
                canvas.drawLine(-8, 0, -1, 7, p);
                break;
            case LINK:
                canvas.rotate(-38);
                box.set(-10, -4, 0, 4);
                canvas.drawArc(box, 90, 180, false, p);
                box.set(0, -4, 10, 4);
                canvas.drawArc(box, -90, 180, false, p);
                for (int y = -4; y <= 4; y += 8) {
                    canvas.drawLine(-5, y, -1, y, p);
                    canvas.drawLine(1, y, 5, y, p);
                }
                canvas.drawLine(-4, 0, 4, 0, p);
                break;
            case BOLT:
                path.moveTo(2, -10); path.lineTo(-7, 1); path.lineTo(-1, 1);
                path.lineTo(-2, 10); path.lineTo(7, -1); path.lineTo(1, -1); path.close();
                canvas.drawPath(path, p);
                break;
            case MORE:
                p.setStyle(Paint.Style.FILL);
                for (int i = -1; i <= 1; i++) canvas.drawCircle(0, i*6, 1.8f, p);
                break;
            case HISTORY:
                box.set(-8, -8, 8, 8);
                canvas.drawArc(box, 200, 307, false, p);
                canvas.drawLine(-9, -7, -9, -2, p); canvas.drawLine(-9, -2, -4, -2, p);
                canvas.drawLine(0, -4, 0, 0, p); canvas.drawLine(0, 0, 3, 2, p);
                break;
            case FILTER:
                canvas.drawLine(-9, -6, 9, -6, p); canvas.drawLine(-6, 0, 6, 0, p);
                canvas.drawLine(-2, 6, 2, 6, p);
                break;
            case SORT:
                canvas.drawLine(-7, -7, -7, 8, p); canvas.drawLine(-10, 5, -7, 8, p);
                canvas.drawLine(-7, 8, -4, 5, p); canvas.drawLine(0, -6, 9, -6, p);
                canvas.drawLine(0, 0, 6, 0, p); canvas.drawLine(0, 6, 3, 6, p);
                break;
            case BOOKMARK:
                path.moveTo(-6, -9); path.lineTo(6, -9); path.lineTo(6, 9);
                path.lineTo(0, 5); path.lineTo(-6, 9); path.close();
                canvas.drawPath(path, p);
                break;
            case SEARCH:
                canvas.drawCircle(-2, -2, 6, p); canvas.drawLine(2.5f, 2.5f, 8, 8, p);
                break;
            case USB:
                box.set(-6, -3, 6, 6);
                canvas.drawRoundRect(box, 2, 2, p);
                canvas.drawRect(-4, -9, 4, -3, p);
                canvas.drawLine(0, 6, 0, 10, p);
                break;
            case DEVICE:
                box.set(-6, -10, 6, 10);
                canvas.drawRoundRect(box, 3, 3, p);
                canvas.drawLine(-1.5f, 6, 1.5f, 6, p);
                break;
            case SIGNAL:
                for (int r = 7; r <= 13; r += 5) {
                    box.set(-r, 6-r, r, 6+r);
                    canvas.drawArc(box, 218, 104, false, p);
                }
                p.setStyle(Paint.Style.FILL); canvas.drawCircle(0, 6, 2, p);
                break;
            case CAMERA:
                box.set(-10, -6, 10, 8);
                canvas.drawRoundRect(box, 3, 3, p);
                canvas.drawCircle(0, 1, 3.5f, p);
                canvas.drawLine(-3, -9, 3, -9, p);
                break;
            case POWER:
                box.set(-8, -7, 8, 9);
                canvas.drawArc(box, -55, 290, false, p);
                canvas.drawLine(0, -10, 0, 0, p);
                break;
            case GRID:
            case EXPAND:
                for (int i=0; i<4; i++) {
                    if (kind == Kind.GRID) {
                        box.set(2, 2, 9, 9); canvas.drawRoundRect(box, 1.5f, 1.5f, p);
                    } else {
                        canvas.drawLine(4, 9, 9, 9, p);
                        canvas.drawLine(9, 9, 9, 4, p);
                    }
                    canvas.rotate(90);
                }
                break;
            case MOTION:
                for (int x = -6; x <= 2; x += 8) {
                    canvas.drawLine(x, -6, x+5, 0, p);
                    canvas.drawLine(x, 6, x+5, 0, p);
                }
                break;
            case MOON:
                path.moveTo(-2, -9);
                path.cubicTo(-3, -1, 2, 3, 9, 2);
                path.cubicTo(5, 15, -16, 8, -7, -6);
                path.quadTo(-5, -8, -2, -9);
                canvas.drawPath(path, p);
                break;
            case PAUSE:
                canvas.drawCircle(0, 0, 9, p);
                canvas.drawLine(-3, -3, -3, 3, p); canvas.drawLine(3, -3, 3, 3, p);
                break;
            case PLUS:
            case CLOSE:
                if (kind == Kind.CLOSE) canvas.rotate(45);
                canvas.drawLine(-8, 0, 8, 0, p); canvas.drawLine(0, -8, 0, 8, p);
                break;
        }
        canvas.restore();
    }
}
