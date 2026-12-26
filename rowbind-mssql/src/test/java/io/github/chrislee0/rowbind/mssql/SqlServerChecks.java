package io.github.chrislee0.rowbind.mssql;

import com.microsoft.sqlserver.jdbc.SQLServerBulkCopy;
import com.microsoft.sqlserver.jdbc.SQLServerBulkCopyOptions;
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;
import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

/** Opt-in only. Use a test server. All tables are local to the owning JDBC session. */
final class SqlServerChecks {
    private static final List<BulkColumn> IDS = Collections.singletonList(integer("id"));

    static void offlineWindows() throws Exception {
        Path file = Files.createTempFile("rb-window-", ".csv");
        try {
            Files.write(file,Arrays.asList("id","1","2","3"),StandardCharsets.UTF_8);
            try (RowCursor<Object[]> rows = RowBind.read(file,Id.class).cursor()
                    .transform(input -> new Iterator<Object[]>() {
                        int left, id;
                        public boolean hasNext() { return left > 0 || input.hasNext(); }
                        public Object[] next() {
                            if (left == 0) {
                                id = input.next().id;
                                left = 3;
                            }
                            left--;
                            return new Object[]{id};
                        }
                    })) {
                int total = 0;
                while (rows.hasNext()) {
                    IteratorBulkData data = new IteratorBulkData(rows,IDS,2);
                    while (data.next()) {
                        if ((Integer)data.getRowData()[0] != total/3+1) throw new AssertionError(total);
                        total++;
                    }
                    if (data.rowsRead() != (total == 9 ? 1 : 2)) throw new AssertionError("Window length");
                }
                if (total != 9 || rows.report().accepted != 3) throw new AssertionError(total);
            }
        } finally { Files.deleteIfExists(file); }
    }

    static void run() throws Exception {
        String url = System.getenv("ROWBIND_SQLSERVER_TEST_URL");
        if (url == null || url.trim().isEmpty()) {
            System.out.println("SKIPPED SQL Server integration (ROWBIND_SQLSERVER_TEST_URL unset)");
            return;
        }
        try (Connection c = DriverManager.getConnection(url)) {
            roundTrip(c);
            direct(c);
            extendedTypes(c);
        }
        for (int workers : new int[]{1,2,4}) {
            ExecutorService pool = Executors.newFixedThreadPool(workers);
            List<Future<Void>> tasks = new ArrayList<>();
            try {
                CompletionService<Void> results = new ExecutorCompletionService<>(pool);
                for (int i=0; i<workers; i++) tasks.add(results.submit(() -> {
                    load(url,workers);
                    return null;
                }));
                for (int i=0; i<workers; i++) results.take().get();
            } finally {
                for (Future<Void> task : tasks) task.cancel(true);
                pool.shutdownNow();
                if (!pool.awaitTermination(180,TimeUnit.SECONDS)) throw new AssertionError("Worker timeout");
            }
        }
        System.out.println("SQL Server checks passed");
    }

    private static void write(Connection c, String table, IteratorBulkData data, int batch) throws SQLException {
        try (SQLServerBulkCopy copy = new SQLServerBulkCopy(c)) {
            SQLServerBulkCopyOptions options = new SQLServerBulkCopyOptions();
            options.setBatchSize(batch);
            options.setKeepNulls(true);
            options.setUseInternalTransaction(false);
            options.setTableLock(false);
            options.setBulkCopyTimeout(120);
            copy.setBulkCopyOptions(options);
            copy.setDestinationTableName(table);
            data.addMappings(copy);
            copy.writeToServer(data);
        }
    }

    private static void direct(Connection c) throws Exception {
        Path file = Files.createTempFile("rb-direct-", ".csv");
        try (Statement s = c.createStatement()) {
            Files.write(file,Arrays.asList("Owner,Record ID,Due Date","甲,1,2026-12-25T01:02:03.123",
                    ",2,", "乙,3,2026-12-26"),StandardCharsets.UTF_8);
            s.execute("CREATE TABLE #rb_file (dueDate datetime2(3), recordId bigint, owner nvarchar(100))");
            RowBindBulkCopy copy = RowBindBulkCopy.into("#rb_file").columns(bigint("recordId").from("Record ID"),
                    nvarchar("owner",100).from("Owner"),datetime2("dueDate",3).from("Due Date")).batchSize(2);
            if (copy.write(c,file) != 3) throw new AssertionError("Direct count");
            try (ResultSet r = s.executeQuery("SELECT recordId, owner, dueDate FROM #rb_file ORDER BY recordId")) {
                if (!r.next() || r.getLong(1)!=1 || !"甲".equals(r.getString(2))
                        || !Timestamp.valueOf("2026-12-25 01:02:03.123").equals(r.getTimestamp(3))
                        || !r.next() || r.getLong(1)!=2 || r.getString(2)!=null || r.getTimestamp(3)!=null
                        || !r.next() || r.getLong(1)!=3 || !"乙".equals(r.getString(2))
                        || !Timestamp.valueOf("2026-12-26 00:00:00").equals(r.getTimestamp(3)) || r.next())
                    throw new AssertionError("Direct projection or array reuse");
            }
            c.rollback();
        } finally { Files.deleteIfExists(file); }
    }

    private static void extendedTypes(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE TABLE #rb_types (id int, severity tinyint, score smallint, active bit, "
                    + "details varchar(max), payload varbinary(max), created datetime)");
            String text = new String(new char[20001]).replace((char)0,'a');
            byte[] bytes = new byte[16001];
            Arrays.fill(bytes,(byte)0xA5);
            List<Object[]> rows = Arrays.asList(new Object[]{1,(short)255,Short.MIN_VALUE,true,text,bytes,
                    Timestamp.valueOf("2026-01-01 12:34:56.002")},new Object[]{2,null,null,null,null,null,null});
            List<BulkColumn> columns = Arrays.asList(integer("id"),tinyint("severity"),smallint("score"),
                    bit("active"),varcharMax("details"),varbinaryMax("payload"),datetime("created"));
            write(c,"#rb_types",new IteratorBulkData(rows.iterator(),columns,BulkValidation.STRICT),1);
            try (ResultSet r = s.executeQuery("SELECT severity,score,active,details,payload,created "
                    + "FROM #rb_types ORDER BY id")) {
                if (!r.next() || r.getShort(1)!=255 || r.getShort(2)!=Short.MIN_VALUE || !r.getBoolean(3)
                        || !text.equals(r.getString(4)) || !Arrays.equals(bytes,r.getBytes(5))
                        || !Timestamp.valueOf("2026-01-01 12:34:56.003").equals(r.getTimestamp(6)))
                    throw new AssertionError("Extended SQL types or datetime rounding");
                if (!r.next()) throw new AssertionError("Missing null row");
                for (int i=1;i<=6;i++) if (r.getObject(i)!=null) throw new AssertionError("Expected null at "+i);
                if (r.next()) throw new AssertionError("Unexpected row");
            }
        } finally { c.rollback(); }
    }

    private static void roundTrip(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE TABLE #rb_check (stamp datetime2(7), body nvarchar(max), id int, label nvarchar(16))");
            c.setAutoCommit(false);
            Timestamp stamp = Timestamp.valueOf("2026-01-02 03:04:05.1234567");
            String body = new String(new char[20000]).replace((char)0,'字');
            List<Object[]> values = Arrays.asList(new Object[]{1,"甲🌟",body,stamp},new Object[]{2,null,null,null});
            List<BulkColumn> columns = Arrays.asList(integer("id"),nvarchar("label",16),
                    nvarcharMax("body"),datetime2("stamp",7));
            write(c,"#rb_check",new IteratorBulkData(values.iterator(),columns),1);
            try (ResultSet r = s.executeQuery("SELECT id,label,body,stamp FROM #rb_check ORDER BY id")) {
                if (!r.next() || r.getInt(1)!=1 || !"甲🌟".equals(r.getString(2))
                        || !body.equals(r.getString(3)) || !stamp.equals(r.getTimestamp(4)))
                    throw new AssertionError("Mapped values");
                if (!r.next() || r.getInt(1)!=2 || r.getObject(2)!=null || r.getObject(3)!=null
                        || r.getObject(4)!=null || r.next()) throw new AssertionError("Nulls");
            }
            c.rollback();
            checkCount(s,"#rb_check",0);
            CancellationException stop = new CancellationException("source stopped");
            Iterator<Object[]> interrupted = new Iterator<Object[]>() {
                int id;
                public boolean hasNext() { return true; }
                public Object[] next() {
                    if (id == 3) throw stop;
                    return new Object[]{++id};
                }
            };
            try {
                write(c,"#rb_check",new IteratorBulkData(interrupted,IDS),2);
                throw new AssertionError("Cancellation ignored");
            } catch (RuntimeException | SQLException e) {
                Throwable cause = e;
                while (cause != null && cause != stop) cause = cause.getCause();
                if (cause != stop) throw e;
            }
            c.rollback();
            checkCount(s,"#rb_check",0);
        }
    }

    private static void checkCount(Statement s,String table,int count) throws SQLException {
        try (ResultSet r = s.executeQuery("SELECT COUNT_BIG(*) FROM " + table)) {
            if (!r.next() || r.getLong(1)!=count) throw new AssertionError("Expected " + count);
        }
    }

    static final class Id { int id; }

    static final class IdRows implements Iterator<Object[]> {
        private final Iterator<Id> source;
        long readNanos;
        IdRows(Iterator<Id> source) { this.source = source; }
        public boolean hasNext() {
            long start = System.nanoTime();
            try { return source.hasNext(); }
            finally { readNanos += System.nanoTime()-start; }
        }
        public Object[] next() {
            long start = System.nanoTime();
            try { return new Object[]{source.next().id}; }
            finally { readNanos += System.nanoTime()-start; }
        }
    }

    private static void load(String url,int workers) throws Exception {
        Path file = Files.createTempFile("rb-cci-", ".csv");
        try (Connection c = DriverManager.getConnection(url); Statement s = c.createStatement()) {
            try (BufferedWriter out = Files.newBufferedWriter(file,StandardCharsets.UTF_8)) {
                out.write("id\n");
                for (int i=1; i<=262144; i++) out.write(i+"\n");
            }
            s.execute("CREATE TABLE #rb_cci (id int NOT NULL)");
            s.execute("CREATE CLUSTERED COLUMNSTORE INDEX ix_rb ON #rb_cci");
            c.setAutoCommit(false);
            for (int n : new int[]{11000,102400,262144}) {
                s.execute("TRUNCATE TABLE #rb_cci");
                c.commit();
                long waits = waitMillis(s);
                long start = System.nanoTime();
                IdRows[] stage = new IdRows[1];
                try (RowCursor<Object[]> rows = RowBind.read(file,Id.class).limit(n)
                        .cancellationCheck(() -> {
                            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                        }).cursor().transform(it -> stage[0] = new IdRows(it))) {
                    long sent = RowBindBulkCopy.into("#rb_cci").columns(IDS).batchSize(n)
                            .timeoutSeconds(120).write(c,rows);
                    if (sent != n) throw new AssertionError("Unexpected write count " + sent);
                    c.commit();
                } catch (Exception | Error e) {
                    try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                    throw e;
                }
                long elapsed = System.nanoTime()-start;
                long waitDelta = waitMillis(s)-waits;
                checkCount(s,"#rb_cci",n);
                long accounted = 0;
                try (ResultSet r = s.executeQuery("SELECT state_description, total_rows, deleted_rows "
                        + "FROM tempdb.sys.column_store_row_groups WHERE object_id=OBJECT_ID('tempdb..#rb_cci') "
                        + "AND state IN (1,2,3)")) {
                    while (r.next()) {
                        long rows = r.getLong(2)-r.getLong(3);
                        accounted += rows;
                        System.out.printf("workers=%d input=%d state=%s rows=%d%n",workers,n,r.getString(1),rows);
                    }
                }
                if (accounted != n) throw new AssertionError("Unaccounted CCI rows " + (n-accounted));
                System.out.printf("workers=%d rows=%d wall_ms=%.1f source_ms=%.1f wait_ms=%d rows/s=%.0f%n",
                        workers,n,elapsed/1e6,stage[0].readNanos/1e6,waitDelta,n*1e9/elapsed);
            }
        } finally { Files.deleteIfExists(file); }
    }

    private static long waitMillis(Statement s) throws SQLException {
        try (ResultSet r = s.executeQuery("SELECT COALESCE(SUM(wait_time_ms),0) "
                + "FROM sys.dm_exec_session_wait_stats WHERE session_id=@@SPID")) {
            if (!r.next()) throw new AssertionError("Session wait statistics unavailable");
            return r.getLong(1);
        }
    }
}
