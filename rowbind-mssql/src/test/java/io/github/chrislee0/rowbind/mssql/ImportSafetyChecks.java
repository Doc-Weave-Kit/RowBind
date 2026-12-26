package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.*;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

final class ImportSafetyChecks {
    private static final RowBindBulkCopy BASE = RowBindBulkCopy.into("stage");
    private static final RowBindBulkCopy IDS = BASE.columns(integer("id"));
    private static final RowBindBulkCopy.Sender DRAIN = (c,d) -> { while (d.next()) d.getRowData(); };
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    static void run() throws Exception {
        Path file = Files.createTempFile("rowbind-safety-",".csv");
        try {
            blanks(file);
            Files.write(file,Arrays.asList("id","1","2","3"));
            cancellation(file);
            snapshots(file);
            windows(file);
            blockBudget(file);
        } finally { Files.deleteIfExists(file); }
        System.out.println("Bulk cancellation, missing values, snapshots, commit boundary and payload checks passed");
    }

    private static void blanks(Path file) throws Exception {
        for (boolean numeric : new boolean[]{false,true}) {
            Files.write(file,Arrays.asList("x,y",numeric ? "42,a" : ",a",numeric ? ",b" : "ok,b"));
            BulkColumn x = numeric ? integer("x") : varchar("x",8);
            RowBindBulkCopy writer = BASE.columns(x.required(),varchar("y",8));
            for (int keep : new int[]{0,100}) {
                RowBind<RowView> reader = RowBind.raw(file).errorPolicy(RowBind.ErrorPolicy.COLLECT)
                        .errorLimits(keep,0);
                check(writer.execute(new WriterChecks.Session().pool,null,writer.openFile(reader),DRAIN)==1);
                ReadReport report = reader.report();
                check(report.errors==1 && report.samples.size()==(keep==0 ? 0 : 1));
                if (keep!=0) check(report.samples.get(0).raw==null);
            }
        }
    }

    private static void cancellation(Path file) throws Exception {
        CancellationException stop = new CancellationException("cancel");
        RowBindBulkCopy converted = BASE.columns(integer("id").convert(v -> {
            if ("2".equals(v)) throw stop;
            return v;
        }));
        RowBindBulkCopy computed = BASE.columns(integer("id"),integer("derived").computed(row -> {
            if (row[0].equals(2)) throw stop;
            return row[0];
        }));
        for (RowBind.ErrorPolicy policy : RowBind.ErrorPolicy.values()) {
            for (RowBindBulkCopy writer : Arrays.asList(converted,computed,converted.async(1),
                    computed.asyncBlocks(1,2,1024))) {
                RowBind<RowView> reader = RowBind.raw(file).errorPolicy(policy);
                WriterChecks.Session db = new WriterChecks.Session();
                try {
                    writer.execute(db.pool,null,writer.openFile(reader),DRAIN);
                    throw new AssertionError();
                } catch (CancellationException failure) { check(failure==stop); }
                check(!db.calls.contains("commit"));
                // Async failure can precede connection acquisition entirely.
                if (!db.calls.isEmpty()) {
                    check(db.calls.contains("close"));
                    if (db.calls.contains("setAutoCommit")) check(db.calls.contains("rollback"));
                }
                check(reader.report().errors==0 && reader.report().accepted==1);
            }
        }
    }

    private static void snapshots(Path file) throws Exception {
        byte[] bytes = {1};
        Timestamp time = Timestamp.valueOf("2026-01-01 12:34:56.1234567");
        Date day = Date.valueOf("2026-01-02");
        RowBindBulkCopy writer = BASE.columns(integer("id"),varbinaryMax("b").constant(bytes),
                datetime2("t",7).optional().defaultValue(time),date("d").constant(day));
        bytes[0]=9; time.setNanos(0); day.setTime(0);
        for (RowBindBulkCopy w : Arrays.asList(writer,writer.mapMapped(row -> row),writer.async(1))) {
            try (BulkInput input = w.openFile(RowBind.raw(file))) {
                while (input.hasNext()) {
                    Object[] row = input.next();
                    check(((byte[])row[1])[0]==1 && ((Timestamp)row[2]).getNanos()==123456700);
                    check(row[3].equals(Date.valueOf("2026-01-02")));
                }
            }
        }
    }

    private static void windows(Path file) throws Exception {
        // The third output needs the first commit. A block larger than the window must flush early.
        for (RowBindBulkCopy base : Arrays.asList(IDS,IDS.async(1),IDS.asyncBlocks(1,8,4096))) {
            CountDownLatch committed = new CountDownLatch(1);
            List<ImportReport> reports = new ArrayList<>();
            RowBindBulkCopy writer = base.commitEvery(2).progress(1000,r -> {
                reports.add(r);
                if (r.committedRows==2) committed.countDown();
            }).mapMapped(row -> {
                if (row[0].equals(3)) {
                    try { check(committed.await(5,TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                }
                return row;
            });
            WriterChecks.Session db = new WriterChecks.Session();
            check(writer.execute(db.pool,null,writer.openFile(RowBind.raw(file)),DRAIN)==3);
            check(reports.size()==2 && reports.get(0).physicalRow==3 && reports.get(1).physicalRow==4);
            check(db.calls.equals(Arrays.asList("setAutoCommit","commit","commit","close")));
        }
    }

    private static void blockBudget(Path file) throws Exception {
        RowBindBulkCopy small = IDS.asyncBlocks(1,2,160);
        for (RowBindBulkCopy w : Arrays.asList(small,small.onReport(r -> {}),small.progress(1,r -> {}),
                small.validation(BulkValidation.STRICT),small.printDetailedStatistics(s -> {}))) {
            check(w.execute(new WriterChecks.Session().pool,null,w.openFile(RowBind.raw(file)),DRAIN)==3);
        }
    }
}
