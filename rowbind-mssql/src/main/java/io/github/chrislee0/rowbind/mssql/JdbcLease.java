package io.github.chrislee0.rowbind.mssql;

import java.sql.*;
import javax.sql.DataSource;
import java.util.concurrent.*;
import io.github.chrislee0.rowbind.CancellationToken;

/** Exclusive local connection. Off-thread acquisition and cleanup require explicit pool support. */
final class JdbcLease implements AutoCloseable {
    final Connection connection;
    private final BulkInput input;
    private final ImportOptions options;
    private final CancellationToken.Registration attached;
    boolean rollback;

    JdbcLease(DataSource pool, ImportOptions options, BulkInput input) throws SQLException {
        this.input = input;
        this.options = options;
        connection = options.resources == null ? pool.getConnection() : acquire(pool);
        attached = input.attach(connection);
    }

    private Connection acquire(DataSource pool) throws SQLException {
        CompletableFuture<Connection> ready = new CompletableFuture<>();
        long start = System.nanoTime();
        input.status.stage = "acquiring";
        Runnable request = () -> {
            try {
                if (ready.isCancelled()) { input.status.stage = "idle"; return; }
                Connection result = pool.getConnection();
                // Exactly one side owns a late connection, even at the timeout boundary.
                if (!ready.complete(result)) {
                    input.status.stage = "closing";
                    result.close();
                    input.status.stage = "idle";
                }
            } catch (Throwable error) {
                input.status.stage = "idle";
                if (!ready.completeExceptionally(error)) input.status.error = error;
            }
        };
        try { options.resources.execute(request); }
        catch (RuntimeException | Error rejection) { input.status.stage = "idle"; throw rejection; }
        boolean received = false;
        try {
            while (true) {
                input.check();
                long left = options.acquire - (System.nanoTime()-start);
                if (left <= 0) throw new SQLTimeoutException("Connection acquisition timed out");
                try {
                    Connection result = ready.get(Math.min(left,TimeUnit.MILLISECONDS.toNanos(50)),TimeUnit.NANOSECONDS);
                    received = true;
                    input.status.stage = "idle";
                    return result;
                }
                catch (TimeoutException poll) { /* check cancellation */ }
            }
        } catch (ExecutionException e) {
            throw BulkInput.propagate(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Connection acquisition interrupted");
        } finally {
            if (!received && !ready.cancel(false) && !ready.isCompletedExceptionally()) {
                Connection late = ready.join();
                Runnable cleanup = () -> {
                    try { late.close(); }
                    catch (Throwable error) { input.status.error = error; }
                    finally { input.status.stage = "idle"; }
                };
                input.status.stage = "closing";
                try { options.resources.execute(cleanup); }
                catch (RejectedExecutionException rejected) { cleanup.run(); }
            }
        }
    }

    private void release() throws SQLException {
        try (Connection owned = connection) {
            attached.close();
            if (rollback) {
                input.status.stage = "rollback";
                if (input.metrics == null) owned.rollback();
                else {
                    long start = System.nanoTime();
                    try { owned.rollback(); }
                    finally { input.metrics.rollback = System.nanoTime()-start; }
                }
            }
            input.status.stage = "closing";
        } catch (SQLException | RuntimeException | Error failure) {
            input.status.error = failure;
            throw failure;
        } finally { input.status.stage = "idle"; }
    }

    @Override public void close() throws SQLException {
        long start = input.metrics == null ? 0 : System.nanoTime();
        input.status.stage = "detaching";
        try {
            if (options.resources == null) { release(); return; }
            FutureTask<Void> job = new FutureTask<>(() -> { release(); return null; });
            try { options.resources.execute(job); }
            catch (RejectedExecutionException rejected) {
                // An executor that is already shut down cannot take ownership.
                try { release(); }
                catch (Throwable cleanup) { rejected.addSuppressed(cleanup); }
                throw rejected;
            }
            try { job.get(input.remaining(),TimeUnit.NANOSECONDS); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SQLException("JDBC cleanup not confirmed",e);
            } catch (TimeoutException e) {
                throw new SQLTimeoutException("JDBC cleanup not confirmed",e);
            } catch (ExecutionException e) { throw BulkInput.propagate(e.getCause()); }
        } catch (SQLException | RuntimeException | Error failure) {
            if (rollback) input.outcome = ImportReport.Outcome.UNKNOWN;
            throw failure;
        } finally {
            if (input.metrics != null) input.metrics.jdbcCleanup = System.nanoTime()-start;
        }
    }
}
