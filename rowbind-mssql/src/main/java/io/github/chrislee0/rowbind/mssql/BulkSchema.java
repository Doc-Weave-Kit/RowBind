package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.ProjectedColumn;
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;
import io.github.chrislee0.rowbind.RowView;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable metadata shared across imports and output windows. */
final class BulkSchema {
    private final BulkColumn[] columns;
    private final ProjectedColumn[] projection;
    final Set<Integer> ordinals;
    private final Charset[] charsets;

    BulkSchema(List<BulkColumn> source) {
        this(source,StandardCharsets.UTF_8);
    }

    BulkSchema(List<BulkColumn> source, Charset varcharCharset) {
        Objects.requireNonNull(varcharCharset,"varcharCharset");
        columns = source.toArray(new BulkColumn[0]);
        if (columns.length == 0) throw new IllegalArgumentException("No columns");
        projection = new ProjectedColumn[columns.length];
        Set<Integer> indexes = new LinkedHashSet<>();
        Set<String> names = new HashSet<>();
        Charset[] resolved = null;
        for (int i = 0; i < columns.length; i++) {
            BulkColumn column = Objects.requireNonNull(columns[i],"column");
            if (!names.add(column.name)) throw new IllegalArgumentException("Duplicate column " + column.name);
            projection[i] = column.projection();
            indexes.add(i+1);
            if (column.type == Types.VARCHAR) {
                if (resolved == null) resolved = new Charset[columns.length];
                resolved[i] = column.charset == null ? varcharCharset : column.charset;
            }
        }
        ordinals = Collections.unmodifiableSet(indexes);
        charsets = resolved;
    }

    BulkSchema varcharCharset(Charset charset) {
        // Keep the declarations unresolved so changing the default twice still works.
        return new BulkSchema(Arrays.asList(columns),charset);
    }

    RowCursor<Object[]> project(RowBind<RowView> reader) throws IOException {
        return reader.reusingCursor(projection);
    }

    RowCursor<Object[]> projectOwned(RowBind<RowView> reader, ImportOptions config, boolean sync) throws IOException {
        return reader.projectedCursor(projection).map(row -> {
            // A filtering iterator may consume many inputs before returning its first output.
            if (config.token != null) config.token.run();
            if (sync && config.check != null && config.check != config.token) config.check.run();
            return BulkInput.isolateValues(row);
        });
    }

    BulkColumn column(int ordinal) {
        if (ordinal < 1 || ordinal > columns.length)
            throw new IllegalArgumentException("Invalid column ordinal " + ordinal);
        return columns[ordinal-1];
    }

    // Encoders are mutable. Create them only for varchar columns, per input stream.
    BulkColumn.TextBuffer[] buffers() {
        if (charsets == null) return null;
        BulkColumn.TextBuffer[] buffers = new BulkColumn.TextBuffer[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (charsets[i] != null) buffers[i] = new BulkColumn.TextBuffer(charsets[i],columns[i].precision);
        }
        return buffers;
    }

    void checkWidth(Object[] row, long number) {
        if (row == null || row.length != columns.length)
            throw new IllegalArgumentException("Output row " + number + ": expected " + columns.length + " columns");
    }

    void validateValues(Object[] row, long number, BulkColumn.TextBuffer[] buffers) {
        for (int i = 0; i < columns.length; i++) {
            if (row[i] != null) columns[i].validate(row[i],number,buffers == null ? null : buffers[i]);
        }
    }
}
