package io.github.chrislee0.rowbind.mssql;

import com.microsoft.sqlserver.jdbc.SQLServerBulkCopyOptions;
import io.github.chrislee0.rowbind.ReadReport;
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;
import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

final class WriterChecks {
    private static int checks;

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
        checks++;
    }

    static final class Session {
        final List<String> calls = new ArrayList<>();
        final SQLException rollbackError = new SQLException("rollback");
        boolean failRollback, failOpen;
        final Connection connection = (Connection)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class},(proxy,method,args) -> {
                    calls.add(method.getName());
                    switch (method.getName()) {
                        case "unwrap": throw new java.sql.SQLFeatureNotSupportedException();
                        case "setAutoCommit": check(Boolean.FALSE.equals(args[0])); break;
                        case "commit": case "close": case "abort": break;
                        case "rollback": if (failRollback) throw rollbackError; break;
                        default: throw new AssertionError(method);
                    }
                    return null;
                });
        final DataSource pool = (DataSource)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class},(proxy,method,args) -> {
                    if (!"getConnection".equals(method.getName())) throw new AssertionError(method);
                    if (failOpen) throw new SQLException("open");
                    return connection;
                });
    }

    static class Item { int id; }
    private static RowCursor<Object[]> rows(RowBind<Item> reader) throws Exception {
        return reader.cursor().map(row -> new Object[]{row.id});
    }

    static void run() throws Exception {
        Path file = Files.createTempFile("writer-", ".csv");
        try {
            Files.write(file,Arrays.asList("id","1","2","3","4","5"),StandardCharsets.UTF_8);
            RowBind<Item> input = RowBind.read(file,Item.class);
            RowBindBulkCopy copy = RowBindBulkCopy.into("dbo.Stage").columns(BulkColumn.integer("id"));
            RowBindBulkCopy windows = copy.batchSize(1).timeoutSeconds(30).tableLock(true)
                    .keepNulls(false).commitEvery(2);
            SQLServerBulkCopyOptions opts = copy.options();
            check(opts.getBatchSize() == 262144 && opts.getBulkCopyTimeout() == 600);
            check(!opts.isTableLock() && opts.isKeepNulls() && !opts.isUseInternalTransaction());
            opts = windows.options();
            check(opts.getBatchSize() == 1 && opts.getBulkCopyTimeout() == 30);
            check(opts.isTableLock() && !opts.isKeepNulls() && !opts.isUseInternalTransaction());
            List<Integer> output = new ArrayList<>();
            List<Integer> ends = new ArrayList<>();
            List<Set<Integer>> ordinals = new ArrayList<>();
            RowBindBulkCopy.Sender send = (connection,data) -> {
                ordinals.add(data.getColumnOrdinals());
                while (data.next()) output.add((Integer)data.getRowData()[0]);
                ends.add(output.size());
            };
            Session session = new Session();
            Session direct = new Session();
            DirectChecks.run(direct.pool,direct.connection);
            AsyncChecks.run(file);
            CancellationChecks.run(file);
            ShutdownChecks.run(file);
            FluentChecks.run(file);
            check(windows.write(session.pool,rows(input),send) == 5);
            check(output.equals(Arrays.asList(1,2,3,4,5)));
            check(ends.equals(Arrays.asList(2,4,5)));
            check(ordinals.get(0) == ordinals.get(2));
            check(session.calls.equals(Arrays.asList("setAutoCommit","commit","commit","commit","close")));
            session.calls.clear();
            check(copy.write(session.connection,rows(input),send) == 5);
            check(session.calls.isEmpty());
            try {
                windows.write(session.connection,input,r -> new Object[]{r.id});
                throw new AssertionError();
            } catch (IllegalStateException expected) { check(session.calls.isEmpty()); }
            check(input.report().reason == ReadReport.Reason.CLOSED);
            check(copy.write(session.pool,input.limit(0),r -> new Object[]{r.id}) == 0);
            check(session.calls.isEmpty());
            check(copy.write(session.pool,rows(input.limit(4)),send) == 4);
            check(session.calls.equals(Arrays.asList("setAutoCommit","commit","close")));
            session.calls.clear();
            session.failRollback = true;
            SQLException original = new SQLException("send");
            try {
                windows.write(session.pool,rows(input),(connection,data) -> {
                    while (data.next()) {
                        if ((Integer)data.getRowData()[0] == 3) throw original;
                    }
                });
                throw new AssertionError();
            } catch (SQLException e) {
                check(e == original && e.getSuppressed()[0] == session.rollbackError);
            }
            check(input.report().reason == ReadReport.Reason.CLOSED);
            check(session.calls.equals(Arrays.asList("setAutoCommit","commit","rollback","close")));
            session.calls.clear();
            session.failRollback = false;
            try {
                copy.validation(BulkValidation.STRICT).commitEvery(2).write(session.pool,
                        input.cursor().map(r -> new Object[]{"wrong type"}),send);
                throw new AssertionError();
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("column id"));
            }
            check(session.calls.equals(Arrays.asList("setAutoCommit","rollback","close")));
            RowBindBulkCopy.Sender drain = (connection,data) -> {
                while (data.next()) check(data.getRowData() != null);
            };
            check(copy.write(session.connection,input.cursor().map(r -> new Object[]{"text"}),drain) == 4);
            check(copy.validation(BulkValidation.NONE).batchSize(10).write(session.connection,
                    input.cursor().map(r -> new Object[0]),drain) == 4);
            try {
                copy.write(session.connection,input.cursor().map(r -> new Object[0]),drain);
                throw new AssertionError();
            } catch (IllegalArgumentException expected) { check(expected.getMessage().contains("columns")); }
            session.failOpen = true;
            try {
                copy.write(session.pool,input,r -> new Object[]{r.id});
                throw new AssertionError();
            } catch (SQLException expected) { check("open".equals(expected.getMessage())); }
            check(input.report().reason == ReadReport.Reason.CLOSED);
            check(input.read(1).size() == 1);
            System.out.println(checks + " writer checks passed");
        } finally { Files.deleteIfExists(file); }
    }
}
