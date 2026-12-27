package io.github.devicebridge.android;

import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Address suggestions live in the form, so no system popup can cover the Connect button. */
final class ConnectionForm extends LinearLayout {
    private final InputField address;
    private final LinearLayout suggestions;
    private final List<String> history;

    ConnectionForm(Context c, List<String> history, Consumer<String> connect,
                   Consumer<ConnectionForm> recent, Runnable scan) {
        super(c);
        this.history = new java.util.ArrayList<>(history);
        setOrientation(VERTICAL);
        setBackground(Ui.outline(c, Ui.surface(c), 20, Ui.line(c), 1));
        setPadding(dp(16), dp(6), dp(16), dp(16));

        LinearLayout heading = Ui.row(c);
        TextView name = Ui.toolbarTitle(c, "无线连接", "无线", 17);
        Ui.expanded(heading, name);
        heading.addView(new IconView(c, IconView.Kind.HISTORY, Ui.muted(c), "连接历史", () -> recent.accept(this)),
                new LayoutParams(dp(48), dp(48)));
        heading.addView(new IconView(c, IconView.Kind.SEARCH, Ui.accent(c), "扫描局域网", scan),
                new LayoutParams(dp(48), dp(48)));
        addView(heading);

        address = Ui.edit(c, Ui.compactText(c) ? "地址:端口" : "IP 地址或主机名:端口");
        address.setId(R.id.connection_address);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI |
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        addView(address);
        suggestions = Ui.col(c);
        addView(suggestions);
        Runnable submit = () -> {
            String value = address.getText().toString().trim();
            if (value.isEmpty()) { address.invalid("请输入连接地址"); return; }
            suggestions.removeAllViews();
            connect.accept(value);
        };
        ActionButton button = Ui.button(c, "连接", submit).primary();
        Ui.block(this, button, 12);
        address.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            submit.run();
            return true;
        });
        address.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) { suggest(text.toString()); }
        });
    }

    private int dp(int size) { return Ui.dp(getContext(), size); }

    void clearHistory() {
        history.clear();
        suggestions.removeAllViews();
    }

    private void suggest(String text) {
        suggestions.removeAllViews();
        String prefix = text.trim().toLowerCase(Locale.ROOT);
        if (prefix.length() < 2) return;
        Context c = getContext();
        for (String endpoint : history) {
            if (!endpoint.toLowerCase(Locale.ROOT).startsWith(prefix) || endpoint.equalsIgnoreCase(prefix)) continue;
            TextView row = Ui.text(c, endpoint, 14);
            row.setTextColor(Ui.accent(c));
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setMinHeight(dp(48));
            row.setBackground(Ui.touch(c, 0, 12));
            row.setFocusable(true);
            row.setOnClickListener(v -> {
                address.setText(endpoint);
                address.setSelection(address.length());
                suggestions.removeAllViews();
            });
            suggestions.addView(row);
            if (suggestions.getChildCount() == 3) break;
        }
    }
}
