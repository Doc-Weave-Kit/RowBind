package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.function.Function;

/**
 * Single-threaded, closeable pull iterator. Always use try-with-resources.
 * A successful hasNext may advance the parser and expire the previous raw view.
 * EOF is repeatable. Early close or failure invalidates further iteration.
 */
public final class RowCursor<T> implements Iterator<T>, AutoCloseable {
    private final ScanSession<?> root;
    private final ScanSession<T> source;
    private final RowCursor<?> upstream;
    private final Iterator<T> stage;
    private final boolean expands;
    private boolean ready, eof, closed;

    RowCursor(ScanSession<T> cursor) {
        root = source = cursor;
        upstream = null;
        stage = null;
        expands = false;
    }

    private RowCursor(RowCursor<?> upstream, Iterator<T> stage, boolean expands) {
        this.expands = expands;
        this.upstream = upstream;
        this.root = upstream.root;
        this.stage = stage;
        source = null;
    }

    /** Source counters, including any prefetched row, before filtering or expansion. */
    public ReadReport report() { return root.report(); }
    public java.nio.file.Path file() { return root.scan.file; }
    public String sheet() { return root.scan.sheet; }
    public long physicalRow() { return root.scan.physical; }
    public long sourceRows() { return root.scan.read; }
    public long readErrors() { return root.scan.errors; }

    /** Map one input to one output without building a collection. Transfers ownership like transform. */
    public <R> RowCursor<R> map(Function<? super T, ? extends R> mapper) {
        return derive(input -> {
            Objects.requireNonNull(mapper,"mapper");
            return new Iterator<R>() {
                public boolean hasNext() { return input.hasNext(); }
                public R next() { return mapper.apply(input.next()); }
            };
        },false);
    }

    public RowCursor<T> filter(java.util.function.Predicate<? super T> keep) {
        return mapMulti((value,out) -> { if (keep.test(value)) out.accept(value); });
    }

    public <R> RowCursor<R> flatMap(Function<? super T,? extends Iterator<? extends R>> mapper) {
        return transform(input -> new Flatten<>(input,Objects.requireNonNull(mapper)));
    }

    private static final class Flatten<T,R> implements Iterator<R>, AutoCloseable {
        final Iterator<T> source;
        final Function<? super T,? extends Iterator<? extends R>> mapper;
        Iterator<? extends R> current;
        Flatten(Iterator<T> source, Function<? super T,? extends Iterator<? extends R>> mapper) {
            this.source = source;
            this.mapper = mapper;
        }
        public boolean hasNext() {
            while (current == null || !current.hasNext()) {
                close();
                if (!source.hasNext()) return false;
                current = Objects.requireNonNull(mapper.apply(source.next()));
            }
            return true;
        }
        public R next() { return current.next(); }
        public void close() {
            Iterator<?> inner = current;
            current = null;
            if (inner instanceof AutoCloseable) {
                try { ((AutoCloseable)inner).close(); }
                catch (RuntimeException e) { throw e; }
                catch (Exception e) {
                    if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                    throw new IllegalStateException("Closing nested iterator",e);
                }
            }
        }
    }

    /** Reuses one buffer for a source row. For unbounded expansion prefer flatMap. */
    public <R> RowCursor<R> mapMulti(java.util.function.BiConsumer<? super T,java.util.function.Consumer<R>> mapper) {
        return transform(input -> {
            Objects.requireNonNull(mapper);
            return new Iterator<R>() {
                private final java.util.ArrayList<R> buffer = new java.util.ArrayList<>();
                private final java.util.function.Consumer<R> emit = value -> {
                    if ((buffer.size() & 255)==255) root.scan.checkpoint();
                    buffer.add(value);
                };
                private int index;
                public boolean hasNext() {
                    while (index == buffer.size()) {
                        if (!input.hasNext()) return false;
                        buffer.clear();
                        index = 0;
                        mapper.accept(input.next(),emit);
                    }
                    return true;
                }
                public R next() { return buffer.set(index++,null); }
            };
        });
    }

    /** Invoke the factory once. Only consume and close the returned outermost iterator. */
    public <R> RowCursor<R> transform(Function<? super Iterator<T>, ? extends Iterator<R>> factory) {
        return derive(factory,true);
    }

    private <R> RowCursor<R> derive(Function<? super Iterator<T>, ? extends Iterator<R>> factory, boolean expands) {
        if (closed) throw new IllegalStateException("Iterator closed");
        try {
            Iterator<R> result = Objects.requireNonNull(factory, "transformer").apply(this);
            return new RowCursor<>(this, Objects.requireNonNull(result, "returned iterator"), expands);
        } catch (RuntimeException | Error e) {
            release(e);
            throw e;
        }
    }

    @Override public boolean hasNext() {
        if (eof) return false;
        if (closed) throw new IllegalStateException("Iterator closed");
        if (ready) return true;
        try {
            ready = stage == null ? source.advance(true) : stage.hasNext();
            if (!ready) {
                eof = true;
                close();
            }
            return ready;
        } catch (IOException e) {
            closed = true; // advance already closed the source
            throw new UncheckedIOException(e);
        } catch (RuntimeException | Error e) {
            release(e);
            throw e;
        }
    }

    @Override public T next() {
        if (!hasNext()) throw new NoSuchElementException("No more rows");
        ready = false;
        try {
            if (stage == null) return source.get();
            // A map always consumes one checked input. An arbitrary transform may
            // keep producing buffered outputs without ever advancing its source.
            if (expands) root.scan.checkpoint();
            return stage.next();
        } catch (RuntimeException | Error e) {
            release(e);
            throw e;
        }
    }

    @Override public void close() {
        Throwable failure = release(null);
        if (failure instanceof Error) throw (Error)failure;
        if (failure instanceof RuntimeException) throw (RuntimeException)failure;
        if (failure instanceof IOException) throw new UncheckedIOException((IOException)failure);
        if (failure != null) throw new IllegalStateException("Iterator close failed",failure);
    }

    // Close downstream first. Keep the first failure, including on construction and EOF.
    private Throwable release(Throwable failure) {
        if (closed) return failure;
        closed = true;
        try {
            if (source != null) {
                if (failure == null) source.close();
                else source.fail(failure);
            } else if (stage != upstream && stage instanceof AutoCloseable) {
                ((AutoCloseable)stage).close();
            }
        } catch (Throwable cleanup) {
            if (cleanup instanceof InterruptedException) Thread.currentThread().interrupt();
            if (failure == null) failure = cleanup;
            else if (failure != cleanup) failure.addSuppressed(cleanup);
        }
        return upstream == null ? failure : upstream.release(failure);
    }
}
