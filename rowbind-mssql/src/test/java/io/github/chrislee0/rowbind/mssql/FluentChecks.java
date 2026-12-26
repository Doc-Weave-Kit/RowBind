package io.github.chrislee0.rowbind.mssql;
import io.github.chrislee0.rowbind.*;
import java.nio.file.*;
import java.util.*;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

final class FluentChecks {
    static void run(Path ids) throws Exception {
        ProjectedColumn id = new ProjectedColumn("id",Integer.class);
        List<Object[]> rows = RowBind.arrays(ids,id).preview(2);
        if (rows.size()!=2 || !rows.get(0)[0].equals(1) || rows.get(0)==rows.get(1)) throw new AssertionError();
        Path file = Files.createTempFile("aliases",".csv");
        try {
            Files.write(file,Arrays.asList("Other,Owner,day","x, abc ,31/01/2024","y, ,01/02/2024"));
            BulkSchema schema = new BulkSchema(Arrays.asList(
                nvarchar("user",2).from("missing","Owner","Other").convert(String::toUpperCase)
                    .trim().emptyAsNull().defaultValue("NA").required().truncate(),
                date("day").format("dd/MM/yyyy"), integer("batch").constant(7),
                nvarchar("code",8).computed(r -> r[0].toString()+r[2])));
            try (RowCursor<Object[]> c = schema.project(RowBind.raw(file))) {
                if (!Arrays.equals(c.next(),new Object[]{"AB",java.sql.Date.valueOf("2024-01-31"),7,"AB7"}))
                    throw new AssertionError();
                if (!c.next()[3].equals("NA7")) throw new AssertionError();
            }
            WriterChecks.Session session = new WriterChecks.Session();
            RowBindBulkCopy writer = RowBindBulkCopy.into("t").columns(integer("id"));
            if (writer.map(r -> new Object[]{1}).write(session.pool,RowBind.raw(file).limit(0))!=0 ||
                writer.transform(i -> Collections.<Object[]>emptyList().iterator()).write(session.pool,file)!=0)
                throw new AssertionError();
        } finally { Files.delete(file); }
        try (BulkInput input = RowBindBulkCopy.into("t").columns(integer("id")).asyncBlocks(1,3,400)
                .open(() -> RowBind.raw(ids).reusingCursor(id))) {
            for (int i=1;i<=5;i++) if (!input.next()[0].equals(i)) throw new AssertionError();
            if (input.hasNext()) throw new AssertionError();
        }
        try (BulkInput input = RowBindBulkCopy.into("t").columns(integer("id")).asyncBlocks(1,3,64)
                .open(() -> RowBind.raw(ids).reusingCursor(id))) {
            input.hasNext(); throw new AssertionError();
        } catch (IllegalArgumentException expected) { }
        List<ImportReport> events = new ArrayList<>();
        WriterChecks.Session pool = new WriterChecks.Session();
        RowBindBulkCopy.into("t").columns(integer("id")).asyncBlocks(2,3,2048).progress(2,events::add)
            .write(pool.pool,RowBind.raw(ids).reusingCursor(id).<Object[]>mapMulti((r,out) -> {
                out.accept(r); out.accept(r);
            }), (conn,data) -> { while (data.next()) data.getRowData(); });
        if (events.size()!=6 || events.get(0).physicalRow!=2 || events.get(0).splitOrdinal!=2
                || events.get(0).driverRows!=2 || events.get(5).committedRows!=10) throw new AssertionError();
        System.out.println("Fluent API checks passed");
    }
}
