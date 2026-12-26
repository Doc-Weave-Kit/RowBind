package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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

    final Path file;
    private final Format format;
    private final Mapping<T> mapping;
    private Charset charset = StandardCharsets.UTF_8;
    private int sheetIndex;
    private String sheetName;
    private int batchSize = 1000;
    private long limit = Long.MAX_VALUE;
    private long headerRow = 1;
    private volatile boolean reading;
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
    private volatile ReadReport last;

    public static RowBind<RowView> raw(File file) { return raw(file.toPath()); }
    public static <T> RowBind<T> read(File file, Class<T> type) { return read(file.toPath(),type); }
    public static RowBind<Object[]> arrays(File file, ProjectedColumn... columns) {
        return arrays(file.toPath(),columns);
    }

    @FunctionalInterface
    public interface InputAction<R,E extends Exception> { R read(Path staged) throws E; }

    /** Borrow input. The staged path and all its cursors must stay within the callback. */
    public static <R,E extends Exception> R withInput(InputStream input, String suffix, long maxBytes,
            InputAction<R,E> action) throws IOException,E {
        if (!(".csv".equals(suffix) || ".xlsx".equals(suffix) || ".xlsb".equals(suffix)) || maxBytes<1)
            throw new IllegalArgumentException("Expected .csv, .xlsx or .xlsb and a positive size limit");
        Objects.requireNonNull(input);
        Objects.requireNonNull(action);
        Path file = Files.createTempFile("rowbind-",suffix);
        try (java.io.Closeable cleanup = () -> Files.deleteIfExists(file)) {
            try (java.io.OutputStream out = Files.newOutputStream(file)) {
                byte[] block = new byte[32768];
                while (true) {
                    CancellationToken.checkInterrupt();
                    int n = input.read(block);
                    if (n<0) break;
                    if (n==0 || n>maxBytes) throw new IOException("Input stalled or exceeded size limit");
                    out.write(block,0,n);
                    maxBytes -= n;
                }
            }
            return action.read(file);
        }
    }

    public static RowBind<RowView> raw(Path file) { return new RowBind<>(file,RowView.class); }
    /** Zone for java.util.Date fields and projections. Defaults to the system zone at reader creation. */
    public synchronized RowBind<T> timeZone(ZoneId zone) {
        mutable();
        mapping.timeZone(Objects.requireNonNull(zone,"zone"));
        return this;
    }

    public synchronized RowBind<T> cancellationCheck(Runnable callback) { mutable(); check = Objects.requireNonNull(callback); return this; }
    public synchronized RowBind<T> limits(ReadLimits value) { mutable(); limits = Objects.requireNonNull(value); return this; }
    public synchronized RowBind<T> sharedStrings(Storage mode, long bytes) {
        mutable();
        if (bytes < 0) throw new IllegalArgumentException("Negative budget");
        storage = Objects.requireNonNull(mode);
        budget = bytes;
        return this;
    }
    public synchronized RowBind<T> normalizeUnicode(java.text.Normalizer.Form form) {
        mutable();
        mapping.normalizeUnicode(form);
        return this;
    }
    public synchronized RowBind<T> formulaPolicy(FormulaPolicy value) { mutable(); formulas = Objects.requireNonNull(value); return this; }
    public synchronized RowBind<T> errorPolicy(ErrorPolicy value) { mutable(); policy = Objects.requireNonNull(value); return this; }
    public synchronized RowBind<T> errorLimits(int retained, long failAt) {
        mutable();
        if (retained < 0 || failAt < 0) throw new IllegalArgumentException("Invalid error limits");
        retention = retained;
        threshold = failAt;
        return this;
    }
    public synchronized RowBind<T> progress(long rows, long milliseconds, java.util.function.Consumer<ReadReport> listener) {
        mutable();
        if (rows < 1 || milliseconds < 1) throw new IllegalArgumentException("Invalid progress interval");
        this.listener = Objects.requireNonNull(listener);
        interval = rows;
        millis = milliseconds;
        return this;
    }
    public ReadReport report() { return last; }
    private final boolean raw;
    private ProjectedColumn[] projection;

    public static RowBind<Object[]> arrays(Path file, ProjectedColumn... columns) {
        if (columns.length == 0) throw new IllegalArgumentException("Missing projected columns");
        RowBind<Object[]> reader = new RowBind<>(file,Object[].class);
        reader.projection = columns.clone();
        for (ProjectedColumn c : reader.projection) Objects.requireNonNull(c);
        return reader;
    }

    public java.util.Optional<T> first() throws IOException {
        List<T> rows = read(1);
        return rows.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(rows.get(0));
    }

    public List<T> preview(int n) throws IOException { return read(n); }

    private RowBind(Path file, Class<T> type) {
        this.file = Objects.requireNonNull(file, "file");
        format = format(file);
        raw = type == RowView.class;
        mapping = new Mapping<>(type,raw || type == Object[].class);
    }

    private static Format format(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".csv")) return Format.CSV;
        else if (name.endsWith(".xlsx")) return Format.XLSX;
        else if (name.endsWith(".xlsb")) return Format.XLSB;
        else throw new IllegalArgumentException("Expected .xlsx, .xlsb or .csv: " + file);
    }

    private RowBind(Path path, RowBind<T> from) {
        file = path;
        format = format(path);
        raw = from.raw;
        mapping = new Mapping<>(from.mapping);
        projection = from.projection;
        charset = from.charset;
        sheetIndex = from.sheetIndex;
        sheetName = from.sheetName;
        batchSize = from.batchSize;
        limit = from.limit;
        headerRow = from.headerRow;
        check = from.check;
        storage = from.storage;
        formulas = from.formulas;
        policy = from.policy;
        limits = from.limits;
        budget = from.budget;
        threshold = from.threshold;
        interval = from.interval;
        millis = from.millis;
        retention = from.retention;
        listener = from.listener;
    }

    /** A frozen configuration. User-supplied callbacks must be safe for concurrent use. */
    public synchronized Function<Path,RowBind<T>> template() {
        mutable();
        RowBind<T> snapshot = new RowBind<>(file,this);
        return path -> new RowBind<>(path,snapshot);
    }

    public List<String> headers() throws IOException {
        try (ScanSession<RowView> session = open(Long.MAX_VALUE,null)) {
            session.scan.headerOnly = true;
            session.advance(false);
            return session.scan.headers();
        }
    }

    public List<String> sheetNames() throws IOException {
        checkExcel();
        RowBind<T> snapshot = template().apply(file);
        RowScan<T> scan = new RowScan<>(snapshot,null,snapshot.headerRow,true);
        scan.checkpoint();
        return Excel.names(file,format==Format.XLSB,scan);
    }

    public static <T> RowBind<T> read(Path file, Class<T> type) {
        if (type == Object[].class) throw new IllegalArgumentException("Use RowBind.arrays");
        return new RowBind<>(file, type);
    }

    /** Opt in to valid cached Excel formula results. Never executes formulas. CSV is unaffected. */
    public synchronized RowBind<T> allowFormulas(boolean enabled) {
        mutable();
        formulas = enabled ? FormulaPolicy.CACHED_VALUE : FormulaPolicy.REJECT;
        return this;
    }

    /** Select by zero-based worksheet index in workbook order. */
    public synchronized RowBind<T> sheet(int index) {
        mutable();
        checkExcel();
        if (index < 0) throw new IllegalArgumentException("Negative sheet index");
        sheetIndex = index;
        sheetName = null;
        return this;
    }

    public synchronized RowBind<T> sheet(String name) {
        mutable();
        checkExcel();
        sheetName = Objects.requireNonNull(name, "name");
        return this;
    }

    private void checkExcel() {
        if (format == Format.CSV) throw new IllegalStateException("CSV has no worksheets");
    }

    public synchronized RowBind<T> charset(Charset charset) {
        mutable();
        if (format != Format.CSV) throw new IllegalStateException("charset applies only to CSV");
        this.charset = Objects.requireNonNull(charset, "charset");
        return this;
    }

    /** One-based Excel row number or CSV logical record number. */
    public synchronized RowBind<T> headerRow(long number) {
        mutable();
        if (number < 1) throw new IllegalArgumentException("headerRow must be positive");
        headerRow = number;
        return this;
    }

    public synchronized RowBind<T> caseSensitive(boolean enabled) {
        mutable();
        mapping.caseSensitive(enabled);
        return this;
    }

    public synchronized RowBind<T> ignoreWhitespace(boolean enabled) {
        mutable();
        mapping.ignoreWhitespace(enabled);
        return this;
    }

    public synchronized RowBind<T> prefix(boolean enabled) {
        mutable();
        mapping.prefix(enabled);
        return this;
    }

    public synchronized RowBind<T> duplicates(Duplicate policy) {
        mutable();
        mapping.duplicates(policy);
        return this;
    }

    /** Called with unmodified text and the actual header unless a field converter is set. */
    public synchronized RowBind<T> globalConverter(BiFunction<String, String, String> converter) {
        mutable();
        mapping.globalConverter(Objects.requireNonNull(converter, "converter"));
        return this;
    }

    /** Strict local date/time pattern, supporting year-of-era patterns such as yyyy-MM-dd. */
    public static DateTimeFormatter dateFormat(String pattern) {
        return FixedDates.format(pattern);
    }

    /** DTOs only. Disable implicit field matches to select only map(field, headers) or field.from(...). */
    public synchronized RowBind<T> autoMapping(boolean enabled) {
        mutable();
        mapping.autoMapping(enabled);
        return this;
    }

    /** Exclude writable DTO fields by Java name. Exclusion always wins over map. */
    public synchronized RowBind<T> ignore(String... fields) {
        mutable();
        mapping.ignore(fields);
        return this;
    }

    /** Match ordered, required headers. */
    public synchronized RowBind<T> map(String field, String... headers) {
        mutable();
        mapping.add(field, null, false, headers, null, null, true);
        return this;
    }

    public static FieldSpec field(String name) { return new FieldSpec(name); }

    public static final class FieldSpec {
        private final String name;
        private String[] aliases;
        private Duplicate duplicate;
        private DateTimeFormatter format;
        private Function<String,String> converter;
        private boolean prefix, explicit;

        private FieldSpec(String name) {
            this.name = Objects.requireNonNull(name);
            aliases = new String[]{name};
        }
        public FieldSpec from(String... names) { aliases = names.clone(); explicit = true; return this; }
        public FieldSpec prefix() { prefix = true; return this; }
        public FieldSpec duplicates(Duplicate policy) { duplicate = Objects.requireNonNull(policy); return this; }
        public FieldSpec format(String pattern) { return format(dateFormat(pattern)); }
        public FieldSpec format(DateTimeFormatter value) { format = Objects.requireNonNull(value); return this; }
        public FieldSpec convert(Function<String,String> value) { converter = Objects.requireNonNull(value); return this; }
    }

    public synchronized RowBind<T> map(FieldSpec field) {
        mutable();
        mapping.add(field.name,field.duplicate,field.prefix,field.aliases,field.format,field.converter,field.explicit);
        return this;
    }

    public synchronized RowBind<T> batchSize(int size) {
        mutable();
        if (size < 1) throw new IllegalArgumentException("batchSize must be positive");
        batchSize = size;
        return this;
    }

    /** Cap subsequent operations, excluding the header and blank records. */
    public synchronized RowBind<T> limit(long rows) {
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
        return projectedCursor(false,columns);
    }

    /** Project on this raw reader with an independent array per row. Custom values are shallow. */
    public RowCursor<Object[]> projectedCursor(ProjectedColumn... columns) throws IOException {
        return projectedCursor(true,columns);
    }

    private RowCursor<Object[]> projectedCursor(boolean owned, ProjectedColumn[] columns) throws IOException {
        if (!raw) throw new IllegalStateException("A projected cursor requires RowBind.raw");
        ProjectedColumn[] fields = columns.clone();
        if (fields.length == 0) throw new IllegalArgumentException("Missing projected columns");
        for (ProjectedColumn field : fields) Objects.requireNonNull(field,"projected column");
        return new RowCursor<>(open(limit,header -> mapping.project(header,fields,owned)));
    }

    @SuppressWarnings("unchecked")
    private ScanSession<T> open(long maximum) throws IOException {
        if (projection != null) return (ScanSession<T>)open(maximum,header -> mapping.project(header,projection,true));
        return open(maximum,raw ? null : mapping::compile);
    }

    private <R> ScanSession<R> open(long maximum, Mapping.Compiler<R> compiler) throws IOException {
        synchronized (this) {
            if (reading) throw new IllegalStateException("Recursive read on the same reader");
            reading = true;
        }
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
