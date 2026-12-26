package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;

import java.io.BufferedWriter;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Locale;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

/** File parsing, conversion and ISQLServerBulkData consumption. No connection or server. */
public final class DirectImportBenchmark {
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final BulkSchema SCHEMA = new BulkSchema(Arrays.asList(
            bigint("id"), nvarchar("owner",100), datetime2("due",3)));
    private static volatile Object[] sink;

    public static final class Item {
        Long id;
        String owner;
        LocalDateTime due;
    }

    private static RowCursor<Object[]> open(Path file, boolean direct) throws Exception {
        if (direct) return SCHEMA.project(RowBind.raw(file));
        return RowBind.read(file,Item.class).cursor().map(row ->
                new Object[]{row.id,row.owner,Timestamp.valueOf(row.due)});
    }

    public static void main(String[] args) throws Exception {
        int n = args.length == 0 ? 100000 : Integer.parseInt(args[0]);
        Path file = Files.createTempFile("projection-", ".csv");
        try {
            try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                out.write("id,owner,due,ignored\n");
                for (int i = 0; i < n; i++) out.write(i+",Chris,2026-12-25T09:30:00.123,extra\n");
            }
            long thread = Thread.currentThread().getId();
            long[][] times = new long[2][5], bytes = new long[2][5];
            for (int round = -3; round < 5; round++) for (int j = 0; j < 2; j++) {
                int mode = (round+j) & 1;
                long before = THREAD.getThreadAllocatedBytes(thread), start = System.nanoTime();
                try (RowCursor<Object[]> rows = open(file,mode == 1)) {
                    IteratorBulkData data = new IteratorBulkData(rows,SCHEMA,Long.MAX_VALUE,BulkValidation.BASIC);
                    int count = 0;
                    while (data.next()) {
                        Object[] row = data.getRowData();
                        if ((Long)row[0] != count++ || !"Chris".equals(row[1])
                                || ((Timestamp)row[2]).getNanos() != 123000000) throw new AssertionError();
                        sink = row;
                    }
                    if (count != n) throw new AssertionError();
                }
                if (round >= 0) {
                    times[mode][round] = System.nanoTime()-start;
                    bytes[mode][round] = THREAD.getThreadAllocatedBytes(thread)-before;
                }
            }
            for (int mode = 0; mode < 2; mode++) {
                Arrays.sort(times[mode]);
                Arrays.sort(bytes[mode]);
                System.out.printf(Locale.ROOT,"%s %,d rows %.2f ms %.2f B/row%n",
                        mode == 0 ? "DTO" : "direct",n,times[mode][2]/1e6,bytes[mode][2]/(double)n);
            }
        } finally { Files.deleteIfExists(file); }
    }
}
