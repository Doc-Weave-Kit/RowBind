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
    private final AtomicInteger next = new AtomicInteger();
    private final ImportTiming timing;
    private final AtomicInteger remaining;
    private volatile Throwable failure;
    private volatile State state = State.RUNNING;

    ImportTask(ImportManager owner, Job[] jobs, int lanes, Runnable success) {
        this.owner = owner;
        this.jobs = jobs;
        this.lanes = lanes;
        timing = new ImportTiming(lanes);
        this.success = success;
        remaining = new AtomicInteger(lanes);
    }

    // Whichever side claims a queued lane owns its single exit signal.
    private static final class Lane implements Runnable {
        private final AtomicReference<ImportTask> pending;
        private final CancellationToken.Registration registration;
        private final int index;
        Lane(ImportTask task, int index) {
            this.index = index;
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
                task.work(index);
            }
        }
    }

    void start(Executor executor) {
        for (int i=0;i<lanes;i++) {
            Lane lane = new Lane(this,i);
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

    private void work(int lane) {
        try {
            while (true) {
                token.run();
                int index = next.getAndIncrement();
                if (index >= jobs.length) break;
                timing.start(lane, System.nanoTime());
                jobs[index].run(token);
                token.run();
                timing.complete(lane, System.nanoTime());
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
    public int getProgress() { return timing.completed(); }
    /** One submitted job counts as one file, even if its output expands into many rows. */
    public int getTotalFiles() { return jobs.length; }

    /** Mean elapsed minutes per successful job, excluding queue time and finalization.
     * Returns -1 before the first successful job. */
    public double getAverageMinutesPerFile() { return timing.averageMinutes(); }

    /** Estimated wall minutes for file jobs only, rounded up while work remains.
     * Returns -1 without a sample or on cancellation/failure, and 0 for finalization/success. */
    public long getEstimatedRemainingMinutes() {
        State snapshot = state;
        if (snapshot == State.FINALIZING || snapshot == State.SUCCEEDED) return 0;
        if (snapshot != State.RUNNING || token.isCancelled() || failure != null) return -1;
        return timing.remainingMinutes(jobs.length, System.nanoTime());
    }

    public Throwable failure() { return failure != null ? failure : token.hookFailure(); }
    static long nanos(Duration timeout) {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        return timeout.toNanos();
    }
    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        return done.await(nanos(timeout),TimeUnit.NANOSECONDS);
    }
}
