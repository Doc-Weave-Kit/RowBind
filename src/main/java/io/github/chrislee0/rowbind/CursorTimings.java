package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.util.Iterator;
import javax.xml.stream.XMLStreamException;

/**
 * Optional, single-scan profiling for streaming adapters. Observe before consuming
 * the cursor. Close the returned outer cursor as usual. Sample counts refer to source
 * records or outer iterator pulls, which need not have the same cardinality.
 */
public final class CursorTimings {
    private long header, read, bind, close, records, samples;
    private long pulls, pullSamples, transform, nested;
    private boolean measuring;
    private ScanSession<?> session;

    /** Attach before constructing any eager transform. */
    public void attach(RowCursor<?> cursor) {
        if (session != null && session != cursor.root) throw new IllegalStateException("Different scan");
        if (session == null) {
            session = cursor.root;
            session.profile(this);
        }
    }

    /** Time the full outer chain, excluding nested source advancement. */
    public <T> RowCursor<T> observe(RowCursor<T> cursor) {
        attach(cursor);
        return new RowCursor<>(cursor,new Iterator<T>() {
            public boolean hasNext() {
                if (!sample(pulls)) return cursor.hasNext();
                long start = begin();
                try { return cursor.hasNext(); }
                finally { end(start); }
            }
            public T next() {
                if (!sample(pulls++)) return cursor.next();
                pullSamples++;
                long start = begin();
                try { return cursor.next(); }
                finally { end(start); }
            }
        },false);
    }

    private long begin() {
        measuring = true;
        nested = 0;
        return System.nanoTime();
    }

    private void end(long start) {
        transform += System.nanoTime()-start-nested;
        measuring = false;
    }

    // Skip the first cold pull. Separate record and output clocks handle filters and splits.
    private static boolean sample(long index) { return (index & 63) == 31; }

    // Only profiled sessions install this decorator. The normal parser has no timing flag.
    RowSource wrap(RowSource source) {
        return new RowSource() {
            private boolean header;
            private long start, parsed;

            @Override public long next(RowScan<?> scan) throws IOException, XMLStreamException {
                header = scan.beforeHeader();
                start = start(header);
                long row = source.next(scan);
                parsed = parsed(header);
                return row;
            }

            @Override public boolean bind(RowScan<?> scan, long row) {
                try { return source.bind(scan,row); }
                finally { record(start,parsed,header); }
            }

            @Override public void close() throws IOException {
                long t = System.nanoTime();
                try { source.close(); }
                finally { close += System.nanoTime()-t; }
            }
        };
    }

    private long start(boolean beforeHeader) {
        return beforeHeader || measuring || sample(records) ? System.nanoTime() : 0;
    }

    private long parsed(boolean beforeHeader) {
        return !beforeHeader && sample(records) ? System.nanoTime() : 0;
    }

    private void record(long start, long parsed, boolean beforeHeader) {
        if (start != 0) {
            long end = System.nanoTime();
            if (measuring) nested += end-start;
            if (beforeHeader) header += end-start;
            else if (parsed != 0) {
                read += parsed-start;
                bind += end-parsed;
                samples++;
            }
        }
        if (!beforeHeader) records++;
    }

    public long headerNanos() { return header; }
    public long closeNanos() { return close; }
    public long records() { return records; }
    public long samples() { return samples; }
    public long readNanos() { return read; }
    public long bindNanos() { return bind; }
    public long pulls() { return pulls; }
    public long pullSamples() { return pullSamples; }
    public long transformNanos() { return transform; }
}
