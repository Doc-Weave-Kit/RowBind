package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.CursorTimings;
import io.github.chrislee0.rowbind.RowCursor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Detail-only counters. Each field has one writer. Read producer totals after join. */
final class ImportMetrics {
    final CursorTimings scan = new CursorTimings();
    final Sample validation = new Sample(), snapshot = new Sample(), handoff = new Sample();
    long open, setup, jdbc, commit, jdbcCleanup, inputCleanup;
    volatile long rollback;
    long writes, commits;
    long full, empty, fullEvents, emptyEvents, offers, polls, depthSum, depthSamples;
    private boolean waitingFull, waitingEmpty;
    int peak;
    boolean transformed;

    static final class Sample {
        long calls, count, nanos;
        long start() {
            if ((calls++ & 63) != 31) return 0;
            count++;
            return System.nanoTime();
        }
        void finish(long start) {
            if (start != 0) nanos += System.nanoTime()-start;
        }
    }

    static double estimateNanos(long nanos, long calls, long samples) {
        return samples == 0 ? 0 : nanos * (double)calls / samples;
    }

    RowCursor<Object[]> observe(RowCursor<Object[]> cursor) {
        scan.attach(cursor);
        return transformed ? scan.observe(cursor) : cursor;
    }

    Object[] snapshot(Object[] row) {
        long t = snapshot.start();
        try { return BulkInput.snapshot(row); }
        finally { snapshot.finish(t); }
    }

    // Try without waiting first. Only a failed attempt starts a queue wait clock.
    // Depth is sampled before enqueue, in queue units. Never count the EOF marker.
    boolean offer(ArrayBlockingQueue<Object> queue, Object item) throws InterruptedException {
        if ((offers++ & 15) == 0) {
            int size = queue.size();
            depthSum += size;
            depthSamples++;
            peak = Math.max(peak,size);
        }
        long t = handoff.start();
        boolean accepted = queue.offer(item);
        handoff.finish(t);
        if (accepted) { waitingFull = false; return true; }
        if (!waitingFull) fullEvents++;
        t = System.nanoTime();
        try {
            waitingFull = !queue.offer(item,50,TimeUnit.MILLISECONDS);
            return !waitingFull;
        }
        finally { full += System.nanoTime()-t; }
    }

    Object poll(ArrayBlockingQueue<Object> queue) throws InterruptedException {
        polls++;
        Object item = queue.poll();
        if (item != null) { waitingEmpty = false; return item; }
        if (!waitingEmpty) emptyEvents++;
        long t = System.nanoTime();
        try {
            item = queue.poll(50,TimeUnit.MILLISECONDS);
            waitingEmpty = item == null;
            return item;
        }
        finally { empty += System.nanoTime()-t; }
    }

    String assessment(long rows, long elapsed, int capacity, boolean complete) {
        if (!complete || rows < 1024 || elapsed < 100_000_000L)
            return insufficient();
        if (commit >= elapsed * .50)
            return "commit_dominated confidence=medium evidence=commit_ge_50pct action=review_commitEvery_and_log_flush_waits";
        if (capacity > 0) {
            if (depthSamples < 16 || polls < 32) return insufficient();
            double occupancy = depthSum / (double)depthSamples / capacity;
            boolean starved = emptyEvents >= 8 && empty > elapsed * .20;
            boolean blocked = fullEvents >= 8 && full > elapsed * .20;
            if (blocked && starved)
                return "queue_backpressure confidence=medium evidence=both_waits_gt_20pct action=compare_row_and_block_queues";
            if (blocked && occupancy >= .70 && jdbc >= elapsed * .50)
                return "consumer_jdbc_side confidence=medium evidence=full_wait_high_depth_high_jdbc_high action=check_sys.dm_exec_requests_and_sys.dm_os_waiting_tasks";
            if (starved && occupancy <= .30 && scan.samples() >= 16)
                return "source_transform confidence=medium evidence=empty_wait_high_depth_low action=profile_reader_and_user_stages";
            if (full + empty > elapsed * .35 && fullEvents + emptyEvents >= 16)
                return "queue_backpressure confidence=low evidence=queue_waits_high action=compare_capacity_and_block_sizes";
        } else {
            if (scan.samples() < 16) return insufficient();
            double source = estimateNanos(scan.readNanos()+scan.bindNanos(),scan.records(),scan.samples())
                    + estimateNanos(scan.transformNanos(),scan.pulls(),scan.pullSamples());
            if (source > elapsed * 1.25) return insufficient();
            if (source > elapsed * .55)
                return "source_transform confidence=low evidence=estimated_source_and_transform_gt_55pct action=profile_reader_and_user_stages";
        }
        return "mixed confidence=low evidence=no_dominant_signal action=compare_with_a_counting_sink";
    }

    static String insufficient() {
        return "insufficient_evidence confidence=none action=collect_a_longer_successful_run";
    }
}
