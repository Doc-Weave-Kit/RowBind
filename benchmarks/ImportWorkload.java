package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicLong;
import java.lang.management.*;

/** Allocation and ordered-split test with an artificial sink, no JDBC. */
public final class ImportWorkload {
    private static final com.sun.management.ThreadMXBean mx =
            (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    private static long bytes() { return mx.getThreadAllocatedBytes(Thread.currentThread().getId()); }
    private static final int N = 20000;
    private static final class Split implements Iterator<Object[]> {
        final Iterator<Object[]> source;
        Object[] row;
        int offset;
        Split(Iterator<Object[]> source) { this.source = source; }
        public boolean hasNext() { return row != null || source.hasNext(); }
        public Object[] next() {
            if (row == null) row = source.next();
            String details = (String)row[2];
            int end = details.indexOf("Path",offset+4);
            Object[] result = {row[0],java.sql.Date.valueOf((LocalDate)row[1]),
                    details.substring(offset,end<0 ? details.length() : end)};
            offset = Math.max(end,0);
            if (end<0) row = null;
            return result;
        }
    }

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("details",".csv");
        try {
            char[] text = new char[1020];
            Arrays.fill(text,'x');
            String part = "Path"+new String(text);
            try (BufferedWriter out = Files.newBufferedWriter(file)) {
                out.write("id,due,Details\n");
                for (int i=0;i<N;i++) out.write(i+",2025-12-31,"+part+part+"\n");
            }
            for (int delay : new int[]{0,1}) for (int size : new int[]{0,1,64}) {
                AtomicLong produced = new AtomicLong();
                RowBindBulkCopy writer = RowBindBulkCopy.into("t").columns(BulkColumn.integer("id"),
                        BulkColumn.date("due"),BulkColumn.nvarchar("text",1024)).threadFactory(task -> new Thread(() -> {
                    long before = bytes();
                    try { task.run(); } finally { produced.set(bytes()-before); }
                }));
                if (size==1) writer = writer.async(512);
                if (size==64) writer = writer.asyncBlocks(8,64,256*1024);
                long[] times = new long[3], allocation = new long[3];
                for (int trial=-1;trial<3;trial++) {
                    long start=System.nanoTime(), before=bytes();
                    try (BulkInput input = writer.open(() -> RowBind.raw(file).reusingCursor(
                            new ProjectedColumn("id",Integer.class),new ProjectedColumn("due",LocalDate.class),
                            new ProjectedColumn("Details",String.class)).transform(Split::new))) {
                        int count=0;
                        while (input.hasNext()) {
                            Object[] row=input.next();
                            if ((Integer)row[0]!=count/2 || ((String)row[2]).length()!=1024) throw new AssertionError();
                            if (++count%256==0 && delay!=0) LockSupport.parkNanos(1000000);
                        }
                        if (count!=2*N) throw new AssertionError();
                    }
                    if (trial>=0) {
                        times[trial]=System.nanoTime()-start;
                        allocation[trial]=bytes()-before+produced.get();
                    }
                }
                Arrays.sort(times);
                Arrays.sort(allocation);
                System.out.printf("delay=%d block=%d %.0f output/s %.0f B/output%n",delay,size,
                        2e9*N/times[1],allocation[1]/(2d*N));
            }
        } finally { Files.delete(file); }
    }
}
