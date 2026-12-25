package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * Single-threaded, closeable pull iterator. Always use try-with-resources.
 * A successful hasNext may advance the parser and expire the previous raw view.
 * EOF is repeatable. Early close or failure invalidates further iteration.
 */
public final class RowIterator<T> implements Iterator<T>, AutoCloseable {
    private final RowCursor<T> cursor;
    private boolean ready, eof, closed;

    RowIterator(RowCursor<T> cursor) {
        this.cursor = cursor;
    }

    @Override public boolean hasNext() {
        if (eof) return false;
        if (closed) throw new IllegalStateException("Iterator closed");
        if (ready) return true;
        try {
            ready = cursor.next();
            if (!ready) {
                eof = true;
                close();
            }
            return ready;
        } catch (IOException e) {
            closed = true;
            throw new UncheckedIOException(e);
        } catch (RuntimeException | Error e) {
            closed = true;
            throw e;
        }
    }

    @Override public T next() {
        if (!hasNext()) throw new NoSuchElementException("No more rows");
        ready = false;
        return cursor.get();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { cursor.close(); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
