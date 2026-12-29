package io.github.chrislee0.rowbind;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import static io.github.chrislee0.rowbind.ImportManager.Job;

/** Single-use builder. Add groups in execution order and one job per file. */
public final class ImportPlan {
    private final ImportManager manager;
    private final Map<String,Job[]> groups = new LinkedHashMap<>();
    private final Map<String,Double> initial = new HashMap<>();
    private Consumer<ImportStatus> success = status -> {};
    private BiConsumer<ImportStatus,Throwable> error = (status,cause) -> {};
    private boolean submitted;

    ImportPlan(ImportManager manager) { this.manager = manager; }

    static String tag(String value) {
        String tag = Objects.requireNonNull(value, "tag").trim();
        if (tag.isEmpty()) throw new IllegalArgumentException("Empty group tag");
        return tag;
    }

    static double minutes(double value) {
        if (!Double.isFinite(value) || value <= 0)
            throw new IllegalArgumentException("Average minutes must be positive and finite");
        return value;
    }

    private void mutable() {
        if (submitted) throw new IllegalStateException("Plan already submitted");
    }

    public ImportPlan group(List<Job> jobs) { return group("default", jobs); }

    public ImportPlan group(String tag, List<Job> jobs) {
        mutable();
        tag = tag(tag);
        Job[] files = jobs.toArray(new Job[0]);
        if (files.length == 0) throw new IllegalArgumentException("Empty group: " + tag);
        for (Job job : files) Objects.requireNonNull(job, "job");
        if (groups.putIfAbsent(tag, files) != null)
            throw new IllegalArgumentException("Duplicate group: " + tag);
        return this;
    }

    /** Optional one-run override of the historical estimate. */
    public ImportPlan initialAverageMinutes(String tag, double value) {
        mutable();
        String key = tag(tag);
        if (!groups.containsKey(key)) throw new IllegalArgumentException("Unknown group: " + key);
        initial.put(key, minutes(value));
        return this;
    }

    public ImportPlan onSuccess(Runnable callback) {
        Objects.requireNonNull(callback);
        return onSuccess(status -> callback.run());
    }

    public ImportPlan onSuccess(Consumer<ImportStatus> callback) {
        mutable();
        success = Objects.requireNonNull(callback);
        return this;
    }

    /** Observe failures after file jobs stop; cancellation alone is not an error. */
    public ImportPlan onError(Consumer<Throwable> callback) {
        Objects.requireNonNull(callback);
        return onError((status,cause) -> callback.accept(cause));
    }

    /**
     * Called once on failure, including a failing success callback, outside the task lock.
     * The original cause remains authoritative. Do not await this task inside the callback.
     */
    public ImportPlan onError(BiConsumer<ImportStatus,Throwable> callback) {
        mutable();
        error = Objects.requireNonNull(callback);
        return this;
    }

    public ImportTask submit() {
        mutable();
        if (groups.isEmpty()) throw new IllegalArgumentException("Empty plan");
        submitted = true;
        try { return manager.submit(groups, initial, success, error); }
        finally { groups.clear(); success = null; error = null; }
    }
}
