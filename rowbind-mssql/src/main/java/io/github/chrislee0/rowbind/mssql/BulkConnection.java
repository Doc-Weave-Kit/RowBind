package io.github.chrislee0.rowbind.mssql;

import com.microsoft.sqlserver.jdbc.ISQLServerConnection;
import com.microsoft.sqlserver.jdbc.SQLServerConnection;
import java.sql.Connection;
import java.sql.SQLException;

/** Resolve the driver's handle only for the Bulk Copy constructor. Never own it. */
final class BulkConnection {
    private BulkConnection() {}

    private static boolean supported(Object handle) {
        // The other implementation accepted by the driver is package-private.
        return handle instanceof SQLServerConnection ||
                (handle instanceof ISQLServerConnection &&
                 handle.getClass().getClassLoader() == SQLServerConnection.class.getClassLoader() &&
                 handle.getClass().getName().equals("com.microsoft.sqlserver.jdbc.SQLServerConnectionPoolProxy"));
    }

    static Connection resolve(Connection lease) throws SQLException {
        if (supported(lease)) return lease;
        // JDBC unwrap already handles nested delegates. Never chase returned wrappers.
        Throwable first = null;
        for (Class<?> type : new Class<?>[]{SQLServerConnection.class, ISQLServerConnection.class}) {
            Object result;
            try {
                result = lease.unwrap(type);
            } catch (SQLException | RuntimeException failure) {
                if (first == null) first = failure;
                else if (failure != first) first.addSuppressed(failure);
                continue;
            }
            if (supported(result)) return (Connection)result;
            String reason = result == null ? "null" : result == lease ? "self" : describe(result.getClass());
            throw failure(lease,"unwrap returned "+reason,first);
        }
        throw failure(lease,"JDBC unwrap unsupported or failed",first);
    }

    private static SQLException failure(Connection lease, String reason, Throwable cause) {
        return new SQLException("Cannot resolve Microsoft Bulk Copy connection ("+reason+"). Wrapper: "+
                describe(lease.getClass())+", driver: "+describe(SQLServerConnection.class)+
                ". Check pool unwrap support and driver classloader visibility.",cause);
    }

    private static String describe(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        return type.getName()+" ["+(loader == null ? "bootstrap" :
                loader.getClass().getName()+"@"+Integer.toHexString(System.identityHashCode(loader)))+"]";
    }
}
