package io.github.chrislee0.rowbind;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** Per group, with one timestamp per worker. Only file boundaries update the timing. */
final class ImportTiming {
    private static final long IDLE = Long.MIN_VALUE;
    private static final double MINUTE = TimeUnit.MINUTES.toNanos(1);
    private final long[] started;
    private double elapsedNanos;
    private volatile int completed;

    ImportTiming(int lanes) {
        started = new long[lanes];
        Arrays.fill(started, IDLE);
    }

    synchronized void start(int lane, long now) {
        started[lane] = now;
    }

    synchronized void complete(int lane, long now) {
        elapsedNanos += now - started[lane];
        started[lane] = IDLE;
        completed++;
    }

    int completed() { return completed; }

    synchronized double averageMinutes() {
        return completed == 0 ? -1 : elapsedNanos / completed / MINUTE;
    }

    synchronized long remainingMinutes(int total, long now) {
        if (completed == total) return 0;
        if (completed == 0) return -1;

        double mean = elapsedNanos / completed;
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
