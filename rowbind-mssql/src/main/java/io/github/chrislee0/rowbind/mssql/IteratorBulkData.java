package io.github.chrislee0.rowbind.mssql;

import com.microsoft.sqlserver.jdbc.ISQLServerBulkData;
import com.microsoft.sqlserver.jdbc.SQLServerBulkCopy;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Single-use data source. Borrows the iterator, never closes or rewinds it.
 * A window stops exactly at its output limit, without probing the next row.
 */
public final class IteratorBulkData implements ISQLServerBulkData {
    private static final long serialVersionUID = 1L;
    private final Iterator<Object[]> rows;
    private final BulkColumn[] columns;
    private final Set<Integer> ordinals;
    private final long limit;
    private Object[] current;
    private long count;
    private boolean finished;

    public IteratorBulkData(Iterator<Object[]> rows, List<BulkColumn> columns) {
        this(rows,columns,Long.MAX_VALUE);
    }

    public IteratorBulkData(Iterator<Object[]> rows, List<BulkColumn> columns, long maxOutputRows) {
        this.rows = Objects.requireNonNull(rows,"rows");
        if (maxOutputRows < 1) throw new IllegalArgumentException("Expected positive output limit");
        limit = maxOutputRows;
        this.columns = columns.toArray(new BulkColumn[0]);
        if (this.columns.length == 0) throw new IllegalArgumentException("No columns");
        Set<Integer> indexes = new LinkedHashSet<>();
        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < this.columns.length; i++) {
            if (!names.add(Objects.requireNonNull(this.columns[i],"column").name))
                throw new IllegalArgumentException("Duplicate column name");
            indexes.add(i+1);
        }
        ordinals = Collections.unmodifiableSet(indexes);
    }

    private BulkColumn column(int ordinal) {
        if (ordinal < 1 || ordinal > columns.length)
            throw new IllegalArgumentException("Invalid column ordinal " + ordinal);
        return columns[ordinal-1];
    }

    @Override public Set<Integer> getColumnOrdinals() { return ordinals; }
    @Override public String getColumnName(int ordinal) { return column(ordinal).name; }
    @Override public int getColumnType(int ordinal) { return column(ordinal).type; }
    @Override public int getPrecision(int ordinal) { return column(ordinal).precision; }
    @Override public int getScale(int ordinal) { return column(ordinal).scale; }

    public void addMappings(SQLServerBulkCopy bulk) throws SQLException {
        for (int ordinal : ordinals) bulk.addColumnMapping(ordinal,getColumnName(ordinal));
    }

    /** Rows handed to the driver in this window, independent of database commits. */
    public long rowsRead() { return count; }

    @Override public boolean next() {
        current = null;
        if (finished) return false;
        finished = true; // Do not resume a failed or exhausted window.
        if (count == limit || !rows.hasNext()) return false;
        Object[] row = rows.next();
        if (row == null || row.length != columns.length)
            throw new IllegalArgumentException("Output row " + (count+1) + ": expected " + columns.length + " columns");
        for (int i = 0; i < columns.length; i++) columns[i].validate(row[i],count+1);
        current = row;
        count++;
        finished = false;
        return true;
    }

    @Override public Object[] getRowData() {
        if (current == null) throw new IllegalStateException("No current row");
        return current;
    }
}
