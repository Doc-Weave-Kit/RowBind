package io.github.chrislee0.rowbind.mssql;

import com.microsoft.sqlserver.jdbc.ISQLServerBulkData;
import com.microsoft.sqlserver.jdbc.SQLServerBulkCopy;
import java.nio.charset.Charset;
import java.sql.SQLException;
import java.util.Iterator;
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
    private final BulkSchema schema;
    private final BulkColumn.TextBuffer[] buffers;
    private final long limit;
    @FunctionalInterface
    private interface Check { void validate(Object[] row, long number); }

    private static final Check TRUST = (row,number) -> {};
    private final Check check;
    private boolean positioned;
    private Object[] current;
    private long count;
    private boolean finished;

    public IteratorBulkData(Iterator<Object[]> rows, List<BulkColumn> columns) {
        this(rows,columns,Long.MAX_VALUE,BulkValidation.BASIC);
    }

    public IteratorBulkData(Iterator<Object[]> rows, List<BulkColumn> columns, BulkValidation validation) {
        this(rows,columns,Long.MAX_VALUE,validation);
    }

    public IteratorBulkData(Iterator<Object[]> rows, List<BulkColumn> columns, long maxOutputRows) {
        this(rows,columns,maxOutputRows,BulkValidation.BASIC);
    }

    public IteratorBulkData(Iterator<Object[]> rows, List<BulkColumn> columns, long maxOutputRows,
                            BulkValidation validation) {
        this(rows,new BulkSchema(columns),maxOutputRows,validation);
    }

    public IteratorBulkData(Iterator<Object[]> rows, List<BulkColumn> columns, BulkValidation validation,
                            Charset varcharCharset) {
        this(rows,columns,Long.MAX_VALUE,validation,varcharCharset);
    }

    public IteratorBulkData(Iterator<Object[]> rows, List<BulkColumn> columns, long maxOutputRows,
                            BulkValidation validation, Charset varcharCharset) {
        this(rows,new BulkSchema(columns,varcharCharset),maxOutputRows,validation);
    }

    IteratorBulkData(Iterator<Object[]> rows, BulkSchema schema, long maxOutputRows, BulkValidation validation) {
        this.rows = Objects.requireNonNull(rows,"rows");
        if (maxOutputRows < 1) throw new IllegalArgumentException("Expected positive output limit");
        limit = maxOutputRows;
        this.schema = schema;
        Objects.requireNonNull(validation,"validation");
        buffers = validation == BulkValidation.STRICT ? schema.buffers() : null;
        ImportMetrics metrics = rows instanceof BulkInput ? ((BulkInput)rows).metrics : null;
        Check selected;
        switch (validation) {
            case NONE: selected = TRUST; break;
            case BASIC: selected = schema::checkWidth; break;
            case STRICT: selected = (row,number) -> {
                schema.checkWidth(row,number);
                schema.validateValues(row,number,buffers);
            }; break;
            default: throw new AssertionError(validation);
        }
        check = metrics == null || validation == BulkValidation.NONE ? selected : (row,number) -> {
            long start = metrics.validation.start();
            try { selected.validate(row,number); }
            finally { metrics.validation.finish(start); }
        };
    }

    @Override public Set<Integer> getColumnOrdinals() { return schema.ordinals; }
    @Override public String getColumnName(int ordinal) { return schema.column(ordinal).name; }
    @Override public int getColumnType(int ordinal) { return schema.column(ordinal).type; }
    @Override public int getPrecision(int ordinal) { return schema.column(ordinal).precision; }
    @Override public int getScale(int ordinal) { return schema.column(ordinal).scale; }

    public void addMappings(SQLServerBulkCopy bulk) throws SQLException {
        for (int ordinal : schema.ordinals) bulk.addColumnMapping(ordinal,getColumnName(ordinal));
    }

    /** Rows handed to the driver in this window, independent of database commits. */
    public long rowsRead() { return count; }

    @Override public boolean next() {
        positioned = false;
        current = null;
        if (finished) return false;
        finished = true; // Do not resume a failed or exhausted window.
        if (count == limit || !rows.hasNext()) return false;
        Object[] row = rows.next();
        try {
            check.validate(row,count+1);
        } catch (IllegalArgumentException invalid) {
            throw rows instanceof BulkInput ? ((BulkInput)rows).diagnostic(invalid) : invalid;
        }
        if (rows instanceof BulkInput) ((BulkInput)rows).delivered();
        positioned = true;
        current = row;
        count++;
        finished = false;
        return true;
    }

    @Override public Object[] getRowData() {
        if (!positioned) throw new IllegalStateException("No current row");
        return current;
    }
}
