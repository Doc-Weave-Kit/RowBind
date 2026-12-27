package io.github.chrislee0.rowbind;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** Per group, with one timestamp per worker. Guarded by the owning task lock. */
final class ImportTiming {
    private static final long IDLE = Long.MIN_VALUE;
    private static final double MINUTE = TimeUnit.MINUTES.toNanos(1);
    private final long[] started;
    private double elapsedNanos;
    private int completed;

    ImportTiming(int lanes) {
        started = new long[lanes];
        Arrays.fill(started, IDLE);
    }

    void start(int lane, long now) {
        started[lane] = now;
    }

    void complete(int lane, long now) {
        elapsedNanos += Math.max(1L, now - started[lane]);
        started[lane] = IDLE;
        completed++;
    }

    void abandon(int lane) { started[lane] = IDLE; }

    int active() {
        int count = 0;
        for (long stamp : started) if (stamp != IDLE) count++;
        return count;
    }

    int completed() { return completed; }

    double averageMinutes() {
        return completed == 0 ? -1 : elapsedNanos / completed / MINUTE;
    }

    long remainingMinutes(int total, long now) {
        return remainingMinutes(total, now, null);
    }

    long remainingMinutes(int total, long now, Double initial) {
        if (completed == total) return 0;
        if (completed == 0 && initial == null) return -1;

        // Start with history, then fade it out over one round of real samples.
        int prior = initial == null ? 0 : Math.max(0, started.length - completed);
        double mean = prior == 0 ? elapsedNanos / completed
                : (elapsedNanos + initial * MINUTE * prior) / (completed + prior);
        int queued = total - completed;
        double[] available = new double[started.length];
        for (int i = 0; i < started.length; i++) {
            if (started[i] != IDLE) {
                queued--;
                long age = Math.max(0L, now - started[i]);
                available[i] = Math.max(0.0, mean - age);
            }
        }
        // Each worker becomes free within one mean duration. Give each a full
        // round of queued files, then assign the tail to the earliest finishers.
        Arrays.sort(available);
        int rounds = queued / available.length;
        int tail = queued % available.length;
        double last = available[available.length - 1];
        if (tail > 0) last = Math.max(last, available[tail - 1] + mean);
        // An unusually slow file may already have exceeded the mean.
        return Math.max(1L, (long) Math.ceil((rounds * mean + last) / MINUTE));
    }
}
