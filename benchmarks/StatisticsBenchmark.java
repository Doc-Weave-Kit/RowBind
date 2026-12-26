package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.RowBind;
import java.io.BufferedWriter;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.sql.Connection;
import java.util.*;
import java.util.function.Consumer;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

/** Compile against the new tree. Run "off" against either version. No database or log I/O. */
public final class StatisticsBenchmark {
    private static volatile int sink;
    private static final Connection CONNECTION = (Connection)Proxy.newProxyInstance(
            StatisticsBenchmark.class.getClassLoader(),new Class<?>[]{Connection.class},
            (proxy,method,args) -> { throw new AssertionError(method); });
    private static final RowBindBulkCopy.Sender COUNT = (connection,data) -> {
        int n = 0;
        while (data.next()) {
            Object[] row = data.getRowData();
            if ((Integer)row[0] != n++ || !"Chris".equals(row[1]) || (Long)row[2] != 125L)
                throw new AssertionError();
        }
        sink = n;
    };

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        int n = Integer.parseInt(args[1]);
        Path file = Files.createTempFile("rowbind-stat-", ".csv");
        try {
            try (BufferedWriter out = Files.newBufferedWriter(file)) {
                out.write("id,owner,amount,unused\n");
                for (int i=0;i<n;i++) out.write(i+",Chris,125,x\n");
            }
            Consumer<String> printer = line -> sink = line.length();
            RowBindBulkCopy writer = RowBindBulkCopy.into("t").columns(integer("id"),nvarchar("owner",50),bigint("amount"));
            if ("simple".equals(mode)) writer = writer.printSimpleStatistics(50000,printer);
            else if ("detailed".equals(mode)) writer = writer.printDetailedStatistics(50000,printer);
            else if (!"off".equals(mode)) throw new IllegalArgumentException(mode);
            com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
            long id = Thread.currentThread().getId();
            long[] times = new long[9], bytes = new long[9], cpu = new long[9];
            for (int r=-5;r<times.length;r++) {
                long before = bean.getThreadAllocatedBytes(id), active = bean.getCurrentThreadCpuTime(), start = System.nanoTime();
                if (writer.execute(null,CONNECTION,writer.openFile(RowBind.raw(file)),COUNT) != n)
                    throw new AssertionError();
                if (r >= 0) {
                    times[r] = System.nanoTime()-start;
                    cpu[r] = bean.getCurrentThreadCpuTime()-active;
                    bytes[r] = bean.getThreadAllocatedBytes(id)-before;
                }
            }
            Arrays.sort(times);
            Arrays.sort(bytes);
            Arrays.sort(cpu);
            System.out.printf(Locale.ROOT,"%s rows=%d medianMs=%.3f cpuMs=%.3f bytesPerRow=%.4f%n",
                    mode,n,times[4]/1e6,cpu[4]/1e6,bytes[4]/(double)n);
        } finally { Files.delete(file); }
    }
}
