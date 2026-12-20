package io.github.devicebridge.android;

import io.github.devicebridge.core.VerifiedFileTransfer.Outcome;
import io.github.devicebridge.core.VerifiedFileTransfer.TransferException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class TransferBatchTests {
    private static int checks;
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }
    private static TransferException interrupted(Outcome outcome) throws Exception {
        Constructor<TransferException> ctor = TransferException.class.getDeclaredConstructor(
                String.class, Throwable.class, Outcome.class, List.class);
        ctor.setAccessible(true);
        return ctor.newInstance("file", new InterruptedIOException(), outcome, Collections.singletonList("cleanup"));
    }
    public static void main(String[] args) throws Exception {
        TransferBatch files = new TransferBatch(false, "fixture", Arrays.asList("a", "b", "c"));
        files.preparing("a");
        check(files.display(0).percent < 0, "no fake size during preparation");
        files.progress(0, 4096, 0);
        files.progress(1024, 4096, 500);
        TransferBatch.Display sample = files.display(500);
        check(sample.percent == 25 && sample.info.contains("2.0 KB/s") && sample.info.contains("2 秒"), "speed and ETA");
        check(!files.display(2600).info.contains("剩余"), "hide stale speed");
        files.progress(4096, 4096, 2700);
        check(files.display(2700).info.contains("校验") && files.display(2700).percent < 0, "all bytes is not success");
        files.preparing("b");
        files.progress(0, 0, 3000);
        check(files.display(3000).info.contains("校验"), "empty file still needs verification");
        files.preparing("c");
        files.progress(1024, -1, 4000);
        check(!files.display(4000).info.contains("%") && !files.display(4000).info.contains("剩余"), "unknown total");
        files.run(() -> true, i -> {
            if (i == 1) throw new IOException("ENOSPC");
            if (i == 2) throw new SecurityException("revoked");
        });
        check(files.summary().contains("成功 1 项") && files.summary().contains("失败 2 项"), "partial batch");
        check(files.details().contains("空间不足") && files.details().contains("权限不足"), "actionable reasons");

        TransferBatch cancelled = new TransferBatch(true, "fixture", Arrays.asList("a", "b", "c"));
        cancelled.run(() -> true, i -> {
            if (i == 1) {
                cancelled.scope.cancelAsync(Runnable::run);
                check(!cancelled.progress(1, 2), "cancel propagates to SYNC");
                throw interrupted(Outcome.UNKNOWN);
            }
        });
        check(cancelled.display(0).heading.contains("正在取消"), "cancel waits for cleanup");
        check(cancelled.summary().contains("成功 1 项") && cancelled.details().contains("结果未知：b")
                && cancelled.details().contains("未执行：c") && cancelled.details().contains("cleanup"),
                "lost acknowledgement stays unknown, preserving warnings");
        TransferBatch upload = new TransferBatch(true, "fixture", Arrays.asList("a", "b"));
        upload.run(() -> true, i -> { throw interrupted(i == 0 ? Outcome.COMMITTED : Outcome.NOT_COMMITTED); });
        check(upload.details().contains("成功：a") && upload.details().contains("已取消：b"), "confirmed upload survives cancellation");
        TransferBatch download = new TransferBatch(false, "fixture", Arrays.asList("a", "b"));
        download.run(() -> true, i -> { throw interrupted(Outcome.COMMITTED); });
        check(!download.summary().contains("成功"), "download must close local output successfully");
        TransferBatch offline = new TransferBatch(false, "fixture", Arrays.asList("a", "b"));
        offline.run(() -> false, i -> { throw new AssertionError("contacted offline target"); });
        check(offline.summary().contains("未执行 2 项"), "disconnected batch");
        TransferBatch worker = new TransferBatch(true, "fixture", Collections.singletonList("queued"));
        worker.scope.own(worker::interrupt);
        worker.bindWorker();
        worker.detachWorker();
        worker.scope.close();
        check(!Thread.interrupted(), "cleanup cannot interrupt a reused executor thread");
        System.out.println("TRANSFER BATCH TESTS: " + checks + " passed");
    }
}
