package io.github.chrislee0.rowbind;

import java.util.*;
import java.util.concurrent.CancellationException;

/** One-shot cancellation. Hooks must be fast and nonblocking. */
public final class CancellationToken implements Runnable {
    public interface Registration extends AutoCloseable { void close(); }
    private final List<Runnable> hooks = new ArrayList<>();
    private volatile boolean cancelled;
    private boolean finished;
    private volatile Throwable hookFailure;

    public boolean isCancelled() { return cancelled; }
    public Throwable hookFailure() { return hookFailure; }

    public static void checkInterrupt() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Interrupted");
    }

    @Override public void run() {
        checkInterrupt();
        if (cancelled) throw new CancellationException("Import cancelled");
    }

    public Registration onCancel(Runnable hook) {
        Objects.requireNonNull(hook);
        Runnable entry = hook::run;
        synchronized (this) {
            if (finished && !cancelled) return () -> {};
            if (!cancelled) {
                hooks.add(entry);
                return () -> { synchronized (this) { hooks.remove(entry); } };
            }
        }
        invoke(entry);
        return () -> {};
    }

    public boolean cancel() {
        List<Runnable> pending;
        synchronized (this) {
            if (cancelled || finished) return false;
            cancelled = true;
            pending = new ArrayList<>(hooks);
            hooks.clear();
        }
        for (Runnable hook : pending) invoke(hook);
        return true;
    }

    // Atomically close cancellation admission, including direct cancel() by a job.
    synchronized boolean finish() {
        if (cancelled) return false;
        hooks.clear();
        finished = true;
        return true;
    }

    private void invoke(Runnable hook) {
        try { hook.run(); }
        catch (RuntimeException failure) {
            synchronized (this) {
                if (hookFailure == null) hookFailure = failure;
                else if (hookFailure != failure) hookFailure.addSuppressed(failure);
            }
        }
    }
}
