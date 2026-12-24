package io.github.chrislee0.rowbind;

import java.io.BufferedWriter;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Repeatable, dependency-free selective vs full mapping benchmark. */
public final class WideRead {
    private static final int ROWS = 50000;
    private static final int EXTRA = 98;

    static class Selected {
        int id, c30;
        String name, c1, c3, c5, c7;
        int c2, c4, c6;
    }

    static class Full extends Selected {
        String c9, c11, c13, c15, c17, c19, c21, c23, c25, c27, c29, c31, c33, c35, c37, c39, c41, c43, c45, c47, c49, c51, c53, c55, c57, c59, c61, c63, c65, c67, c69, c71, c73, c75, c77, c79, c81, c83, c85, c87, c89, c91, c93, c95, c97;
        int c8, c10, c12, c14, c16, c18, c20, c22, c24, c26, c28, c32, c34, c36, c38, c40, c42, c44, c46, c48, c50, c52, c54, c56, c58, c60, c62, c64, c66, c68, c70, c72, c74, c76, c78, c80, c82, c84, c86, c88, c90, c92, c94, c96, c98;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("rowbind-wide-");
        try {
            generate(dir);
            run(dir);
        } finally {
            for (String ext : new String[]{"csv", "xlsx", "xlsb"}) Files.deleteIfExists(dir.resolve("wide." + ext));
            Files.delete(dir);
        }
    }

    static void generate(Path dir) throws Exception {
        try (BufferedWriter out = Files.newBufferedWriter(dir.resolve("wide.csv"), StandardCharsets.UTF_8)) {
            out.write("id,name");
            for (int j = 1; j <= EXTRA; j++) out.write(",c" + j);
            for (int i = 1; i <= ROWS; i++) {
                out.write("\n" + i + ",名字-" + i);
                for (int j = 1; j <= EXTRA; j++) out.write((j % 2 == 0 ? "," : ",application-") + (i + j));
            }
        }
        Fixtures.workbook(dir.resolve("wide.xlsx"), ROWS, false, "", EXTRA);
        BinaryFixtures.workbook(dir.resolve("wide.xlsb"), ROWS, false, EXTRA);
    }

    static void run(Path dir) throws Exception {
        for (String ext : new String[]{"csv", "xlsb", "xlsx"}) {
            Path file = dir.resolve("wide." + ext);
            measure(RowBind.read(file, Selected.class), ext + " 10/100");
            measure(RowBind.read(file, Full.class), ext + " 100/100");
        }
    }

    @SuppressWarnings("deprecation") // Thread.getId() keeps the benchmark usable on Java 8.
    private static long allocated() {
        try {
            Method m = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", long.class);
            return (Long) m.invoke(ManagementFactory.getThreadMXBean(), Thread.currentThread().getId());
        } catch (ReflectiveOperationException | SecurityException e) {
            return -1;
        }
    }

    private static <T extends Selected> void measure(RowBind<T> reader, String name) throws Exception {
        long[] ms = new long[5], bytes = new long[5];
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        boolean cpuTime = bean.isCurrentThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled();
        long[] cpu = new long[ms.length];
        for (int round = -2; round < ms.length; round++) {
            int[] seen = {0};
            long before = allocated();
            long cpuStart = cpuTime ? bean.getCurrentThreadCpuTime() : 0;
            long start = System.nanoTime();
            long total = reader.forEachBatch(5000, rows -> {
                for (Selected row : rows) {
                    int n = ++seen[0];
                    if (row.id != n || row.c30 != n + 30 || !row.name.equals("名字-" + n)
                            || !row.c1.equals("application-" + (n + 1))) throw new AssertionError(n);
                    if (row instanceof Full && ((Full) row).c16 != n + 16) throw new AssertionError(n);
                }
                return true;
            });
            long duration = System.nanoTime() - start;
            long cpuDuration = cpuTime ? bean.getCurrentThreadCpuTime() - cpuStart : -1;
            long after = allocated();
            if (total != ROWS || seen[0] != ROWS) throw new AssertionError(total);
            if (round >= 0) {
                ms[round] = duration;
                cpu[round] = cpuDuration;
                bytes[round] = before < 0 || after < 0 ? -1 : (after - before) / ROWS;
            }
        }
        Arrays.sort(ms);
        Arrays.sort(cpu);
        Arrays.sort(bytes);
        System.out.printf("%s median %.1f ms elapsed, %.1f ms CPU, %d allocated bytes/row%n",
                name, ms[2] / 1e6, cpuTime ? cpu[2] / 1e6 : -1, bytes[2]);
    }
}
