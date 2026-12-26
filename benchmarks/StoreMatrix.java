package io.github.chrislee0.rowbind;

import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.lang.management.*;
import java.io.*;
import java.util.zip.*;

/** Linux-only optional I/O counters. Measures open, deleted spool files via /proc. */
public final class StoreMatrix {
    private static final com.sun.management.ThreadMXBean MX =
            (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    private static final int N = 30000;

    static long reads() throws IOException {
        Path io = Paths.get("/proc/self/io");
        if (Files.exists(io)) for (String line : Files.readAllLines(io))
            if (line.startsWith("syscr:")) return Long.parseLong(line.substring(6).trim());
        return -1;
    }

    static long allocatedDisk() throws Exception {
        Path dir = Paths.get("/proc/self/fd");
        if (!Files.exists(dir)) return -1;
        long total = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
            String pid = ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
            for (Path f : files) {
                try {
                    String name = Files.readSymbolicLink(f).toString();
                    if (!name.contains("/rowbind-") || !name.contains(".tmp")) continue;
                    Process stat = new ProcessBuilder("stat","-Lc","%b","/proc/"+pid+"/fd/"+f.getFileName()).start();
                    try (BufferedReader in = new BufferedReader(new InputStreamReader(stat.getInputStream()))) {
                        String blocks = in.readLine();
                        if (stat.waitFor() != 0) return -1;
                        total += Long.parseLong(blocks)*512;
                    }
                } catch (NoSuchFileException ignored) { }
            }
        }
        return total;
    }

    static void generate(Path file,String mode) throws Exception {
        Path base = Files.createTempFile("template-", ".xlsx");
        try {
            Fixtures.workbook(base,N,false);
            try (ZipFile src = new ZipFile(base.toFile());
                 ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
                for (Enumeration<? extends ZipEntry> entries=src.entries(); entries.hasMoreElements();) {
                    ZipEntry e = entries.nextElement();
                    zip.putNextEntry(new ZipEntry(e.getName()));
                    if (e.getName().equals("xl/worksheets/b.xml")) {
                        Writer out = new BufferedWriter(new OutputStreamWriter(zip,StandardCharsets.UTF_8));
                        out.write("<worksheet><sheetData><row><c t=\"s\"><v>0</v></c><c t=\"s\"><v>1</v></c></row>");
                        String run = "<r><t>"+new String(new char[512]).replace((char)0,'x')+"</t></r>";
                        int count = mode.equals("rich") ? 300 : N;
                        for (int i=0;i<count;i++) {
                            out.write("<row><c><v>"+i+"</v></c>");
                            if (mode.equals("rich")) {
                                out.write("<c t=\"inlineStr\"><is>");
                                for (int j=0;j<64;j++) out.write(run);
                                out.write("</is></c>");
                            } else {
                                int id = i==0 ? N+1 : mode.equals("unique") ? i+1 : mode.equals("collision") ? 10000+(i%2)*409 : 10000+i%32;
                                out.write("<c t=\"s\"><v>"+id+"</v></c>");
                            }
                            out.write("</row>");
                        }
                        out.write("</sheetData></worksheet>");
                        out.flush();
                    } else try (InputStream in=src.getInputStream(e)) {
                        byte[] bytes = new byte[8192];
                        int n;
                        while ((n=in.read(bytes)) >= 0) zip.write(bytes,0,n);
                    }
                    zip.closeEntry();
                }
            }
        } finally { Files.deleteIfExists(base); }
    }

    static long gc() {
        long result = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) result+=b.getCollectionCount();
        return result;
    }

    public static void main(String[] args) throws Exception {
        for (String mode : Arrays.asList("repeat","collision","unique","skip","rich")) {
            Path file = Files.createTempFile("strings-", ".xlsx");
            try {
                generate(file,mode);
                long[] times=new long[3], bytes=new long[3], calls=new long[3];
                long disk=0, logical=0, collections=0, tid=Thread.currentThread().getId();
                int count=0;
                ProjectedColumn col = mode.equals("skip") ? new ProjectedColumn("id",Integer.class)
                        : new ProjectedColumn("name",String.class);
                for (int round=-2;round<3;round++) {
                    if (round==0) collections=gc();
                    long r=reads(), b=MX.getThreadAllocatedBytes(tid), t=System.nanoTime();
                    count=0;
                    try (RowCursor<Object[]> cursor = RowBind.raw(file).sharedStrings(RowBind.Storage.AUTO,65536)
                            .reusingCursor(col)) {
                        while (cursor.hasNext()) {
                            Object value=cursor.next()[0];
                            if (value==null || (mode.equals("rich") && value.toString().length()!=32768))
                                throw new AssertionError();
                            if (++count==1 && round==-1) disk=allocatedDisk();
                        }
                        logical=cursor.report().tempBytes;
                    }
                    if (round>=0) {
                        times[round]=System.nanoTime()-t;
                        bytes[round]=MX.getThreadAllocatedBytes(tid)-b;
                        calls[round]=r<0 ? -1 : reads()-r;
                    }
                }
                if (count!=(mode.equals("rich") ? 300 : N)) throw new AssertionError(count);
                Arrays.sort(times); Arrays.sort(bytes); Arrays.sort(calls);
                System.out.printf(Locale.ROOT,"%s %.0f rows/s %.1f B/row %d reads %d GC %d logical %d allocated%n",
                        mode,count*1e9/times[1],bytes[1]/(double)count,calls[1],gc()-collections,logical,disk);
            } finally { Files.deleteIfExists(file); }
        }
    }
}
