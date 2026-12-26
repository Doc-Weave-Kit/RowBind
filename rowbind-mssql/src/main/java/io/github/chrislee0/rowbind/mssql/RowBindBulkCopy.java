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
import java.util.concurrent.ThreadFactory;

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
    private final int capacity;
    private final ThreadFactory threads;

    @FunctionalInterface
    public interface CursorFactory {
        RowCursor<Object[]> open() throws IOException;
    }

    /** One producer for file reading and transformation. The caller remains the JDBC consumer. */
    public RowBindBulkCopy async(int capacity) {
        return async(capacity,task -> new Thread(task,"rowbind-producer"));
    }

    public RowBindBulkCopy async(int capacity, ThreadFactory threads) {
        if (capacity < 1) throw new IllegalArgumentException("Expected positive queue capacity");
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,commitEvery,
                validation,capacity,Objects.requireNonNull(threads,"threads"));
    }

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
            return new RowBindBulkCopy(table,new BulkSchema(columns),262144,600,false,true,0,BulkValidation.BASIC,0,null);
        }
    }

    private RowBindBulkCopy(String table, BulkSchema schema, int batchSize, int timeout,
                            boolean tableLock, boolean keepNulls, long commitEvery, BulkValidation validation,
                            int capacity, ThreadFactory threads) {
        this.capacity = capacity;
        this.threads = threads;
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
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,commitEvery,level,capacity,threads);
    }

    /** Driver batch size, independent of transaction boundaries. */
    public RowBindBulkCopy batchSize(int rows) {
        if (rows < 1) throw new IllegalArgumentException("Expected positive batch size");
        return new RowBindBulkCopy(table,schema,rows,timeout,tableLock,keepNulls,commitEvery,validation,capacity,threads);
    }

    public RowBindBulkCopy timeoutSeconds(int seconds) {
        if (seconds < 0) throw new IllegalArgumentException("Negative timeout");
        return new RowBindBulkCopy(table,schema,batchSize,seconds,tableLock,keepNulls,commitEvery,validation,capacity,threads);
    }

    public RowBindBulkCopy tableLock(boolean enabled) {
        return new RowBindBulkCopy(table,schema,batchSize,timeout,enabled,keepNulls,commitEvery,validation,capacity,threads);
    }

    public RowBindBulkCopy keepNulls(boolean enabled) {
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,enabled,commitEvery,validation,capacity,threads);
    }

    /** DataSource only. Earlier output windows remain committed on subsequent failure. */
    public RowBindBulkCopy commitEvery(long outputRows) {
        if (outputRows < 1) throw new IllegalArgumentException("Expected positive window size");
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,outputRows,validation,capacity,threads);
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
        return write(pool,() -> schema.project(reader));
    }

    /** Uses the configured raw reader and leaves transaction control to the caller. */
    public long write(Connection connection, RowBind<RowView> reader) throws IOException, SQLException {
        return write(connection,() -> schema.project(reader));
    }

    public <T> long write(DataSource pool, RowBind<T> reader,
                          Function<? super T,Object[]> map) throws IOException, SQLException {
        return write(pool,() -> reader.cursor().map(map));
    }

    public <T> long write(Connection connection, RowBind<T> reader,
                          Function<? super T,Object[]> map) throws IOException, SQLException {
        return write(connection,() -> reader.cursor().map(map));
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

    /** Open, iterate and close the whole pipeline on its owning thread. */
    public long write(DataSource pool, CursorFactory factory) throws IOException, SQLException {
        return execute(pool,null,open(factory),this::send);
    }

    public long write(Connection connection, CursorFactory factory) throws IOException, SQLException {
        return execute(null,connection,open(factory),this::send);
    }

    BulkInput open(CursorFactory factory) throws IOException {
        Objects.requireNonNull(factory,"factory");
        return capacity == 0 ? new BulkInput(factory.open()) : new BulkInput(capacity,factory,threads,null);
    }

    private BulkInput take(RowCursor<Object[]> rows) {
        Objects.requireNonNull(rows,"rows");
        return capacity == 0 ? new BulkInput(rows) : new BulkInput(capacity,() -> rows,threads,rows);
    }

    long write(DataSource pool, RowCursor<Object[]> rows, Sender sender) throws SQLException {
        return execute(pool,null,take(rows),sender);
    }

    long write(Connection connection, RowCursor<Object[]> rows, Sender sender) throws SQLException {
        return execute(null,connection,take(rows),sender);
    }

    long execute(DataSource pool, Connection borrowed, BulkInput rows, Sender sender) throws SQLException {
        try (BulkInput input = rows) {
            try {
                if (pool == null) {
                    Objects.requireNonNull(borrowed,"connection");
                    if (commitEvery != 0) throw new IllegalStateException("commitEvery requires a DataSource");
                    if (!input.hasNext()) return 0;
                    IteratorBulkData data = new IteratorBulkData(input,schema,Long.MAX_VALUE,validation);
                    sender.send(borrowed,data);
                    if (input.hasNext()) throw new SQLException("Bulk copy stopped before EOF");
                    return data.rowsRead();
                }
                if (!input.hasNext()) return 0;
                try (Connection connection = pool.getConnection()) {
                    connection.setAutoCommit(false);
                    try {
                        long total = 0;
                        long window = commitEvery == 0 ? Long.MAX_VALUE : commitEvery;
                        boolean more;
                        do {
                            IteratorBulkData data = new IteratorBulkData(input,schema,window,validation);
                            sender.send(connection,data);
                            long count = data.rowsRead();
                            if (count == 0) throw new SQLException("Bulk copy did not consume a pending row");
                            // Preserve synchronous commit windows without reading ahead.
                            boolean probe = capacity != 0 || count < window;
                            more = probe && input.hasNext();
                            if (count < window && more)
                                throw new SQLException("Bulk copy stopped before the end of its window");
                            input.check();
                            connection.commit();
                            total += count;
                            if (!probe) more = input.hasNext();
                        } while (more);
                        return total;
                    } catch (SQLException | RuntimeException | Error failure) {
                        Throwable first = input.stop(failure);
                        try { connection.rollback(); }
                        catch (SQLException | RuntimeException | Error cleanup) {
                            if (cleanup != first) first.addSuppressed(cleanup);
                        }
                        throw BulkInput.propagate(first);
                    }
                }
            } catch (SQLException | RuntimeException | Error failure) {
                throw BulkInput.propagate(input.stop(failure));
            }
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
