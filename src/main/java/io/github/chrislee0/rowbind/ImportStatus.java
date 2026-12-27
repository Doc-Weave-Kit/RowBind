package io.github.chrislee0.rowbind;

import java.util.*;

/**
 * Detached, immutable view for a controller. Times are minutes. Unknown averages
 * and estimates are null. No jobs, callbacks, exceptions or executor references.
 */
public final class ImportStatus {
    public enum GroupState { IDLE, PENDING, RUNNING, CANCELLING, CANCELLED, FAILED, SUCCEEDED, SKIPPED }

    public static final class Group {
        public final String tag;
        public final GroupState state;
        public final int totalFiles, completedFiles, activeFiles;
        public final Double averageMinutesPerFile, lastAverageMinutesPerFile;
        public final Long estimatedRemainingMinutes;

        Group(String tag, GroupState state, int total, int completed, int active,
              Double average, Double last, Long eta) {
            this.tag = tag;
            this.state = state;
            totalFiles = total;
            completedFiles = completed;
            activeFiles = active;
            averageMinutesPerFile = average;
            lastAverageMinutesPerFile = last;
            estimatedRemainingMinutes = eta;
        }
    }

    public final ImportTask.State state;
    public final String currentGroup;
    public final int totalFiles, completedFiles, activeFiles, progressPercent;
    public final Double averageMinutesPerFile;
    public final Long estimatedRemainingMinutes;
    public final List<Group> groups;

    ImportStatus(ImportTask.State state, List<Group> rows) {
        this.state = state;
        groups = Collections.unmodifiableList(new ArrayList<>(rows));
        int total = 0, completed = 0, active = 0;
        double sum = 0;
        String current = null;
        long eta = 0;
        boolean known = state == ImportTask.State.RUNNING || state == ImportTask.State.FINALIZING
                || state == ImportTask.State.SUCCEEDED;
        for (Group group : groups) {
            total += group.totalFiles;
            completed += group.completedFiles;
            active += group.activeFiles;
            if (group.averageMinutesPerFile != null)
                sum += group.averageMinutesPerFile * group.completedFiles;
            if (group.state == GroupState.RUNNING || group.state == GroupState.CANCELLING)
                current = group.tag;
            if (group.estimatedRemainingMinutes == null) known = false;
            else eta += Math.min(Long.MAX_VALUE - eta, group.estimatedRemainingMinutes);
        }
        totalFiles = total;
        completedFiles = completed;
        activeFiles = active;
        progressPercent = total == 0 ? 0 : (int)(100L * completed / total);
        averageMinutesPerFile = completed == 0 ? null : sum / completed;
        estimatedRemainingMinutes = known ? Long.valueOf(eta) : null;
        currentGroup = current;
    }

    public Group getGroup(String tag) {
        for (Group group : groups) if (group.tag.equals(tag)) return group;
        throw new IllegalArgumentException("Unknown group: " + tag);
    }

    /** Persist in the final success callback. Partial or failed runs are rejected. */
    public Map<String,Double> completedAverages() {
        if (state != ImportTask.State.FINALIZING && state != ImportTask.State.SUCCEEDED)
            throw new IllegalStateException("Import has not reached successful completion");
        Map<String,Double> result = new LinkedHashMap<>();
        for (Group group : groups) result.put(group.tag, group.averageMinutesPerFile);
        return Collections.unmodifiableMap(result);
    }
}
