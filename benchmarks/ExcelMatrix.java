package io.github.chrislee0.rowbind;

import java.lang.management.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;

/** Compile alongside the dependency-free test fixtures. No JDBC or input generation in timings. */
public final class ExcelMatrix {
    private static final int ROWS = 12000;
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static long gc() {
        long n = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans())
            n += bean.getCollectionCount();
        return n;
    }
    private static void measure(Path file, String name, ProjectedColumn... columns) throws Exception {
        long[] time = new long[3], bytes = new long[3];
        long tid = Thread.currentThread().getId(), collections = 0;
        for (int trial = -2; trial < 3; trial++) {
            if (trial == 0) collections = gc();
            long before = THREAD.getThreadAllocatedBytes(tid), start = System.nanoTime();
            int count = 0;
            try (RowCursor<Object[]> rows = RowBind.raw(file).reusingCursor(columns)) {
                while (rows.hasNext()) {
                    Object[] row = rows.next();
                    if (row[0] == null || row[row.length-1] == null) throw new AssertionError();
                    count++;
                }
            }
            if (count != ROWS) throw new AssertionError(count);
            if (trial >= 0) {
                time[trial] = System.nanoTime()-start;
                bytes[trial] = THREAD.getThreadAllocatedBytes(tid)-before;
            }
        }
        Arrays.sort(time);
        Arrays.sort(bytes);
        if (Boolean.getBoolean("rowbind.guardAllocations")) {
            int max = file.toString().endsWith("xlsx") ? ("wide".equals(name) ? 7600 : 4400)
                    : ("wide".equals(name) ? 4400 : 1100);
            if (bytes[1] <= 0 || bytes[1] > (long)max*ROWS)
                throw new AssertionError(name+" allocated "+bytes[1]/(double)ROWS+" B/row, expected <= "+max);
        }
        System.out.printf(Locale.ROOT,"%s %s %.0f rows/s %.1f B/row %d GC%n",
                file.toString().endsWith("xlsx") ? "xlsx" : "xlsb",name,ROWS*1e9/time[1],
                bytes[1]/(double)ROWS,gc()-collections);
    }

    public static void main(String[] args) throws Exception {
        for (String ext : Arrays.asList("xlsb","xlsx")) {
            Path file = Files.createTempFile("matrix-","."+ext);
            try {
                if ("xlsx".equals(ext)) Fixtures.workbook(file,ROWS,false,"",80);
                else BinaryFixtures.workbook(file,ROWS,false,80);
                ProjectedColumn[] dates = new ProjectedColumn[10], numeric = new ProjectedColumn[10],
                        text = new ProjectedColumn[10], wide = new ProjectedColumn[80];
                for (int i = 0; i < 10; i++) {
                    dates[i] = new ProjectedColumn("c"+(62+i*2),LocalDateTime.class);
                    numeric[i] = new ProjectedColumn("c"+(2+i*2),Long.class);
                    text[i] = new ProjectedColumn("c"+(1+i*2),String.class);
                }
                for (int i = 0; i < wide.length; i++)
                    wide[i] = new ProjectedColumn("c"+(i+1),i%2 == 0 ? String.class : Integer.class);
                measure(file,"date",dates);
                measure(file,"numeric",numeric);
                measure(file,"text",text);
                measure(file,"narrow",new ProjectedColumn("id",Integer.class));
                measure(file,"wide",wide);
            } finally { Files.deleteIfExists(file); }
        }
    }
}
