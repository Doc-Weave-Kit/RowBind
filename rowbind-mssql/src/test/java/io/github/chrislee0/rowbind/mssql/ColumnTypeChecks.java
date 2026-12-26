package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowCursor;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.sql.Types;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;
import static java.nio.charset.StandardCharsets.*;

final class ColumnTypeChecks {
    private static int checks;
    private static final BulkValidation STRICT = BulkValidation.STRICT;
    private static final Charset GBK = Charset.forName("GBK");

    private static void check(boolean value) {
        if (!value) throw new AssertionError("Column type check " + checks);
        checks++;
    }

    interface Action { void run() throws Exception; }

    private static void reject(String message, Action action) throws Exception {
        try { action.run(); throw new AssertionError("Expected " + message); }
        catch (IllegalArgumentException e) { check(e.getMessage().contains(message)); }
    }

    private static void rejectNull(Action action) throws Exception {
        try { action.run(); throw new AssertionError("Null charset accepted"); }
        catch (NullPointerException expected) { checks++; }
    }

    private static boolean accepts(BulkColumn column, Object value) {
        return new IteratorBulkData(Collections.singletonList(new Object[]{value}).iterator(),
                Collections.singletonList(column),STRICT).next();
    }

    static void run() throws Exception {
        arrays();
        Path file = Files.createTempFile("bulk-types-", ".csv");
        try {
            projections(file);
            charsets(file);
        } finally { Files.delete(file); }
        excel();
        System.out.println(checks + " column type checks passed");
    }

    private static void arrays() throws Exception {
        List<BulkColumn> columns = Arrays.asList(tinyint("t"),smallint("s"),bit("b"),varcharMax("v"),
                varbinaryMax("p"),datetime("d"));
        String large = new String(new char[8191]).replace('\0','a') + "🌟中文";
        Timestamp fraction = Timestamp.valueOf("2026-01-01 12:00:00.123456789");
        Object[] row = {(short)255,Short.MIN_VALUE,true,large,new byte[16000],fraction};
        IteratorBulkData data = new IteratorBulkData(Arrays.asList(row,new Object[6],row).iterator(),columns,STRICT);
        int[] types = {Types.TINYINT,Types.SMALLINT,Types.BIT,Types.VARCHAR,Types.VARBINARY,Types.TIMESTAMP};
        int[] precision = {3,5,1,Integer.MAX_VALUE,Integer.MAX_VALUE,29};
        for (int i=0;i<types.length;i++) {
            check(data.getColumnType(i+1)==types[i] && data.getPrecision(i+1)==precision[i]);
            check(data.getScale(i+1)==(i==5 ? 3 : 0));
        }
        check(data.next() && data.getRowData()==row && fraction.getNanos()==123456789);
        check(data.next() && data.next() && !data.next());
        reject("tinyint",() -> accepts(tinyint("t"),(short)-1));
        reject("tinyint",() -> accepts(tinyint("t"),(short)256));
        reject("Short",() -> accepts(tinyint("t"),(byte)-1));
        reject("Short",() -> accepts(smallint("s"),32768));
        reject("Boolean",() -> accepts(bit("b"),1));
        reject("byte[]",() -> accepts(varbinaryMax("p"),"AQI="));
        reject("unencodable",() -> accepts(varcharMax("v",US_ASCII),large));
        reject("unencodable",() -> accepts(varcharMax("v"),large+"\uD800"));
        check(accepts(varchar("v",3),"中") && accepts(varchar("v",8000),large.substring(0,8000)));
        reject("bytes",() -> accepts(varchar("v",2),"中"));
        reject("bytes",() -> accepts(varchar("v",8000),large));
        check(accepts(varbinary("p",8000),new byte[8000]));
        reject("bytes",() -> accepts(varbinary("p",8000),new byte[8001]));
        reject("length",() -> varchar("v",8001));
        reject("length",() -> varbinary("v",0));
        rejectNull(() -> varchar("v",1,null));
        rejectNull(() -> varcharMax("v",null));
        check(new IteratorBulkData(Collections.singletonList(new Object[]{"中"}).iterator(),
                Collections.singletonList(varchar("v",2)),STRICT,GBK).next());
        reject("unencodable",() -> new IteratorBulkData(Collections.singletonList(new Object[]{"中"}).iterator(),
                Collections.singletonList(varcharMax("v")),1,STRICT,US_ASCII).next());

        BulkColumn d = datetime("stamp").from("Date").required();
        check(accepts(d,Timestamp.valueOf("1753-01-01 00:00:00")));
        for (String end : new String[]{"997","998","998333333"})
            check(accepts(d,Timestamp.valueOf("9999-12-31 23:59:59."+end)));
        for (String invalid : new String[]{"1752-12-31 23:59:59","9999-12-31 23:59:59.998333334",
                "9999-12-31 23:59:59.999"})
            reject("datetime",() -> accepts(d,Timestamp.valueOf(invalid)));
        reject("scale",() -> accepts(datetime2("d",3),fraction));
        for (BulkValidation mode : Arrays.asList(BulkValidation.BASIC,BulkValidation.NONE))
            check(new IteratorBulkData(Collections.singletonList(new Object[]{-1,65536,2,"中","bad",fraction})
                    .iterator(),columns,mode,US_ASCII).next());
    }

    private static void projections(Path file) throws Exception {
        List<BulkColumn> columns = Arrays.asList(tinyint("t"),smallint("s"),bit("b"),varcharMax("v"),
                varbinaryMax("p"),datetime("d").format("dd/MM/yyyy HH:mm:ss.SSS"));
        BulkSchema schema = new BulkSchema(columns);
        RowBindBulkCopy writer = RowBindBulkCopy.into("dbo.Stage").columns(columns).validation(STRICT);
        byte[] bytes = new byte[9001];
        Arrays.fill(bytes,(byte)0xff);
        String text = new String(new char[20000]).replace('\0','中');
        Files.write(file,Arrays.asList("id,t,s,b,v,p,d","1,255,-32768,1,"+text+","+
                Base64.getEncoder().encodeToString(bytes)+",31/12/2026 10:20:30.005",
                "2,0,32767,0,a,AQI=,","3,,,,,,"));
        Object[][] expected = {{(short)255,Short.MIN_VALUE,true,text,bytes,Timestamp.valueOf("2026-12-31 10:20:30.005")},
                {(short)0,Short.MAX_VALUE,false,"a",new byte[]{1,2},null},new Object[6]};
        for (RowBindBulkCopy copy : Arrays.asList(writer,writer.async(1))) {
            int[] n = {0};
            check(copy.execute(new WriterChecks.Session().pool,null,copy.open(() -> schema.project(RowBind.raw(file))),
                    (conn,data) -> {
                        while (data.next()) check(Arrays.deepEquals(data.getRowData(),expected[n[0]++]));
                    })==3);
        }
        for (String bad : new String[]{"-1","256","65536","1.5",",32768",",-32769",",1.5",",,2",",,,,***"}) {
            Files.write(file,Arrays.asList("t,s,b,v,p,d",bad));
            reject("Row 2",() -> writer.validation(BulkValidation.NONE).write(new WriterChecks.Session().pool,file));
        }
        configuredNumbers(file);
        Files.write(file,Arrays.asList("t,s,b,v,p,d","1,1,true,x,,01/01/1752 00:00:00.000"));
        reject("datetime",() -> writer.write(new WriterChecks.Session().pool,schema.project(RowBind.raw(file)),
                (conn,data) -> data.next()));
    }

    private static void configuredNumbers(Path file) throws Exception {
        Files.write(file,Arrays.asList("id,x","1,"));
        for (Object[] test : new Object[][]{
                {tinyint("x"),0,(short)0}, {tinyint("x"),255L,(short)255},
                {smallint("x"),-32768,Short.MIN_VALUE}, {smallint("x"),32767d,Short.MAX_VALUE},
                {integer("x"),new BigDecimal("12.00"),12}, {bigint("x"),100,100L},
                {bigint("x"),BigInteger.valueOf(Long.MAX_VALUE),Long.MAX_VALUE},
                {bigint("x"),Math.nextDown(0x1p63),Long.MAX_VALUE-1023},
                {bit("x"),0,false}, {bit("x"),BigDecimal.ONE,true}, {bit("x"),null,null},
                {decimal("x",20,0),Long.MAX_VALUE,BigDecimal.valueOf(Long.MAX_VALUE)},
                {decimal("x",5,2),1.25,new BigDecimal("1.25")}}) {
            BulkColumn column = (BulkColumn)test[0];
            for (BulkColumn rule : Arrays.asList(column.constant(test[1]),column.defaultValue(test[1]))) {
                BulkSchema schema = new BulkSchema(Arrays.asList(integer("id"),rule));
                try (RowCursor<Object[]> c = schema.project(RowBind.raw(file))) {
                    check(java.util.Objects.equals(test[2],c.next()[1]));
                }
            }
        }
        for (Object[] test : new Object[][]{
                {tinyint("x"),(short)256}, {tinyint("x"),-1}, {tinyint("x"),1.1},
                {smallint("x"),32768}, {smallint("x"),-32769}, {integer("x"),Long.MAX_VALUE},
                {bigint("x"),BigInteger.ONE.shiftLeft(63)}, {bigint("x"),new BigDecimal("1.0000000000000001")},
                {bit("x"),2}, {bit("x"),-1}, {bit("x"),0.5}, {bit("x"),Double.NaN},
                {decimal("x",5,2),Float.POSITIVE_INFINITY}, {smallint("x"),"1"}}) {
            BulkColumn column = (BulkColumn)test[0];
            String message = "Column x ("+java.sql.JDBCType.valueOf(column.type)+")";
            reject(message,() -> column.constant(test[1]));
            reject(message,() -> column.defaultValue(test[1]));
        }
    }

    private static void charsets(Path file) throws Exception {
        Files.write(file,Arrays.asList("alias,v,utf,maxUtf,n"," 中 ,中文,🌟,🌟,🌟"),UTF_8);
        List<BulkColumn> columns = Arrays.asList(varchar("code",2).from("alias").trim().required(),
                varcharMax("v"),varchar("utf",4,UTF_8),varcharMax("maxUtf",UTF_8),nvarchar("n",2));
        BulkSchema schema = new BulkSchema(columns);
        RowBindBulkCopy base = RowBindBulkCopy.into("dbo.Stage").columns(columns).validation(STRICT);
        RowBindBulkCopy gbk = base.varcharCharset(US_ASCII).varcharCharset(GBK).commitEvery(1);
        rejectNull(() -> base.varcharCharset(null));
        Object[] expected = {"中","中文","🌟","🌟","🌟"};
        RowBindBulkCopy.Sender sender = (conn,data) -> {
            while (data.next()) check(Arrays.equals(expected,data.getRowData()));
        };
        for (RowBindBulkCopy copy : Arrays.asList(gbk,gbk.async(1),gbk.asyncBlocks(2,3,2048))) {
            check(copy.write(new WriterChecks.Session().pool,schema.project(RowBind.raw(file)),sender)==1);
            check(copy.write(new WriterChecks.Session().pool,RowBind.raw(file).cursor().map(r -> expected.clone()),sender)==1);
        }
        reject("too many bytes",() -> base.write(new WriterChecks.Session().pool,schema.project(RowBind.raw(file)),sender));
        reject("unencodable",() -> gbk.varcharCharset(US_ASCII).async(1).write(new WriterChecks.Session().pool,
                RowBind.raw(file).cursor().map(r -> expected.clone()),sender));
        check(gbk.write(new WriterChecks.Session().pool,schema.project(RowBind.raw(file)),sender)==1);
    }

    private static void excel() throws Exception {
        Path file = Files.createTempFile("bulk-types-", ".xlsx");
        try {
            String ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
            String rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
                zip.putNextEntry(new ZipEntry("_rels/.rels"));
                zip.write(("<Relationships xmlns='http://schemas.openxmlformats.org/package/2006/relationships'>"+
                        "<Relationship Id='book' Type='"+rel+"/officeDocument' Target='xl/workbook.xml'/></Relationships>").getBytes(UTF_8));
                zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
                zip.write(("<workbook xmlns='"+ns+"' xmlns:r='"+rel+"'><sheets><sheet name='A' sheetId='1' "+
                        "r:id='s'/></sheets></workbook>").getBytes(UTF_8));
                zip.putNextEntry(new ZipEntry("xl/_rels/workbook.xml.rels"));
                zip.write(("<Relationships xmlns='http://schemas.openxmlformats.org/package/2006/relationships'>"+
                        "<Relationship Id='s' Type='"+rel+"/worksheet' Target='worksheets/a.xml'/></Relationships>").getBytes(UTF_8));
                zip.putNextEntry(new ZipEntry("xl/worksheets/a.xml"));
                zip.write(("<worksheet xmlns='"+ns+"'><sheetData><row><c t='inlineStr'><is><t>t</t></is></c>"+
                        "<c t='inlineStr'><is><t>d</t></is></c></row><row><c><v>255</v></c><c><v>61.5</v></c></row>"+
                        "<row><c><v>256</v></c></row></sheetData></worksheet>").getBytes(UTF_8));
            }
            BulkSchema schema = new BulkSchema(Arrays.asList(tinyint("t"),datetime("d")));
            try (RowCursor<Object[]> rows = schema.project(RowBind.raw(file))) {
                check(Arrays.equals(rows.next(),new Object[]{(short)255,Timestamp.valueOf("1900-03-01 12:00:00")}));
                reject("Row 3",rows::next);
            }
        } finally { Files.delete(file); }
    }
}
