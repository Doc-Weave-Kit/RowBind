package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.CancellationException;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

final class MappedChecks {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    static void run() throws Exception {
        Path file = Files.createTempFile("mapped-", ".csv");
        try {
            Files.write(file,Arrays.asList("unused,Details,ID","x,\"a|/1\nb|/2\nd|/4\",1","y,,2","z,c|/3,3"));
            RowBindBulkCopy writer = RowBindBulkCopy.into("dbo.Stage").columns(integer("id"),
                    nvarcharMax("text").from("Details").defaultValue("missing"),
                    tinyint("kind").constant(0),integer("twice").computed(r -> (int)r[0]*2))
                    .validation(BulkValidation.STRICT);
            for (RowBindBulkCopy copy : Arrays.asList(writer,writer.async(1),writer.asyncBlocks(1,2,2048))) {
                oneToOne(file,copy);
                failure(file,copy);
            }
            split(file);
            retained(file);
            System.out.println("Mapped transformation checks passed");
        } finally { Files.delete(file); }
    }

    private static void oneToOne(Path file, RowBindBulkCopy copy) throws Exception {
        RowBind<RowView> reader = RowBind.raw(file).limit(2);
        List<Object[]> outputs = new ArrayList<>();
        RowBindBulkCopy.Source source = copy.mapMapped(row -> {
            check(row[2].equals((short)0));
            row[0] = (int)row[0]+10;
            return row;
        });
        WriterChecks.Session owner = new WriterChecks.Session();
        check(copy.execute(null,owner.connection,copy.open(source.factory(reader)),(c,data) -> {
            while (data.next()) outputs.add(data.getRowData());
        })==2);
        check(owner.calls.isEmpty());
        check(Arrays.equals(outputs.get(0),new Object[]{11,"a|/1\nb|/2\nd|/4",(short)0,2}));
        check(Arrays.equals(outputs.get(1),new Object[]{12,"missing",(short)0,4}));
        RowBindBulkCopy.Source empty = copy.transformMapped(input -> {
            while (input.hasNext()) input.next();
            return Collections.emptyIterator();
        });
        check(empty.write(owner.pool,file)==0 && empty.write(owner.connection,reader)==0);
        check(empty.write(owner.connection,file)==0 && empty.write(owner.pool,reader)==0);
        check(owner.calls.isEmpty());
    }

    private static void split(Path file) throws Exception {
        BulkColumn[] columns = new BulkColumn[40];
        columns[0] = integer("id");
        for (int i=1;i<38;i++) columns[i] = integer("c"+i).constant(i);
        columns[38] = nvarcharMax("Details");
        columns[39] = nvarcharMax("Path").constant(null);
        RowBindBulkCopy base = RowBindBulkCopy.into("t").columns(columns)
                .validation(BulkValidation.STRICT).commitEvery(2);
        Thread caller = Thread.currentThread();
        for (boolean async : new boolean[]{false,true}) {
            ImportReport[] report = {null};
            RowBindBulkCopy copy = (async ? base.async(1) : base).onReport(r -> report[0]=r);
            int[] factories = {0};
            RowBindBulkCopy.Source source = copy.transformMapped(input -> {
                check((Thread.currentThread()!=caller)==async);
                factories[0]++;
                return new DetailsSplitIterator(input);
            });
            RowBind<RowView> reader = RowBind.raw(file);
            for (int scan=1;scan<=2;scan++) {
                List<Object[]> outputs = new ArrayList<>();
                WriterChecks.Session owner = new WriterChecks.Session();
                check(copy.execute(owner.pool,null,copy.open(source.factory(reader)),(c,data) -> {
                    check(Thread.currentThread()==caller);
                    while (data.next()) outputs.add(data.getRowData());
                })==4);
                check(owner.calls.equals(Arrays.asList("setAutoCommit","commit","commit","close")));
                check(factories[0]==scan && report[0].producerTerminated);
                check(report[0].sourceRows==3 && report[0].transformedRows==4 &&
                        report[0].driverRows==4 && report[0].committedRows==4);
                check(outputs.get(0)!=outputs.get(1));
                for (int i=0;i<4;i++) {
                    Object[] row = outputs.get(i);
                    check(row[0].equals(i==3 ? 3 : 1) && row[37].equals(37));
                    check(row[38].equals("abdc".substring(i,i+1)) && row[39].equals("/"+"1243".charAt(i)));
                }
            }
        }
    }

    private static void retained(Path file) throws Exception {
        byte[] bytes = {1};
        Date day = Date.valueOf("2026-01-01");
        Timestamp stamp = Timestamp.valueOf("2026-01-01 01:02:03.1234567");
        RowBindBulkCopy copy = RowBindBulkCopy.into("t").columns(integer("id"),
                varbinaryMax("bin").constant(bytes),date("day").constant(day),
                datetime2("stamp",7).computed(r -> { stamp.setNanos((int)r[0]*100); return stamp; }),
                nvarcharMax("Details"));
        RowBindBulkCopy.Source source = copy.transformMapped(input -> {
            check(input.hasNext() && input.hasNext());
            Object[] first = input.next();
            check(input.hasNext() && input.hasNext());
            Object[] second = input.next();
            check(first!=second && first[0].equals(1) && second[0].equals(2) && second[4]==null);
            check(((Timestamp)first[3]).getNanos()==100 && ((Timestamp)second[3]).getNanos()==200);
            ((byte[])first[1])[0] = 9;
            ((Date)first[2]).setTime(0);
            check(((byte[])second[1])[0]==1 && bytes[0]==1 && day.equals(second[2]) && day.getTime()!=0);
            return Arrays.asList(first,second).iterator();
        });
        try (RowCursor<Object[]> cursor = source.factory(RowBind.raw(file)).open()) {
            check(cursor.hasNext() && cursor.hasNext() && cursor.next()[0].equals(1));
            check(cursor.next()[0].equals(2) && !cursor.hasNext());
        }
        Object[] original = new Object[40];
        original[38] = "a|1\nb|2";
        DetailsSplitIterator split = new DetailsSplitIterator(Collections.singletonList(original).iterator());
        check(split.hasNext() && split.hasNext() && split.next()!=original);
        check(split.next()==original && !split.hasNext());
    }

    private static void failure(Path file, RowBindBulkCopy copy) throws Exception {
        RowBind<RowView> reader = RowBind.raw(file);
        WriterChecks.Session owner = new WriterChecks.Session();
        try {
            copy.execute(owner.pool,null,copy.open(copy.mapMapped(row -> {
                row[0] = "bad"; return row;
            }).factory(reader)),(c,data) -> data.next());
            throw new AssertionError();
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("Integer"));
            check(owner.calls.equals(Arrays.asList("setAutoCommit","rollback","close")));
        }
        RuntimeException problem = new IllegalStateException("factory");
        try {
            copy.transformMapped(it -> { throw problem; }).write(owner.pool,reader);
            throw new AssertionError();
        } catch (IllegalStateException e) { check(e==problem); }
        CancellationToken token = new CancellationToken();
        try {
            copy.cancellation(token).transformMapped(input -> {
                input.next();
                token.cancel();
                input.next();
                throw new AssertionError();
            }).write(owner.pool,reader);
            throw new AssertionError();
        } catch (CancellationException expected) { check(token.isCancelled()); }
        check(reader.preview(1).size()==1);
    }
}
