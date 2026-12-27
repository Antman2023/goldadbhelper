package io.github.devicebridge.android;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Buttons share a row when their actual translated labels fit, and stack otherwise. */
final class ActionStrip extends LinearLayout {
    ActionStrip(Context context) {
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int available = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        int gap = Ui.dp(getContext(), 8);
        int count = 0, needed = 0;
        for (int i = 0; i < getChildCount(); i++) {
            TextView button = (TextView) getChildAt(i);
            if (button.getVisibility() == View.GONE) continue;
            int label = (int) Math.ceil(button.getPaint().measureText(button.getText().toString()));
            int width = Math.max(button.getMinimumWidth(),
                    label + button.getCompoundPaddingLeft() + button.getCompoundPaddingRight());
            needed += width + (count++ == 0 ? 0 : gap);
        }
        boolean stack = needed > available && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED;
        setOrientation(stack ? VERTICAL : HORIZONTAL);
        int visible = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View button = getChildAt(i);
            if (button.getVisibility() == View.GONE) continue;
            LayoutParams params = (LayoutParams) button.getLayoutParams();
            params.width = stack ? LayoutParams.MATCH_PARENT : LayoutParams.WRAP_CONTENT;
            params.height = LayoutParams.WRAP_CONTENT;
            params.weight = stack ? 0 : 1;
            int space = visible++ == 0 ? 0 : gap;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            params.leftMargin = stack || rtl ? 0 : space;
            params.rightMargin = !stack && rtl ? space : 0;
            params.topMargin = stack ? space : 0;
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
