package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import static io.github.chrislee0.rowbind.RowBind.Duplicate.*;
import static io.github.chrislee0.rowbind.RowBind.dateFormat;

public final class RowBindTest {
    static class Base { long id; }
    static class Item extends Base {
        private String name = "default";
        LocalDateTime date;
        boolean active;
    }

    static class Event extends Base {
        LocalDate due;
        LocalDateTime created;
        LocalTime start;
        String name = "initial";
    }

    private static int checks;

    public static void main(String[] args) throws Exception {
        Path csv = Files.createTempFile("rows-", ".csv");
        Path xlsx = Files.createTempFile("rows-", ".xlsx");
        Path xlsb = Files.createTempFile("rows-", ".xlsb");
        try {
            RowBuffer buffer = new RowBuffer(2,false);
            buffer.set(1,RowBuffer.INTEGER,Long.MIN_VALUE);
            eq(RowBuffer.INTEGER,buffer.tag(1));
            eq(Long.MIN_VALUE,buffer.bits(1));
            buffer.reset();
            eq(RowBuffer.EMPTY,buffer.tag(1));
            buffer.set(1,"");
            eq(RowBuffer.TEXT,buffer.tag(1));
            spoolMatrix(xlsx,xlsb);
            csvSlices(csv);
            csvRecords(csv);
            projection(csv);
            mappings(csv);
            conversions(csv);
            fixedDates(csv);
            isoDates();
            batches(csv);
            excel(xlsx);
            formulas(xlsx);
            binary(xlsb);
            nativeBinary(xlsb);
            nativeXml(xlsx);
            numericBinding(xlsb);
            streaming(csv,xlsx,xlsb);
            iterators(csv,xlsx,xlsb);
            transforms(csv,xlsx,xlsb);
            checkpointCounts(csv,xlsx,xlsb);
            saveBatches(csv,xlsx,xlsb);
            selection(csv,xlsx,xlsb);
            arrayProjection(csv,xlsx,xlsb);
            legacyDates(csv,xlsx,xlsb);
            emptyInputs(csv,xlsx,xlsb);
            System.out.println(checks + " checks passed");
            ConcurrencyChecks.main(args);
            PoolChecks.main(args);
            WorkflowChecks.main(args);
            StorageChecks.main(args);
            NativeChecks.main(args);
            FailurePathChecks.run(csv);
        } finally {
            Files.deleteIfExists(csv);
            Files.deleteIfExists(xlsx);
            Files.deleteIfExists(xlsb);
        }
    }

    static class Legacy { java.util.Date date; }

    private static void legacyDates(Path csv,Path xlsx,Path xlsb) throws Exception {
        write(csv,"date\n2026-03-08T02:30:00.123\n2026-11-01T01:30:00.123\n");
        java.util.TimeZone original = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
            RowBind<Legacy> local = RowBind.read(csv,Legacy.class);
            RowBind<RowView> raw = RowBind.raw(csv);
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"));
            eq(java.time.Instant.parse("2026-03-07T18:30:00.123Z"),local.read(1).get(0).date.toInstant());
            try (RowCursor<Object[]> c = raw.reusingCursor(new ProjectedColumn("date",java.util.Date.class))) {
                eq(local.read(1).get(0).date,c.next()[0]);
            }
            eq(java.time.Instant.parse("2026-03-08T07:30:00.123Z"),
                    RowBind.read(csv,Legacy.class).read(1).get(0).date.toInstant());
        } finally { java.util.TimeZone.setDefault(original); }
        RowBind<Legacy> reader = RowBind.read(csv,Legacy.class).timeZone(java.time.ZoneOffset.UTC);
        eq(java.time.Instant.parse("2026-03-08T02:30:00.123Z"),reader.read(1).get(0).date.toInstant());
        java.time.ZoneId ny = java.time.ZoneId.of("America/New_York");
        List<Legacy> rows = reader.timeZone(ny).readAll();
        eq(java.time.Instant.parse("2026-03-08T07:30:00.123Z"),rows.get(0).date.toInstant());
        eq(java.time.Instant.parse("2026-11-01T05:30:00.123Z"),rows.get(1).date.toInstant());
        try (RowCursor<Object[]> cursor = RowBind.raw(csv).timeZone(ny)
                .reusingCursor(new ProjectedColumn("date",java.util.Date.class))) {
            java.util.Date retained = (java.util.Date)cursor.next()[0];
            eq(rows.get(0).date,retained);
            retained.setTime(0);
            eq(rows.get(1).date,cursor.next()[0]);
        }
        write(csv,"date\n#29/02/2024\n");
        eq(java.time.Instant.parse("2024-02-29T00:00:00Z"),RowBind.read(csv,Legacy.class).timeZone(java.time.ZoneOffset.UTC)
                .map(RowBind.field("date").format(dateFormat("dd/MM/yyyy")).convert(v -> v.substring(1))).read(1).get(0).date.toInstant());
        Fixtures.workbook(xlsx,3,false);
        BinaryFixtures.workbook(xlsb,3,false);
        for (Path file : Arrays.asList(xlsx,xlsb)) {
            Legacy value = RowBind.read(file,Legacy.class).timeZone(java.time.ZoneOffset.UTC).sheet(1).headerRow(file == xlsx ? 1 : 3)
                    .allowFormulas(true).read(1).get(0);
            eq(java.time.Instant.parse(file == xlsx ? "1900-03-01T12:00:00Z" : "1904-03-02T12:00:00Z"),
                    value.date.toInstant());
            try (RowCursor<Object[]> cursor = RowBind.raw(file).timeZone(java.time.ZoneOffset.UTC).sheet(1).headerRow(file == xlsx ? 1 : 3)
                    .allowFormulas(true).reusingCursor(new ProjectedColumn("date",java.util.Date.class))) {
                eq(value.date,cursor.next()[0]);
            }
        }
        eq(LocalDateTime.of(1899,12,30,18,0),ProjectedColumn.decoder(LocalDateTime.class).decode("-0.25",true,false));
    }

    private static void fixedDates(Path csv) throws Exception {
        LocalDateTime time = LocalDateTime.of(2024,2,29,23,58,42,123000000);
        for (String day : new String[]{"yyyyMMdd","dd/MM/yyyy","MM/dd/yyyy","dd-MM-yyyy","yyyy/MM/dd","yyyy-MM-dd"}) {
            for (String suffix : new String[]{""," HH:mm"," HH:mm:ss"," HH:mm:ss.SSS"}) {
                DateTimeFormatter format = dateFormat(day+suffix);
                write(csv,"date\n"+time.format(format)+"\n");
                RowBind<Item> direct = RowBind.read(csv,Item.class).map(RowBind.field("date").format(format));
                LocalDateTime parsed = direct.read(1).get(0).date;
                eq(RowBind.read(csv,Item.class).map(RowBind.field("date").format(format).convert(v -> v)).read(1).get(0).date,parsed);
                eq(time.format(format),parsed.format(format));
            }
        }
        for (String invalid : Arrays.asList("29/02/2025","01/01/0000","01-01-2026","29/02/2024x")) {
            write(csv,"date\n"+invalid+"\n");
            expect(IllegalArgumentException.class,() -> RowBind.read(csv,Item.class)
                    .map(RowBind.field("date").format(dateFormat("dd/MM/yyyy"))).read(1),"Row 2");
        }
        write(csv,"date\n20240229 23:58:42.123\n");
        eq(time.toInstant(java.time.ZoneOffset.UTC),RowBind.read(csv,Legacy.class)
                .timeZone(java.time.ZoneOffset.UTC).map(RowBind.field("date").format(dateFormat("yyyyMMdd HH:mm:ss.SSS")))
                .read(1).get(0).date.toInstant());
    }

    private static void isoDates() throws Exception {
        ProjectedColumn.Decoder time = ProjectedColumn.decoder(LocalDateTime.class);
        ProjectedColumn.Decoder day = ProjectedColumn.decoder(LocalDate.class);
        for (String suffix : Arrays.asList("","T00:00","t09:08:07","T09:08:07"," 09:08:07.1",
                "T09:08:07.01","T09:08:07.001","T09:08:07.1234567","T09:08:07.999999999")) {
            String text = "2024-02-29"+suffix;
            LocalDateTime expected = suffix.isEmpty() ? LocalDate.of(2024,2,29).atStartOfDay()
                    : LocalDateTime.parse(text.replace(' ','T'));
            eq(expected,time.decode(text,false,false));
            eq(expected.toLocalDate(),day.decode(text,false,false));
        }
        for (String invalid : Arrays.asList("2025-02-29","2026-00-01","2025-99-01T09:08:07",
                "2025-01-01T24:00:00","2025-01-01T12:60:00","2025-01-01T00:00:60",
                "2025-01-01T00:00:00.1234567890","2025-01-01T00:00:00.0x","abcd-12-01T00:00:00")) {
            expect(java.time.DateTimeException.class,() -> time.decode(invalid,false,false),"");
        }
        eq(LocalDateTime.of(1900,3,2,0,0),time.decode("61.9999999999",true,false));
        eq(LocalDateTime.of(1904,1,1,0,0),time.decode("0",true,true));
    }

    static class ParentFields { String name = "initial"; }
    static class Selected extends ParentFields {
        int id = -1;
        final int fixed = 7;
        static int shared;
    }

    private static void selection(Path csv, Path xlsx, Path xlsb) throws Exception {
        write(csv,"Name,ID\n名字-1,1\n名字-2,2\n");
        Fixtures.workbook(xlsx,3,false);
        BinaryFixtures.workbook(xlsb,3,false);
        for (Path file : Arrays.asList(csv,xlsx,xlsb)) {
            RowBind<Selected> r = RowBind.read(file,Selected.class).map("id","missing","ID");
            eq("名字-1",r.read(1).get(0).name);
            Selected item = r.autoMapping(false).read(1).get(0);
            eq(1,item.id);
            eq("initial",item.name);
            eq("名字-1",r.autoMapping(true).read(1).get(0).name);
            r.map(RowBind.field("name").convert(v -> { throw new AssertionError(); }));
            eq("initial",r.autoMapping(false).read(1).get(0).name);
            r.map(RowBind.field("name").format("yyyy-MM-dd"));
            eq("initial",r.read(1).get(0).name);
            r.map(RowBind.field("name").from("NAME").convert(v -> v+"!"));
            eq("名字-1!",r.read(1).get(0).name);
            expect(IllegalArgumentException.class,() -> r.ignore("name","unknown"),"Unknown writable");
            eq("名字-1!",r.read(1).get(0).name);
            for (String bad : Arrays.asList("shared","fixed","Name"))
                expect(IllegalArgumentException.class,() -> r.ignore(bad),"Unknown writable");
            eq("initial",r.ignore("name","name").read(1).get(0).name);
            r.map("name","absent").autoMapping(true);
            eq("initial",r.read(1).get(0).name);
            eq("initial",r.template().apply(file).read(1).get(0).name);
            expect(IllegalArgumentException.class,() -> r.ignore("id").read(1),"No matching");
            expect(IllegalArgumentException.class,() -> RowBind.read(file,Selected.class).autoMapping(false).read(1),"No matching");
            expect(IllegalArgumentException.class,() -> RowBind.read(file,Selected.class)
                    .autoMapping(false).map("id","absent").read(1),"No header");
            eq(-1,RowBind.read(file,Selected.class).ignore("id").read(1).get(0).id);
            eq("initial",RowBind.read(file,Selected.class).ignore("name").globalConverter((v,h) -> {
                if (h.equalsIgnoreCase("Name")) throw new AssertionError();
                return v;
            }).read(1).get(0).name);
            expect(IllegalStateException.class,() -> RowBind.raw(file).ignore("id"),"requires DTO");
            expect(IllegalStateException.class,() -> RowBind.arrays(file,new ProjectedColumn("id",Long.class))
                    .autoMapping(false),"requires DTO");
        }
    }

    private static void arrayProjection(Path csv, Path xlsx, Path xlsb) throws Exception {
        write(csv,"irrelevant,Name,ID\nx,名字-1,1\nx,名字-2,2\n");
        ProjectedColumn id = new ProjectedColumn("id",Long.class);
        ProjectedColumn name = new ProjectedColumn("name",String.class);
        for (Path file : Arrays.asList(csv,xlsx,xlsb)) {
            RowBind<RowView> input = RowBind.raw(file).limit(2);
            Object[] first;
            try (RowCursor<Object[]> rows = input.reusingCursor(name,id,new ProjectedColumn("ID",Integer.class))) {
                first = rows.next();
                eq(Arrays.asList("名字-1",1L,1),Arrays.asList(first));
                eq(true,first == rows.next());
                eq(Arrays.asList("名字-2",2L,2),Arrays.asList(first));
                eq(false,rows.hasNext());
            }
            eq(2L,input.report().accepted);
            try (RowCursor<Object[]> rows = input.reusingCursor(id,new ProjectedColumn("id",String.class))) {
                Object[] next = rows.next();
                eq(false,first == next);
                eq(Arrays.asList(1L,"1"),Arrays.asList(next));
            }
            try (RowCursor<Object[]> rows = input.globalConverter((v,h) -> v+"0").reusingCursor(id)) {
                eq(10L,rows.next()[0]);
            }
        }
        ProjectedColumn date = new ProjectedColumn("date",LocalDateTime.class);
        for (Path file : Arrays.asList(xlsx,xlsb)) {
            RowBind<RowView> reader = RowBind.raw(file).sheet("明细").allowFormulas(true).limit(2)
                    .headerRow(file == xlsb ? 3 : 1);
            try (RowCursor<Object[]> rows = reader.reusingCursor(date)) {
                eq(LocalDateTime.of(file == xlsb ? 1904 : 1900,3,1,12,0)
                        .plusDays(file == xlsb ? 1 : 0),rows.next()[0]);
                eq(null,rows.next()[0]);
            }
        }
        BinaryFixtures.workbook(xlsb,2,false,0,new double[]{2147483648d,2});
        RowBind<RowView> binary = RowBind.raw(xlsb).errorPolicy(RowBind.ErrorPolicy.COLLECT);
        try (RowCursor<Object[]> rows = binary.reusingCursor(new ProjectedColumn("ID",Integer.class))) {
            eq(2,rows.next()[0]);
            eq("2147483648",rows.report().samples.get(0).raw);
        }
        write(csv,"I D,id,Name\n1,2,A\n3,,\n4,bad,C\n5,6,D\n");
        RowBind<RowView> input = RowBind.raw(csv).ignoreWhitespace(true);
        expect(IllegalArgumentException.class,() -> input.reusingCursor(id).next(),"Ambiguous");
        expect(IllegalArgumentException.class,() -> input.reusingCursor(date).next(),"No header");
        input.duplicates(LAST).errorPolicy(RowBind.ErrorPolicy.USE_NULL);
        try (RowCursor<Object[]> rows = input.reusingCursor(id,name)) {
            eq(2L,rows.next()[0]);
            eq(Arrays.asList(null,null),Arrays.asList(rows.next()));
            eq(Arrays.asList(null,"C"),Arrays.asList(rows.next()));
            eq(6L,rows.next()[0]);
        }
        eq(1L,input.report().errors);
        eq("bad",input.report().samples.get(0).raw);
        expect(IllegalArgumentException.class,input::reusingCursor,"Missing");
        expect(IllegalStateException.class,() -> RowBind.read(csv,Base.class).reusingCursor(id),"raw");
    }

    private static void checkpointCounts(Path... files) throws Exception {
        for (Path file : files) {
            int[] checks = {0};
            RowBind<Base> reader = RowBind.read(file,Base.class).cancellationCheck(() -> checks[0]++);
            long rows = reader.forEach(x -> true);
            int direct = checks[0];
            checks[0] = 0;
            try (RowCursor<Long> ids = reader.cursor().map(x -> x.id).map(id -> id)) {
                while (ids.hasNext()) ids.next();
            }
            eq(direct,checks[0]);
            checks[0] = 0;
            try (RowCursor<Base> outputs = reader.cursor().transform(input -> input)) {
                while (outputs.hasNext()) outputs.next();
            }
            eq(direct + rows,(long)checks[0]);
        }
    }

    private static void saveBatches(Path csv, Path xlsx, Path xlsb) throws Exception {
        for (Path path : Arrays.asList(csv,xlsx,xlsb)) {
            RowBind<Base> input = RowBind.read(path,Base.class).batchSize(2);
            List<List<Base>> saved = new ArrayList<>();
            int[] calls = {0};
            try (RowCursor<Long> ids = input.limit(1).cursor().map(row -> {
                calls[0]++;
                return row.id;
            })) {
                eq(true,ids.hasNext());
                eq(true,ids.hasNext());
                eq(0,calls[0]);
                eq(1L,ids.next());
                eq(false,ids.hasNext());
                eq(1,calls[0]);
            }
            expect(NullPointerException.class,() -> input.cursor().map(null),"mapper");
            try (RowCursor<Long> ids = input.cursor().map(row -> { throw new IllegalStateException("mapping"); })) {
                expect(IllegalStateException.class,ids::next,"mapping");
            }
            eq(ReadReport.Reason.FAILED,input.report().reason);
            eq(3L,input.limit(Long.MAX_VALUE).saveBatches(saved::add));
            eq(2,saved.size());
            eq(2,saved.get(0).size());
            eq(3L,saved.get(1).get(0).id);
            eq(ReadReport.Reason.COMPLETED,input.report().reason);
            List<RowView> raw = new ArrayList<>();
            eq(2L,RowBind.raw(path).limit(2).saveBatches(1,raw::addAll));
            eq(1L,raw.get(0).longValue(0));
            IOException failure = new IOException("writer failure");
            try {
                input.saveBatches(2,batch -> { if (batch.size() == 1) throw failure; });
                throw new AssertionError();
            } catch (IOException e) { eq(failure,e); }
            eq(ReadReport.Reason.FAILED,input.report().reason);
            eq(1L,input.limit(1).saveBatches(5,batch -> eq(1,batch.size())));
            eq(ReadReport.Reason.LIMIT,input.report().reason);
            eq(0L,input.limit(0).saveBatches(batch -> { throw new AssertionError(); }));
            expect(IllegalArgumentException.class,() -> input.saveBatches(0,saved::add),"positive");
        }
    }

    private static void emptyInputs(Path csv, Path xlsx, Path xlsb) throws Exception {
        write(csv,"");
        try (RowCursor<Base> rows = RowBind.read(csv,Base.class).cursor()) {
            expect(IllegalArgumentException.class,rows::hasNext,"Missing header");
            eq(ReadReport.Reason.FAILED,rows.report().reason);
        }
        for (Path file : Arrays.asList(xlsx,xlsb)) {
            write(file,"");
            RowBind<Base> input = RowBind.read(file,Base.class);
            try { input.cursor().close(); throw new AssertionError("Invalid workbook accepted"); }
            catch (IOException expected) { checks++; }
            if (file == xlsx) Fixtures.workbook(file,0,false);
            else BinaryFixtures.workbook(file,0,false);
            try (RowCursor<Base> rows = input.cursor()) {
                eq(false,rows.hasNext());
                eq(ReadReport.Reason.COMPLETED,rows.report().reason);
            }
        }
        write(csv,"id");
        try (RowCursor<Base> rows = RowBind.read(csv,Base.class).cursor().transform(it -> it)) {
            eq(false,rows.hasNext());
            eq(0L,rows.report().accepted);
        }
    }

    private static void iterators(Path csv, Path xlsx, Path xlsb) throws Exception {
        write(csv,"id,name\n1,a\n2,b\n3,c");
        Fixtures.workbook(xlsx,3,false);
        BinaryFixtures.workbook(xlsb,3,false);
        for (Path file : Arrays.asList(csv,xlsx,xlsb)) {
            RowBind<Item> reader = RowBind.read(file,Item.class).sharedStrings(RowBind.Storage.DISK,0);
            try (RowCursor<Item> rows = reader.cursor()) {
                expect(IllegalStateException.class, () -> reader.map("id","other"), "active");
                expect(IllegalStateException.class, () -> reader.limit(2), "active");
                for (long id = 1; id <= 3; id++) {
                    eq(true,rows.hasNext());
                    eq(true,rows.hasNext());
                    eq(id,rows.next().id);
                }
                eq(false,rows.hasNext());
                eq(false,rows.hasNext());
                expect(java.util.NoSuchElementException.class,rows::next,"No more");
                eq(ReadReport.Reason.COMPLETED,reader.report().reason);
            }
            try (RowCursor<Item> rows = reader.limit(1).cursor()) {
                eq(1L,rows.next().id);
                eq(false,rows.hasNext());
                eq(ReadReport.Reason.LIMIT,reader.report().reason);
            }
            try (RowCursor<Item> rows = reader.cursor()) {
                eq(true,rows.hasNext());
                rows.close();
                rows.close();
                expect(IllegalStateException.class,rows::next,"closed");
                eq(ReadReport.Reason.CLOSED,reader.report().reason);
            }
            try (RowCursor<Item> rows = reader.limit(0).cursor()) {
                eq(false,rows.hasNext());
            }
        }
        write(csv,"id\n1\n\"unclosed");
        try (RowCursor<Base> rows = RowBind.read(csv,Base.class).cursor()) {
            eq(1L,rows.next().id);
            expect(java.io.UncheckedIOException.class, rows::hasNext, "3");
        }
    }

    private static final class Broken implements java.util.Iterator<Base>, AutoCloseable {
        final java.util.Iterator<Base> source;
        final String label;
        final RuntimeException failure;
        final StringBuilder order;
        Broken(java.util.Iterator<Base> source, String label, StringBuilder order, RuntimeException failure) {
            this.failure = failure;
            this.order = order;
            this.source = source;
            this.label = label;
        }
        public boolean hasNext() { return source.hasNext(); }
        public Base next() { throw failure; }
        public void close() throws IOException { order.append(label); throw new IOException(label); }
    }

    private static void transforms(Path csv, Path xlsx, Path xlsb) throws Exception {
        write(csv,"id,ids,details\n1,\"a,, b,\",/java/path\n2,,other\n3,end,unused");
        int[] factories = {0};
        RecordSplitIterator[] split = {null};
        RowBind<RecordSplitIterator.SourceRecord> reader =
                RowBind.read(csv,RecordSplitIterator.SourceRecord.class).limit(2);
        try (RowCursor<Object[]> rows = reader.cursor()
                .transform(it -> { factories[0]++; return split[0] = new RecordSplitIterator(it); })
                .transform(it -> { factories[0]++; return it; })) {
            eq(2,factories[0]);
            eq(0L,split[0].calculations);
            Object[] last = null;
            for (String token : new String[]{"a","","b","",null}) {
                eq(true,rows.hasNext());
                eq(true,rows.hasNext());
                Object[] row = rows.next();
                eq(false,row == last);
                eq(token,row[1]);
                eq(token == null ? "Other" : "Java",row[2]);
                last = row;
            }
            eq(false,rows.hasNext());
            eq(2L,split[0].calculations);
            eq(2,factories[0]);
        }
        eq(ReadReport.Reason.LIMIT,reader.report().reason);
        RuntimeException stop = new java.util.concurrent.CancellationException("stop");
        boolean[] cancel = {false};
        reader.cancellationCheck(() -> { if (cancel[0]) throw stop; });
        try (RowCursor<Object[]> rows = reader.cursor().transform(RecordSplitIterator::new)) {
            rows.next();
            eq(true,rows.hasNext());
            cancel[0] = true;
            try { rows.next(); throw new AssertionError(); }
            catch (RuntimeException e) { eq(stop,e); }
        }
        eq(ReadReport.Reason.FAILED,reader.report().reason);
        cancel[0] = false;
        expect(NullPointerException.class,() -> reader.cursor().transform(null),"transformer");
        expect(NullPointerException.class,() -> reader.cursor().transform(it -> null),"returned");
        expect(IllegalArgumentException.class,() -> reader.cursor().transform(it -> {
            throw new IllegalArgumentException("factory");
        }),"factory");
        eq(ReadReport.Reason.FAILED,reader.report().reason);

        for (Path file : Arrays.asList(csv,xlsx,xlsb)) {
            RowBind<Base> input = RowBind.read(file,Base.class).sharedStrings(RowBind.Storage.DISK,0);
            try (RowCursor<Base> rows = input.cursor().transform(it -> new java.util.Iterator<Base>() {
                Base pending;
                public boolean hasNext() {
                    while (pending == null && it.hasNext()) {
                        Base row = it.next();
                        if (row.id > 2) pending = row;
                    }
                    return pending != null;
                }
                public Base next() {
                    if (!hasNext()) throw new java.util.NoSuchElementException();
                    Base value = pending;
                    pending = null;
                    return value;
                }
            })) {
                eq(3L,rows.next().id);
                eq(false,rows.hasNext());
            }
            StringBuilder order = new StringBuilder();
            RuntimeException failure = new RuntimeException("primary");
            try (RowCursor<Base> rows = input.cursor().transform(it -> new Broken(it,"A",order,failure))
                    .transform(it -> new Broken(it,"B",order,failure))) {
                rows.next();
                throw new AssertionError();
            } catch (RuntimeException e) {
                eq(failure,e);
                eq("BA",order.toString());
                eq(2,e.getSuppressed().length);
                eq("B",e.getSuppressed()[0].getMessage());
                eq("A",e.getSuppressed()[1].getMessage());
            }
            eq(ReadReport.Reason.FAILED,input.report().reason);
            try (RowCursor<Base> rows = input.cursor().transform(it -> new Broken(it,"C",order,failure))) {
                expect(java.io.UncheckedIOException.class,rows::close,"C");
            }
            eq("BAC",order.toString());
            eq(1,input.read(1).size());
        }
    }

    private static void streaming(Path csv, Path xlsx, Path xlsb) throws Exception {
        write(csv,"id,name,extra\r\n1,,\r\n2,abc\r\n3,z,x\r\n");
        RowBind<RowView> raw = RowBind.raw(csv);
        RowView first, saved;
        try (RowCursor<RowView> rows = raw.cursor()) {
            eq(true,rows.hasNext());
            first = rows.next();
            saved = first.snapshot();
            eq(RowView.Kind.STRING,first.kind(1));
            eq("",first.text(1));
            eq(true,rows.hasNext());
            eq(RowView.Kind.MISSING,rows.next().kind(2));
            expect(IllegalStateException.class, () -> first.text(0), "expired");
            eq(1L,saved.longValue(0));
            expect(IllegalStateException.class, raw::cursor, "Recursive");
        }
        eq(ReadReport.Reason.CLOSED,raw.report().reason);
        eq(3,raw.readAll().size());
        eq(1L,raw.read(1).get(0).longValue(0));
        eq(ReadReport.Reason.LIMIT,raw.report().reason);
        eq(3L,raw.forEachBatch(4, batch -> false));
        eq(ReadReport.Reason.CALLBACK_STOP,raw.report().reason);
        eq(2L,raw.forEachBatch(2, batch -> false));
        eq(ReadReport.Reason.CALLBACK_STOP,raw.report().reason);
        write(csv,"ＩＤ,name\n1,a\nbad,b\nxxx,c\n4,d");
        List<ReadReport> updates = new ArrayList<>();
        RowBind<Item> typed = RowBind.read(csv,Item.class)
                .normalizeUnicode(java.text.Normalizer.Form.NFKC)
                .errorPolicy(RowBind.ErrorPolicy.COLLECT).errorLimits(1,0)
                .progress(1,1000,updates::add);
        eq(2,typed.readAll().size());
        eq(4,updates.size());
        eq(2L,typed.report().errors);
        eq(2L,typed.report().skipped);
        eq(1,typed.report().samples.size());
        eq(3L,typed.report().samples.get(0).row);
        eq("bad",typed.report().samples.get(0).raw);
        eq(0L,typed.errorPolicy(RowBind.ErrorPolicy.USE_DEFAULT).readAll().get(1).id);
        eq(null,RowBind.read(csv,Item.class).map(RowBind.field("name").convert(v -> { throw new IllegalArgumentException(); }))
                .errorPolicy(RowBind.ErrorPolicy.USE_NULL).read(1).get(0).name);
        expect(IllegalArgumentException.class,typed.errorLimits(0,1)::readAll,"Row 3");
        expect(IOException.class,RowBind.raw(csv).limits(new ReadLimits(1,32,256,20,1000,0))::readAll,"Column limit");
        Fixtures.workbook(xlsx,10000,false);
        BinaryFixtures.workbook(xlsb,10000,false);
        for (Path file : Arrays.asList(xlsx,xlsb)) {
            for (RowBind.Storage mode : RowBind.Storage.values()) {
                RowBind<RowView> reader = RowBind.raw(file).sharedStrings(mode,
                        mode == RowBind.Storage.MEMORY ? 4000000 : 512);
                eq("名字-1",reader.read(1).get(0).text(1));
                eq(10000L,reader.forEach(row -> true));
                eq(ReadReport.Reason.COMPLETED,reader.report().reason);
                if (mode == RowBind.Storage.MEMORY) eq(0L,reader.report().tempBytes);
                else eq(true,reader.report().tempBytes > 0);
            }
            expect(IOException.class,RowBind.raw(file).sharedStrings(RowBind.Storage.MEMORY,1)::readAll,"budget");
            expect(IOException.class,RowBind.raw(file).sharedStrings(RowBind.Storage.DISK,0)
                    .limits(new ReadLimits(128,65535,100000,64,10000000,0))::readAll,"temporary");
            expect(IOException.class,RowBind.raw(file).limits(new ReadLimits(128,65535,100000,64,8,0))::readAll,"limit");
            for (int point : new int[]{1,15,300}) {
                RuntimeException stop = new IllegalStateException("stop");
                int[] calls = {0};
                RowBind<RowView> reader = RowBind.raw(file).errorPolicy(RowBind.ErrorPolicy.SKIP_ROW)
                        .sharedStrings(RowBind.Storage.DISK,0)
                        .cancellationCheck(() -> { if (++calls[0]==point) throw stop; });
                try { reader.forEach(row -> true); throw new AssertionError(); }
                catch (RuntimeException e) { eq(stop,e); }
                eq(1,reader.cancellationCheck(() -> {}).read(1).size());
            }
        }
        RowView formula = RowBind.raw(xlsx).sheet("明细").formulaPolicy(RowBind.FormulaPolicy.FORMULA_TEXT)
                .sharedStrings(RowBind.Storage.HYBRID,256).read(1).get(0);
        eq("6+1",formula.text(26));
        eq(RowView.Kind.FORMULA,formula.kind(26));
        eq(RowView.Kind.NUMBER,formula.kind(27));
        eq(LocalDateTime.of(1900,3,1,12,0),formula.dateTime(27));
        eq(RowView.Kind.MISSING,formula.kind(1));
    }

    private static void csvRecords(Path file) throws Exception {
        RowBind<Item> reader = RowBind.read(file, Item.class);
        write(file, "\ufeffID,Name,date,active\r\n1,\"a,\"\"b\"\"\r\nc\",2026-12-01,true\r\n"
                + ",,,\r\n2,,,\r3,last,,0");
        List<Item> rows = reader.readAll();
        eq(3, rows.size());
        eq("a,\"b\"\r\nc", rows.get(0).name);
        eq(true, rows.get(0).active);
        eq(LocalDateTime.of(2026, 12, 1, 0, 0), rows.get(0).date);
        eq("default", rows.get(1).name);
        eq("last", rows.get(2).name);
        eq(3L, rows.get(2).id);

        char[] letters = new char[70000];
        Arrays.fill(letters, 'a');
        String longName = new String(letters);
        write(file, "name\n\"" + longName + "\"\"x\"");
        eq(longName + "\"x", reader.readAll().get(0).name);
        write(file, "id\n1\n2\n\"unfinished");
        eq(1, reader.read(1).size());
        eq(1L, reader.forEach(i -> false));
        eq(2L, reader.forEachBatch(2, batch -> false));
        expect(IOException.class, reader::readAll, "record 4");
        write(file, "id,name\n1,hello\nnot-number,bye");
        eq(1L, reader.forEach(i -> false));
        expect(IllegalArgumentException.class, reader::readAll, "Row 3, column 1, field id");
        write(file, "id\n");
        eq(0, reader.readAll().size());
        eq(0, reader.read(0).size());
        expect(IllegalStateException.class, () -> reader.sheet(0), "CSV");
        expect(IllegalArgumentException.class, () -> reader.read(-1), "Negative");
        Charset gbk = Charset.forName("GBK");
        Files.write(file, "标题\nname\n广州".getBytes(gbk));
        eq("广州", reader.charset(gbk).headerRow(2).readAll().get(0).name);
        write(file, "name\n=6+1");
        eq("=6+1", RowBind.read(file, Item.class).readAll().get(0).name);
    }

    private static void projection(Path file) throws Exception {
        RowBind<Item> reader = RowBind.read(file, Item.class)
                .map("id", "key")
                .map(RowBind.field("name").convert(v -> "id-" + v).from("key"));
        write(file, "ignored,key,extra\r\nx,1,\r\nonly ignored\r\n,,\r\n,,\"\"\r\n"
                + "\"a\"\"b\",2\r\n,,\"\"\"\"\r\n,,\"line\nbreak\"\r\n,3");
        List<Item> rows = reader.readAll();
        eq(6, rows.size());
        eq(1L, rows.get(0).id);
        eq("id-1", rows.get(0).name);
        eq(0L, rows.get(1).id);
        eq("default", rows.get(1).name);
        eq("id-2", rows.get(2).name);
        eq("default", rows.get(3).name);
        eq("default", rows.get(4).name);
        eq(3L, rows.get(5).id);
        write(file, "key,bad\n1,\"broken\"suffix");
        expect(IOException.class, reader::readAll, "record 2, field 2");
        write(file, "key,bad\n1,unclosed\"quote");
        expect(IOException.class, reader::readAll, "Quote in unquoted field");

        // Exercise split unquoted fields, escaped quotes and CRLF around buffer boundaries.
        for (int n : new int[]{8191, 8192, 32767, 32768, 65537}) {
            char[] padding = new char[n - "name\n".length()];
            Arrays.fill(padding, 'x');
            String value = new String(padding);
            write(file, "name\n" + value + "\r\n\"" + value + "\"\"Z\"\n" + value);
            List<Item> items = RowBind.read(file, Item.class).readAll();
            eq(3, items.size());
            eq(value, items.get(0).name);
            eq(value + "\"Z", items.get(1).name);
            eq(value, items.get(2).name);
        }
        // Bigger than the verification heap if materialized as a String.
        try (java.io.BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            char[] block = new char[32768];
            Arrays.fill(block, 'a');
            out.write("unused,key\n\"");
            for (int i = 0; i < 1100; i++) out.write(block);
            out.write("\",42\n");
        }
        eq("id-42", reader.limits(new ReadLimits(16384, 40<<20, 48<<20, 100, 1L<<30, 0)).readAll().get(0).name);
    }

    private static void mappings(Path file) throws Exception {
        write(file, "fallback,FALLBACK,\"User \nName (EN)\",ID\nwrong,wrong2,right,3");
        RowBind<Item> reader = RowBind.read(file, Item.class)
                .ignoreWhitespace(true).map(RowBind.field("name").prefix().from("missing", "user name", "fallback"));
        eq("right", reader.readAll().get(0).name);
        eq("right", reader.readAll().get(0).name);
        eq("wrong", reader.caseSensitive(true).readAll().get(0).name);
        reader.caseSensitive(false).ignoreWhitespace(false);
        expect(IllegalArgumentException.class, reader::readAll, "columns 1 and 2");
        eq("wrong2", reader.duplicates(LAST).readAll().get(0).name);
        eq("wrong", reader.map(RowBind.field("name").duplicates(FIRST).from("fallback")).readAll().get(0).name);
        eq("wrong2", reader.map(RowBind.field("name").duplicates(LAST).from("fallback")).readAll().get(0).name);
        expect(IllegalArgumentException.class, () -> reader.map("xyz", "header"), "Unknown");
        expect(IllegalArgumentException.class, () -> reader.map("name", "absent").readAll(), "No header");

        write(file, "id,ID,name\n2,3,first");
        RowBind<Item> auto = RowBind.read(file, Item.class);
        expect(IllegalArgumentException.class, auto::readAll, "Ambiguous");
        eq(2L, auto.caseSensitive(true).readAll().get(0).id);
        eq(3L, auto.caseSensitive(false).duplicates(LAST).readAll().get(0).id);
        write(file, "ID no,NAME label\n5,next");
        eq(5L, auto.prefix(true).readAll().get(0).id);
        write(file, "n a m e,Name\nA,B");
        expect(IllegalArgumentException.class, () -> auto.ignoreWhitespace(true).duplicates(ERROR).readAll(), "Ambiguous");
        write(file, "old,new\nA,");
        eq("default", auto.map("name", "new", "old").readAll().get(0).name);
    }

    private static void conversions(Path file) throws Exception {
        write(file, "\"report\ncaption\"\nnotes\nID,Due,Created,Start,Name,Unused\n"
                + " #42 ,D=29/02/2024,20241201,19.05,  Chris  ,ignored\n");
        List<String> seen = new ArrayList<>();
        RowBind<Event> reader = RowBind.read(file, Event.class).headerRow(3)
                .map(RowBind.field("due").format(dateFormat("dd/MM/yyyy")).convert(text -> {
                    eq("D=29/02/2024", text);
                    return text.substring(2);
                }).from("Deadline", "Due"))
                .map(RowBind.field("created").format(dateFormat("uuuuMMdd")))
                .map(RowBind.field("start").format(dateFormat("HH.mm")))
                .map(RowBind.field("name").convert(String::trim))
                .globalConverter((text, header) -> {
                    seen.add(header);
                    if ("ID".equals(header)) {
                        eq(" #42 ", text);
                        return text.trim().substring(1);
                    }
                    return text;
                });
        Event event = reader.readAll().get(0);
        eq(42L, event.id);
        eq(LocalDate.of(2024, 2, 29), event.due);
        eq(LocalDateTime.of(2024, 12, 1, 0, 0), event.created);
        eq(LocalTime.of(19, 5), event.start);
        eq("Chris", event.name);
        java.util.Collections.sort(seen);
        eq(Arrays.asList("Created", "ID", "Start"), seen);
        expect(IllegalArgumentException.class, () -> reader.headerRow(0), "positive");

        write(file, "Due (old),\" DUE\n (New)\",Name\nbad,value=31/12/2026,abc");
        RowBind<Event> mixed = RowBind.read(file, Event.class).ignoreWhitespace(true)
                .map(RowBind.field("due").prefix().duplicates(LAST).format(dateFormat("dd/MM/yyyy")).from("due"))
                .globalConverter((text, header) -> {
                    if ("Name".equals(header)) return "global-" + text;
                    eq(" DUE\n (New)", header);
                    return text.substring(6);
                });
        Event first = mixed.read(1).get(0);
        eq(LocalDate.of(2026, 12, 31), first.due);
        eq("global-abc", first.name);
        mixed.map(RowBind.field("due").prefix().duplicates(LAST).format(dateFormat("yyyyMMdd")).convert(text -> "20240229").from("Due"));
        mixed.globalConverter((text, header) -> {
            eq("Name", header);
            return "new-" + text;
        });
        eq("new-abc", mixed.read(1).get(0).name);
        eq(LocalDate.of(2024, 2, 29), mixed.read(1).get(0).due);
        eq("initial", mixed.map(RowBind.field("name").convert(text -> null)).read(1).get(0).name);
        eq("initial", mixed.map(RowBind.field("name").convert(text -> "")).read(1).get(0).name);
        mixed.map(RowBind.field("name").convert(text -> { throw new IllegalStateException("bad name"); }));
        expect(IllegalArgumentException.class, mixed::readAll, "Row 2, column 3, field name");
        write(file, "Name\nabc");
        RowBind<Event> cached = RowBind.read(file, Event.class);
        eq("abc", cached.readAll().get(0).name);
        eq("ABC", cached.globalConverter((v, h) -> v.toUpperCase()).readAll().get(0).name);
        eq("abc!", cached.globalConverter((v, h) -> v + "!").readAll().get(0).name);
        expect(IllegalArgumentException.class, () -> cached.map(RowBind.field("name").format(dateFormat("yyyy"))).readAll(), "Date format");

        write(file, "due,created\n20260229,2026/12/01 09:14");
        RowBind<Event> dates = RowBind.read(file, Event.class)
                .map(RowBind.field("due").format(dateFormat("yyyyMMdd")))
                .map(RowBind.field("created").format(DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm")));
        expect(IllegalArgumentException.class, dates::readAll, "Row 2, column 1, field due");
        write(file, "due,created\n20260228,2026/12/01 09:14");
        eq(LocalDateTime.of(2026, 12, 1, 9, 14), dates.readAll().get(0).created);
    }

    private static void batches(Path file) throws Exception {
        write(file, "id\n1\n2\n3\n4\n5\n6\n");
        RowBind<Item> reader = RowBind.read(file, Item.class).batchSize(2);
        List<List<Item>> batches = new ArrayList<>();
        eq(5L, reader.limit(5).forEachBatch(batches::add));
        eq(3, batches.size());
        eq(2, batches.get(0).size());
        eq(1L, batches.get(0).get(0).id);
        eq(5L, batches.get(2).get(0).id);
        eq(1, batches.get(2).size());
        eq(4L, reader.forEachBatch(batch -> batch.get(0).id < 3));
        eq(3L, reader.forEach(i -> i.id != 3));
        eq(2, reader.read(2).size());
        eq(5, reader.readAll().size());
        eq(0L, reader.limit(0).forEach(i -> { throw new AssertionError(); }));
        expect(IllegalArgumentException.class, () -> reader.batchSize(0), "positive");
    }

    private static void excel(Path file) throws Exception {
        Fixtures.workbook(file, 12000, false);
        RowBind<Item> r = RowBind.read(file, Item.class);
        eq(12000L, r.forEachBatch(5000, b -> true));
        eq(5000L, r.forEachBatch(5000, b -> false));
        eq("名字-1", r.sheet("Users").read(1).get(0).name);
        expect(IOException.class, () -> r.sheet(1).read(4), "明细!AA4");
        List<Item> items = r.allowFormulas(true).read(4);
        eq(7L, items.get(0).id);
        eq(LocalDateTime.of(1900, 3, 1, 12, 0), items.get(0).date);
        eq("名字-12000", items.get(0).name);
        eq("名字-1", items.get(1).name);
        eq("名字-11999", items.get(2).name);
        eq("A&\rB", items.get(3).name);
        eq(0L, items.get(1).id);
        eq(null, items.get(1).date);
        eq(1L, r.sheet("明细").forEach(i -> false));
        eq(4L, r.forEachBatch(2, b -> b.get(0).name.equals("名字-12000")));
        // The deliberately broken fifth record must only fail a full scan.
        expect(IOException.class, r::readAll, "Missing shared string");
        expect(IllegalStateException.class, () -> r.forEach(i -> { throw new IllegalStateException("callback"); }), "callback");
        eq(2L, r.sheet(0).read(2).get(1).id);
        expect(IllegalArgumentException.class, () -> r.sheet("absent").readAll(), "Worksheet");
        expect(IllegalArgumentException.class, () -> r.sheet(2).readAll(), "Worksheet");
        Fixtures.workbook(file, 10, true);
        eq(LocalDateTime.of(1904, 3, 2, 12, 0), r.sheet(1).read(1).get(0).date);
        RowBind<Event> book = RowBind.read(file, Event.class).sheet("明细").allowFormulas(true)
                .map(RowBind.field("due").format(dateFormat("dd-MM-yyyy")).convert(v -> {
                    eq("61.5", v);
                    return "25-12-2026";
                }).from("date"))
                .globalConverter((v, h) -> {
                    if ("date".equals(h)) throw new AssertionError("Local converter should win");
                    return v;
                });
        eq(LocalDate.of(2026, 12, 25), book.read(1).get(0).due);
        eq("名字-1", RowBind.read(file, Event.class).sheet(1).allowFormulas(true).headerRow(4)
                .map("name", "名字-10").read(1).get(0).name);
        expect(IllegalArgumentException.class, () -> book.headerRow(3).read(1), "Missing header row 3");
        eq("_x0041_", Xml.unescape("_x005F_x0041_"));
    }

    private static void formulas(Path file) throws Exception {
        RowBind<Item> reader = RowBind.read(file, Item.class).sheet(1);
        // Unmapped B4 is still checked, including for header previews.
        Fixtures.workbook(file, 3, false, "<c t=\"e\"><f>1/0</f><v>#DIV/0!</v></c>");
        expect(IOException.class, () -> reader.read(1), "明细!B4");
        reader.allowFormulas(true);
        expect(IOException.class, () -> reader.read(1), "#DIV/0!");
        for (String invalid : Arrays.asList("<c><f>6+1</f></c>", "<c><f/><v/></c>",
                "<c t=\"b\"><f/><v>4</v></c>", "<c><f/><v>NaN</v></c>",
                "<c t=\"str\"><f/></c>", "<c t=\"s\"><f/><v>999</v></c>")) {
            Fixtures.workbook(file, 3, false, invalid);
            expect(IOException.class, () -> reader.read(1), "明细!B4");
        }
        Fixtures.workbook(file, 3, false, "<c r=\"AA4\" t=\"str\"><f t=\"shared\" si=\"1\"/><v>31</v></c>");
        eq(31L, reader.read(1).get(0).id);
        expect(IOException.class, () -> reader.allowFormulas(false).read(1), "disabled");
        Fixtures.workbook(file, 3, false, "<c t=\"str\"><f/><v/></c><c t=\"b\"><f/><v>0</v></c>");
        eq(1, reader.allowFormulas(true).read(1).size());
        Fixtures.workbook(file, 3, false,
                "<c r=\"AA4\" t=\"str\"><v>1<![CDATA[2]]><!--split-->&#51;</v></c>");
        eq(123L, reader.read(1).get(0).id);
        // Even a row with only unmapped inline rich text must be delivered.
        eq(4L, RowBind.read(file, Base.class).sheet(1).limit(4).forEach(item -> true));
    }

    static class NumericFields {
        long id = -1;
        Long boxed;
        int small;
        Integer boxedInt;
        short narrow;
        Short boxedShort;
        byte tiny;
        Byte boxedByte;
    }

    private static void spoolMatrix(Path xlsx, Path xlsb) throws Exception {
        String large = new String(new char[70000]).replace((char)0,'甲');
        java.util.Random indices = new java.util.Random(17);
        try (io.github.chrislee0.rowbind.internal.storage.StringStore store =
                     new io.github.chrislee0.rowbind.internal.storage.StringStore(() -> {},Long.MAX_VALUE)) {
            for (int i = 0; i < 7000; i++) {
                store.add(i == 4 ? large : i%7==0 ? "" : "🌟"+i);
                if (i%83==0) {
                    int id = indices.nextInt(i+1);
                    String wanted = id == 4 ? large : id%7==0 ? "" : "🌟"+id;
                    eq(wanted.length(),store.length(id));
                    eq(wanted,store.get(id));
                }
            }
            eq(large,store.get(4));
            eq("🌟6999",store.get(6999));
            expect(IOException.class,() -> store.get(7000),"index");
            expect(IOException.class,() -> store.length(-1),"index");
        }
        Fixtures.workbook(xlsx,4,false,"<c r=\"AA4\" t=\"s\"><v>9999</v></c>");
        expect(IOException.class,() -> RowBind.read(xlsx,SerialDateOnly.class).sheet(1).read(1),"shared string");
        BinaryFixtures.workbook(xlsb,8,false);
        for (Path file : Arrays.asList(xlsx,xlsb)) {
            eq(1L,RowBind.read(file,Base.class).sharedStrings(RowBind.Storage.DISK,0).read(1).get(0).id);
            expect(IOException.class,() -> RowBind.read(file,Base.class)
                    .limits(new ReadLimits(32,128,128,64,1000000,1))
                    .sharedStrings(RowBind.Storage.DISK,0).read(1),"temporary");
        }
    }

    static class SerialDateOnly { LocalDateTime date; }

    private static void csvSlices(Path csv) throws Exception {
        String pad = new String(new char[32753]).replace('\0','z');
        write(csv,"text,id\n"+pad+",\"-9223372036854775808\"\nx,+3\nx,2e2\nx,\"0002\"\nx,9223372036854775807");
        List<Base> rows = RowBind.read(csv,Base.class).readAll();
        int i=0;
        for (long n : new long[]{Long.MIN_VALUE,3,200,2,Long.MAX_VALUE}) eq(n,rows.get(i++).id);
        write(csv,"id\n-0\n1.25\n3.2E+3\n-12.345678901234567\n");
        List<Floating> numbers = RowBind.read(csv,Floating.class).readAll();
        eq(-0.0,numbers.get(0).id);
        eq(1.25,numbers.get(1).id);
        eq(3200d,numbers.get(2).id);
        eq(-12.345678901234567,numbers.get(3).id);
        write(csv,"id\n1\n0\ntrue\nfalse\n");
        try (RowCursor<Object[]> c = RowBind.raw(csv).reusingCursor(new ProjectedColumn("id",Boolean.class))) {
            for (boolean b : new boolean[]{true,false,true,false}) eq(b,c.next()[0]);
        }
        write(csv,"id\n9223372036854775808\n12a\n\"1\"\"3\"\n-9223372036854775809\n");
        RowBind<Base> r = RowBind.read(csv,Base.class).errorPolicy(RowBind.ErrorPolicy.COLLECT);
        eq(0,r.readAll().size());
        eq("1\"3",r.report().samples.get(2).raw);
        eq(4L,r.report().errors);
    }

    private static void nativeXml(Path file) throws Exception {
        String prefix = "<c r=\"AA4\"><v>", suffix = "</v></c>";
        for (String s : Arrays.asList("1<!--a-->2<![CDATA[3]]>","9223372036854775807",
                "-9223372036854775808","2.0E2","0004")) {
            Fixtures.workbook(file,3,false,prefix+s+suffix);
            String text = s.startsWith("1<") ? "123" : s;
            long expected = new java.math.BigDecimal(text).longValueExact();
            eq(expected,RowBind.read(file,Base.class).sheet(1).read(1).get(0).id);
            try (RowCursor<Object[]> c = RowBind.raw(file).sheet(1).limit(1).reusingCursor(
                    new ProjectedColumn("id",Long.class),new ProjectedColumn("id",String.class))) {
                eq(Arrays.asList(expected,text),Arrays.asList(c.next()));
            }
        }
        for (String text : Arrays.asList("-0.0","0.123","1.234567890123456789","1.23E-5")) {
            Fixtures.workbook(file,3,false,prefix+text+suffix);
            eq(Double.parseDouble(text),RowBind.read(file,Floating.class).sheet(1).read(1).get(0).id);
        }
        for (String text : Arrays.asList("59.99999999999","61.00000015625","-0.25","45000.123456789123")) {
            Fixtures.workbook(file,3,false,prefix+text+suffix);
            eq(ProjectedColumn.decoder(LocalDateTime.class).decode(text,true,false),
                    RowBind.read(file,Serial.class).sheet(1).read(1).get(0).id);
        }
        Fixtures.workbook(file,3,false,prefix+"60"+suffix);
        expect(IllegalArgumentException.class,() -> RowBind.read(file,Serial.class).sheet(1).read(1),"Row 4");
        Fixtures.workbook(file,3,false,prefix+"9223372036854775808"+suffix);
        expect(IllegalArgumentException.class,() -> RowBind.read(file,Base.class).sheet(1).read(1),"column 27");
        Fixtures.workbook(file,3,false,prefix+"123"+suffix);
        eq(124L,RowBind.read(file,Base.class).sheet(1).map(RowBind.field("id").convert(v -> "124").from("ID")).read(1).get(0).id);
    }

    static class Floating { double id; }
    static class Serial { LocalDateTime id; }
    private static void nativeBinary(Path file) throws Exception {
        double[] numbers = {-0.0,1.25,-0.25,59.99999999999,60,61.5,45000.123456789,
                Math.nextUp(1.5),Math.nextDown(1.5),0.00000015625};
        BinaryFixtures.workbook(file,numbers.length,false,0,numbers);
        List<Floating> rows = RowBind.read(file,Floating.class).readAll();
        List<Serial> dates = RowBind.read(file,Serial.class).readAll();
        ProjectedColumn.Decoder decoder = ProjectedColumn.decoder(LocalDateTime.class);
        try (RowCursor<Object[]> cursor = RowBind.raw(file).reusingCursor(new ProjectedColumn("id",Double.class))) {
            for (int i=0;i<numbers.length;i++) {
                eq(numbers[i],rows.get(i).id);
                eq(numbers[i],cursor.next()[0]);
                eq(decoder.decode(Double.toString(numbers[i]),true,true),dates.get(i).id);
            }
        }
        try (RowCursor<Object[]> cursor = RowBind.raw(file).sheet(1).headerRow(3).allowFormulas(true)
                .limit(3).reusingCursor(new ProjectedColumn("ID",Double.class),
                        new ProjectedColumn("active",Boolean.class))) {
            eq(Arrays.asList(-9d,true),Arrays.asList(cursor.next()));
            eq(Arrays.asList(7d,null),Arrays.asList(cursor.next()));
            eq(Arrays.asList(null,true),Arrays.asList(cursor.next()));
        }
        expect(IllegalArgumentException.class,() -> decoder.decode("60.5",true,false),"fictitious");
    }

    private static void numericBinding(Path file) throws Exception {
        BinaryFixtures.workbook(file, 300, false);
        RowBind<NumericFields> numeric = RowBind.read(file, NumericFields.class)
                .map("boxed", "id").map("small", "id").map("boxedInt", "id")
                .map("narrow", "id").map("boxedShort", "id")
                .map("tiny", "id").map("boxedByte", "id");
        List<NumericFields> first = numeric.read(2);
        eq(1L, first.get(0).id);
        eq(2L, first.get(1).id);
        eq(Long.valueOf(2), first.get(1).boxed);
        eq(2, first.get(1).small);
        eq(Integer.valueOf(2), first.get(1).boxedInt);
        eq((short)2, first.get(1).narrow);
        eq(Short.valueOf((short)2), first.get(1).boxedShort);
        eq((byte)2, first.get(1).tiny);
        eq(Byte.valueOf((byte)2), first.get(1).boxedByte);
        // Overflow must use the existing error policies and exact source text.
        expect(IllegalArgumentException.class, numeric::readAll, "Row 129");
        List<NumericFields> skipped = numeric.errorPolicy(RowBind.ErrorPolicy.SKIP_ROW).readAll();
        eq(127, skipped.size());
        eq("128", numeric.report().samples.get(0).raw);
        eq(300, numeric.errorPolicy(RowBind.ErrorPolicy.USE_DEFAULT).readAll().size());
        // One textual consumer of the same column disables the integer shortcut for that slot.
        RowBind<Item> mixed = RowBind.read(file, Item.class).map(RowBind.field("name").convert(v -> "id-" + v).from("id"));
        eq("id-2", mixed.read(2).get(1).name);
        eq(2L, mixed.read(2).get(1).id);
        eq(11L, RowBind.read(file, Base.class).map(RowBind.field("id").convert(v -> v + "1")).read(1).get(0).id);
        eq("2", RowBind.raw(file).read(2).get(1).text(0));
        double[] ids = {9007199254740991d,-9007199254740991d,0d,1.25,9007199254740992d};
        BinaryFixtures.workbook(file,ids.length,false,0,ids);
        RowBind<Base> real = RowBind.read(file,Base.class).errorPolicy(RowBind.ErrorPolicy.COLLECT);
        List<Base> exact = real.readAll();
        eq(9007199254740991L,exact.get(0).id);
        eq(-9007199254740991L,exact.get(1).id);
        eq(0L,exact.get(2).id);
        eq("1.25",real.report().samples.get(0).raw);
        eq(Double.toString(ids[4]),RowBind.raw(file).readAll().get(4).text(0));
        eq(1L,RowBind.read(file,Base.class).globalConverter((header,text) -> "1").read(1).get(0).id);
        // Negative integer and missing/other cell types must not retain a prior row's value.
        List<Item> details = RowBind.read(file, Item.class).sheet(1).headerRow(3)
                .allowFormulas(true).read(3);
        eq(-9L, details.get(0).id);
        eq(7L, details.get(1).id);
        eq(0L, details.get(2).id);
    }

    private static void binary(Path file) throws Exception {
        BinaryFixtures.workbook(file, 12000, false);
        RowBind<Item> reader = RowBind.read(file, Item.class);
        eq(12000L, reader.forEachBatch(5000, b -> true));
        eq(5000L, reader.forEachBatch(5000, b -> false));
        eq("名字-1", reader.sheet("Users").read(1).get(0).name);
        reader.sheet("明细").headerRow(3);
        eq(1L, reader.forEach(row -> false));
        expect(IOException.class, reader::readAll, "明细!AA5");
        List<Item> items = reader.sheet(1).allowFormulas(true).read(3);
        eq("名字-12000", items.get(0).name);
        eq(-9L, items.get(0).id);
        eq(true, items.get(0).active);
        eq(LocalDateTime.of(1904, 3, 2, 12, 0), items.get(0).date);
        eq("名字-1", items.get(1).name);
        eq(7L, items.get(1).id);
        eq("text🌟", items.get(2).name);
        eq(true, items.get(2).active);
        eq(0L, items.get(2).id);
        eq(3L, RowBind.read(file, Base.class).sheet(1).headerRow(3).allowFormulas(true)
                .limit(3).forEach(item -> true));
        expect(IOException.class, reader::readAll, "明细!D7: Excel error #DIV/0!");
        BinaryFixtures.workbook(file, 3, true);
        expect(IOException.class, reader::readAll, "明细!D7");
        eq("名字-3!", reader.map(RowBind.field("name").convert(s -> s + "!").from("Name")).read(1).get(0).name);
    }

    private static void write(Path file, String text) throws IOException {
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    private interface Attempt { void run() throws Exception; }

    private static void expect(Class<? extends Exception> type, Attempt action, String contains) throws Exception {
        try {
            action.run();
        } catch (Exception e) {
            if (!type.isInstance(e) || !e.getMessage().contains(contains)) throw e;
            checks++;
            return;
        }
        throw new AssertionError("Expected " + type.getSimpleName() + " containing " + contains);
    }

    private static void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError(expected + " != " + actual);
        checks++;
    }
}
