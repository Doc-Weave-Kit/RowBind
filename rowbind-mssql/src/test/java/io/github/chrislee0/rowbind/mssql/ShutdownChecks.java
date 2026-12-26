package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.sql.*;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import javax.sql.DataSource;

final class ShutdownChecks {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    private static void block(CountDownLatch gate) {
        boolean interrupted = false;
        try {
            while (true) {
                try { if (!gate.await(5,TimeUnit.SECONDS)) throw new AssertionError(); return; }
                catch (InterruptedException e) { interrupted = true; }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }

    static void run(Path file) throws Exception {
        ExecutorService resources = Executors.newFixedThreadPool(2);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        RowBindBulkCopy writer = RowBindBulkCopy.into("t").columns(BulkColumn.integer("id"))
                .connectionTimeout(Duration.ofMillis(300),resources).shutdownTimeout(Duration.ofMillis(100));
        try {
            check(writer.tryWrite(null,() -> { throw new java.io.IOException(); }).failure instanceof java.io.IOException);
            for (String stage : new String[]{"acquiring","rollback","closing","abort"}) {
                CountDownLatch gate = new CountDownLatch(1), entered = new CountDownLatch(1), closed = new CountDownLatch(1);
                CancellationToken token = new CancellationToken();
                AtomicInteger closes = new AtomicInteger();
                AtomicReference<ImportReport> result = new AtomicReference<>();
                Connection connection = (Connection)Proxy.newProxyInstance(ShutdownChecks.class.getClassLoader(),
                    new Class<?>[]{Connection.class},(p,m,a) -> {
                        String name = m.getName();
                        if (stage.equals(name) || (stage.equals("closing") && name.equals("close"))) {
                            entered.countDown();
                            block(gate);
                        }
                        if (name.equals("close")) { closes.incrementAndGet(); closed.countDown(); }
                        if (name.equals("abort")) throw new SQLException("unsupported");
                        return null;
                    });
                DataSource pool = (DataSource)Proxy.newProxyInstance(ShutdownChecks.class.getClassLoader(),
                    new Class<?>[]{DataSource.class},(p,m,a) -> {
                        if (stage.equals("acquiring")) { entered.countDown(); block(gate); }
                        return connection;
                    });
                Future<?> running = caller.submit(() -> {
                    try {
                        writer.onReport(result::set).cancellation(token).abortOnCancel(resources).write(pool,
                            RowBind.raw(file).reusingCursor(new ProjectedColumn("id",Integer.class)),(c,d) -> {
                                if (stage.equals("abort")) {
                                    token.cancel();
                                    block(entered);
                                }
                                throw new SQLException("sink");
                            });
                        throw new AssertionError();
                    } catch (SQLException expected) {
                        if (stage.equals("acquiring")) check(expected instanceof SQLTimeoutException);
                    }
                    return null;
                });
                try {
                    check(entered.await(3,TimeUnit.SECONDS));
                    running.get(3,TimeUnit.SECONDS);
                    check(closes.get()==0 && result.get().failure!=null);
                    check(!result.get().resourceStage().equals("idle"));
                } finally { gate.countDown(); }
                check(closed.await(3,TimeUnit.SECONDS) && closes.get()==1);
            }
            CountDownLatch gate = new CountDownLatch(1), entered = new CountDownLatch(1);
            AtomicReference<Thread> late = new AtomicReference<>();
            CancellationToken stop = new CancellationToken();
            Future<ImportReport> result = caller.submit(() -> writer.async(1).cancellation(stop)
                    .tryWrite(new WriterChecks.Session().pool,() -> {
                        late.set(Thread.currentThread());
                        entered.countDown();
                        block(gate);
                        throw new java.io.IOException("late");
                    }));
            check(entered.await(3,TimeUnit.SECONDS));
            stop.cancel();
            ImportReport report;
            try {
                report = result.get(3,TimeUnit.SECONDS);
                check(!report.producerTerminated && report.isProducerAlive());
            } finally { gate.countDown(); }
            late.get().join(3000);
            check(!report.isProducerAlive());
        } finally { resources.shutdownNow(); caller.shutdownNow(); }
        System.out.println("Delayed acquisition, rollback, close, abort and producer checks passed");
    }
}
