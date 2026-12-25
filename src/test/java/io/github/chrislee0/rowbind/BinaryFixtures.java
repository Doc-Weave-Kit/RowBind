package io.github.chrislee0.rowbind;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static io.github.chrislee0.rowbind.Fixtures.*;

/** Minimal binary parts for the record reader. No external workbook generator required. */
final class BinaryFixtures {
    private final OutputStream out;
    private final ByteArrayOutputStream payload = new ByteArrayOutputStream();

    private BinaryFixtures(OutputStream out) {
        this.out = out;
    }

    private void varint(int n) throws IOException {
        while (n >= 128) {
            out.write((n & 127) | 128);
            n >>>= 7;
        }
        out.write(n);
    }

    private void record(int type) throws IOException {
        varint(type);
        varint(payload.size());
        payload.writeTo(out);
        payload.reset();
    }

    private BinaryFixtures i(int n) {
        for (int shift = 0; shift < 32; shift += 8) payload.write(n >>> shift);
        return this;
    }

    private BinaryFixtures b(int n) {
        payload.write(n);
        return this;
    }

    private BinaryFixtures real(double n) {
        long bits = Double.doubleToLongBits(n);
        return i((int) bits).i((int) (bits >>> 32));
    }

    private BinaryFixtures str(String text) throws IOException {
        i(text.length());
        payload.write(text.getBytes(StandardCharsets.UTF_16LE));
        return this;
    }

    private BinaryFixtures cell(int column) {
        return i(column).i(0);
    }

    private void row(int n) throws IOException {
        i(n).i(0).i(0).b(0).i(0).record(0);
    }

    private void formula(int type) throws IOException {
        b(0).b(0).i(3).b(0x1e).b(7).b(0).i(0).record(type);
    }

    static void workbook(Path path, int count, boolean truncated) throws IOException {
        workbook(path, count, truncated, 0);
    }

    static void workbook(Path path, int count, boolean truncated, int extra) throws IOException {
        workbook(path,count,truncated,extra,null);
    }

    static void workbook(Path path, int count, boolean truncated, int extra, double[] realIds) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            part(zip, "_rels/.rels", RELS + rel("book", "officeDocument", "xl/workbook.bin") + "</Relationships>");
            part(zip, "xl/_rels/workbook.bin.rels", RELS + rel("one", "worksheet", "/xl/worksheets/a.bin")
                    + rel("strings", "sharedStrings", "sharedStrings.bin")
                    + rel("two", "worksheet", "worksheets/b.bin") + "</Relationships>");
            zip.putNextEntry(new ZipEntry("xl/workbook.bin"));
            BufferedOutputStream stream = new BufferedOutputStream(zip);
            BinaryFixtures f = new BinaryFixtures(stream);
            f.record(131);
            f.i(1).i(0).str("").record(153);
            f.record(143);
            f.i(0).i(4).str("two").str("Users").record(156);
            f.i(0).i(1).str("one").str("明细").record(156);
            f.record(144);
            f.record(132);
            stream.flush();
            zip.putNextEntry(new ZipEntry("xl/sharedStrings.bin"));
            f.i(count).i(count).record(159);
            for (int i = 1; i <= count; i++) f.b(0).str("名字-" + i).record(19);
            f.record(160);
            stream.flush();
            zip.putNextEntry(new ZipEntry("xl/worksheets/b.bin"));
            f.record(129);
            f.record(145);
            f.row(0);
            f.cell(0).str("ID").record(6);
            f.cell(1).b(0).str("Name").record(62);
            for (int j = 1; j <= extra; j++) f.cell(j + 1).str("c" + j).record(6);
            for (int i = 1; i <= count; i++) {
                f.row(i);
                if (realIds == null) f.cell(0).i((i << 2) | 2).record(2);
                else f.cell(0).real(realIds[i-1]).record(5);
                f.cell(1).i(i - 1).record(7);
                for (int j = 1; j <= extra; j++) {
                    if (j % 2 == 0) f.cell(j + 1).i(((i + j) << 2) | 2).record(2);
                    else f.cell(j + 1).str("application-" + (i + j)).record(6);
                }
            }
            f.record(146);
            f.record(130);
            stream.flush();
            zip.putNextEntry(new ZipEntry("xl/worksheets/a.bin"));
            f.record(129);
            f.record(145);
            f.row(2);
            f.cell(0).str("name").record(6);
            f.cell(2).str("active").record(6);
            f.cell(26).str("ID").record(6);
            f.cell(27).str("date").record(6);
            f.row(3);
            f.cell(0).i(count - 1).record(7);
            f.cell(2).b(1).record(4);
            f.cell(26).i((-900 << 2) | 3).record(2);
            f.cell(27).real(61.5).record(5);
            f.row(4);
            f.cell(0).i(0).record(7);
            f.cell(26).real(7).formula(9);
            f.row(5);
            f.cell(0).str("text🌟").formula(8);
            f.cell(2).b(1).formula(10);
            f.row(6);
            if (truncated) f.cell(3).record(9);
            else f.cell(3).b(7).formula(11);
            f.record(146);
            f.record(130);
            stream.flush();
        }
    }
}
