package io.github.chrislee0.rowbind.mssql;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable metadata shared across imports and output windows. */
final class BulkSchema {
    private final BulkColumn[] columns;
    final Set<Integer> ordinals;
    private final boolean hasVarchar;

    BulkSchema(List<BulkColumn> source) {
        columns = source.toArray(new BulkColumn[0]);
        if (columns.length == 0) throw new IllegalArgumentException("No columns");
        Set<Integer> indexes = new LinkedHashSet<>();
        Set<String> names = new HashSet<>();
        boolean encoded = false;
        for (int i = 0; i < columns.length; i++) {
            BulkColumn column = Objects.requireNonNull(columns[i],"column");
            if (!names.add(column.name)) throw new IllegalArgumentException("Duplicate column " + column.name);
            indexes.add(i+1);
            encoded |= column.charset != null;
        }
        ordinals = Collections.unmodifiableSet(indexes);
        hasVarchar = encoded;
    }

    BulkColumn column(int ordinal) {
        if (ordinal < 1 || ordinal > columns.length)
            throw new IllegalArgumentException("Invalid column ordinal " + ordinal);
        return columns[ordinal-1];
    }

    // Encoders are mutable. Create them only for varchar columns, per input stream.
    BulkColumn.TextBuffer[] buffers() {
        if (!hasVarchar) return null;
        BulkColumn.TextBuffer[] buffers = new BulkColumn.TextBuffer[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (columns[i].charset != null) buffers[i] = new BulkColumn.TextBuffer(columns[i]);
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
