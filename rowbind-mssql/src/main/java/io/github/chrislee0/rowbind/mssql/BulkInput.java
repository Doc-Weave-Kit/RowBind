package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.RowCursor;
import io.github.chrislee0.rowbind.RowView;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Connection;
import io.github.chrislee0.rowbind.CancellationToken;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Single producer and single consumer. Only the calling thread touches JDBC. */
final class BulkInput implements Iterator<Object[]>, AutoCloseable {
    private static final Object[] WAKE = new Object[0];
    private final RowCursor<Object[]> sync;
    private final ArrayBlockingQueue<Object[]> queue;
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final Thread worker;
    private volatile boolean stopping, done;
    private Object[] pending;

    final long start = System.nanoTime();
    volatile long sourceRows, transformed, errors;
    long committed, sent;
    ImportReport.Outcome outcome = ImportReport.Outcome.LOCAL;
    private final ImportOptions config;
    private Connection attached;

    BulkInput(RowCursor<Object[]> rows, ImportOptions config) {
        this.config = config;
        sync = Objects.requireNonNull(rows,"rows");
        queue = null;
        worker = null;
    }

    BulkInput(int capacity, RowBindBulkCopy.CursorFactory source, ImportOptions config, RowCursor<Object[]> owned) {
        this.config = config;
        sync = null;
        try {
            queue = new ArrayBlockingQueue<>(capacity);
            worker = Objects.requireNonNull(config.threads.newThread(() -> produce(source)),"producer thread");
            if (worker.getState() != Thread.State.NEW) throw new IllegalStateException("Expected a new thread");
            worker.start();
        } catch (RuntimeException | Error start) {
            if (owned != null) {
                try { owned.close(); }
                catch (Throwable close) { suppress(start,close); }
            }
            throw start;
        }
    }

    boolean terminated() { return worker == null || !worker.isAlive(); }

    CancellationToken.Registration attach(Connection connection) {
        if (config.abort == null) return () -> {};
        synchronized (this) { attached = connection; }
        CancellationToken.Registration registration = config.token == null ? () -> {} :
                config.token.onCancel(this::requestAbort);
        return () -> {
            registration.close();
            synchronized (this) { attached = null; }
        };
    }

    // Serialize abort initiation with detaching the connection before returning it to the pool.
    private void requestAbort() {
        if (config.abort == null) return;
        try { config.abort.execute(this::abort); }
        catch (RuntimeException e) { record(e); }
    }

    private synchronized void abort() {
        if (attached == null) return;
        Connection connection = attached;
        attached = null;
        try { connection.abort(config.abort); }
        catch (SQLException | RuntimeException e) { record(e); }
    }

    void beginCommit() {
        check();
        synchronized (config.token == null ? this : config.token) {
            if (config.token != null) config.token.run();
            Throwable error = failure.get();
            if (error != null) throw unchecked(error);
            outcome = ImportReport.Outcome.UNKNOWN;
        }
    }

    private void produce(RowBindBulkCopy.CursorFactory source) {
        RowCursor<Object[]> opened = null;
        try (RowCursor<Object[]> cursor = opened = source.open()) {
            while (!stopping && cursor.hasNext()) {
                if (config.token != null) config.token.run();
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                Object[] row = snapshot(cursor.next());
                transformed++;
                while (!stopping && !queue.offer(row,50,TimeUnit.MILLISECONDS)) {
                    if (config.token != null) config.token.run();
                }
            }
        } catch (Throwable error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            if (!stopping || !(error instanceof InterruptedException) || error.getSuppressed().length != 0)
                record(error instanceof IOException ? new UncheckedIOException((IOException)error) : error);
        } finally {
            if (opened != null) {
                sourceRows = opened.sourceRows();
                errors = opened.readErrors();
            }
            if (!stopping && failure.get() != null) requestAbort();
            // Publication follows cursor cleanup. The optional wake-up never blocks on a full queue.
            done = true;
            queue.offer(WAKE);
        }
    }

    static Object[] snapshot(Object[] values) {
        if (values == null) throw new IllegalArgumentException("Async rows require a non-null array");
        Object[] copy = java.util.Arrays.copyOf(values,values.length,Object[].class);
        for (int i=0;i<copy.length;i++) {
            Object value = copy[i];
            if (value == null) continue;
            Class<?> type = value.getClass();
            if (type == String.class || type == Integer.class || type == Long.class || type == Boolean.class
                    || type == BigDecimal.class || type == Short.class || type == Byte.class
                    || type == Double.class || type == Float.class) continue;
            if (type == byte[].class) copy[i] = ((byte[])value).clone();
            else if (type == java.sql.Timestamp.class || type == java.sql.Date.class || type == java.util.Date.class)
                copy[i] = ((java.util.Date)value).clone();
            else if (type == RowView.class) copy[i] = ((RowView)value).snapshot();
            else throw new IllegalArgumentException("Unsupported async value in column "+(i+1)+": "+type.getName());
        }
        return copy;
    }

    private static void suppress(Throwable first,Throwable other) {
        if (first != other && other.getCause() != first) first.addSuppressed(other);
    }

    private Throwable record(Throwable error) {
        if (failure.compareAndSet(null,error)) return error;
        Throwable first = failure.get();
        suppress(first,error);
        return first;
    }

    void check() {
        Throwable first = failure.get();
        if (first != null) throw unchecked(first);
        CancellationToken.checkInterrupt();
        if (config.token != null) config.token.run();
        if (config.check != null) config.check.run();
    }

    private static RuntimeException unchecked(Throwable error) {
        if (error instanceof Error) throw (Error)error;
        if (error instanceof RuntimeException) return (RuntimeException)error;
        return new IllegalStateException("Producer failed",error);
    }

    // Publish before rolling back, so a producer blocked on a full queue stops immediately.
    Throwable stop(Throwable error) {
        if (sync != null) return error;
        Throwable first = record(error);
        if (!stopping) {
            stopping = true;
            if (!done) worker.interrupt();
        }
        return first;
    }

    static RuntimeException propagate(Throwable failure) throws SQLException {
        if (failure instanceof SQLException) throw (SQLException)failure;
        return unchecked(failure);
    }

    @Override public boolean hasNext() {
        check();
        if (sync != null) return sync.hasNext();
        while (pending == null) {
            boolean finished = done;
            try {
                Object[] row = finished ? queue.poll() : queue.poll(50,TimeUnit.MILLISECONDS);
                check();
                if (row == WAKE || (row == null && finished)) return false;
                pending = row;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Bulk consumer interrupted");
            }
        }
        return true;
    }

    @Override public Object[] next() {
        if (sync != null) { Object[] row = sync.next(); transformed++; return row; }
        if (!hasNext()) throw new NoSuchElementException();
        Object[] row = pending;
        pending = null;
        return row;
    }

    @Override public void close() {
        if (sync != null) {
            sourceRows = sync.sourceRows();
            errors = sync.readErrors();
            sync.close();
            return;
        }
        if (!stopping) {
            stopping = true;
            if (!done) worker.interrupt();
        }
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime()+config.wait;
        try {
            while (worker.isAlive()) {
                long remaining = deadline-System.nanoTime();
                if (remaining <= 0)
                    throw new IllegalStateException("Producer termination unconfirmed for "+worker.getName());
                try { worker.join(Math.max(1,TimeUnit.NANOSECONDS.toMillis(remaining))); }
                catch (InterruptedException e) { interrupted = true; }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
