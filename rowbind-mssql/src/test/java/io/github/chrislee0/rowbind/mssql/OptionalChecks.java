package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.*;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

final class OptionalChecks {
    static void run() throws Exception {
        for (String ext : Arrays.asList(".csv",".xlsx",".xlsb")) {
            Path file = Files.createTempFile("optional-",ext);
            try {
                fixture(file,ext,"id,code,other","1,7,bad");
                BulkColumn id = integer("id");
                BulkColumn absent = varchar("missing",32).convert(s -> { throw new AssertionError(); });
                BulkColumn fallback = absent.optional().defaultValue("Unknown").required();
                BulkColumn code = integer("type").optional().from("missing","CODE","other");
                RowBindBulkCopy base = RowBindBulkCopy.into("t");
                RowBindBulkCopy copy = base.columns(id,code,integer("k").optional().constant(null),
                        varchar("derived",32).computed(row -> row[4]),fallback,integer("x").optional());
                for (RowBindBulkCopy writer : Arrays.asList(copy,copy.mapMapped(row -> row))) {
                    try (RowCursor<Object[]> rows = writer.fileCursor(RowBind.raw(file))) {
                        if (!Arrays.equals(rows.next(),new Object[]{1,7,null,"Unknown","Unknown",null}))
                            throw new AssertionError(ext);
                    }
                }
                reject(file,base.columns(id,absent),"No header");
                reject(file,base.columns(id,absent.optional().required()),"field missing");
                reject(file,base.columns(id,integer("other").optional().defaultValue(0)),"field other");
                reject(file,base.columns(fallback,integer("k").constant(1)),"No matching");
                try (RowCursor<Object[]> rows = base.columns(integer("k").constant(1)).fileCursor(RowBind.raw(file))) {
                    if (!rows.next()[0].equals(1)) throw new AssertionError();
                }
                fixture(file,ext,"id,code,CODE","1,7,8");
                reject(file,base.columns(id,code),"Ambiguous header");
            } finally { Files.delete(file); }
        }
        System.out.println("Optional header checks passed (CSV/XLSX/XLSB)");
    }

    private static void reject(Path file, RowBindBulkCopy writer, String part) throws IOException {
        try (RowCursor<Object[]> rows = writer.fileCursor(RowBind.raw(file))) {
            rows.next();
            throw new AssertionError(part);
        } catch (IllegalArgumentException e) {
            if (!e.getMessage().contains(part)) throw e;
        }
    }

    private static void fixture(Path file, String ext, String... rows) throws IOException {
        if (ext.equals(".csv")) { Files.write(file,Arrays.asList(rows)); return; }
        boolean binary = ext.equals(".xlsb");
        String suffix = binary ? ".bin" : ".xml";
        String ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        String rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
        String links = "<Relationships xmlns='http://schemas.openxmlformats.org/package/2006/relationships'>"+
                "<Relationship Id='s' Type='"+rel+"/";
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("_rels/.rels"));
            zip.write((links+"officeDocument' Target='xl/workbook"+suffix+"'/></Relationships>").getBytes(UTF_8));
            zip.putNextEntry(new ZipEntry("xl/_rels/workbook"+suffix+".rels"));
            zip.write((links+"worksheet' Target='worksheets/a"+suffix+"'/></Relationships>").getBytes(UTF_8));
            zip.putNextEntry(new ZipEntry("xl/workbook"+suffix));
            if (binary) {
                record(zip,131); record(zip,143);
                record(zip,156,0,1,"s","Sheet");
                record(zip,144); record(zip,132);
            } else zip.write(("<workbook xmlns='"+ns+"' xmlns:r='"+rel+"'><sheets><sheet name='Sheet' "+
                    "sheetId='1' r:id='s'/></sheets></workbook>").getBytes(UTF_8));
            zip.putNextEntry(new ZipEntry("xl/worksheets/a"+suffix));
            if (binary) { record(zip,129); record(zip,145); }
            StringBuilder xml = new StringBuilder("<worksheet xmlns='"+ns+"'><sheetData>");
            int r = 0;
            for (String row : rows) {
                xml.append("<row>");
                if (binary) record(zip,0,r++,0,0,0,0);
                int c = 0;
                for (String value : row.split(",")) {
                    if (binary) record(zip,6,c++,0,value);
                    xml.append("<c t='inlineStr'><is><t>").append(value).append("</t></is></c>");
                }
                xml.append("</row>");
            }
            if (binary) { record(zip,146); record(zip,130); }
            else zip.write(xml.append("</sheetData></worksheet>").toString().getBytes(UTF_8));
        }
    }

    // Only the small BIFF12 records used above, with a single-byte payload length.
    private static void record(OutputStream out, int type, Object... fields) throws IOException {
        ByteBuffer payload = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN);
        for (Object field : fields) {
            if (field instanceof Integer) payload.putInt((int)field);
            else payload.putInt(field.toString().length()).put(field.toString().getBytes(UTF_16LE));
        }
        out.write(type);
        if (type >= 128) out.write(type >>> 7);
        out.write(payload.position());
        out.write(payload.array(),0,payload.position());
    }
}
