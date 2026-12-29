package io.github.chrislee0.rowbind;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.BiConsumer;

/** Bounded admission across groups. The caller owns the executor. */
public final class ImportManager {
    @FunctionalInterface public interface Job { void run(CancellationToken token) throws Exception; }
    private final Executor executor;
    private final int parallelism;
    private final Set<ImportTask> active = new HashSet<>();
    private int reserved;
    private boolean stopped;
    private final Map<String,Double> history = new LinkedHashMap<>();
    private volatile ImportTask current = ImportTask.idle(Collections.emptyMap());

    public ImportManager(Executor executor, int parallelism) {
        if (parallelism < 1) throw new IllegalArgumentException("parallelism");
        this.executor = Objects.requireNonNull(executor);
        this.parallelism = parallelism;
    }

    /** Reserve only the workers and connections assigned to imports, excluding foreground traffic. */
    public static ImportManager bounded(Executor executor, int workers, int connections, int perFile) {
        if (perFile<1 || connections<perFile) throw new IllegalArgumentException("Insufficient connection budget");
        return new ImportManager(executor,Math.min(workers,connections/perFile));
    }

    /** Install an explicit context per job. The scope restores any previous state on this thread. */
    public static Job scoped(java.util.function.Supplier<? extends AutoCloseable> install, Job job) {
        Objects.requireNonNull(install);
        Objects.requireNonNull(job);
        return token -> {
            token.run();
            try (AutoCloseable scope = Objects.requireNonNull(install.get(),"scope")) {
                job.run(token);
            }
        };
    }

    /** Restore successful per-tag averages at application startup, before submitting any work. */
    public void restoreAverageMinutes(Map<String,Double> averages) {
        Map<String,Double> copy = new LinkedHashMap<>();
        averages.forEach((tag,value) -> {
            if (copy.put(ImportPlan.tag(tag),ImportPlan.minutes(value)) != null)
                throw new IllegalArgumentException("Duplicate group: " + tag);
        });
        synchronized (this) {
            if (stopped || current.getState() != ImportTask.State.IDLE)
                throw new IllegalStateException("Restore history before the first import");
            history.clear();
            history.putAll(copy);
            current = ImportTask.idle(copy);
        }
    }

    /** Latest submitted plan, including after termination. Before submission this is IDLE. */
    public ImportTask current() { return current; }
    public ImportPlan plan() { return new ImportPlan(this); }

    public ImportTask submit(Job job) {
        return submit(Collections.singletonList(job),() -> {});
    }

    public ImportTask submit(List<Job> jobs, Runnable onSuccess) {
        return plan().group(jobs).onSuccess(onSuccess).submit();
    }

    ImportTask submit(Map<String,Job[]> groups, Map<String,Double> initial, Consumer<ImportStatus> success,
                      BiConsumer<ImportStatus,Throwable> error) {
        int width = 0;
        for (Job[] jobs : groups.values()) width = Math.max(width, jobs.length);
        ImportTask task;
        synchronized (this) {
            if (stopped || reserved == parallelism) throw new RejectedExecutionException("Stopped or full");
            int lanes = Math.min(width, parallelism-reserved);
            task = new ImportTask(this,executor,groups,lanes,history,initial,success,error);
            active.add(task);
            reserved += lanes;
            current = task;
        }
        task.start();
        return task;
    }

    synchronized void finished(ImportTask task, int lanes, Map<String,Double> averages) {
        history.putAll(averages);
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
