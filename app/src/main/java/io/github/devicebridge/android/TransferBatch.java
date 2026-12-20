package io.github.devicebridge.android;

import io.github.devicebridge.core.OperationScope;
import io.github.devicebridge.core.VerifiedFileTransfer;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One worker owns the journal. The UI samples only the current file until completion. */
final class TransferBatch {
    interface Item { void transfer(int index) throws Exception; }
    interface Connection { boolean connected(); }
    enum State {
        SUCCESS("成功"), FAILED("失败"), CANCELLED("已取消"), SKIPPED("未执行"), UNKNOWN("结果未知");
        final String label;
        State(String label) { this.label = label; }
    }

    final OperationScope scope = new OperationScope();
    final String title, target;
    final boolean upload;
    private final List<String> names;
    private final int[] counts = new int[State.values().length];
    private final StringBuilder details = new StringBuilder();
    private int completed, warnings;
    private long bytes, total = -1, lastBytes, lastTime;
    private double speed;
    private String file;
    private int current;
    private Thread worker;

    TransferBatch(boolean upload, String target, List<String> names) {
        this.upload = upload;
        this.title = upload ? "上传" : "下载";
        this.target = target;
        this.names = new ArrayList<>(names);
    }

    // Do not cancel a queued Future: even a job cancelled before start must release its
    // snapshots and account for every item. Never interrupt a reused pool thread.
    synchronized void bindWorker() throws InterruptedIOException {
        worker = Thread.currentThread();
        scope.checkActive();
    }
    synchronized void interrupt() { if (worker != null) worker.interrupt(); }
    synchronized void detachWorker() { worker = null; }

    synchronized void preparing(String name) {
        file = name;
        current = completed + 1;
        bytes = lastBytes = 0;
        speed = 0;
        total = -1;
        lastTime = -1;
    }
    synchronized boolean progress(long transferred, long size) {
        return progress(transferred, size, System.nanoTime() / 1000000);
    }
    synchronized boolean progress(long transferred, long size, long now) {
        if (scope.isCancelled() || Thread.currentThread().isInterrupted()) return false;
        bytes = transferred;
        total = size;
        if (lastTime < 0) lastTime = now;
        long elapsed = now - lastTime;
        if (elapsed >= 250) {
            speed = (bytes - lastBytes) * 1000.0 / elapsed;
            lastBytes = bytes;
            lastTime = now;
        }
        return true;
    }

    static final class Display {
        final String heading, info;
        final int percent;
        Display(String heading, String info, int percent) {
            this.heading = heading;
            this.info = info;
            this.percent = percent;
        }
    }
    synchronized Display display(long now) {
        if (scope.isCancelled()) return new Display("正在取消…", "正在等待传输结束并清理临时文件", -1);
        if (file == null) return new Display("正在准备…", "共 " + names.size() + " 项", -1);
        String heading = "第 " + current + " 项，共 " + names.size() + " 项\n" + file;
        if (lastTime < 0) return new Display(heading, "正在准备文件…", -1);
        if (total >= 0 && bytes >= total) return new Display(heading, size(bytes) + " · 正在校验并收尾…", -1);
        int percent = total > 0 ? Math.min(99, (int)(bytes * 100.0 / total)) : -1;
        String info = size(bytes);
        if (percent >= 0) info += " / " + size(total) + " · " + percent + "%";
        if (speed > 0 && now - lastTime < 2000) {
            info += "\n" + size((long)speed) + "/s";
            if (total > 0) info += " · 预计剩余 " + (long)Math.ceil((total - bytes) / speed) + " 秒";
        }
        return new Display(heading, info, percent);
    }
    static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1048576) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024d);
        if (bytes < 1073741824) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576d);
        return String.format(Locale.ROOT, "%.1f GB", bytes / 1073741824d);
    }

    void verified(String name, VerifiedFileTransfer.Report report) {
        details.append(name).append(" · ").append(size(report.bytes)).append("\nSHA-256 ").append(report.sha256).append('\n');
        for (String warning : report.cleanupWarnings) warning(warning);
    }
    void warning(String text) { warnings++; details.append("提醒：").append(text).append('\n'); }
    private void record(State state, String reason) {
        counts[state.ordinal()]++;
        details.append(state.label).append("：").append(names.get(completed++));
        if (reason != null) details.append(" · ").append(reason);
        details.append("\n\n");
    }
    void run(Connection connection, Item item) {
        while (completed < names.size() && !scope.isCancelled() && !Thread.currentThread().isInterrupted()
                && connection.connected()) {
            preparing(names.get(completed));
            try {
                scope.checkActive();
                item.transfer(completed);
                record(State.SUCCESS, null);
            } catch (VerifiedFileTransfer.TransferException e) {
                for (String warning : e.cleanupWarnings) warning(warning);
                if (upload && e.outcome == VerifiedFileTransfer.Outcome.UNKNOWN)
                    record(State.UNKNOWN, "可能已写入目标，请核对后再操作。"+reason(e.getCause()));
                else if (upload && e.outcome == VerifiedFileTransfer.Outcome.COMMITTED)
                    record(State.SUCCESS, "目标已确认写入，收尾时中断");
                else record(e.cancelled || scope.isCancelled() ? State.CANCELLED : State.FAILED, reason(e.getCause()));
            } catch (Exception e) {
                record(scope.isCancelled() ? State.CANCELLED : State.FAILED, reason(e));
            }
        }
        skipRemaining(scope.isCancelled() || Thread.currentThread().isInterrupted() ? "操作已取消" : "设备已断开");
    }
    static String reason(Throwable error) {
        if (error == null) return "操作未完成";
        String message = error.getMessage();
        if (message == null) return error.getClass().getSimpleName();
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("enospc") || lower.contains("no space")) return "空间不足，请清理存储后重试";
        if (error instanceof SecurityException || lower.contains("permission denied")) return "读写权限不足，请重新授权或更换目录";
        if (lower.contains("eexist") || lower.contains("already exists")) return "目标已存在，未覆盖同名文件";
        return message;
    }
    void skipRemaining(String reason) {
        while (completed < names.size()) record(State.SKIPPED, reason);
    }
    String summary() {
        StringBuilder text = new StringBuilder("目标：").append(target).append("\n共 ").append(names.size()).append(" 项");
        for (State state : State.values()) {
            int count = counts[state.ordinal()];
            if (count > 0) text.append("\n").append(state.label).append(" ").append(count).append(" 项");
        }
        if (warnings > 0) text.append("\n有 ").append(warnings).append(" 条提醒，请查看详情");
        return text.toString();
    }
    String details() { return details.toString().trim(); }
}
