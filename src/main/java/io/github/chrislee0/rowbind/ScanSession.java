package io.github.chrislee0.rowbind;

import java.io.*;
import java.util.function.Consumer;
import javax.xml.stream.XMLStreamException;
import static io.github.chrislee0.rowbind.ReadReport.Reason;

/** Checked I/O and source accounting shared by callbacks and the public cursor. */
final class ScanSession<T> implements Closeable {
    final RowScan<T> scan;
    private RowSource source;
    private final long limit;
    private final Consumer<ReadReport> release;
    private ReadReport report;

    ScanSession(RowScan<T> scan, RowSource source, long limit, Consumer<ReadReport> release) {
        this.scan=scan;
        this.source=source;
        this.limit=limit;
        this.release=release;
    }
    void profile(CursorTimings timings) {
        if (source != null) source = timings.wrap(source);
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
                scan.checkLength();
                if (source.bind(scan,row)) return true;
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
    T get() {
        if (scan.current == null) throw new IllegalStateException("No current row");
        return scan.current;
    }
    ReadReport report() { return report == null ? new ReadReport(scan,Reason.READING) : report; }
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
