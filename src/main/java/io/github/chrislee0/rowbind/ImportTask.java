package io.github.chrislee0.rowbind;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import static io.github.chrislee0.rowbind.ImportManager.Job;
import static io.github.chrislee0.rowbind.ImportStatus.GroupState;

/** One cancellable plan. Groups run in order, files within each group run concurrently. */
public final class ImportTask {
    public enum State { IDLE, RUNNING, CANCELLING, CANCELLED, FAILED, SUCCEEDED, FINALIZING }
    private final Object lock = new Object();
    private final CancellationToken token = new CancellationToken();
    private final CountDownLatch done = new CountDownLatch(1);
    private final List<Stage> stages = new ArrayList<>();
    private final AtomicInteger dispatches = new AtomicInteger();
    private final int lanes, total;
    private final ImportStatus idle;
    private ImportManager owner;
    private Executor executor;
    private Consumer<ImportStatus> success;
    private BiConsumer<ImportStatus,Throwable> error;
    private int index, remaining;
    private volatile int completed;
    private volatile Throwable failure;
    private volatile State state;

    private static final class Stage {
        final String tag;
        final Job[] jobs;
        final int width;
        final ImportTiming timing;
        final Double previous, initial;
        int next;
        Stage(String tag, Job[] jobs, int lanes, Double previous, Double initial) {
            this.tag = tag;
            this.jobs = jobs;
            this.width = Math.min(lanes, jobs.length);
            timing = new ImportTiming(width);
            this.previous = previous;
            this.initial = initial;
        }
    }

    static ImportTask idle(Map<String,Double> history) {
        List<ImportStatus.Group> rows = new ArrayList<>();
        history.forEach((tag,value) -> rows.add(new ImportStatus.Group(tag,GroupState.IDLE,
                0,0,0,null,value,null)));
        return new ImportTask(new ImportStatus(State.IDLE,rows));
    }

    private ImportTask(ImportStatus idle) {
        this.idle = idle;
        lanes = total = 0;
        state = State.IDLE;
        token.finish();
        done.countDown();
    }

    ImportTask(ImportManager owner, Executor executor, Map<String,Job[]> groups, int lanes,
               Map<String,Double> history, Map<String,Double> initial, Consumer<ImportStatus> success,
               BiConsumer<ImportStatus,Throwable> error) {
        idle = null;
        this.owner = owner;
        this.executor = executor;
        this.success = success;
        this.error = error;
        this.lanes = lanes;
        int count = 0;
        for (Map.Entry<String,Job[]> e : groups.entrySet()) {
            String tag = e.getKey();
            count = Math.addExact(count,e.getValue().length);
            stages.add(new Stage(tag,e.getValue(),lanes,history.get(tag),
                    initial.getOrDefault(tag,history.get(tag))));
        }
        total = count;
        remaining = stages.get(0).width;
        state = State.RUNNING;
    }

    // A queued lane is claimed exactly once by its executor or cancellation hook.
    private static final class Lane implements Runnable {
        private final AtomicReference<ImportTask> pending;
        private final CancellationToken.Registration registration;
        private final int number;
        Lane(ImportTask task, int number) {
            this.number = number;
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
                task.work(number);
            }
        }
    }

    // A direct executor can finish an entire stage inside execute(). Drain iteratively
    // so that even thousands of such groups never recurse through the call stack.
    void start() {
        if (dispatches.getAndIncrement() != 0) return;
        do {
            int stageIndex = index;
            Executor target = executor;
            int width = stages.get(stageIndex).width;
            for (int i = 0; i < width; i++) {
                Lane lane = new Lane(this,i);
                if (token.isCancelled()) { lane.discard(); continue; }
                try { target.execute(lane); }
                catch (RuntimeException | Error e) {
                    fail(e);
                    lane.discard();
                    for (int j = i + 1; j < width; j++) exit();
                    // Later dispatches happen on workers. Their failures belong to the task.
                    if (stageIndex == 0) throw e;
                    break;
                }
            }
        } while (dispatches.decrementAndGet() != 0);
    }

    private void work(int lane) {
        Stage stage = stages.get(index);
        try {
            while (true) {
                token.run();
                Job job;
                synchronized (lock) {
                    if (state != State.RUNNING || stage.next == stage.jobs.length) break;
                    job = stage.jobs[stage.next++];
                    stage.timing.start(lane,System.nanoTime());
                }
                token.run();
                job.run(token);
                token.run();
                synchronized (lock) {
                    stage.timing.complete(lane,System.nanoTime());
                    completed++;
                }
            }
        } catch (Throwable e) {
            synchronized (lock) { stage.timing.abandon(lane); }
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            fail(e);
        } finally { exit(); }
    }

    private void fail(Throwable e) {
        synchronized (lock) {
            if (state != State.RUNNING && state != State.CANCELLING) return;
            if (failure != null) {
                if (failure != e) failure.addSuppressed(e);
            } else if (!(e instanceof CancellationException || e instanceof InterruptedException)) failure = e;
        }
        cancel();
    }

    // No worker waits for another. Only the last lane can advance or finalize.
    private void exit() {
        boolean advance, publish;
        synchronized (lock) {
            if (--remaining != 0) return;
            boolean running = state == State.RUNNING && !token.isCancelled() && failure == null;
            advance = running && index + 1 < stages.size();
            publish = running && !advance && token.finish();
            if (advance) remaining = stages.get(++index).width;
            if (publish) state = State.FINALIZING;
        }
        if (advance) { start(); return; }
        Map<String,Double> averages = Collections.emptyMap();
        try {
            if (publish) {
                ImportStatus status = snapshot();
                success.accept(status);
                averages = status.completedAverages();
            }
        } catch (Throwable e) {
            failure = e;
        } finally {
            for (Stage stage : stages) Arrays.fill(stage.jobs,null);
            success = null;
            synchronized (lock) {
                state = failure != null ? State.FAILED : publish ? State.SUCCEEDED : State.CANCELLED;
            }
            try {
                // The original failure is authoritative; observers cannot replace it.
                // State is terminal here, but termination is not signalled until this callback exits.
                if (state == State.FAILED) error.accept(snapshot(),failure);
            } catch (Throwable callbackFailure) {
                if (callbackFailure != failure) failure.addSuppressed(callbackFailure);
                if (callbackFailure instanceof InterruptedException) Thread.currentThread().interrupt();
            } finally {
                error = null;
                owner.finished(this,lanes,averages);
                owner = null;
                executor = null;
                done.countDown();
            }
        }
    }

    /** Returns false after finalization has been admitted. */
    public boolean cancel() {
        synchronized (lock) {
            if (state != State.RUNNING) return false;
            state = State.CANCELLING;
        }
        return token.cancel();
    }

    private GroupState groupState(int i, State view) {
        if (i < index || view == State.SUCCEEDED || view == State.FINALIZING) return GroupState.SUCCEEDED;
        if (i > index) return view == State.RUNNING ? GroupState.PENDING : GroupState.SKIPPED;
        if (view == State.FAILED && completed == total) return GroupState.SUCCEEDED;
        return GroupState.valueOf(view.name());
    }

    /** A single consistent view, including all waiting groups. Safe to serialize as JSON. */
    public ImportStatus snapshot() {
        if (idle != null) return idle;
        synchronized (lock) {
            State view = state == State.RUNNING && token.isCancelled() ? State.CANCELLING : state;
            long now = System.nanoTime();
            List<ImportStatus.Group> rows = new ArrayList<>(stages.size());
            for (int i = 0; i < stages.size(); i++) {
                Stage stage = stages.get(i);
                GroupState phase = groupState(i,view);
                ImportTiming timing = stage.timing;
                Double average = timing.completed() == 0 ? null : Double.valueOf(timing.averageMinutes());
                Long eta = null;
                if (phase == GroupState.SUCCEEDED) eta = 0L;
                if (phase == GroupState.RUNNING || phase == GroupState.PENDING) {
                    long minutes = timing.remainingMinutes(stage.jobs.length,now,stage.initial);
                    if (minutes >= 0) eta = minutes;
                }
                rows.add(new ImportStatus.Group(stage.tag,phase,stage.jobs.length,timing.completed(),
                        timing.active(),average,view == State.SUCCEEDED ? average : stage.previous,eta));
            }
            return new ImportStatus(view,rows);
        }
    }

    public String getCurrentGroup() { return snapshot().currentGroup; }
    public ImportStatus.Group getGroup(String tag) { return snapshot().getGroup(tag); }
    public CancellationToken.Registration onCancel(Runnable hook) { return token.onCancel(hook); }
    public boolean isTerminated() { return done.getCount() == 0; }
    public State getState() { return state; }
    public int getProgress() { return completed; }
    public int getTotalFiles() { return total; }
    public double getAverageMinutesPerFile() {
        Double value = snapshot().averageMinutesPerFile;
        return value == null ? -1 : value;
    }
    public long getEstimatedRemainingMinutes() {
        Long value = snapshot().estimatedRemainingMinutes;
        return value == null ? -1 : value;
    }
    public Throwable failure() { return failure != null ? failure : token.hookFailure(); }
    static long nanos(Duration timeout) {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        return timeout.toNanos();
    }
    /** Wait for termination including callbacks, regardless of outcome. Does not cancel on interruption. */
    public void awaitTermination() throws InterruptedException {
        done.await();
    }

    /** A false result does not cancel the task. */
    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        return done.await(nanos(timeout),TimeUnit.NANOSECONDS);
    }

    /**
     * Wait for successful termination, including callbacks, and return the final snapshot.
     * Never wait from this task's jobs or callbacks, or from a saturated shared executor.
     * Interruption affects the waiter only.
     */
    public ImportStatus await() throws InterruptedException, ExecutionException {
        awaitTermination();
        return requireSuccess();
    }

    /** Like await(), but a timeout does not cancel the task. */
    public ImportStatus await(Duration timeout)
            throws InterruptedException, ExecutionException, TimeoutException {
        if (!awaitTermination(timeout)) throw new TimeoutException("Import did not terminate");
        return requireSuccess();
    }

    private ImportStatus requireSuccess() throws ExecutionException {
        switch (getState()) {
            case SUCCEEDED: return snapshot();
            case FAILED: throw new ExecutionException(failure());
            case CANCELLED: throw new CancellationException("Import cancelled");
            default: throw new IllegalStateException("No completed import: " + getState());
        }
    }
}
