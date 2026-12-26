package io.github.chrislee0.rowbind.mssql;

import com.microsoft.sqlserver.jdbc.*;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

final class ConnectionChecks {
    interface Unwrap { Object get(Class<?> type) throws SQLException; }
    private static Connection proxy(Unwrap fn, List<String> calls) {
        return (Connection)Proxy.newProxyInstance(ConnectionChecks.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (p,m,args) -> {
                    calls.add(m.getName());
                    if ("unwrap".equals(m.getName())) return fn.get((Class<?>)args[0]);
                    throw new AssertionError(m);
                });
    }
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    static void run() throws Exception {
        // Test fixture only. Construct the actual unconnected driver class without network I/O.
        Constructor<SQLServerConnection> ctor = SQLServerConnection.class.getDeclaredConstructor(String.class);
        ctor.setAccessible(true);
        SQLServerConnection nativeHandle = ctor.newInstance("offline");
        check(BulkConnection.resolve(nativeHandle) == nativeHandle);
        List<String> calls = new ArrayList<>();
        Connection wrapper = proxy(type -> nativeHandle,calls);
        check(BulkConnection.resolve(wrapper) == nativeHandle && calls.size()==1);
        SQLException cause = new SQLException("private details");
        Connection fallback = proxy(type -> {
            if (type == ISQLServerConnection.class) return nativeHandle;
            throw cause;
        },calls);
        check(BulkConnection.resolve(fallback) == nativeHandle && calls.size()==3);
        Connection[] cycle = new Connection[2];
        cycle[0] = proxy(type -> cycle[1],calls);
        cycle[1] = proxy(type -> cycle[0],calls);
        Connection[] self = new Connection[1];
        self[0] = proxy(type -> self[0],calls);
        for (Connection bad : Arrays.asList(cycle[0],self[0],proxy(type -> null,calls))) {
            calls.clear();
            try { BulkConnection.resolve(bad); throw new AssertionError(); }
            catch (SQLException e) { check(calls.size()==1 && e.getMessage().contains("classloader")); }
        }
        calls.clear();
        Connection unsupported = proxy(type -> { throw cause; },calls);
        Path file = Files.createTempFile("wrapper-", ".csv");
        try {
            Files.write(file,Arrays.asList("id","1"));
            RowBindBulkCopy writer = RowBindBulkCopy.into("t").columns(BulkColumn.integer("id"));
            try { writer.write(unsupported,file); throw new AssertionError(); }
            catch (SQLException e) {
                check(e.getCause()==cause && !e.getMessage().contains(cause.getMessage()));
                check(calls.equals(Arrays.asList("unwrap","unwrap")));
            }
            WriterChecks.Session local = new WriterChecks.Session();
            try { writer.write(local.pool,file); throw new AssertionError(); }
            catch (SQLException e) {
                check(local.calls.equals(Arrays.asList("setAutoCommit","unwrap","unwrap","rollback","close")));
            }
        } finally { Files.delete(file); }
        System.out.println("Connection unwrap checks passed");
    }
}
