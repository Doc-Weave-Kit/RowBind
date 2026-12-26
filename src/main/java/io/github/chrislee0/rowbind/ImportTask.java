package io.github.chrislee0.rowbind;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.github.chrislee0.rowbind.ImportManager.Job;

/** One fail-fast group. No worker waits for a sibling on the same executor. */
public final class ImportTask {
    public enum State { RUNNING, CANCELLING, CANCELLED, FAILED, SUCCEEDED, FINALIZING }
    private final CancellationToken token = new CancellationToken();
    private final CountDownLatch done = new CountDownLatch(1);
    private final ImportManager owner;
    private final Job[] jobs;
    private Runnable success;
    private final int lanes;
    private final AtomicInteger next = new AtomicInteger(), completed = new AtomicInteger();
    private final AtomicInteger remaining;
    private volatile Throwable failure;
    private volatile State state = State.RUNNING;

    ImportTask(ImportManager owner, Job[] jobs, int lanes, Runnable success) {
        this.owner = owner;
        this.jobs = jobs;
        this.lanes = lanes;
        this.success = success;
        remaining = new AtomicInteger(lanes);
    }

    // Whichever side claims a queued lane owns its single exit signal.
    private static final class Lane implements Runnable {
        private final AtomicReference<ImportTask> pending;
        private final CancellationToken.Registration registration;
        Lane(ImportTask task) {
            pending = new AtomicReference<>(task);
            registration = task.token.onCancel(this::discard);
        }
        void discard() {
            ImportTask task = pending.getAndSet(null);
            if (task != null) task.exit();
        }
        public void run() {
            ImportTask task = pending.getAndSet(null);
            if (task != null) {
                registration.close();
                task.work();
            }
        }
    }

    void start(Executor executor) {
        for (int i=0;i<lanes;i++) {
            Lane lane = new Lane(this);
            if (token.isCancelled()) { lane.discard(); continue; }
            try { executor.execute(lane); }
            catch (RuntimeException | Error e) {
                fail(e);
                lane.discard();
                for (int j=i+1;j<lanes;j++) exit();
                throw e;
            }
        }
    }

    private void work() {
        try {
            while (true) {
                token.run();
                int index = next.getAndIncrement();
                if (index >= jobs.length) break;
                jobs[index].run(token);
                token.run();
                completed.incrementAndGet();
            }
        } catch (Throwable e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            fail(e);
        } finally { exit(); }
    }

    private void fail(Throwable e) {
        synchronized (this) {
            if (failure != null) {
                if (failure != e) failure.addSuppressed(e);
            } else if (!(e instanceof CancellationException || e instanceof InterruptedException)) failure = e;
        }
        cancel();
    }

    private void exit() {
        if (remaining.decrementAndGet() != 0) return;
        // Admit publication exactly once, atomically with respect to task and token cancellation.
        // Never execute application code under the task monitor.
        boolean publish;
        synchronized (this) {
            publish = state == State.RUNNING && token.finish();
            if (publish) state = State.FINALIZING;
        }
        try {
            if (publish) success.run();
        } catch (Throwable e) {
            // Publication has started. Even a CancellationException here is a failed publication.
            failure = e;
        } finally {
            synchronized (this) {
                state = failure != null ? State.FAILED : state == State.CANCELLING || token.isCancelled() ? State.CANCELLED : State.SUCCEEDED;
            }
            // A retained task handle should not retain completed jobs or cancellation closures.
            java.util.Arrays.fill(jobs,null);
            success = null;
            owner.finished(this,lanes);
            done.countDown();
        }
    }

    /** Returns false once finalization has been admitted. Wait for its actual outcome. */
    public boolean cancel() {
        synchronized (this) {
            if (state != State.RUNNING) return false;
            state = State.CANCELLING;
        }
        return token.cancel();
    }
    public CancellationToken.Registration onCancel(Runnable hook) { return token.onCancel(hook); }
    public boolean isTerminated() { return done.getCount() == 0; }
    public State getState() { return state; }
    public int getProgress() { return completed.get(); }
    public Throwable failure() { return failure != null ? failure : token.hookFailure(); }
    static long nanos(Duration timeout) {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        return timeout.toNanos();
    }
    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        return done.await(nanos(timeout),TimeUnit.NANOSECONDS);
    }
}
