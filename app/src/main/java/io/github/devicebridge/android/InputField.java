package io.github.devicebridge.android;

import android.content.Context;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Keeps Android's editing, input method and accessibility behavior inside the app's field. */
final class InputField extends EditText {
    private TextView error;
    private boolean embedded;

    InputField(Context c, String hint) {
        super(c);
        setSingleLine(true);
        setImeOptions(getImeOptions());
        setHint(hint);
        setTextSize(15);
        setMinimumHeight(Ui.dp(c, 50));
        applyAppearance();
        addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            public void onTextChanged(CharSequence value, int start, int before, int count) {}
            public void afterTextChanged(Editable value) { clearError(); }
        });
    }

    @Override public void setImeOptions(int options) {
        // A fullscreen extract editor would obscure the rest of the form in landscape.
        super.setImeOptions(options | EditorInfo.IME_FLAG_NO_FULLSCREEN);
    }

    void inSearchBar() {
        embedded = true;
        applyAppearance();
    }

    void applyAppearance() {
        Context c = getContext();
        setTextColor(Ui.ink(c));
        setHintTextColor(Ui.muted(c));
        if (embedded) setBackground(null);
        else if (error != null) {
            error.setTextColor(Ui.color(c, R.color.ui_danger));
            setBackground(Ui.outline(c, Ui.surface(c), 12, error.getCurrentTextColor(), 2));
        } else {
            StateListDrawable states = new StateListDrawable();
            states.addState(new int[]{android.R.attr.state_focused}, Ui.outline(c, Ui.surface(c), 12, Ui.accent(c), 2));
            states.addState(new int[]{}, Ui.outline(c, Ui.page(c), 12, Ui.line(c), 1));
            setBackground(states);
        }
        int x = embedded ? 0 : Ui.dp(c, 14);
        setPadding(x, Ui.dp(c, 10), x, Ui.dp(c, 10));
    }

    /** A nearby label stays readable with the keyboard open. Editing clears the previous result. */
    void invalid(CharSequence reason) {
        requestFocus();
        CharSequence text = reason == null ? "请检查输入内容" : reason;
        announceForAccessibility(text);
        if (error == null) {
            if (!(getParent() instanceof LinearLayout) ||
                    ((LinearLayout) getParent()).getOrientation() != LinearLayout.VERTICAL) {
                Ui.notice(getRootView(), text);
                return;
            }
            LinearLayout parent = (LinearLayout) getParent();
            Context c = getContext();
            error = Ui.label(c, text, 13, Ui.color(c, R.color.ui_danger));
            error.setPadding(Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 6));
            parent.addView(error, parent.indexOfChild(this) + 1);
            applyAppearance();
        } else error.setText(text);
        error.post(() -> {
            if (error != null) error.requestRectangleOnScreen(
                    new android.graphics.Rect(0, 0, error.getWidth(), error.getHeight()));
        });
    }

    private void clearError() {
        if (error == null) return;
        if (error.getParent() instanceof LinearLayout) ((LinearLayout)error.getParent()).removeView(error);
        error = null;
        applyAppearance();
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setContentInvalid(error != null);
    }
}
