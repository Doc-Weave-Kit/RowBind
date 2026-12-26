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
class BulkInput implements Iterator<Object[]>, AutoCloseable {
    private static final Object[] WAKE = new Object[0];
    private final RowCursor<Object[]> sync;
    final ImportStatistics stats;
    final ImportMetrics metrics;
    private final ArrayBlockingQueue<Object> queue;
    private ArrayBlockingQueue<Block> free;
    private Block draining;
    private int nextRow;
    private long producingRow, producingOrdinal;
    long physicalRow, ordinal;
    volatile java.nio.file.Path file;
    volatile String sheet;

    private static final class Located {
        final Object[] values;
        final long row, ordinal;
        Located(Object[] values, long row, long ordinal) {
            this.values = values;
            this.row = row;
            this.ordinal = ordinal;
        }
    }

    private void locate(RowCursor<Object[]> cursor) {
        file = cursor.file();
        sheet = cursor.sheet();
        sourceRows = cursor.sourceRows();
        errors = cursor.readErrors();
        long current = cursor.physicalRow();
        producingOrdinal = current == producingRow ? producingOrdinal+1 : 1;
        producingRow = current;
    }

    private void accept(Object item) {
        if (item instanceof Located) {
            Located located = (Located)item;
            physicalRow = located.row;
            ordinal = located.ordinal;
            pending = located.values;
        } else pending = (Object[])item;
    }

    void delivered() {
        sent++;
        if (config.progress != null && sent % config.interval == 0) progress();
    }

    void refreshSource() {
        if (sync != null) {
            sourceRows = sync.sourceRows();
            errors = sync.readErrors();
        }
    }

    void progress() {
        if (config.progress != null) config.progress.accept(new ImportReport(this,null));
    }

    IllegalArgumentException diagnostic(IllegalArgumentException error) {
        if (physicalRow == 0) return error;
        return new IllegalArgumentException(error.getMessage()+" in "+file+
                (sheet == null ? "" : " / "+sheet)+", row "+physicalRow+", output "+ordinal,error);
    }


    private static final class Block {
        final Object[] rows;
        int size;
        long bytes;
        Block(int size) { rows = new Object[size]; reset(); }
        void reset() { size = 0; bytes = 32L+8L*rows.length; }
    }
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final Thread worker;
    private volatile boolean stopping, done;
    private Object[] pending;

    final ImportReport.Status status = new ImportReport.Status();
    private boolean timing;
    private long stopStarted;
    long remaining() {
        if (!timing) { stopStarted = System.nanoTime(); timing = true; }
        return Math.max(0,config.wait-(System.nanoTime()-stopStarted));
    }

    final long start = System.nanoTime();
    volatile long sourceRows, errors;
    volatile long transformed;
    long committed, sent;
    ImportReport.Outcome outcome = ImportReport.Outcome.LOCAL;
    private final ImportOptions config;
    private Connection attached;

    BulkInput(RowCursor<Object[]> rows, ImportOptions config, ImportStatistics stats) {
        this.config = config;
        this.stats = stats;
        metrics = stats == null ? null : stats.metrics;
        Objects.requireNonNull(rows,"rows");
        sync = metrics == null ? rows : metrics.observe(rows);
        queue = null;
        worker = null;
    }

    BulkInput(int capacity, long window, RowBindBulkCopy.CursorFactory source, ImportOptions config, RowCursor<Object[]> owned, ImportStatistics stats) {
        this.config = config;
        this.stats = stats;
        metrics = stats == null ? null : stats.metrics;
        sync = null;
        try {
            queue = new ArrayBlockingQueue<>(capacity);
            if (config.blockRows > 1) free = new ArrayBlockingQueue<>(capacity);
            worker = Objects.requireNonNull(config.threads.newThread(() -> produce(source,window)),"producer thread");
            if (worker.getState() != Thread.State.NEW) throw new IllegalStateException("Expected a new thread");
            status.producer = new java.lang.ref.WeakReference<>(worker);
            worker.start();
        } catch (RuntimeException | Error start) {
            if (owned != null) {
                try { owned.close(); }
                catch (Throwable close) { suppress(start,close); }
            }
            throw start;
        }
    }

    // Select the hot path once. Subclasses are stateless because the async constructor
    // may start the producer before it returns. All state is initialized by the base.
    static class Reporting extends BulkInput {
        Reporting(RowCursor<Object[]> rows, ImportOptions options, ImportStatistics stats) {
            super(rows,options,stats);
        }
        Reporting(int capacity, long window, RowBindBulkCopy.CursorFactory source, ImportOptions options,
                  RowCursor<Object[]> owned, ImportStatistics stats) {
            super(capacity,window,source,options,owned,stats);
        }
        @Override void delivered() {
            super.delivered();
            stats.delivered(this);
        }
    }

    static final class Detailed extends Reporting {
        Detailed(RowCursor<Object[]> rows, ImportOptions options, ImportStatistics stats) {
            super(rows,options,stats);
        }
        Detailed(int capacity, long window, RowBindBulkCopy.CursorFactory source, ImportOptions options,
                 RowCursor<Object[]> owned, ImportStatistics stats) {
            super(capacity,window,source,options,owned,stats);
        }
        @Override boolean offer(ArrayBlockingQueue<Object> target, Object item) throws InterruptedException {
            return metrics.offer(target,item);
        }
        @Override Object poll(ArrayBlockingQueue<Object> source) throws InterruptedException {
            return metrics.poll(source);
        }
        @Override Object[] copyRow(Object[] values) { return metrics.snapshot(values); }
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
        catch (RuntimeException e) { status.error = e; record(e); }
    }

    private synchronized void abort() {
        if (attached == null) return;
        Connection connection = attached;
        attached = null;
        try { connection.abort(config.abort); }
        catch (SQLException | RuntimeException e) { status.error = e; record(e); }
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

    boolean offer(ArrayBlockingQueue<Object> target, Object item) throws InterruptedException {
        return target.offer(item,50,TimeUnit.MILLISECONDS);
    }

    Object poll(ArrayBlockingQueue<Object> source) throws InterruptedException {
        return source.poll(50,TimeUnit.MILLISECONDS);
    }

    Object[] copyRow(Object[] values) { return snapshot(values); }

    private void publish(Object item) throws InterruptedException {
        while (!stopping && !offer(queue,item))
            if (config.token != null) config.token.run();
    }

    private Block acquire() {
        Block result = free.poll();
        return result != null ? result : new Block(config.blockRows);
    }

    private static long payload(Object[] row) {
        long bytes = 24L + 8L*row.length;
        for (Object value : row) {
            if (value == null) continue;
            bytes += 64;
            if (value instanceof String) bytes += 2L*((String)value).length();
            else if (value instanceof byte[]) bytes += ((byte[])value).length;
            else if (value instanceof BigDecimal) bytes += ((BigDecimal)value).precision();
            else if (value instanceof RowView) {
                RowView view = (RowView)value;
                for (int i=0;i<view.size();i++) bytes += 64L+(view.text(i)==null ? 0 : 2L*view.text(i).length());
            }
        }
        return bytes;
    }

    private void produce(RowBindBulkCopy.CursorFactory source, long window) {
        RowCursor<Object[]> opened = null;
        try (RowCursor<Object[]> cursor = opened = stats == null ? source.open() :
                stats.observeProducer(this,source.open())) {
            Block block = null;
            long left = window;
            while (!stopping && cursor.hasNext()) {
                if (config.token != null) config.token.run();
                else if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                Object[] row = copyRow(cursor.next());
                transformed++;
                Object item = row;
                if (config.progress != null || config.report != null || config.trace) {
                    locate(cursor);
                    item = new Located(row,producingRow,producingOrdinal);
                }
                if (free == null) { publish(item); continue; }
                // Budget the row payload independently of optional location metadata.
                long bytes = payload(row);
                if (block == null) block = acquire();
                if (block.bytes + bytes > config.blockBytes && block.size != 0) {
                    publish(block);
                    block = acquire();
                }
                if (block.bytes + bytes > config.blockBytes)
                    throw new IllegalArgumentException("Async row exceeds block payload limit");
                block.bytes += bytes;
                block.rows[block.size++] = item;
                // Flush even a partial block at a commit boundary. Otherwise a producer
                // waiting for the previous commit could strand that window in its own block.
                boolean boundary = window > 0 && --left == 0;
                if (boundary) left = window;
                if (boundary || block.size == block.rows.length) {
                    publish(block);
                    block = null;
                }
            }
            if (block != null && !stopping) publish(block);
        } catch (Throwable error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            if (!stopping || !(error instanceof InterruptedException) || error.getSuppressed().length != 0)
                record(error instanceof IOException ? new UncheckedIOException((IOException)error) : error);
        } finally {
            if (opened != null) {
                file = opened.file(); sheet = opened.sheet();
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
        return isolateValues(java.util.Arrays.copyOf(values,values.length,Object[].class));
    }

    /** The array is already owned. Detach mutable values supplied by callbacks or defaults. */
    static Object[] isolateValues(Object[] copy) {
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
            else throw new IllegalArgumentException("Unsupported snapshot value in column "+(i+1)+": "+type.getName());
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
        Throwable first = sync == null ? failure.get() : null;
        if (first != null) throw unchecked(first);
        if (config.token != null) config.token.run();
        else if (!(config.check instanceof CancellationToken)) CancellationToken.checkInterrupt();
        if (config.check != null && config.check != config.token) config.check.run();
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
            if (draining != null) {
                accept(draining.rows[nextRow]);
                draining.rows[nextRow++] = null;
                if (nextRow == draining.size) {
                    draining.reset();
                    free.offer(draining);
                    draining = null;
                }
                break;
            }
            boolean finished = done;
            try {
                Object row = finished ? queue.poll() : poll(queue);
                check();
                if (row == WAKE || (row == null && finished)) return false;
                if (row instanceof Block) {
                    draining = (Block)row;
                    nextRow = 0;
                } else accept(row);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Bulk consumer interrupted");
            }
        }
        return true;
    }

    @Override public Object[] next() {
        if (sync != null) {
            Object[] row = sync.next();
            transformed++;
            if (config.progress != null || config.report != null || config.trace) {
                locate(sync);
                physicalRow = producingRow;
                ordinal = producingOrdinal;
            }
            return row;
        }
        if (pending == null && !hasNext()) throw new NoSuchElementException();
        Object[] row = pending;
        pending = null;
        return row;
    }

    @Override public void close() {
        if (metrics == null) { release(); return; }
        long start = System.nanoTime();
        try { release(); }
        finally { metrics.inputCleanup = System.nanoTime()-start; }
    }

    private void release() {
        if (sync != null) {
            file = sync.file(); sheet = sync.sheet();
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

        try {
            while (worker.isAlive()) {
                long remaining = remaining();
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
