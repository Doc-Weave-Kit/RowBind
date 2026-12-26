package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.io.BufferedWriter;
import java.lang.management.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

/** Offline file-to-adapter benchmark. Consumer checks sequence and never opens a connection. */
public final class AsyncImportBenchmark {
    private static final com.sun.management.ThreadMXBean MX =
            (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    private static final int N = 100000;
    private static long bytes() { return MX.getThreadAllocatedBytes(Thread.currentThread().getId()); }
    private static long gc() {
        long count = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) count+=b.getCollectionCount();
        return count;
    }

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("rb-queue-", ".csv");
        try {
            try (BufferedWriter out = Files.newBufferedWriter(file,StandardCharsets.UTF_8)) {
                out.write("id,name\n");
                for (int i=0;i<N;i++) out.write(i+",owner\n");
            }
            List<BulkColumn> columns = Arrays.asList(integer("id"),nvarchar("name",10));
            BulkSchema schema = new BulkSchema(columns);
            for (int capacity : new int[]{0,64,1024,-64}) {
                AtomicLong produced = new AtomicLong();
                RowBindBulkCopy writer = RowBindBulkCopy.into("dbo.Stage").columns(columns);
                if (capacity!=0) writer = writer.async(Math.abs(capacity),task -> new Thread(() -> {
                    long start = bytes();
                    try { task.run(); } finally { produced.set(bytes()-start); }
                }));
                if (capacity < 0) writer = writer.asyncBlocks(16,64,65536);
                long[] times = new long[5], allocations = new long[5];
                long collections = 0;
                for (int sample=-2;sample<5;sample++) {
                    if (sample==0) collections=gc();
                    long initial = bytes(), start = System.nanoTime();
                    try (BulkInput rows = writer.open(() -> schema.project(RowBind.raw(file)))) {
                        IteratorBulkData data = new IteratorBulkData(rows,schema,Long.MAX_VALUE,BulkValidation.BASIC);
                        int i=0;
                        while (data.next()) {
                            Object[] row=data.getRowData();
                            if ((Integer)row[0] != i++ || !"owner".equals(row[1])) throw new AssertionError();
                        }
                        if (i!=N) throw new AssertionError(i);
                    }
                    if (sample>=0) {
                        times[sample]=System.nanoTime()-start;
                        allocations[sample]=bytes()-initial+produced.get();
                    }
                }
                Arrays.sort(times);
                Arrays.sort(allocations);
                System.out.printf(Locale.ROOT,"%s %.0f rows/s %.1f B/row %d GC%n",capacity<0?"blocks 16x64":"queue "+capacity,
                        N*1e9/times[2],allocations[2]/(double)N,gc()-collections);
            }
        } finally { Files.deleteIfExists(file); }
    }
}
