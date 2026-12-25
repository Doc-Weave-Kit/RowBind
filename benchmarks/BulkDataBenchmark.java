package io.github.chrislee0.rowbind.mssql;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Offline, single-threaded. Excludes file parsing, JDBC calls and database work. */
public final class BulkDataBenchmark {
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final int N = 500000;
    private static volatile Object[] sink;

    private static long allocated() {
        return THREAD.getThreadAllocatedBytes(Thread.currentThread().getId());
    }

    private static void run(BulkColumn text, String label, BulkValidation level) {
        long[] nanos = new long[5], bytes = new long[5];
        String[] values = {"Java", "广州", "A🌟", "longer text", null};
        for (int round = -3; round < 5; round++) {
            Iterator<Object[]> source = new Iterator<Object[]>() {
                int index;
                public boolean hasNext() { return index < N; }
                public Object[] next() {
                    if (!hasNext()) throw new NoSuchElementException();
                    return new Object[]{index,values[index++ % values.length]};
                }
            };
            IteratorBulkData data = new IteratorBulkData(source,Arrays.asList(BulkColumn.integer("id"),text),level);
            long before = allocated(), start = System.nanoTime();
            int id = 0;
            while (data.next()) {
                Object[] row = data.getRowData();
                if (data.getRowData() != row || (Integer)row[0] != id || row[1] != values[id%values.length])
                    throw new AssertionError(id);
                sink = row;
                id++;
            }
            long elapsed = System.nanoTime()-start, used = allocated()-before;
            if (id != N || data.rowsRead() != N) throw new AssertionError(id);
            if (round >= 0) { nanos[round] = elapsed; bytes[round] = used; }
        }
        Arrays.sort(nanos);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT,"%s %,d rows, %.2f ms, %.2f B/row%n",
                label+" "+level,N,nanos[2]/1e6,bytes[2]/(double)N);
    }

    public static void main(String[] args) {
        if (!THREAD.isThreadAllocatedMemorySupported() || !THREAD.isThreadAllocatedMemoryEnabled())
            throw new UnsupportedOperationException("HotSpot allocation counters required");
        for (BulkValidation level : BulkValidation.values()) {
            run(BulkColumn.varchar("text",64,StandardCharsets.UTF_8),"varchar UTF-8",level);
            run(BulkColumn.nvarchar("text",64),"nvarchar",level);
        }
    }
}
