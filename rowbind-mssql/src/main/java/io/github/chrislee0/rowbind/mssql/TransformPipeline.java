package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;
import io.github.chrislee0.rowbind.RowView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/** Immutable stage descriptions. Actual iterators belong to one scan on its reading thread. */
final class TransformPipeline {
    static final TransformPipeline EMPTY = new TransformPipeline(null, Collections.emptyList());

    private final Function<RowCursor<RowView>, RowCursor<Object[]>> raw;
    private final List<UnaryOperator<RowCursor<Object[]>>> mapped;

    private TransformPipeline(Function<RowCursor<RowView>, RowCursor<Object[]>> raw,
                              List<UnaryOperator<RowCursor<Object[]>>> mapped) {
        this.raw = raw;
        this.mapped = mapped;
    }

    TransformPipeline start(Function<RowCursor<RowView>, RowCursor<Object[]>> stage) {
        if (raw != null || !mapped.isEmpty())
            throw new IllegalStateException("A raw map or transform must be the first and only raw stage");
        return new TransformPipeline(stage, mapped);
    }

    TransformPipeline append(UnaryOperator<RowCursor<Object[]>> stage) {
        List<UnaryOperator<RowCursor<Object[]>>> next = new ArrayList<>(mapped);
        next.add(stage);
        return new TransformPipeline(raw, Collections.unmodifiableList(next));
    }

    void checkArrayInput() {
        if (raw != null)
            throw new IllegalStateException("Raw map/transform requires a Path or RowBind.raw reader, not Object[] input");
    }

    RowCursor<Object[]> file(RowBind<RowView> reader, BulkSchema schema, ImportOptions options, boolean sync,
                             ImportMetrics metrics)
            throws IOException {
        if (metrics != null) metrics.transformed = raw != null || !mapped.isEmpty();
        long start = metrics == null ? 0 : System.nanoTime();
        if (raw != null) {
            RowCursor<RowView> input;
            try { input = reader.cursor(); }
            finally { if (metrics != null) metrics.open = System.nanoTime()-start; }
            if (metrics != null) metrics.scan.attach(input);
            if (options.token != null || (sync && options.check != null)) {
                input = input.map(view -> { check(options, sync); return view; });
            }
            return arrays(raw.apply(input), options, sync);
        }
        RowCursor<Object[]> input;
        try { input = mapped.isEmpty() ? schema.project(reader) : schema.projectOwned(reader); }
        finally { if (metrics != null) metrics.open = System.nanoTime()-start; }
        if (metrics != null) metrics.scan.attach(input);
        return mapped.isEmpty() ? input : apply(input, options, sync, true);
    }

    RowCursor<Object[]> arrays(RowCursor<Object[]> rows, ImportOptions options, boolean sync) {
        return mapped.isEmpty() ? rows : apply(rows, options, sync, false);
    }

    // A filter may consume many inputs before the next JDBC call.
    private static void check(ImportOptions options, boolean sync) {
        if (options.token != null) options.token.run();
        if (sync && options.check != null && options.check != options.token) options.check.run();
    }

    private RowCursor<Object[]> apply(RowCursor<Object[]> rows, ImportOptions options, boolean sync, boolean owned) {
        for (UnaryOperator<RowCursor<Object[]>> stage : mapped) {
            // External cursors and raw mappers may reuse one array. Typed projection and
            // mapped outputs transfer ownership. Detach mutable elements before downstream edits.
            final boolean transferred = owned;
            rows = rows.map(row -> {
                check(options, sync);
                if (row == null) throw new IllegalArgumentException("Null input to mapped stage");
                return transferred ? BulkInput.isolateValues(row) : BulkInput.snapshot(row);
            });
            rows = stage.apply(rows);
            owned = true;
        }
        return rows;
    }
}
