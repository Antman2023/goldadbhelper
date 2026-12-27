package io.github.devicebridge.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import java.util.function.IntPredicate;

/** Virtualized rows shared by menus and choice dialogs, including long package and file names. */
final class MenuRows extends BaseAdapter {
    private final String[] labels;
    private final ToggleView.Kind mark;
    private final IntPredicate checked;
    private final IntPredicate enabled;
    private final boolean navigation;

    static MenuRows navigation(String[] labels, int selected) {
        return new MenuRows(labels, null, i -> i == selected, null, true);
    }

    MenuRows(String[] labels) { this(labels, null, i -> false, null); }

    MenuRows(String[] labels, ToggleView.Kind mark, IntPredicate checked, IntPredicate enabled) {
        this(labels, mark, checked, enabled, false);
    }

    private MenuRows(String[] labels, ToggleView.Kind mark, IntPredicate checked,
                     IntPredicate enabled, boolean navigation) {
        this.navigation = navigation;
        this.labels = labels;
        this.mark = mark;
        this.checked = checked;
        this.enabled = enabled;
    }

    static ListView list(Context c) {
        ListView list = new ListView(c);
        list.setDivider(new ColorDrawable(0));
        list.setDividerHeight(Ui.dp(c, 3));
        list.setCacheColorHint(0);
        list.setSelector(new ColorDrawable(0));
        list.setPadding(Ui.dp(c, 10), Ui.dp(c, 4), Ui.dp(c, 10), Ui.dp(c, 4));
        list.setClipToPadding(false);
        return list;
    }

    @Override public int getCount() { return labels.length; }
    @Override public String getItem(int i) { return labels[i]; }
    @Override public long getItemId(int i) { return i; }
    @Override public boolean areAllItemsEnabled() { return enabled == null; }
    @Override public boolean isEnabled(int i) { return enabled == null || enabled.test(i); }

    @Override public View getView(int i, View reusable, ViewGroup parent) {
        Context c = parent.getContext();
        TextView label = (TextView) reusable;
        if (label == null) {
            if (navigation) label = new Destination(c);
            else label = mark == null ? Ui.text(c, "", 15) : new ToggleView(c, mark, labels[i]);
            label.setFocusable(false);
            label.setClickable(false);
            label.setMinHeight(Ui.dp(c, 50));
            label.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            label.setPaddingRelative(Ui.dp(c, navigation ? 52 : mark == null ? 14 : 40), Ui.dp(c, 10),
                    Ui.dp(c, 12), Ui.dp(c, 10));
        }
        boolean active = checked.test(i);
        if (mark != null) ((ToggleView) label).setChecked(active);
        label.setText(labels[i]);
        if (navigation) ((Destination) label).position = i;
        label.setTextColor(navigation && i == 9 ? Ui.color(c, R.color.ui_danger) : active ? Ui.accent(c) : Ui.ink(c));
        label.setEnabled(isEnabled(i));
        label.setAlpha(label.isEnabled() ? 1f : .5f);
        label.setBackground(Ui.rowBackground(c, active));
        return label;
    }

    private static final class Destination extends TextView {
        private final ModuleIconView.Symbol icon = new ModuleIconView.Symbol();
        private int position;

        Destination(Context c) {
            super(c, null, 0);
            setTextSize(15);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float unit = getResources().getDisplayMetrics().density;
            float x = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? getWidth() - 26 * unit : 26 * unit;
            canvas.save();
            canvas.translate(x, getHeight() / 2f);
            canvas.scale(unit, unit);
            icon.draw(canvas, position, getCurrentTextColor());
            canvas.restore();
        }
    }
}
