package io.github.chrislee0.rowbind.mssql;

import com.microsoft.sqlserver.jdbc.SQLServerBulkCopy;
import com.microsoft.sqlserver.jdbc.SQLServerBulkCopyOptions;
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;
import io.github.chrislee0.rowbind.RowView;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Immutable, reusable import configuration. Supply trusted destination identifiers.
 * All write methods consume and close the supplied cursor. A DataSource supplies a
 * dedicated connection for local transactions. A supplied Connection stays caller-owned.
 */
public final class RowBindBulkCopy {
    private final String table;
    private final BulkSchema schema;
    private final int batchSize, timeout;
    private final boolean tableLock, keepNulls;
    private final long commitEvery;
    private final BulkValidation validation;

    public static Destination into(String table) {
        if (table == null || table.trim().isEmpty()) throw new IllegalArgumentException("Missing table");
        return new Destination(table);
    }

    public static final class Destination {
        private final String table;

        private Destination(String table) { this.table = table; }

        public RowBindBulkCopy columns(BulkColumn... columns) {
            return columns(Arrays.asList(columns));
        }

        public RowBindBulkCopy columns(List<BulkColumn> columns) {
            return new RowBindBulkCopy(table,new BulkSchema(columns),262144,600,false,true,0,BulkValidation.BASIC);
        }
    }

    private RowBindBulkCopy(String table, BulkSchema schema, int batchSize, int timeout,
                            boolean tableLock, boolean keepNulls, long commitEvery, BulkValidation validation) {
        this.table = table;
        this.schema = schema;
        this.batchSize = batchSize;
        this.timeout = timeout;
        this.tableLock = tableLock;
        this.keepNulls = keepNulls;
        this.commitEvery = commitEvery;
        this.validation = Objects.requireNonNull(validation,"validation");
    }

    /** Defaults to BASIC. Select STRICT for value checks or NONE for trusted producers. */
    public RowBindBulkCopy validation(BulkValidation level) {
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,commitEvery,level);
    }

    /** Driver batch size, independent of transaction boundaries. */
    public RowBindBulkCopy batchSize(int rows) {
        if (rows < 1) throw new IllegalArgumentException("Expected positive batch size");
        return new RowBindBulkCopy(table,schema,rows,timeout,tableLock,keepNulls,commitEvery,validation);
    }

    public RowBindBulkCopy timeoutSeconds(int seconds) {
        if (seconds < 0) throw new IllegalArgumentException("Negative timeout");
        return new RowBindBulkCopy(table,schema,batchSize,seconds,tableLock,keepNulls,commitEvery,validation);
    }

    public RowBindBulkCopy tableLock(boolean enabled) {
        return new RowBindBulkCopy(table,schema,batchSize,timeout,enabled,keepNulls,commitEvery,validation);
    }

    public RowBindBulkCopy keepNulls(boolean enabled) {
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,enabled,commitEvery,validation);
    }

    /** DataSource only. Earlier output windows remain committed on subsequent failure. */
    public RowBindBulkCopy commitEvery(long outputRows) {
        if (outputRows < 1) throw new IllegalArgumentException("Expected positive window size");
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,outputRows,validation);
    }

    /** Direct file import. Required headers default to destination names unless from() overrides them. */
    public long write(DataSource pool, Path file) throws IOException, SQLException {
        return write(pool,RowBind.raw(file));
    }

    /** Direct file import into a caller-owned connection. */
    public long write(Connection connection, Path file) throws IOException, SQLException {
        return write(connection,RowBind.raw(file));
    }

    /** Use raw reader settings for sheet, header, limits, cancellation and text conversion. */
    public long write(DataSource pool, RowBind<RowView> reader) throws IOException, SQLException {
        return write(pool,schema.project(reader));
    }

    /** Uses the configured raw reader and leaves transaction control to the caller. */
    public long write(Connection connection, RowBind<RowView> reader) throws IOException, SQLException {
        return write(connection,schema.project(reader));
    }

    public <T> long write(DataSource pool, RowBind<T> reader,
                          Function<? super T,Object[]> map) throws IOException, SQLException {
        return write(pool,reader.cursor().map(map));
    }

    public <T> long write(Connection connection, RowBind<T> reader,
                          Function<? super T,Object[]> map) throws IOException, SQLException {
        return write(connection,reader.cursor().map(map));
    }

    /** Return the number of output rows after successful local commits. */
    public long write(DataSource pool, RowCursor<Object[]> rows) throws SQLException {
        return write(pool,rows,this::send);
    }

    /** Return output rows sent. The caller controls transaction completion. */
    public long write(Connection connection, RowCursor<Object[]> rows) throws SQLException {
        return write(connection,rows,this::send);
    }

    @FunctionalInterface
    interface Sender {
        void send(Connection connection, IteratorBulkData data) throws SQLException;
    }

    // Package-private boundary to exercise transaction logic without a SQL Server.
    long write(DataSource pool, RowCursor<Object[]> rows, Sender sender) throws SQLException {
        try (RowCursor<Object[]> input = rows) {
            Objects.requireNonNull(pool,"pool");
            if (!input.hasNext()) return 0;
            try (Connection connection = pool.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    long total = 0;
                    long window = commitEvery == 0 ? Long.MAX_VALUE : commitEvery;
                    do {
                        IteratorBulkData data = new IteratorBulkData(input,schema,window,validation);
                        sender.send(connection,data);
                        long count = data.rowsRead();
                        if (count == 0) throw new SQLException("Bulk copy did not consume a pending row");
                        if (count < window && input.hasNext())
                            throw new SQLException("Bulk copy stopped before the end of its window");
                        connection.commit();
                        total += count;
                    } while (input.hasNext());
                    return total;
                } catch (SQLException | RuntimeException | Error failure) {
                    try { connection.rollback(); }
                    catch (SQLException | RuntimeException cleanup) {
                        if (cleanup != failure) failure.addSuppressed(cleanup);
                    }
                    throw failure;
                }
            }
        }
    }

    long write(Connection connection, RowCursor<Object[]> rows, Sender sender) throws SQLException {
        try (RowCursor<Object[]> input = rows) {
            Objects.requireNonNull(connection,"connection");
            if (commitEvery != 0) throw new IllegalStateException("commitEvery requires a DataSource");
            if (!input.hasNext()) return 0;
            IteratorBulkData data = new IteratorBulkData(input,schema,Long.MAX_VALUE,validation);
            sender.send(connection,data);
            if (input.hasNext()) throw new SQLException("Bulk copy stopped before EOF");
            return data.rowsRead();
        }
    }

    SQLServerBulkCopyOptions options() throws SQLException {
        SQLServerBulkCopyOptions options = new SQLServerBulkCopyOptions();
        options.setBatchSize(batchSize);
        options.setBulkCopyTimeout(timeout);
        options.setTableLock(tableLock);
        options.setKeepNulls(keepNulls);
        options.setUseInternalTransaction(false);
        return options;
    }

    private void send(Connection connection, IteratorBulkData data) throws SQLException {
        try (SQLServerBulkCopy bulk = new SQLServerBulkCopy(connection)) {
            bulk.setBulkCopyOptions(options());
            bulk.setDestinationTableName(table);
            data.addMappings(bulk);
            bulk.writeToServer(data);
        }
    }
}
