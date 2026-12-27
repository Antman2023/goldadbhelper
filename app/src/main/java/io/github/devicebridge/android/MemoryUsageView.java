package io.github.devicebridge.android;

import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.devicebridge.core.DeviceParsers;
import java.util.Locale;

/** A list header, so the memory summary can scroll away on smaller displays. */
final class MemoryUsageView extends LinearLayout {
    private final TextView used, available, total;
    private final MeterView meter;

    MemoryUsageView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setPadding(Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 12), Ui.dp(c, 12));
        LinearLayout card = Ui.card(c, 14);
        addView(card);
        LinearLayout heading = Ui.row(c);
        Ui.expanded(heading, Ui.heading(c, "设备内存", 16));
        total = Ui.label(c, "读取中…", 14, Ui.muted(c));
        heading.addView(total);
        card.addView(heading);
        meter = new MeterView(c);
        meter.setMax(1000);
        meter.setVisibility(GONE);
        Ui.block(card, meter, 10);
        LinearLayout amounts = Ui.row(c);
        used = Ui.label(c, "", 13, Ui.accent(c));
        available = Ui.label(c, "", 13, Ui.muted(c));
        available.setGravity(Gravity.END);
        Ui.expanded(amounts, used);
        Ui.expanded(amounts, available);
        Ui.block(card, amounts, 6);
    }

    void bind(DeviceParsers.MemoryInfo memory) {
        total.setText(human(memory.totalBytes));
        used.setText("已用 " + human(memory.usedBytes));
        available.setText("可用 " + human(memory.availableBytes));
        String source = memory.frameworkAvailability ? "由目标系统 ActivityManager 提供" : "由目标内核 MemAvailable 提供";
        available.setContentDescription("可用内存 " + human(memory.availableBytes)
                + (memory.availableBytes == null ? "" : "，" + source));
        // A missing measurement must never look like zero usage.
        if (memory.usedBytes == null || memory.totalBytes == null || memory.totalBytes <= 0) {
            meter.setVisibility(GONE);
        } else {
            meter.setIndeterminate(false);
            meter.setProgress(Math.round(1000f * memory.usedBytes / memory.totalBytes));
            meter.setVisibility(VISIBLE);
        }
    }

    private static String human(Long value) {
        if (value == null) return "未提供";
        return value < 1073741824L ? String.format(Locale.ROOT, "%.1f MB", value / 1048576d)
                : String.format(Locale.ROOT, "%.2f GB", value / 1073741824d);
    }
}
