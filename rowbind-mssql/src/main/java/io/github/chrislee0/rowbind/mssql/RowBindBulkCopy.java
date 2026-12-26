package io.github.chrislee0.rowbind.mssql;

import com.microsoft.sqlserver.jdbc.SQLServerBulkCopy;
import com.microsoft.sqlserver.jdbc.SQLServerBulkCopyOptions;
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;
import io.github.chrislee0.rowbind.RowView;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import io.github.chrislee0.rowbind.CancellationToken;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.concurrent.ThreadFactory;

/**
 * Immutable, reusable import configuration. Supply trusted destination identifiers.
 * Configure columns before writing. File inputs use typed projection unless an initial
 * raw stage replaces it. Array inputs accept only mapped stages. User callbacks are
 * shared across copies and must be safe for concurrent calls when sharing a writer.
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
    private final ImportOptions config;

    @FunctionalInterface
    public interface CursorFactory {
        RowCursor<Object[]> open() throws IOException;
    }

    /** One producer for file reading and transformation. The caller remains the JDBC consumer. */
    public RowBindBulkCopy async(int capacity) {
        return async(capacity,config.threads != null ? config.threads : task -> new Thread(task,"rowbind-producer"));
    }

    public RowBindBulkCopy async(int capacity, ThreadFactory threads) {
        if (capacity < 1) throw new IllegalArgumentException("Expected positive queue capacity");
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,commitEvery,
                validation,capacity,config).with(c -> {
                    c.threads = Objects.requireNonNull(threads);
                    c.blockRows = 1;
                });
    }

    /** Bounded queue of blocks. The byte budget estimates payload, not JVM heap. */
    public RowBindBulkCopy asyncBlocks(int blocks, int rows, long bytesPerBlock) {
        if (rows < 2 || bytesPerBlock < 32L + 8L*rows)
            throw new IllegalArgumentException("Invalid block limits");
        return async(blocks).with(c -> { c.blockRows = rows; c.blockBytes = bytesPerBlock; });
    }

    private RowBindBulkCopy with(Consumer<ImportOptions> change) {
        ImportOptions copy = new ImportOptions(config);
        change.accept(copy);
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,commitEvery,validation,capacity,copy);
    }

    public RowBindBulkCopy threadFactory(ThreadFactory threads) {
        return with(c -> c.threads = Objects.requireNonNull(threads));
    }

    /** Called only on the JDBC caller. Use cancellation(token) for both sides. */
    public RowBindBulkCopy cancellationCheck(Runnable check) {
        return with(c -> c.check = Objects.requireNonNull(check));
    }

    public RowBindBulkCopy cancellation(CancellationToken token) {
        return with(c -> c.token = Objects.requireNonNull(token));
    }

    /** Opt in only for a dedicated DataSource whose connections support JDBC abort. */
    public RowBindBulkCopy abortOnCancel(Executor cleanupExecutor) {
        return with(c -> c.abort = Objects.requireNonNull(cleanupExecutor));
    }

    /** Dedicated, thread-independent local pools only. Supply a separate live asynchronous executor. */
    public RowBindBulkCopy connectionTimeout(Duration timeout, Executor resources) {
        if (timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Positive timeout required");
        return with(c -> {
            c.acquire = timeout.toNanos();
            c.resources = Objects.requireNonNull(resources);
        });
    }

    public RowBindBulkCopy shutdownTimeout(Duration wait) {
        if (wait.isNegative()) throw new IllegalArgumentException("Negative timeout");
        return with(c -> c.wait = wait.toNanos());
    }

    public RowBindBulkCopy timeout(Duration timeout) {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        return timeoutSeconds(Math.toIntExact(timeout.getSeconds() + (timeout.getNano()==0 ? 0 : 1)));
    }

    public RowBindBulkCopy progress(long every, Consumer<ImportReport> listener) {
        if (every < 1) throw new IllegalArgumentException("Positive interval required");
        return with(c -> { c.interval = every; c.progress = Objects.requireNonNull(listener); });
    }

    /** Print every N driver rows and again after cleanup. Printer failures are isolated. */
    public RowBindBulkCopy printSimpleStatistics(long interval, Consumer<String> printer) {
        if (interval < 1) throw new IllegalArgumentException("Positive interval required");
        return statistics(interval,printer,false);
    }

    /** Print one summary after cleanup, including on failure. */
    public RowBindBulkCopy printSimpleStatistics(Consumer<String> printer) {
        return statistics(0,printer,false);
    }

    /** As for simple statistics, with sampled timings and a final assessment. */
    public RowBindBulkCopy printDetailedStatistics(long interval, Consumer<String> printer) {
        if (interval < 1) throw new IllegalArgumentException("Positive interval required");
        return statistics(interval,printer,true);
    }

    /** Print detailed final statistics only, one call per line on the JDBC caller. */
    public RowBindBulkCopy printDetailedStatistics(Consumer<String> printer) {
        return statistics(0,printer,true);
    }

    private RowBindBulkCopy statistics(long interval, Consumer<String> printer, boolean detailed) {
        return with(c -> {
            c.printer = Objects.requireNonNull(printer,"printer");
            c.printInterval = interval;
            c.detailed = detailed;
        });
    }

    private ImportStatistics statistics() {
        return config.printer == null ? null :
                new ImportStatistics(config,batchSize,timeout,capacity,validation,commitEvery);
    }

    public RowBindBulkCopy onReport(Consumer<ImportReport> listener) {
        return with(c -> c.report = Objects.requireNonNull(listener));
    }

    /** Configure columns anywhere in the chain before writing. */
    public static RowBindBulkCopy into(String table) {
        if (table == null || table.trim().isEmpty()) throw new IllegalArgumentException("Missing table");
        return new RowBindBulkCopy(table,null,262144,600,false,true,0,BulkValidation.BASIC,0,new ImportOptions());
    }

    public RowBindBulkCopy columns(BulkColumn... columns) {
        return columns(Arrays.asList(columns));
    }

    /** Replace the entire destination schema without changing stages or writer settings. */
    public RowBindBulkCopy columns(List<BulkColumn> columns) {
        return new RowBindBulkCopy(table,new BulkSchema(columns,config.varcharCharset),batchSize,timeout,
                tableLock,keepNulls,commitEvery,validation,capacity,config);
    }

    private void requireColumns() {
        if (schema == null) throw new IllegalStateException("Configure columns(...) before writing");
    }

    private RowBindBulkCopy(String table, BulkSchema schema, int batchSize, int timeout,
                            boolean tableLock, boolean keepNulls, long commitEvery, BulkValidation validation,
                            int capacity, ImportOptions config) {
        this.capacity = capacity;
        if (config.trace != (validation == BulkValidation.STRICT)) {
            config = new ImportOptions(config);
            config.trace = validation == BulkValidation.STRICT;
        }
        this.config = config;
        this.table = table;
        this.schema = schema;
        this.batchSize = batchSize;
        this.timeout = timeout;
        this.tableLock = tableLock;
        this.keepNulls = keepNulls;
        this.commitEvery = commitEvery;
        this.validation = Objects.requireNonNull(validation,"validation");
    }

    /** Default STRICT validation encoding for varchar and varchar(max). Column overrides win. */
    public RowBindBulkCopy varcharCharset(Charset charset) {
        ImportOptions copy = new ImportOptions(config);
        copy.varcharCharset = Objects.requireNonNull(charset,"charset");
        return new RowBindBulkCopy(table,schema == null ? null : schema.varcharCharset(charset),batchSize,
                timeout,tableLock,keepNulls,commitEvery,validation,capacity,copy);
    }

    /** Defaults to BASIC. Select STRICT for value checks or NONE for trusted producers. */
    public RowBindBulkCopy validation(BulkValidation level) {
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,commitEvery,level,capacity,config);
    }

    /** Driver batch size, independent of transaction boundaries. */
    public RowBindBulkCopy batchSize(int rows) {
        if (rows < 1) throw new IllegalArgumentException("Expected positive batch size");
        return new RowBindBulkCopy(table,schema,rows,timeout,tableLock,keepNulls,commitEvery,validation,capacity,config);
    }

    public RowBindBulkCopy timeoutSeconds(int seconds) {
        if (seconds < 0) throw new IllegalArgumentException("Negative timeout");
        return new RowBindBulkCopy(table,schema,batchSize,seconds,tableLock,keepNulls,commitEvery,validation,capacity,config);
    }

    public RowBindBulkCopy tableLock(boolean enabled) {
        return new RowBindBulkCopy(table,schema,batchSize,timeout,enabled,keepNulls,commitEvery,validation,capacity,config);
    }

    public RowBindBulkCopy keepNulls(boolean enabled) {
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,enabled,commitEvery,validation,capacity,config);
    }

    /** DataSource only. Earlier output windows remain committed on subsequent failure. */
    public RowBindBulkCopy commitEvery(long outputRows) {
        if (outputRows < 1) throw new IllegalArgumentException("Expected positive window size");
        return new RowBindBulkCopy(table,schema,batchSize,timeout,tableLock,keepNulls,outputRows,validation,capacity,config);
    }

    /** Replace file projection with a raw one-to-one stage. Must be the first stage. */
    public RowBindBulkCopy map(Function<RowView,Object[]> mapper) {
        Objects.requireNonNull(mapper,"mapper");
        return with(c -> c.pipeline = c.pipeline.start(rows -> rows.map(mapper)));
    }

    /** Replace file projection with one raw iterator factory per scan. Must be the first stage. */
    public RowBindBulkCopy transform(Function<Iterator<RowView>,Iterator<Object[]>> transform) {
        Objects.requireNonNull(transform,"transform");
        return with(c -> c.pipeline = c.pipeline.start(rows -> rows.transform(transform)));
    }

    /** Append a one-to-one stage. The mapper may update its owned input array in place. */
    public RowBindBulkCopy mapMapped(Function<Object[],Object[]> mapper) {
        Objects.requireNonNull(mapper,"mapper");
        return with(c -> c.pipeline = c.pipeline.append(rows -> rows.map(mapper)));
    }

    /** Append a lazy stage. Transfer distinct output arrays and never mutate them after handoff. */
    public RowBindBulkCopy transformMapped(Function<Iterator<Object[]>,Iterator<Object[]>> transform) {
        Objects.requireNonNull(transform,"transform");
        return with(c -> c.pipeline = c.pipeline.append(rows -> rows.transform(transform)));
    }

    @FunctionalInterface
    private interface Attempt {
        void run(RowBindBulkCopy writer) throws IOException, SQLException;
    }

    /** Capture operation failures as data. Inspect failure before scheduling follow-up work. */
    public ImportReport tryWrite(DataSource pool, Path path) {
        return attempt(writer -> writer.write(pool,path));
    }

    public ImportReport tryWrite(DataSource pool, CursorFactory source) {
        return attempt(writer -> writer.write(pool,source));
    }

    private ImportReport attempt(Attempt operation) {
        long start = System.nanoTime();
        ImportReport[] result = new ImportReport[1];
        try { operation.run(onReport(r -> result[0] = r)); }
        catch (IOException | SQLException | RuntimeException failure) {
            if (result[0] == null) result[0] = new ImportReport(start,failure);
        }
        if (config.report != null) config.report.accept(result[0]);
        return result[0];
    }

    /** Direct file import. Required headers default to destination names unless from() overrides them. */
    public long write(DataSource pool, Path file) throws IOException, SQLException {
        return write(pool,raw(file));
    }

    /** Direct file import into a caller-owned connection. */
    public long write(Connection connection, Path file) throws IOException, SQLException {
        return write(connection,raw(file));
    }

    private RowBind<RowView> raw(Path file) {
        try { return RowBind.raw(file); }
        catch (RuntimeException | Error failure) {
            if (config.printer != null) statistics().finish(null,failure);
            throw failure;
        }
    }

    /** Use raw reader settings for sheet, header, limits, cancellation and text conversion. */
    public long write(DataSource pool, RowBind<RowView> reader) throws IOException, SQLException {
        return execute(pool,null,openFile(reader),this::send);
    }

    /** Uses the configured raw reader and leaves transaction control to the caller. */
    public long write(Connection connection, RowBind<RowView> reader) throws IOException, SQLException {
        return execute(null,connection,openFile(reader),this::send);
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

    RowCursor<Object[]> fileCursor(RowBind<RowView> reader) throws IOException {
        return config.pipeline.file(reader,schema,config,capacity==0,null);
    }

    BulkInput openFile(RowBind<RowView> reader) throws IOException {
        ImportStatistics stats = statistics();
        try {
            requireColumns();
            if (stats == null) return start(() -> fileCursor(reader),null,null);
            return start(() -> config.pipeline.file(reader,schema,config,capacity==0,stats.metrics),stats,null);
        } catch (IOException | RuntimeException | Error failure) {
            if (stats != null) stats.finish(null,failure);
            throw failure;
        }
    }

    private BulkInput start(CursorFactory factory, ImportStatistics stats, RowCursor<Object[]> owned) throws IOException {
        if (stats != null && stats.metrics != null) {
            CursorFactory original = factory;
            factory = () -> {
                long start = System.nanoTime();
                try { return original.open(); }
                finally { stats.metrics.setup = System.nanoTime()-start; }
            };
        }
        if (stats == null)
            return capacity == 0 ? new BulkInput(factory.open(),config,null)
                    : new BulkInput(capacity,factory,config,owned,null);
        if (stats.metrics == null)
            return capacity == 0 ? new BulkInput.Reporting(factory.open(),config,stats)
                    : new BulkInput.Reporting(capacity,factory,config,owned,stats);
        return capacity == 0 ? new BulkInput.Detailed(factory.open(),config,stats)
                : new BulkInput.Detailed(capacity,factory,config,owned,stats);
    }

    private void checkArrayInput() {
        requireColumns();
        config.pipeline.checkArrayInput();
    }

    BulkInput open(CursorFactory factory) throws IOException {
        ImportStatistics stats = statistics();
        try {
            Objects.requireNonNull(factory,"factory");
            checkArrayInput();
            return start(() -> {
                ImportMetrics m = stats == null ? null : stats.metrics;
                if (m == null) return config.pipeline.arrays(factory.open(),config,capacity==0);
                long start = System.nanoTime();
                RowCursor<Object[]> cursor;
                try { cursor = factory.open(); }
                finally { m.open = System.nanoTime()-start; }
                m.transformed = true;
                m.scan.attach(cursor);
                return config.pipeline.arrays(cursor,config,capacity==0);
            },stats,null);
        } catch (IOException | RuntimeException | Error failure) {
            if (stats != null) stats.finish(null,failure);
            throw failure;
        }
    }

    private BulkInput take(RowCursor<Object[]> rows) {
        Objects.requireNonNull(rows,"rows");
        ImportStatistics stats = statistics();
        try {
            try { checkArrayInput(); }
            catch (IllegalStateException invalid) {
                try { rows.close(); }
                catch (RuntimeException | Error cleanup) { if (cleanup != invalid) invalid.addSuppressed(cleanup); }
                throw invalid;
            }
            if (stats != null && stats.metrics != null) {
                stats.metrics.transformed = true;
                stats.metrics.scan.attach(rows);
            }
            return start(() -> config.pipeline.arrays(rows,config,capacity==0),stats,rows);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        } catch (RuntimeException | Error failure) {
            if (stats != null) stats.finish(null,failure);
            throw failure;
        }
    }

    long write(DataSource pool, RowCursor<Object[]> rows, Sender sender) throws SQLException {
        return execute(pool,null,take(rows),sender);
    }

    long write(Connection connection, RowCursor<Object[]> rows, Sender sender) throws SQLException {
        return execute(null,connection,take(rows),sender);
    }

    long execute(DataSource pool, Connection borrowed, BulkInput rows, Sender sender) throws SQLException {
        Throwable error = null;
        if (pool == null) rows.outcome = ImportReport.Outcome.CALLER_MANAGED;
        try (BulkInput input = rows) {
            try {
                if (pool == null) {
                    Objects.requireNonNull(borrowed,"connection");
                    if (commitEvery != 0) throw new IllegalStateException("commitEvery requires a DataSource");
                    if (!input.hasNext()) return 0;
                    IteratorBulkData data = new IteratorBulkData(input,schema,Long.MAX_VALUE,validation);
                    send(sender,borrowed,data,input.metrics);
                    if (input.hasNext()) throw new SQLException("Bulk copy stopped before EOF");
                    return data.rowsRead();
                }
                if (!input.hasNext()) return 0;
                try (JdbcLease lease = new JdbcLease(pool,config,input)) {
                    Connection connection = lease.connection;
                    input.check();
                    connection.setAutoCommit(false);
                    try {
                        long total = 0;
                        long window = commitEvery == 0 ? Long.MAX_VALUE : commitEvery;
                        boolean more;
                        do {
                            IteratorBulkData data = new IteratorBulkData(input,schema,window,validation);
                            send(sender,connection,data,input.metrics);
                            long count = data.rowsRead();
                            if (count == 0) throw new SQLException("Bulk copy did not consume a pending row");
                            // Preserve synchronous commit windows without reading ahead.
                            boolean probe = capacity != 0 || count < window;
                            more = probe && input.hasNext();
                            if (count < window && more)
                                throw new SQLException("Bulk copy stopped before the end of its window");
                            input.beginCommit();
                            if (input.metrics == null) connection.commit();
                            else {
                                input.metrics.commits++;
                                long start = System.nanoTime();
                                try { connection.commit(); }
                                finally { input.metrics.commit += System.nanoTime()-start; }
                            }
                            input.committed += count;
                            input.outcome = ImportReport.Outcome.LOCAL;
                            input.progress();
                            total += count;
                            if (!probe) more = input.hasNext();
                        } while (more);
                        return total;
                    } catch (SQLException | RuntimeException | Error failure) {
                        Throwable first = input.stop(failure);
                        lease.rollback = true;
                        throw BulkInput.propagate(first);
                    }
                }
            } catch (SQLException | RuntimeException | Error failure) {
                throw BulkInput.propagate(input.stop(failure));
            }
        } catch (SQLException | RuntimeException | Error failure) {
            error = failure;
            throw failure;
        } finally {
            if (rows.stats != null) rows.stats.finish(rows,error);
            if (config.report != null) {
                try { config.report.accept(new ImportReport(rows,error)); }
                catch (RuntimeException | Error observer) {
                    if (error == null) throw observer;
                    if (error != observer) error.addSuppressed(observer);
                }
            }
        }
    }

    private static void send(Sender sender, Connection connection, IteratorBulkData data, ImportMetrics metrics)
            throws SQLException {
        if (metrics == null) { sender.send(connection,data); return; }
        metrics.writes++;
        long start = System.nanoTime();
        try { sender.send(connection,data); }
        finally { metrics.jdbc += System.nanoTime()-start; }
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
        try (SQLServerBulkCopy bulk = new SQLServerBulkCopy(BulkConnection.resolve(connection))) {
            bulk.setBulkCopyOptions(options());
            bulk.setDestinationTableName(table);
            data.addMappings(bulk);
            bulk.writeToServer(data);
        }
    }
}
