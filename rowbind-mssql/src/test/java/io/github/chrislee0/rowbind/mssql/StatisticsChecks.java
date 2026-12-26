package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.io.IOException;
import java.nio.file.*;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

final class StatisticsChecks {
    private static final RowBindBulkCopy BASE = RowBindBulkCopy.into("sensitive_table").columns(integer("id"));
    private static final RowBindBulkCopy.Sender COUNT = (c,d) -> { while (d.next()) d.getRowData(); };

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    private static void contains(List<String> lines, String fragment) {
        if (lines.stream().noneMatch(s -> s.contains(fragment))) throw new AssertionError(fragment+" in "+lines);
    }

    private static long drain(RowBindBulkCopy copy, Path file) throws Exception {
        return copy.execute(new WriterChecks.Session().pool,null,copy.openFile(RowBind.raw(file)),COUNT);
    }

    static void run() throws Exception {
        Path file = Files.createTempFile("sensitive_file", ".csv");
        try {
            Files.write(file,Arrays.asList("id","1","2","3","4","5"));
            simple(file);
            failures(file);
            List<String> records = new ArrayList<>();
            records.add("id");
            for (int n=0;n<2048;n++) records.add(Integer.toString(n));
            Files.write(file,records);
            detailed(file);
            concurrent(file);
            queues();
            List<String> raw = new ArrayList<>();
            check(drain(BASE.map(view -> new Object[]{Integer.parseInt(view.text(0))})
                    .printDetailedStatistics(raw::add),file)==2048);
            contains(raw,"pullSamples=32");
            contains(raw,"recordSamples=32");
            Files.write(file,Collections.singletonList("id"));
            List<String> lines = new ArrayList<>();
            check(BASE.printDetailedStatistics(lines::add).write(new WriterChecks.Session().pool,file)==0);
            contains(lines,"report=final status=success outcome=LOCAL sourceRows=0");
            contains(lines,"assessment=insufficient_evidence");
            Files.write(file,Arrays.asList("id","1","sensitive_cell"));
            lines.clear();
            try { drain(BASE.printDetailedStatistics(lines::add),file); throw new AssertionError(); }
            catch (IllegalArgumentException expected) {
                contains(lines,"status=failed");
                contains(lines,"readErrors=1");
                contains(lines,"assessment=insufficient_evidence");
                check(!lines.toString().contains("sensitive"));
            }
        } finally { Files.delete(file); }
        System.out.println("Statistics, isolated printers, concurrent imports and assessment checks passed");
    }

    private static void simple(Path file) throws Exception {
        List<String> lines = new ArrayList<>();
        try { BASE.printSimpleStatistics(0,lines::add); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { }
        try { BASE.printDetailedStatistics(-1,lines::add); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { }
        AtomicInteger progress = new AtomicInteger(), reports = new AtomicInteger();
        RowBindBulkCopy writer = BASE.printSimpleStatistics(2,lines::add).commitEvery(2)
                .progress(2,r -> progress.incrementAndGet()).onReport(r -> reports.incrementAndGet());
        try (BulkInput off = BASE.openFile(RowBind.raw(file));
             BulkInput simple = writer.openFile(RowBind.raw(file))) {
            check(off.getClass() == BulkInput.class && off.stats == null && off.metrics == null);
            check(simple.getClass() == BulkInput.Reporting.class && simple.metrics == null);
        }
        check(drain(BASE,file)==5 && lines.isEmpty());
        check(drain(writer,file)==5 && progress.get()==5 && reports.get()==1);
        check(lines.size()==3);
        contains(lines,"sourceRows=2 outputRows=2 driverRows=2 committedRows=0");
        contains(lines,"driverRows=4 committedRows=2");
        contains(lines,"driverRows=5 committedRows=5");
        check(lines.get(2).contains("report=final"));
        lines.clear();
        RowBindBulkCopy caller = BASE.printSimpleStatistics(lines::add);
        check(caller.execute(null,new WriterChecks.Session().connection,caller.openFile(RowBind.raw(file)),COUNT)==5);
        check(lines.size()==1);
        contains(lines,"outcome=CALLER_MANAGED");
        contains(lines,"driverRows=5 committedRows=0");
        lines.clear();
        RowBindBulkCopy split = BASE.transformMapped(it -> new Iterator<Object[]>() {
            Object[] again;
            public boolean hasNext() { return again != null || it.hasNext(); }
            public Object[] next() {
                if (again == null) { again = it.next(); return again.clone(); }
                Object[] row = again;
                again = null;
                return row;
            }
        }).printDetailedStatistics(5,lines::add);
        check(drain(split,file)==10);
        contains(lines,"sourceRows=3 outputRows=5 driverRows=5");
        contains(lines,"expansion=2.000");
        check(lines.stream().filter(s -> s.contains("report=periodic")).count()==2);
        check(lines.stream().filter(s -> s.contains("report=final")).count()==1);
    }

    private static void failures(Path file) throws Exception {
        List<String> lines = new ArrayList<>();
        WriterChecks.Session owner = new WriterChecks.Session();
        RowBindBulkCopy writer = BASE.printDetailedStatistics(lines::add).commitEvery(2);
        SQLException failure = new SQLException("sensitive_exception");
        try {
            writer.execute(owner.pool,null,writer.openFile(RowBind.raw(file)),(c,d) -> {
                if (owner.calls.contains("commit")) throw failure;
                COUNT.send(c,d);
            });
            throw new AssertionError();
        } catch (SQLException e) { check(e == failure); }
        contains(lines,"status=failed outcome=LOCAL");
        contains(lines,"driverRows=2 committedRows=2");
        contains(lines,"rollbackMs=");
        check(!lines.toString().contains("sensitive"));
        lines.clear();
        owner.failRollback = true;
        try {
            writer.execute(owner.pool,null,writer.openFile(RowBind.raw(file)),(c,d) -> { throw failure; });
            throw new AssertionError();
        } catch (SQLException e) { check(e == failure); }
        contains(lines,"outcome=UNKNOWN");
        lines.clear();
        CancellationToken token = new CancellationToken();
        token.cancel();
        try { drain(writer.async(1).cancellation(token),file); throw new AssertionError(); }
        catch (CancellationException expected) { contains(lines,"status=cancelled"); }
        lines.clear();
        try { writer.write(owner.pool,file.resolveSibling("nonexistent-"+file.getFileName())); throw new AssertionError(); }
        catch (IOException expected) { contains(lines,"status=failed outcome=NOT_STARTED"); }
        lines.clear();
        try { writer.write(owner.pool,() -> { throw new IOException(); }); throw new AssertionError(); }
        catch (IOException expected) { check(lines.stream().filter(s -> s.contains("report=final")).count()==1); }
        WriterChecks.Session clean = new WriterChecks.Session();
        AtomicInteger calls = new AtomicInteger();
        RowBindBulkCopy broken = BASE.printSimpleStatistics(5,line -> {
            calls.incrementAndGet();
            if (line.contains("report=final") && clean.calls.contains("close")) calls.incrementAndGet();
            throw new IllegalStateException();
        });
        check(broken.execute(clean.pool,null,broken.openFile(RowBind.raw(file)),COUNT)==5);
        check(calls.get()==3 && !clean.calls.contains("rollback"));
        try {
            broken.execute(clean.pool,null,broken.openFile(RowBind.raw(file)),(c,d) -> { throw failure; });
            throw new AssertionError();
        } catch (SQLException e) { check(e == failure); }
    }

    private static void detailed(Path file) throws Exception {
        for (RowBindBulkCopy config : Arrays.asList(BASE,BASE.async(3),BASE.asyncBlocks(2,8,4096))) {
            List<String> lines = new ArrayList<>();
            RowBindBulkCopy writer = config.mapMapped(row -> row).printDetailedStatistics(lines::add)
                    .validation(BulkValidation.STRICT).timeoutSeconds(27).batchSize(1024);
            BulkInput rows = writer.openFile(RowBind.raw(file));
            check(rows.getClass() == BulkInput.Detailed.class);
            check(writer.execute(new WriterChecks.Session().pool,null,rows,COUNT)==2048);
            contains(lines,"report=final status=success");
            contains(lines,"batchRows=1024 timeoutSeconds=27");
            contains(lines,"recordSamples=32");
            contains(lines,"pullSamples=32");
            contains(lines,"validationSamples=32");
            contains(lines,"sourceRows=2048 outputRows=2048 driverRows=2048 committedRows=2048");
            check(lines.stream().noneMatch(s -> s.contains("periodic") || s.contains("\n") || s.contains("sensitive")));
            ImportMetrics m = rows.metrics;
            if (config == BASE) {
                contains(lines,"async=off");
                check(m.depthSamples == 0);
                conclusions(m);
            } else {
                boolean blocks = config != BASE && lines.toString().contains("async=blocks");
                contains(lines,blocks ? "capacity=2 queueUnit=blocks" : "capacity=3 queueUnit=rows");
                contains(lines,"snapshotSamples=32");
                check(m.offers >= (blocks ? 256 : 2048) && m.depthSamples > 0 && m.peak <= (blocks ? 2 : 3));
                check(m.full >= 0 && m.empty >= 0 && m.handoff.count > 0);
            }
        }
        for (BulkValidation v : BulkValidation.values()) {
            List<String> lines = new ArrayList<>();
            check(drain(BASE.validation(v).printDetailedStatistics(lines::add),file)==2048);
            contains(lines,"validationSamples="+(v == BulkValidation.NONE ? 0 : 32));
        }
    }

    private static void conclusions(ImportMetrics m) {
        long second = 1_000_000_000L;
        m.commit = second;
        check(m.assessment(10,second,1,true).startsWith("insufficient"));
        check(m.assessment(2048,second,1,false).startsWith("insufficient"));
        check(m.assessment(2048,second,1,true).startsWith("commit_dominated"));
        m.commit = 0;
        m.jdbc = second;
        m.depthSamples = m.polls = 100;
        m.depthSum = 90;
        m.full = second/3;
        m.fullEvents = 10;
        check(m.assessment(2048,second,1,true).startsWith("consumer_jdbc_side"));
        m.emptyEvents = 10;
        m.empty = second/3;
        check(m.assessment(2048,second,1,true).startsWith("queue_backpressure"));
        m.full = m.depthSum = 0;
        check(m.assessment(2048,second,1,true).startsWith("source_transform"));
        m.empty = 0;
        check(m.assessment(2048,second,1,true).startsWith("mixed"));
    }

    private static void queues() throws Exception {
        ImportMetrics m = new ImportMetrics();
        ArrayBlockingQueue<Object> queue = new ArrayBlockingQueue<>(1);
        queue.add("busy");
        check(!m.offer(queue,"pending") && !m.offer(queue,"pending"));
        check(m.full > 0 && m.fullEvents == 1 && m.peak == 1);
        check("busy".equals(m.poll(queue)));
        check(m.poll(queue) == null && m.poll(queue) == null);
        check(m.empty > 0 && m.emptyEvents == 1);
        check(m.offer(queue,"next") && "next".equals(m.poll(queue)));
    }

    private static void concurrent(Path file) throws Exception {
        Set<String> tasks = ConcurrentHashMap.newKeySet();
        ConcurrentLinkedQueue<String> lines = new ConcurrentLinkedQueue<>();
        RowBindBulkCopy shared = BASE.asyncBlocks(2,16,4096).printDetailedStatistics(1024,lines::add);
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            List<Future<Long>> futures = new ArrayList<>();
            for (int i=0;i<4;i++) futures.add(workers.submit(() -> shared.execute(null,
                    new WriterChecks.Session().connection,shared.openFile(RowBind.raw(file)),COUNT)));
            for (Future<Long> f : futures) check(f.get(10,TimeUnit.SECONDS)==2048);
        } finally { workers.shutdownNow(); }
        for (String line : lines) {
            check(line.startsWith("rowbind task="));
            tasks.add(line.split(" ")[1]);
        }
        check(tasks.size()==4);
        check(lines.stream().filter(s -> s.contains("report=final status=success")).count()==4);
        check(lines.stream().filter(s -> s.contains("report=periodic")).count()==8);
    }
}
