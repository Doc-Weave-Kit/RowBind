package io.github.chrislee0.rowbind;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Bounded admission across groups. The caller owns the executor. */
public final class ImportManager {
    @FunctionalInterface public interface Job { void run(CancellationToken token) throws Exception; }
    private final Executor executor;
    private final int parallelism;
    private final Set<ImportTask> active = new HashSet<>();
    private int reserved;
    private boolean stopped;

    public ImportManager(Executor executor, int parallelism) {
        if (parallelism < 1) throw new IllegalArgumentException("parallelism");
        this.executor = Objects.requireNonNull(executor);
        this.parallelism = parallelism;
    }

    public ImportTask submit(Job job) {
        return submit(Collections.singletonList(job),() -> {});
    }

    public ImportTask submit(List<Job> jobs, Runnable onSuccess) {
        Job[] copy = jobs.toArray(new Job[0]);
        for (Job job : copy) Objects.requireNonNull(job);
        if (copy.length == 0) throw new IllegalArgumentException("Empty job group");
        ImportTask task;
        synchronized (this) {
            if (stopped || reserved == parallelism) throw new RejectedExecutionException("Stopped or full");
            int lanes = Math.min(copy.length,parallelism-reserved);
            task = new ImportTask(this,copy,lanes,Objects.requireNonNull(onSuccess));
            active.add(task);
            reserved += lanes;
        }
        task.start(executor);
        return task;
    }

    synchronized void finished(ImportTask task, int lanes) {
        active.remove(task);
        reserved -= lanes;
    }

    private synchronized ImportTask[] snapshot(boolean stop) {
        stopped |= stop;
        return active.toArray(new ImportTask[0]);
    }

    public void cancelAll() {
        for (ImportTask task : snapshot(false)) task.cancel();
    }

    public boolean shutdown(Duration timeout) throws InterruptedException {
        long budget = ImportTask.nanos(timeout), start = System.nanoTime();
        ImportTask[] tasks = snapshot(true);
        for (ImportTask task : tasks) task.cancel();
        for (ImportTask task : tasks)
            if (!task.awaitTermination(Duration.ofNanos(Math.max(0,budget-(System.nanoTime()-start))))) return false;
        return true;
    }
}
