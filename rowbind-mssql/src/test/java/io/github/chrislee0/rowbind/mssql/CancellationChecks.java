package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class CancellationChecks {
    static void run(Path file) throws Exception {
        RowBindBulkCopy base = RowBindBulkCopy.into("t").columns(BulkColumn.integer("id"));
        for (int capacity : new int[]{0,1,64,-1}) {
            CancellationToken token = new CancellationToken();
            WriterChecks.Session session = new WriterChecks.Session();
            AtomicReference<ImportReport> report = new AtomicReference<>();
            Thread owner = Thread.currentThread();
            RowBindBulkCopy copy = base.commitEvery(2).onReport(report::set)
                .cancellation(token).abortOnCancel(Runnable::run).timeout(Duration.ofMillis(1))
                .shutdownTimeout(Duration.ofSeconds(2)).cancellationCheck(() -> {
                    if (Thread.currentThread()!=owner) throw new AssertionError();
                });
            if (capacity>0) copy = copy.threadFactory(Thread::new).async(capacity);
            if (capacity<0) copy = copy.asyncBlocks(1,2,1024);
            try {
                copy.write(session.pool,RowBind.raw(file).reusingCursor(new ProjectedColumn("id",Integer.class)),
                    (c,data) -> {
                        while (data.next()) data.getRowData();
                        if (session.calls.contains("commit")) token.cancel();
                    });
                throw new AssertionError();
            } catch (CancellationException expected) {
                ImportReport r = report.get();
                if (r.failure != expected || r.driverRows!=4 || r.committedRows!=2 ||
                    !r.producerTerminated || !session.calls.equals(Arrays.asList(
                    "setAutoCommit","commit","abort","rollback","close"))) throw new AssertionError(session.calls);
            }
        }
        WriterChecks.Session session = new WriterChecks.Session();
        CancellationToken token = new CancellationToken();
        try {
            base.cancellation(token).abortOnCancel(Runnable::run).write(session.connection,
                RowBind.raw(file).reusingCursor(new ProjectedColumn("id",Integer.class)),
                (c,d) -> token.cancel());
            throw new AssertionError();
        } catch (CancellationException expected) {
            if (!session.calls.isEmpty()) throw new AssertionError();
        }
        System.out.println("Commit gate, reports and cancellation checks passed");
    }
}
