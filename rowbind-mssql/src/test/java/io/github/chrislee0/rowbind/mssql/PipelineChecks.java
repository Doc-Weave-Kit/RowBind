package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

final class PipelineChecks {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    private interface Action { void run() throws Exception; }
    private static void reject(String part, Action action) throws Exception {
        try { action.run(); throw new AssertionError("Expected rejection: "+part); }
        catch (IllegalStateException expected) { check(expected.getMessage().contains(part)); }
    }

    static void run() throws Exception {
        Path file = Files.createTempFile("pipeline-", ".csv");
        try {
            Files.write(file,Arrays.asList("id","1","2","3"));
            RowBindBulkCopy base = RowBindBulkCopy.into("t").columns(integer("id"));
            ordering(file,base);
            for (RowBindBulkCopy copy : Arrays.asList(base,base.async(1),base.asyncBlocks(2,2,1024))) {
                overloads(file,copy);
                incompatible(file,copy);
                isolation(file,copy);
            }
            concurrent(file,base);
            System.out.println("Immutable pipeline and terminal overload checks passed");
        } finally { Files.delete(file); }
    }

    private static final class Expand implements Iterator<Object[]> {
        final Iterator<Object[]> input;
        Object[] pending;
        Expand(Iterator<Object[]> input) { this.input = input; }
        public boolean hasNext() { return pending!=null || input.hasNext(); }
        public Object[] next() {
            if (pending==null) {
                pending = input.next();
                return pending.clone();
            }
            Object[] result = pending;
            pending = null;
            result[0] = (int)result[0]+1;
            return result;
        }
    }

    private static List<Integer> collect(Path file, RowBindBulkCopy writer) throws Exception {
        List<Integer> values = new ArrayList<>();
        WriterChecks.Session owner = new WriterChecks.Session();
        long count = writer.execute(owner.pool,null,writer.openFile(RowBind.raw(file)),(conn,data) -> {
            while (data.next()) values.add((Integer)data.getRowData()[0]);
        });
        check(count==values.size());
        return values;
    }

    private static void ordering(Path file, RowBindBulkCopy base) throws Exception {
        AtomicInteger opened = new AtomicInteger();
        List<ImportReport> reports = new ArrayList<>();
        RowBindBulkCopy writer = RowBindBulkCopy.into("t")
                .varcharCharset(StandardCharsets.US_ASCII)
                .mapMapped(row -> { row[0]=(int)row[0]*10; return row; })
                .columns(integer("old"))
                .timeout(Duration.ofMillis(1100)).tableLock(true)
                .transformMapped(input -> { opened.incrementAndGet(); return new Expand(input); })
                .columns(Collections.singletonList(integer("dest").from("id")))
                .validation(BulkValidation.STRICT).keepNulls(false)
                .mapMapped(row -> { row[0]=(int)row[0]+100; return row; })
                .batchSize(5).commitEvery(3).onReport(reports::add)
                .transformMapped(input -> input).shutdownTimeout(Duration.ofSeconds(3));
        check(writer.options().getBatchSize()==5 && writer.options().getBulkCopyTimeout()==2);
        check(writer.options().isTableLock() && !writer.options().isKeepNulls());
        for (RowBindBulkCopy copy : Arrays.asList(writer,writer.async(2),writer.asyncBlocks(1,2,1024))) {
            check(collect(file,copy).equals(Arrays.asList(110,111,120,121,130,131)));
            ImportReport report = reports.get(reports.size()-1);
            check(report.sourceRows==3 && report.transformedRows==6 && report.committedRows==6);
        }
        check(opened.get()==3 && reports.size()==3);
        check(collect(file,base).equals(Arrays.asList(1,2,3)));
        RowBindBulkCopy raw = base.map(view -> new Object[]{(int)view.longValue(0)+1})
                .columns(integer("missing")).mapMapped(row -> new Object[]{(int)row[0]*2});
        check(collect(file,raw).equals(Arrays.asList(4,6,8)));
        RowBindBulkCopy fromRaw = base.transform(input -> new Iterator<Object[]>() {
            public boolean hasNext() { return input.hasNext(); }
            public Object[] next() { return new Object[]{(int)input.next().longValue(0)}; }
        }).transformMapped(Expand::new).async(1);
        check(collect(file,fromRaw).equals(Arrays.asList(1,2,2,3,3,4)));
        RowBindBulkCopy charset = base.varcharCharset(StandardCharsets.US_ASCII)
                .mapMapped(r -> new Object[]{"中"}).columns(varchar("id",4)).validation(BulkValidation.STRICT);
        try { collect(file,charset); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { check(expected.getMessage().contains("unencodable")); }
    }

    // Consume everything in the final filter. Exercise every public entry point with no live JDBC.
    private static void overloads(Path file, RowBindBulkCopy base) throws Exception {
        WriterChecks.Session session = new WriterChecks.Session();
        RowBind<RowView> reader = RowBind.raw(file);
        RowBind<WriterChecks.Item> dto = RowBind.read(file,WriterChecks.Item.class);
        RowBindBulkCopy.CursorFactory factory = () -> reader.reusingCursor(new ProjectedColumn("id",Integer.class));
        AtomicInteger scans = new AtomicInteger(), visits = new AtomicInteger(), reports = new AtomicInteger();
        RowBindBulkCopy copy = base.mapMapped(row -> {
            visits.incrementAndGet();
            row[0] = (int)row[0]+100;
            return row;
        }).transformMapped(input -> {
            scans.incrementAndGet();
            for (int i=1;i<=3;i++) check(input.next()[0].equals(100+i));
            check(!input.hasNext());
            return Collections.emptyIterator();
        }).onReport(r -> { check(r.failure==null && r.sourceRows==3); reports.incrementAndGet(); });
        check(copy.write(session.pool,file)==0);
        check(copy.write(session.connection,file)==0);
        check(copy.write(session.pool,reader)==0);
        check(copy.write(session.connection,reader)==0);
        check(copy.write(session.pool,dto,r -> new Object[]{r.id})==0);
        check(copy.write(session.connection,dto,r -> new Object[]{r.id})==0);
        check(copy.write(session.pool,factory)==0);
        check(copy.write(session.connection,factory)==0);
        check(copy.write(session.pool,factory.open())==0);
        check(copy.write(session.connection,factory.open())==0);
        check(copy.tryWrite(session.pool,file).failure==null);
        check(copy.tryWrite(session.pool,factory).failure==null);
        check(scans.get()==12 && visits.get()==36 && reports.get()==12 && session.calls.isEmpty());
        RowBindBulkCopy raw = base.map(row -> new Object[]{row.text(0)}).transformMapped(input -> {
            check(input.next()[0].equals("1"));
            return Collections.emptyIterator();
        });
        check(raw.tryWrite(session.pool,file).failure==null);
    }

    private static void incompatible(Path file, RowBindBulkCopy base) throws Exception {
        RowBindBulkCopy raw = base.map(row -> new Object[]{1});
        reject("first",() -> raw.map(row -> new Object[]{2}));
        reject("first",() -> raw.transform(input -> Collections.emptyIterator()));
        reject("first",() -> base.mapMapped(r -> r).map(row -> new Object[]{1}));
        reject("first",() -> base.transformMapped(i -> i).transform(i -> Collections.emptyIterator()));
        WriterChecks.Session owner = new WriterChecks.Session();
        RowBind<RowView> reader = RowBind.raw(file);
        RowBindBulkCopy.CursorFactory never = () -> { throw new AssertionError("Unexpected open"); };
        reject("Raw",() -> raw.write(owner.pool,never));
        reject("Raw",() -> raw.write(owner.connection,reader,r -> new Object[]{1}));
        check(raw.tryWrite(owner.pool,never).failure instanceof IllegalStateException);
        reject("Raw",() -> raw.write(owner.connection,reader.cursor().map(r -> new Object[]{1})));
        check(reader.report().reason==ReadReport.Reason.CLOSED);
        RowBindBulkCopy unfinished = RowBindBulkCopy.into("t").mapMapped(r -> r);
        reject("columns",() -> unfinished.write(owner.pool,reader.cursor().map(r -> new Object[]{1})));
        check(unfinished.tryWrite(owner.pool,file).failure instanceof IllegalStateException);
        check(reader.preview(1).size()==1 && owner.calls.isEmpty());
        CancellationToken token = new CancellationToken();
        RowBindBulkCopy cancelled = base.transform(input -> {
            input.next();
            token.cancel();
            input.next();
            throw new AssertionError("Raw filter missed cancellation");
        }).cancellation(token);
        check(cancelled.tryWrite(owner.pool,file).failure instanceof CancellationException);
    }

    private static void isolation(Path file, RowBindBulkCopy base) throws Exception {
        Object[] borrowed = {0,new byte[1]};
        RowBindBulkCopy writer = base.map(view -> {
            int n = (int)view.longValue(0);
            borrowed[0] = n;
            ((byte[])borrowed[1])[0] = (byte)n;
            return borrowed;
        }).transformMapped(input -> {
            Object[] a = input.next(), b = input.next();
            check(a != b && a[0].equals(1) && b[0].equals(2));
            check(((byte[])a[1])[0]==1 && ((byte[])b[1])[0]==2);
            return Arrays.asList(a,b).iterator();
        }).mapMapped(r -> new Object[]{r[0]});
        check(collect(file,writer).equals(Arrays.asList(1,2)));
        RowBindBulkCopy external = base.transformMapped(input -> {
            Object[] a = input.next(), b = input.next();
            check(a!=b && a[0].equals(1) && b[0].equals(2));
            return Collections.emptyIterator();
        });
        check(external.write(new WriterChecks.Session().pool,
                RowBind.raw(file).reusingCursor(new ProjectedColumn("id",Integer.class)))==0);
    }

    private static void concurrent(Path file, RowBindBulkCopy base) throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(4);
        CyclicBarrier start = new CyclicBarrier(4);
        try {
            RowBindBulkCopy shared = base.mapMapped(r -> { r[0]=(int)r[0]*10; return r; });
            List<Future<List<Integer>>> futures = new ArrayList<>();
            for (int i=0;i<4;i++) {
                final int offset = i;
                futures.add(workers.submit(() -> {
                    RowBindBulkCopy derived = shared.transformMapped(Expand::new)
                            .mapMapped(r -> { r[0]=(int)r[0]+offset; return r; });
                    start.await(5,TimeUnit.SECONDS);
                    List<Integer> result = new ArrayList<>();
                    WriterChecks.Session session = new WriterChecks.Session();
                    derived.execute(null,session.connection,derived.openFile(RowBind.raw(file)),(conn,data) -> {
                        while (data.next()) result.add((Integer)data.getRowData()[0]);
                    });
                    check(session.calls.isEmpty());
                    return result;
                }));
            }
            for (int i=0;i<4;i++) check(futures.get(i).get(10,TimeUnit.SECONDS)
                    .equals(Arrays.asList(10+i,11+i,20+i,21+i,30+i,31+i)));
            check(collect(file,shared).equals(Arrays.asList(10,20,30)));
            check(collect(file,base).equals(Arrays.asList(1,2,3)));
        } finally { workers.shutdownNow(); }
    }
}
