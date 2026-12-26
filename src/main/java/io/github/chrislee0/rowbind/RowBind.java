package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Reusable configuration for one input file. Each terminal operation opens its
 * own streams and starts at the beginning. Configure and use on one thread.
 */
public final class RowBind<T> {
    public enum Duplicate { ERROR, FIRST, LAST }
    private enum Format { CSV, XLSX, XLSB }

    private final Path file;
    private final Format format;
    private final Mapping<T> mapping;
    private Charset charset = StandardCharsets.UTF_8;
    private int sheetIndex;
    private String sheetName;
    private int batchSize = 1000;
    private long limit = Long.MAX_VALUE;
    private long headerRow = 1;
    private boolean reading;
    public enum Storage { MEMORY, DISK, HYBRID, AUTO }
    public enum FormulaPolicy { REJECT, CACHED_VALUE, FORMULA_TEXT }
    public enum ErrorPolicy { FAIL_FAST, SKIP_ROW, USE_NULL, USE_DEFAULT, COLLECT }

    Runnable check;
    Storage storage = Storage.AUTO;
    FormulaPolicy formulas = FormulaPolicy.REJECT;
    ErrorPolicy policy = ErrorPolicy.FAIL_FAST;
    ReadLimits limits = ReadLimits.defaults();
    long budget = 1L << 20, threshold, interval = 10000, millis = 1000;
    int retention = 100;
    java.util.function.Consumer<ReadReport> listener;
    private ReadReport last;

    public static RowBind<RowView> raw(Path file) { return new RowBind<>(file,RowView.class); }
    /** Zone for java.util.Date fields and projections. Defaults to the system zone at reader creation. */
    public RowBind<T> timeZone(ZoneId zone) {
        mutable();
        mapping.timeZone(Objects.requireNonNull(zone,"zone"));
        return this;
    }

    public RowBind<T> cancellationCheck(Runnable callback) { mutable(); check = Objects.requireNonNull(callback); return this; }
    public RowBind<T> limits(ReadLimits value) { mutable(); limits = Objects.requireNonNull(value); return this; }
    public RowBind<T> sharedStrings(Storage mode, long bytes) {
        mutable();
        if (bytes < 0) throw new IllegalArgumentException("Negative budget");
        storage = Objects.requireNonNull(mode);
        budget = bytes;
        return this;
    }
    public RowBind<T> normalizeUnicode(java.text.Normalizer.Form form) {
        mutable();
        mapping.normalizeUnicode(form);
        return this;
    }
    public RowBind<T> formulaPolicy(FormulaPolicy value) { mutable(); formulas = Objects.requireNonNull(value); return this; }
    public RowBind<T> errorPolicy(ErrorPolicy value) { mutable(); policy = Objects.requireNonNull(value); return this; }
    public RowBind<T> errorLimits(int retained, long failAt) {
        mutable();
        if (retained < 0 || failAt < 0) throw new IllegalArgumentException("Invalid error limits");
        retention = retained;
        threshold = failAt;
        return this;
    }
    public RowBind<T> progress(long rows, long milliseconds, java.util.function.Consumer<ReadReport> listener) {
        mutable();
        if (rows < 1 || milliseconds < 1) throw new IllegalArgumentException("Invalid progress interval");
        this.listener = Objects.requireNonNull(listener);
        interval = rows;
        millis = milliseconds;
        return this;
    }
    public ReadReport report() { return last; }
    private final boolean raw;

    private RowBind(Path file, Class<T> type) {
        this.file = Objects.requireNonNull(file, "file");
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".csv")) format = Format.CSV;
        else if (name.endsWith(".xlsx")) format = Format.XLSX;
        else if (name.endsWith(".xlsb")) format = Format.XLSB;
        else throw new IllegalArgumentException("Expected .xlsx, .xlsb or .csv: " + file);
        raw = type == RowView.class;
        mapping = new Mapping<>(type,raw);
    }

    public static <T> RowBind<T> read(Path file, Class<T> type) {
        return new RowBind<>(file, type);
    }

    /** Opt in to valid cached Excel formula results. Never executes formulas. CSV is unaffected. */
    public RowBind<T> allowFormulas(boolean enabled) {
        mutable();
        formulas = enabled ? FormulaPolicy.CACHED_VALUE : FormulaPolicy.REJECT;
        return this;
    }

    /** Select by zero-based worksheet index in workbook order. */
    public RowBind<T> sheet(int index) {
        mutable();
        checkExcel();
        if (index < 0) throw new IllegalArgumentException("Negative sheet index");
        sheetIndex = index;
        sheetName = null;
        return this;
    }

    public RowBind<T> sheet(String name) {
        mutable();
        checkExcel();
        sheetName = Objects.requireNonNull(name, "name");
        return this;
    }

    private void checkExcel() {
        if (format == Format.CSV) throw new IllegalStateException("CSV has no worksheets");
    }

    public RowBind<T> charset(Charset charset) {
        mutable();
        if (format != Format.CSV) throw new IllegalStateException("charset applies only to CSV");
        this.charset = Objects.requireNonNull(charset, "charset");
        return this;
    }

    /** One-based Excel row number or CSV logical record number. */
    public RowBind<T> headerRow(long number) {
        mutable();
        if (number < 1) throw new IllegalArgumentException("headerRow must be positive");
        headerRow = number;
        return this;
    }

    public RowBind<T> caseSensitive(boolean enabled) {
        mutable();
        mapping.caseSensitive(enabled);
        return this;
    }

    public RowBind<T> ignoreWhitespace(boolean enabled) {
        mutable();
        mapping.ignoreWhitespace(enabled);
        return this;
    }

    public RowBind<T> prefix(boolean enabled) {
        mutable();
        mapping.prefix(enabled);
        return this;
    }

    public RowBind<T> duplicates(Duplicate policy) {
        mutable();
        mapping.duplicates(policy);
        return this;
    }

    /** Called with unmodified text and the actual header unless a field converter is set. */
    public RowBind<T> globalConverter(BiFunction<String, String, String> converter) {
        mutable();
        mapping.globalConverter(Objects.requireNonNull(converter, "converter"));
        return this;
    }

    /** Strict local date/time pattern, supporting year-of-era patterns such as yyyy-MM-dd. */
    public static DateTimeFormatter dateFormat(String pattern) {
        return new DateTimeFormatterBuilder().appendPattern(pattern)
                .parseDefaulting(ChronoField.ERA, 1)
                .toFormatter().withResolverStyle(ResolverStyle.STRICT);
    }

    /** Match ordered, required headers. */
    public RowBind<T> map(String field, String... headers) {
        mutable();
        mapping.add(field, null, false, headers, null, null);
        return this;
    }

    public RowBind<T> map(String field, Duplicate policy, String... headers) {
        mutable();
        mapping.add(field, Objects.requireNonNull(policy, "policy"), false, headers, null, null);
        return this;
    }

    /** Convert raw text before type conversion. Omit headers to match the field name. */
    public RowBind<T> map(String field, Function<String, String> converter, String... headers) {
        mutable();
        mapping.add(field, null, false, headers,
                null, Objects.requireNonNull(converter, "converter"));
        return this;
    }

    public RowBind<T> map(String field, Duplicate policy, Function<String, String> converter, String... headers) {
        mutable();
        mapping.add(field, Objects.requireNonNull(policy, "policy"), false, headers,
                null, Objects.requireNonNull(converter, "converter"));
        return this;
    }

    /** Parse date/time text after any global conversion. */
    public RowBind<T> map(String field, DateTimeFormatter format, String... headers) {
        mutable();
        mapping.add(field, null, false, headers,
                Objects.requireNonNull(format, "format"), null);
        return this;
    }

    public RowBind<T> map(String field, Duplicate policy, DateTimeFormatter format, String... headers) {
        mutable();
        mapping.add(field, Objects.requireNonNull(policy, "policy"), false, headers,
                Objects.requireNonNull(format, "format"), null);
        return this;
    }

    /** Apply only the field converter, then parse the resulting date/time text. */
    public RowBind<T> map(String field, DateTimeFormatter format, Function<String, String> converter,
                          String... headers) {
        mutable();
        mapping.add(field, null, false, headers,
                Objects.requireNonNull(format, "format"), Objects.requireNonNull(converter, "converter"));
        return this;
    }

    public RowBind<T> map(String field, Duplicate policy, DateTimeFormatter format,
                          Function<String, String> converter, String... headers) {
        mutable();
        mapping.add(field, Objects.requireNonNull(policy, "policy"), false, headers,
                Objects.requireNonNull(format, "format"), Objects.requireNonNull(converter, "converter"));
        return this;
    }

    /** Match ordered, required prefixes. */
    public RowBind<T> mapPrefix(String field, String... prefixes) {
        mutable();
        mapping.add(field, null, true, prefixes, null, null);
        return this;
    }

    public RowBind<T> mapPrefix(String field, Duplicate policy, String... prefixes) {
        mutable();
        mapping.add(field, Objects.requireNonNull(policy, "policy"), true, prefixes, null, null);
        return this;
    }

    /** Convert raw text before type conversion. Omit prefixes to match the field name. */
    public RowBind<T> mapPrefix(String field, Function<String, String> converter, String... prefixes) {
        mutable();
        mapping.add(field, null, true, prefixes,
                null, Objects.requireNonNull(converter, "converter"));
        return this;
    }

    public RowBind<T> mapPrefix(String field, Duplicate policy, Function<String, String> converter,
                                String... prefixes) {
        mutable();
        mapping.add(field, Objects.requireNonNull(policy, "policy"), true, prefixes,
                null, Objects.requireNonNull(converter, "converter"));
        return this;
    }

    /** Parse date/time text after any global conversion. */
    public RowBind<T> mapPrefix(String field, DateTimeFormatter format, String... prefixes) {
        mutable();
        mapping.add(field, null, true, prefixes,
                Objects.requireNonNull(format, "format"), null);
        return this;
    }

    public RowBind<T> mapPrefix(String field, Duplicate policy, DateTimeFormatter format, String... prefixes) {
        mutable();
        mapping.add(field, Objects.requireNonNull(policy, "policy"), true, prefixes,
                Objects.requireNonNull(format, "format"), null);
        return this;
    }

    /** Apply only the field converter, then parse the resulting date/time text. */
    public RowBind<T> mapPrefix(String field, DateTimeFormatter format, Function<String, String> converter,
                                String... prefixes) {
        mutable();
        mapping.add(field, null, true, prefixes,
                Objects.requireNonNull(format, "format"), Objects.requireNonNull(converter, "converter"));
        return this;
    }

    public RowBind<T> mapPrefix(String field, Duplicate policy, DateTimeFormatter format,
                                Function<String, String> converter, String... prefixes) {
        mutable();
        mapping.add(field, Objects.requireNonNull(policy, "policy"), true, prefixes,
                Objects.requireNonNull(format, "format"), Objects.requireNonNull(converter, "converter"));
        return this;
    }

    public RowBind<T> batchSize(int size) {
        mutable();
        if (size < 1) throw new IllegalArgumentException("batchSize must be positive");
        batchSize = size;
        return this;
    }

    /** Cap subsequent operations, excluding the header and blank records. */
    public RowBind<T> limit(long rows) {
        mutable();
        if (rows < 0) throw new IllegalArgumentException("Negative row limit");
        limit = rows;
        return this;
    }

    /** Materialize all rows within the configured limit. Use callbacks for large files. */
    public List<T> readAll() throws IOException {
        return read(limit);
    }

    /** Materialize at most the first n rows without changing the configured limit. */
    public List<T> read(long n) throws IOException {
        if (n < 0) throw new IllegalArgumentException("Negative row count");
        List<T> result = new ArrayList<>();
        scan(Math.min(limit, n), row -> result.add(owned(row)));
        return result;
    }

    /** Return false from the callback to stop. Returns the number of delivered rows. */
    public long forEach(Predicate<? super T> action) throws IOException {
        return scan(limit, Objects.requireNonNull(action));
    }

    /** Save all accepted rows using the configured batch size. */
    public <E extends Exception> long saveBatches(BatchWriter<T,E> writer) throws IOException, E {
        return saveBatches(batchSize,writer);
    }

    /** Deliver distinct, nonempty batches, including the final partial batch, to a caller-owned sink. */
    public <E extends Exception> long saveBatches(int size, BatchWriter<T,E> writer) throws IOException, E {
        Objects.requireNonNull(writer,"writer");
        return this.<E>scanBatches(size,batch -> {
            writer.write(batch);
            return true;
        });
    }

    public long forEachBatch(Predicate<? super List<T>> action) throws IOException {
        return forEachBatch(batchSize, action);
    }

    /** Delivers distinct lists, including a final partial batch on success or limit. */
    public long forEachBatch(int size, Predicate<? super List<T>> action) throws IOException {
        Objects.requireNonNull(action);
        return scanBatches(size,action::test);
    }

    @FunctionalInterface
    private interface BatchAction<T,E extends Exception> {
        boolean test(List<T> batch) throws E;
    }

    private <E extends Exception> long scanBatches(int size, BatchAction<T,E> action) throws IOException, E {
        if (size < 1) throw new IllegalArgumentException("Batch size must be positive");
        try (ScanSession<T> cursor = open(limit)) {
            try {
                List<T> batch = new ArrayList<>(Math.min(size,8192));
                while (cursor.advance(false)) {
                    batch.add(owned(cursor.get()));
                    if (batch.size() == size) {
                        if (!deliver(cursor,batch,action)) {
                            cursor.completeBatch(false);
                            return cursor.scan.accepted;
                        }
                        batch = new ArrayList<>(Math.min(size,8192));
                    }
                }
                cursor.completeBatch(batch.isEmpty() || deliver(cursor,batch,action));
            } catch (Exception | Error e) {
                cursor.fail(e);
                throw e;
            }
            return cursor.scan.accepted;
        }
    }

    private <E extends Exception> boolean deliver(ScanSession<T> cursor, List<T> batch, BatchAction<T,E> action) throws E {
        cursor.scan.checkpoint();
        boolean more = action.test(batch);
        cursor.scan.checkpoint();
        return more;
    }

    @SuppressWarnings("unchecked")
    private T owned(T row) { return raw ? (T)((RowView)row).snapshot() : row; }

    private void mutable() {
        if (reading) throw new IllegalStateException("Cannot configure an active reader");
    }

    /** Open a single-pass iterator. A raw view expires on the next lookahead or close. */
    public RowCursor<T> cursor() throws IOException { return new RowCursor<>(open(limit)); }

    /**
     * Open a typed projection on a raw reader. Every result aliases one array owned by
     * this cursor. Consume or clone it before the next hasNext/next, including in transforms.
     */
    public RowCursor<Object[]> reusingCursor(ProjectedColumn... columns) throws IOException {
        if (!raw) throw new IllegalStateException("A projected cursor requires RowBind.raw");
        ProjectedColumn[] fields = columns.clone();
        if (fields.length == 0) throw new IllegalArgumentException("Missing projected columns");
        for (ProjectedColumn field : fields) Objects.requireNonNull(field,"projected column");
        return new RowCursor<>(open(limit,header -> mapping.project(header,fields)));
    }

    private ScanSession<T> open(long maximum) throws IOException {
        return open(maximum,raw ? null : mapping::compile);
    }

    private <R> ScanSession<R> open(long maximum, Mapping.Compiler<R> compiler) throws IOException {
        if (reading) throw new IllegalStateException("Recursive read on the same reader");
        reading = true;
        last = null;
        RowScan<R> scan = new RowScan<>(this,compiler,headerRow,format != Format.CSV);
        try {
            scan.checkpoint();
            RowSource source = maximum == 0 ? null : format == Format.CSV
                ? new Csv(file,charset,scan) : Excel.open(file,format==Format.XLSB,sheetIndex,sheetName,scan);
            return new ScanSession<>(scan,source,maximum,report -> { last=report; reading=false; });
        } catch (IOException | RuntimeException | Error e) {
            reading = false;
            if (scan.cancelled != null) throw scan.cancelled;
            throw e;
        }
    }
    private long scan(long maximum, Predicate<? super T> action) throws IOException {
        try (ScanSession<T> cursor = open(maximum)) {
            while (cursor.advance(true)) {
                boolean more;
                try { more = action.test(cursor.get()); }
                catch (RuntimeException | Error ex) { cursor.fail(ex); throw ex; }
                if (!more) {
                    cursor.finish(ReadReport.Reason.CALLBACK_STOP);
                    break;
                }
            }
            return cursor.scan.accepted;
        }
    }
}
