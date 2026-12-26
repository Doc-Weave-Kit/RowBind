package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static io.github.chrislee0.rowbind.mssql.WriterChecks.Session;

final class AsyncChecks {
    private static int checks;
    private static void check(boolean b) {
        if (!b) throw new AssertionError("Async check " + checks);
        checks++;
    }
    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(3,TimeUnit.SECONDS)) throw new AssertionError("Timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        }
    }
    private static RowCursor<Object[]> source(Path path) throws Exception {
        return RowBind.raw(path).reusingCursor(new ProjectedColumn("id",Integer.class));
    }

    static void run(Path path) throws Exception {
        Thread caller = Thread.currentThread();
        AtomicReference<Thread> producer = new AtomicReference<>();
        RowBindBulkCopy writer = RowBindBulkCopy.into("dbo.Test").columns(BulkColumn.integer("id"))
                .async(1,r -> {
                    Thread t = new Thread(r,"test-rowbind-producer");
                    producer.set(t);
                    return t;
                });
        Session session = new Session();
        List<Object[]> observed = new ArrayList<>();
        RowBindBulkCopy.Sender drain = (conn,data) -> {
            if (Thread.currentThread()!=caller) throw new AssertionError();
            while (data.next()) observed.add(data.getRowData());
        };
        RowBindBulkCopy.CursorFactory factory = () -> {
            if (Thread.currentThread()!=producer.get()) throw new AssertionError();
            return RowBind.raw(path).reusingCursor(new ProjectedColumn("id",Integer.class))
                    .map(row -> {
                        if (Thread.currentThread()!=producer.get()) throw new AssertionError();
                        return row;
                    }).transform(iterator -> iterator);
        };
        check(writer.commitEvery(2).execute(session.pool,null,writer.open(factory),drain)==5);
        check(session.calls.equals(Arrays.asList("setAutoCommit","commit","commit","commit","close")));
        check(!producer.get().isAlive());
        for (int i=0;i<5;i++) check(observed.get(i)[0].equals(i+1));
        Timestamp timestamp = Timestamp.valueOf("2026-01-01 00:00:00.1234567");
        byte[] bytes = {4};
        try (RowCursor<RowView> raw = RowBind.raw(path).cursor()) {
            Object[] stable = BulkInput.snapshot(new Object[]{bytes,timestamp,raw.next()});
            bytes[0]=0;
            timestamp.setNanos(0);
            raw.next();
            check(((byte[])stable[0])[0]==4);
            check(((Timestamp)stable[1]).getNanos()==123456700);
            check(((RowView)stable[2]).longValue(0)==1);
        }
        try { BulkInput.snapshot(new Object[]{new Object[]{"mutable"}}); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { check(expected.getMessage().contains("column 1")); }
        try { BulkInput.snapshot(new Object[]{new ArrayList<>()}); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { check(true); }
        session.calls.clear();
        check(writer.write(session.connection,source(path),drain)==5 && session.calls.isEmpty());
        check(writer.write(session.pool,RowBind.raw(path).limit(0).reusingCursor(new ProjectedColumn("id",Integer.class)),drain)==0);
        check(session.calls.isEmpty() && !producer.get().isAlive());

        RuntimeException error = new IllegalStateException("producer");
        CountDownLatch first = new CountDownLatch(1);
        try {
            writer.write(session.pool,source(path).map(row -> {
                if (row[0].equals(2)) { await(first); throw error; }
                return row;
            }),(conn,data) -> {
                if (!data.next()) throw new AssertionError();
                first.countDown();
                data.next();
            });
            throw new AssertionError();
        } catch (IllegalStateException failure) { check(failure == error); }
        check(session.calls.equals(Arrays.asList("setAutoCommit","rollback","close")));
        check(!producer.get().isAlive());

        CountDownLatch full = new CountDownLatch(1);
        session.calls.clear();
        session.failRollback = true;
        SQLException writeFailure = new SQLException("consumer");
        try {
            writer.write(session.pool,source(path).map(row -> {
                if (row[0].equals(3)) full.countDown();
                return row;
            }),(conn,data) -> { await(full); throw writeFailure; });
            throw new AssertionError();
        } catch (SQLException failure) {
            check(failure==writeFailure && Arrays.asList(failure.getSuppressed()).contains(session.rollbackError));
        }
        check(!producer.get().isAlive());
        check(session.calls.equals(Arrays.asList("setAutoCommit","rollback","close")));
        session.failRollback = false;
        session.calls.clear();
        try {
            writer.write(session.pool,source(path),(conn,data) -> data.next());
            throw new AssertionError();
        } catch (SQLException failure) { check(failure.getMessage().contains("stopped")); }
        check(session.calls.contains("rollback") && !session.calls.contains("commit"));
        check(!producer.get().isAlive());

        RowBind<RowView> reader = RowBind.raw(path);
        try {
            writer.async(1,r -> { throw error; }).write(session.pool,reader.cursor().map(v -> new Object[]{1}),drain);
            throw new AssertionError();
        } catch (RuntimeException failure) { check(failure == error); }
        check(reader.report().reason==ReadReport.Reason.CLOSED);
        try {
            writer.write(session.connection,() -> { throw new java.io.IOException("open"); });
            throw new AssertionError();
        } catch (java.io.UncheckedIOException failure) { check(failure.getCause().getMessage().equals("open")); }
        check(!producer.get().isAlive());

        for (int i=0;i<20;i++) {
            CountDownLatch published = new CountDownLatch(1);
            try {
                writer.write(session.connection,source(path).map(row -> {
                    if (row[0].equals(2)) { await(published); throw new IllegalArgumentException("racing producer"); }
                    return row;
                }),(conn,data) -> {
                    published.countDown();
                    throw new SQLException("racing consumer");
                });
                throw new AssertionError();
            } catch (SQLException | IllegalArgumentException expected) { check(!producer.get().isAlive()); }
        }
        CountDownLatch opening = new CountDownLatch(1);
        AtomicReference<Throwable> outcome = new AtomicReference<>();
        Thread blocked = new Thread(() -> {
            try {
                writer.write(session.pool,() -> {
                    opening.countDown();
                    await(new CountDownLatch(1));
                    throw new AssertionError();
                });
            } catch (CancellationException expected) {
                if (!Thread.currentThread().isInterrupted()) outcome.set(new AssertionError("Lost interruption"));
            } catch (Throwable other) { outcome.set(other); }
        });
        blocked.start();
        await(opening);
        blocked.interrupt();
        blocked.join(5000);
        check(!blocked.isAlive() && !producer.get().isAlive() && outcome.get()==null);
        System.out.println(checks + " async checks passed");
    }
}
