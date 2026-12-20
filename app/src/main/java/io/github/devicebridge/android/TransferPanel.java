package io.github.devicebridge.android;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/** Sample on the main thread instead of posting a runnable for every SYNC chunk. */
final class TransferPanel implements Runnable {
    private final TransferBatch batch;
    private final TextView heading, info;
    private final ProgressBar progress;
    private final AlertDialog dialog;

    TransferPanel(MainActivity activity, TransferBatch batch) {
        this.batch = batch;
        LinearLayout panel = Ui.col(activity);
        heading = Ui.text(activity, "", 15);
        heading.setMaxLines(3);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        info = Ui.text(activity, "", 14);
        info.setTextColor(Ui.muted(activity));
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        panel.addView(heading);
        LinearLayout.LayoutParams bounds = new LinearLayout.LayoutParams(-1, -2);
        bounds.leftMargin = bounds.rightMargin = Ui.dp(activity, 16);
        panel.addView(progress, bounds);
        panel.addView(info);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(panel);
        dialog = new AlertDialog.Builder(activity).setTitle("正在" + batch.title)
                .setView(scroll).setCancelable(false).setNegativeButton("取消传输", null).show();
        activity.ownDialog(dialog);
        Button cancel = dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
        cancel.setOnClickListener(v -> {
            cancel.setEnabled(false);
            dialog.setTitle("正在取消");
            batch.scope.cancelAsync(BridgeRuntime.CLOSERS);
            BridgeRuntime.UI.removeCallbacks(this);
            run();
        });
        run();
    }

    @Override public void run() {
        if (!dialog.isShowing()) return;
        TransferBatch.Display state = batch.display(System.nanoTime() / 1000000);
        heading.setText(state.heading);
        info.setText(state.info);
        progress.setIndeterminate(state.percent < 0);
        if (state.percent >= 0) progress.setProgress(state.percent);
        if (!batch.scope.isCancelled()) BridgeRuntime.UI.postDelayed(this, 250);
    }
    void dismiss() {
        BridgeRuntime.UI.removeCallbacks(this);
        if (dialog.isShowing()) dialog.dismiss();
    }

    static AlertDialog result(MainActivity activity, TransferBatch batch, Runnable acknowledged) {
        TextView text = Ui.text(activity, batch.summary(), 15);
        text.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(text);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(batch.title + "结果")
                .setView(scroll).setPositiveButton("确定", (d,w) -> acknowledged.run()).setOnCancelListener(d -> acknowledged.run()).setNeutralButton("展开详情", null).show();
        activity.ownDialog(dialog);
        Button toggle = dialog.getButton(DialogInterface.BUTTON_NEUTRAL);
        toggle.setOnClickListener(v -> {
            boolean expanded = !toggle.isSelected();
            toggle.setSelected(expanded);
            toggle.setText(expanded ? "收起详情" : "展开详情");
            text.setText(expanded ? batch.summary() + "\n\n" + batch.details() : batch.summary());
            scroll.scrollTo(0, 0);
        });
        return dialog;
    }
}
