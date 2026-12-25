package io.github.chrislee0.rowbind;

import java.io.BufferedWriter;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.GarbageCollectorMXBean;
import java.util.concurrent.CancellationException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Standalone constrained-heap regression, no dependencies or prebuilt fixtures. */
public final class LargeRead {
    public static class Item {
        int id;
        String name;
    }

    public static void main(String[] args) throws Exception {
        int n = args.length == 0 ? 1000000 : Integer.parseInt(args[0]);
        if (n < 1 || n == Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid row count");
        int excelRows = Math.min(n, 1048575);
        Path csv = Files.createTempFile("large-", ".csv");
        Path book = Files.createTempFile("large-", ".xlsx");
        Path binary = Files.createTempFile("large-", ".xlsb");
        try {
            try (BufferedWriter out = Files.newBufferedWriter(csv, StandardCharsets.UTF_8)) {
                out.write("id,name\n");
                for (int i = 1; i <= n; i++) out.write(i + ",名字-" + i + "\n");
            }
            verify(csv, n);
            Fixtures.workbook(book, excelRows, false);
            verify(book, excelRows);
            BinaryFixtures.workbook(binary, excelRows, false);
            verify(binary, excelRows);
            expand(csv,n);
            expand(book,excelRows);
            expand(binary,excelRows);
            cancellation(csv, n);
            cancellation(book, excelRows);
            cancellation(binary, excelRows);
        } finally {
            Files.deleteIfExists(csv);
            Files.deleteIfExists(book);
            Files.deleteIfExists(binary);
        }
    }

    private static final class Twice implements java.util.Iterator<Item> {
        private final java.util.Iterator<Item> source;
        private Item pending;

        Twice(java.util.Iterator<Item> source) { this.source = source; }
        public boolean hasNext() { return pending != null || source.hasNext(); }
        public Item next() {
            if (pending == null) return pending = source.next();
            Item item = pending;
            pending = null;
            return item;
        }
    }

    private static void expand(Path file, int n) throws Exception {
        long start = System.nanoTime();
        long outputs = 0;
        try (RowCursor<Item> rows = RowBind.read(file,Item.class).cursor().transform(Twice::new)) {
            while (rows.hasNext()) {
                Item row = rows.next();
                if (row.id != outputs / 2 + 1 || !("名字-" + row.id).equals(row.name))
                    throw new AssertionError(row.id);
                outputs++;
            }
            if (rows.report().accepted != n || outputs != 2L*n) throw new AssertionError(outputs);
        }
        System.out.printf("%s: %,d cursor outputs in %.3f s%n",file.getFileName(),outputs,
                (System.nanoTime()-start)/1e9);
    }

    private static void verify(Path file, int n) throws Exception {
        int[] seen = {0};
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans())
            if (pool.getType() == MemoryType.HEAP) pool.resetPeakUsage();
        long gcCount = gc(false), gcTime = gc(true);
        RowBind<Item> reader = RowBind.read(file, Item.class);
        long start = System.nanoTime();
        long count = reader.forEachBatch(5000, batch -> {
            for (Item item : batch) {
                if (item.id != ++seen[0] || !("名字-" + item.id).equals(item.name)) throw new AssertionError(item.id);
            }
            return true;
        });
        if (count != n || seen[0] != n) throw new AssertionError(count);
        long elapsed = System.nanoTime() - start;
        long peakSum = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans())
            if (pool.getType() == MemoryType.HEAP) peakSum += pool.getPeakUsage().getUsed();
        System.out.printf("%s: %,d rows in %.2f s; heap pool peak sum %,d B; GC count %d, GC ms %d; logical temp peak %,d B%n",
                file.getFileName(), n, elapsed / 1e9, peakSum, delta(gcCount,gc(false)),
                delta(gcTime,gc(true)), reader.report().tempBytes);
    }
    private static long gc(boolean time) {
        long total = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long value = time ? bean.getCollectionTime() : bean.getCollectionCount();
            if (value < 0) return -1;
            total += value;
        }
        return total;
    }

    private static long delta(long before, long after) {
        return before < 0 || after < 0 ? -1 : after - before;
    }

    private static void cancellation(Path file, int n) throws Exception {
        long[] requested = {0};
        int[] seen = {0};
        CancellationException stop = new CancellationException("benchmark stop");
        RowBind<Item> reader = RowBind.read(file,Item.class).sharedStrings(RowBind.Storage.DISK,0)
                .cancellationCheck(() -> { if (requested[0] != 0) throw stop; });
        try {
            reader.forEach(row -> {
                if (++seen[0] == Math.min(n,500)) requested[0] = System.nanoTime();
                return true;
            });
            throw new AssertionError("Cancellation was not observed");
        } catch (CancellationException e) {
            if (e != stop) throw new AssertionError("Cancellation identity", e);
        }
        if (reader.report().reason != ReadReport.Reason.FAILED)
            throw new AssertionError("Cancellation report");
        System.out.printf("%s: cancellation at row %d took %.3f ms including cleanup%n",
                file.getFileName(), seen[0], (System.nanoTime()-requested[0])/1e6);
        if (reader.cancellationCheck(() -> {}).read(1).size() != 1)
            throw new AssertionError("Cannot reopen after cancellation");
    }
}
