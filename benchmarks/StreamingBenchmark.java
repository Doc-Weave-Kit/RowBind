package io.github.chrislee0.rowbind;

import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.ThreadMXBean;
import io.github.chrislee0.rowbind.RecordSplitIterator.SourceRecord;
import java.io.BufferedWriter;
import java.lang.management.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import javax.management.NotificationEmitter;
import javax.management.openmbean.CompositeData;

/** Standalone HotSpot measurement. No JDBC and no database work. */
public final class StreamingBenchmark {
    private static final ThreadMXBean THREADS = (ThreadMXBean)ManagementFactory.getThreadMXBean();
    private static final AtomicLong RETAINED = new AtomicLong();
    private static final Set<String> HEAP = new HashSet<>();
    private static final int BATCH = 5000;

    private static void observeCollections() {
        for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans())
            if (p.getType() == MemoryType.HEAP) HEAP.add(p.getName());
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            ((NotificationEmitter)gc).addNotificationListener((event,handback) -> {
                if (!GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(event.getType())) return;
                GarbageCollectionNotificationInfo info =
                        GarbageCollectionNotificationInfo.from((CompositeData)event.getUserData());
                long total = 0;
                for (Map.Entry<String,MemoryUsage> e : info.getGcInfo().getMemoryUsageAfterGc().entrySet())
                    if (HEAP.contains(e.getKey())) total += e.getValue().getUsed();
                RETAINED.accumulateAndGet(total,Math::max);
            },null,null);
        }
    }

    private static long allocated() { return THREADS.getThreadAllocatedBytes(Thread.currentThread().getId()); }
    private static long gc(boolean time) {
        long value = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans())
            value += time ? bean.getCollectionTime() : bean.getCollectionCount();
        return value;
    }

    private static final class Sink {
        long outputs, splitNanos;

        void accept(Object[] row) {
            if ((Integer)row[0] != outputs/2+1 || !(outputs%2 == 0 ? "A" : "B").equals(row[1])
                    || !"Java".equals(row[2])) throw new AssertionError(outputs);
            outputs++;
        }

        void consume(Iterator<Object[]> rows) {
            while (rows.hasNext()) accept(rows.next());
        }

        // Time conversion and validation only where the bound batch already exists.
        boolean batch(List<SourceRecord> rows) {
            long start = System.nanoTime();
            consume(new RecordSplitIterator(rows.iterator()));
            splitNanos += System.nanoTime()-start;
            return true;
        }
    }

    private static long[] work(Path file, int n, boolean batch) throws Exception {
        long start = allocated();
        Sink sink = new Sink();
        RowBind<SourceRecord> input = RowBind.read(file,SourceRecord.class);
        if (batch) input.forEachBatch(BATCH,sink::batch);
        else try (RowCursor<Object[]> rows = input.cursor().transform(RecordSplitIterator::new)) {
            sink.consume(rows);
        }
        if (sink.outputs != 2L*n || input.report().accepted != n) throw new AssertionError();
        return new long[] { allocated()-start,sink.splitNanos };
    }

    private static void run(List<Path> files, int n, boolean batch) throws Exception {
        int workers = files.size();
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            for (int round = -1; round < 3; round++) {
                System.gc();
                Thread.sleep(50);
                RETAINED.set(0);
                long count = gc(false), time = gc(true);
                List<Future<long[]>> tasks = new ArrayList<>();
                long start = System.nanoTime();
                for (Path file : files) tasks.add(pool.submit(() -> work(file,n,batch)));
                long bytes = 0, split = 0;
                for (Future<long[]> task : tasks) {
                    long[] result = task.get();
                    bytes += result[0];
                    split += result[1];
                }
                long elapsed = System.nanoTime()-start;
                long collections = gc(false)-count, gcMs = gc(true)-time;
                Thread.sleep(50); // Allow asynchronous HotSpot GC notifications to arrive.
                if (round >= 0) System.out.printf(Locale.ROOT,
                    "%s %d %d wall_ms=%.1f source/s=%.0f allocated_B/source=%.1f max_after_gc_MiB=%.2f gc=%d gc_ms=%d batch_split_check_worker_ms=%.1f%n",
                    batch ? "batch" : "cursor",workers,round,elapsed/1e6,workers*(double)n*1e9/elapsed,
                    bytes/(double)n/workers,RETAINED.get()/1048576.0,collections,gcMs,split/1e6);
            }
        } finally {
            pool.shutdownNow();
            if (!pool.awaitTermination(1,TimeUnit.MINUTES)) throw new AssertionError("Workers still running");
        }
    }

    public static void main(String[] args) throws Exception {
        observeCollections();
        int n = args.length == 0 ? 800000 : Integer.parseInt(args[0]);
        List<Path> files = new ArrayList<>();
        try {
            for (int i=0; i<4; i++) {
                Path file = Files.createTempFile("split-", ".csv");
                files.add(file);
                try (BufferedWriter writer = Files.newBufferedWriter(file,StandardCharsets.UTF_8)) {
                    writer.write("id,ids,details\n");
                    for (int id=1; id<=n; id++) writer.write(id + ",\"A, B\",/java/synthetic/路径/" + id + "\n");
                }
            }
            for (int workers : new int[]{1,2,4}) {
                run(files.subList(0,workers),n,true);
                run(files.subList(0,workers),n,false);
            }
        } finally {
            for (Path file : files) Files.deleteIfExists(file);
        }
    }
}
