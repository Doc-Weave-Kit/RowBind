package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Date;
import java.sql.Timestamp;
import java.util.Arrays;
import javax.sql.DataSource;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

final class DirectChecks {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Direct check " + checks);
        checks++;
    }

    static void run(DataSource pool, Connection connection) throws Exception {
        Path file = Files.createTempFile("direct-", ".csv");
        try {
            BulkColumn id = bigint("recordId");
            BulkColumn[] columns = {id.from("Record ID"),nvarchar("owner",100).from("Owner"),
                    datetime2("dueDate",3).from("Due Date"),date("day"),bit("active"),decimal("amount",6,2),
                    varbinary("bytes",8),varchar("code",4,StandardCharsets.UTF_8),integer("counter"),
                    nvarcharMax("details")};
            BulkSchema schema = new BulkSchema(Arrays.asList(columns));
            RowBindBulkCopy copy = RowBindBulkCopy.into("dbo.ImportTemp").columns(columns);
            String header = "unused,code,Record ID,Owner,Due Date,day,active,amount,bytes,counter,details";
            Files.write(file,Arrays.asList(header),StandardCharsets.UTF_8);
            check(copy.write(pool,file) == 0);
            check(copy.write(connection,file) == 0);
            check(copy.write(pool,RowBind.raw(file).limit(0)) == 0);
            check(copy.write(connection,RowBind.raw(file)) == 0);
            Files.write(file,Arrays.asList(header,
                    "x,ABC,10,甲,2026-12-25T12:45:30.123,2026-12-25,true,12.34,AQI=,4,中文",
                    "x,,11,,,,,,,,","x,,12,乙,2026-12-26,,,,,,"),StandardCharsets.UTF_8);
            Object[] expected = {10L,"甲",Timestamp.valueOf("2026-12-25 12:45:30.123"),
                    Date.valueOf("2026-12-25"),true,new BigDecimal("12.34"),new byte[]{1,2},"ABC",4,"中文"};
            try (RowCursor<Object[]> rows = schema.project(RowBind.raw(file));
                 RowCursor<Object[]> independent = schema.project(RowBind.raw(file))) {
                Object[] separate = independent.next();
                Object[][] seen = new Object[3][];
                int[] n = {0};
                check(copy.validation(BulkValidation.STRICT).commitEvery(2).write(pool,rows,(conn,data) -> {
                    while (data.next()) {
                        Object[] row = data.getRowData();
                        check(row == data.getRowData() && row != separate);
                        if (n[0] == 0) check(Arrays.deepEquals(expected,row));
                        if (n[0] == 1) check(Arrays.equals(row,new Object[]{11L,null,null,null,null,null,null,null,null,null}));
                        if (n[0] == 2) check(Timestamp.valueOf("2026-12-26 00:00:00").equals(row[2]));
                        seen[n[0]++] = row;
                    }
                }) == 3);
                check(Arrays.deepEquals(expected,separate));
                check(seen[0] == seen[1] && seen[1] == seen[2]);
            }
            try {
                RowBindBulkCopy.into("dbo.t").columns(id).write(pool,file);
                throw new AssertionError();
            } catch (IllegalArgumentException expectedError) {
                check(expectedError.getMessage().contains("recordId"));
            }
            try { id.from(""); throw new AssertionError(); }
            catch (IllegalArgumentException e) { check(e.getMessage().contains("header")); }
            Files.write(file,Arrays.asList(header,"x,,bad"),StandardCharsets.UTF_8);
            try {
                copy.validation(BulkValidation.NONE).write(connection,file);
                throw new AssertionError();
            } catch (IllegalArgumentException e) {
                check(e.getMessage().contains("Row 2, column 3"));
            }
            System.out.println(checks + " direct import checks passed");
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
