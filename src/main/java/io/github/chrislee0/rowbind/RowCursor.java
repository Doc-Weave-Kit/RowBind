package io.github.chrislee0.rowbind;

import java.io.*;
import java.util.Iterator;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.xml.stream.XMLStreamException;
import static io.github.chrislee0.rowbind.ReadReport.Reason;

/** Forward-only. Use try-with-resources for early exits. */
public final class RowCursor<T> implements Closeable {
    final RowScan<T> scan;
    private final RowSource source;
    private final long limit;
    private final Consumer<ReadReport> release;
    private ReadReport report;

    RowCursor(RowScan<T> scan, RowSource source, long limit, Consumer<ReadReport> release) {
        this.scan=scan;
        this.source=source;
        this.limit=limit;
        this.release=release;
    }
    private boolean transferred;

    public boolean next() throws IOException {
        if (transferred) throw new IllegalStateException("Cursor ownership transferred");
        return advance(true);
    }

    /** Transfer the remaining rows to one stateful transformation. */
    public <R> RowIterator<R> transform(Function<? super Iterator<T>, ? extends Iterator<R>> factory) {
        if (report != null || transferred) throw new IllegalStateException("Cursor closed or transferred");
        transferred = true;
        return new RowIterator<>(this).transform(factory);
    }
    private Reason exhausted;

    boolean advance(boolean autoFinish) throws IOException {
        if (report != null) return false;
        try {
            if (scan.accepted >= limit) {
                exhausted = Reason.LIMIT;
                if (autoFinish) finish(exhausted);
                return false;
            }
            while (true) {
                scan.reset();
                scan.checkpoint();
                long row = source.next(scan);
                if (row < 0) {
                    scan.complete();
                    exhausted = Reason.COMPLETED;
                    if (autoFinish) finish(exhausted);
                    return false;
                }
                if (scan.end(row)) return true;
            }
        } catch (XMLStreamException e) {
            IOException failure = new IOException("Invalid XML: "+e.getMessage(),e);
            fail(scan.cancelled == null ? failure : scan.cancelled);
            if (scan.cancelled != null) throw scan.cancelled;
            throw failure;
        } catch (IOException | RuntimeException | Error e) {
            if (scan.cancelled != null && scan.cancelled != e) {
                fail(scan.cancelled);
                throw scan.cancelled;
            }
            fail(e);
            throw e;
        }
    }
    void completeBatch(boolean more) throws IOException {
        finish(more ? exhausted : Reason.CALLBACK_STOP);
    }
    void fail(Throwable e) {
        try { finish(Reason.FAILED); }
        catch (IOException | RuntimeException | Error cleanup) { if (cleanup != e) e.addSuppressed(cleanup); }
    }
    public T get() {
        if (scan.current == null) throw new IllegalStateException("No current row");
        return scan.current;
    }
    public ReadReport report() { return report == null ? new ReadReport(scan,Reason.READING) : report; }
    void finish(Reason reason) throws IOException {
        if (report != null) return;
        scan.reset();
        try { if (source != null) source.close(); }
        catch (IOException | RuntimeException | Error e) { reason = Reason.FAILED; throw e; }
        finally {
            report = new ReadReport(scan,reason);
            release.accept(report);
        }
    }
    @Override public void close() throws IOException { finish(Reason.CLOSED); }
}
