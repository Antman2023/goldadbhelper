package io.github.devicebridge.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

/** A text action with an app-owned shape, focus treatment and disabled state. */
final class ActionButton extends TextView {
    ActionButton(Context context, CharSequence title, Runnable action) {
        super(context, null, 0);
        setText(title);
        setTextSize(15);
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setGravity(Gravity.CENTER);
        setMinHeight(Ui.dp(context, 48));
        setMinimumWidth(Ui.dp(context, 48));
        setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 12), Ui.dp(context, 8));
        setFocusable(true);
        setOnClickListener(v -> action.run());
        colors(Ui.accent(context), Ui.selected(context));
    }

    ActionButton primary() {
        return colors(Ui.color(getContext(), R.color.ui_on_accent), Ui.accent(getContext()));
    }

    ActionButton quiet() {
        return colors(Ui.accent(getContext()), 0);
    }

    ActionButton colors(int foreground, int background) {
        Context c = getContext();
        int[] disabled = {-android.R.attr.state_enabled};
        setTextColor(new ColorStateList(new int[][]{disabled, {}}, new int[]{Ui.muted(c), foreground}));
        StateListDrawable states = new StateListDrawable();
        states.addState(disabled, Ui.rounded(Ui.raised(c), Ui.dp(c, 13)));
        states.addState(new int[]{android.R.attr.state_focused, -android.R.attr.state_pressed},
                Ui.outline(c, background, 13, foreground, 2));
        int highlight = (foreground & 0x00ffffff) | 0x24000000;
        states.addState(new int[]{}, Compatibility.ripple(highlight, Ui.rounded(background, Ui.dp(c, 13)),
                Ui.rounded(0xffffffff, Ui.dp(c, 13))));
        setBackground(states);
        return this;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.Button");
    }

    @Override public void onInitializeAccessibilityEvent(AccessibilityEvent event) {
        super.onInitializeAccessibilityEvent(event);
        event.setClassName("android.widget.Button");
    }
}
