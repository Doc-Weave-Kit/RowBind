# Streaming API

[Mapping and converters](../README.md) · [中文](API.zh-CN.md) · [Performance](../benchmarks/README.md)

Each terminal operation creates a synchronous cursor. Configure the reader on one thread. Finish or close the current scan before switching worksheets. The reader owns its internal file, ZIP and temporary handles. It starts no background tasks.

```java
import io.github.chrislee0.rowbind.*;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CancellationException;

class Import {
    static void run(Path file, AtomicBoolean stop) throws Exception {
        RowBind<RowView> input = RowBind.raw(file)
            .sharedStrings(RowBind.Storage.AUTO, 1L << 20)
            .cancellationCheck(() -> {
                if (stop.get()) throw new CancellationException();
            });
        try (RowCursor<RowView> rows = input.cursor()) {
            while (rows.hasNext()) {
                RowView row = rows.next();
                long id = row.longValue(0);
                String name = row.text(1);
                // Bind these values to the current database record here.
            }
        }
        ReadReport report = input.report();
        System.out.println(report.reason + " " + report.accepted);
    }
}
```

## Cursor, transformation and database writes

[Both import paths with complete examples](IMPORT-GUIDE.md)

- `saveBatches(size, writer)` and `saveBatches(writer)` deliver distinct lists synchronously. The latter uses `batchSize`, default 1,000. `BatchWriter<T,E>` may throw checked exceptions. Failures stop the scan. Writer results are ignored. Use `forEachBatch` for a normal early stop. The application owns persistence transactions.
- `cursor().map(fn)` lazily maps one-to-one. `transform(factory)` also supports filtering and expansion. Both transfer ownership to the returned cursor.
- `RowBindBulkCopy.write` takes and closes the cursor. With a dedicated DataSource, commit once per file or per `commitEvery(n)` output rows. A borrowed Connection leaves transactions to the caller and rejects `commitEvery`.

### Bulk Copy stage order

Every transformation returns a new `RowBindBulkCopy`. Each `mapMapped` or `transformMapped` appends one stage in declaration order. A single `map` or `transform` is allowed only as the first transformation. Invalid ordering throws `IllegalStateException` at configuration time.

| Input to write | Initial conversion | Downstream stages |
|---|---|---|
| `Path` or `RowBind.raw(file)` | Typed column projection or a raw stage replacing it | All mapped stages in order |
| `write(target, reader, mapper)` | Caller mapper builds the arrays | Mapped stages only |
| `RowCursor<Object[]>` or `CursorFactory` | Caller supplies arrays | Mapped stages only |

The target can be a DataSource or Connection. Array inputs with a raw stage fail before opening a factory. An already supplied cursor is closed on rejection. `tryWrite(pool, path)` and `tryWrite(pool, factory)` follow the corresponding write rules and expose failures in `ImportReport.failure`. Each stage applies once. Configure columns before writing.

### Direct projection and validation

- `RowBindBulkCopy.into(table).columns(bigint("id").from("Record ID")).write(pool, file)` takes a Path or configured `RowBind.raw(file)` and also accepts a caller-owned Connection. Required headers default to destination names. `from` has no effect on caller-produced arrays.
- `RowBind.raw(file).projectedCursor(columns)` produces independent arrays with shallow custom values. Bulk Copy offers `mapMapped` for projected edits and `transformMapped` for lazy expansion. Both receive owned arrays in destination order and isolate supported mutable JDBC values.
- `RowBind.raw(file).reusingCursor(new ProjectedColumn("ID", Long.class))` returns a `RowCursor<Object[]>` with a single array per cursor. Even the next `hasNext` may overwrite it. Call `clone()` before retaining, queuing or buffering it. DTOs, raw snapshots and callback lists keep their existing ownership.
- Default `BASIC` checks non-null arrays and width. `NONE` skips structure and value checks. `STRICT` adds type, encoding, size and precision checks. File parsing, formula checks, schema declaration checks and conversion stay active. Maps share source checks. Each arbitrary transform checks cancellation before emitting an output.

### SQL Server column declarations

Use `.columns(varchar("owner", 100), varcharMax("details")).varcharCharset(charset)` to set the writer default for STRICT checks. The default is UTF-8. An explicit charset on either column wins. A new writer keeps all existing rules. CSV decoding is independent.

Use `Short` for `tinyint` (0–255) and `smallint`, `Boolean` for `bit`, `byte[]` for `varbinaryMax` and `Timestamp` for `datetime`. Legacy datetime rounds to 1/300 second on write. Keep `datetime2(name, scale)` for fixed fractional precision. See [declarations, validation and MAX memory use](IMPORT-GUIDE.md#varchar-encoding-and-sql-server-types).

### Cursor lifetime

The former boolean next()/get() pair is retired. cursor() returns a RowCursor implementing Iterator and AutoCloseable. Opening can throw IOException. Iteration and close wrap I/O errors in UncheckedIOException with the cause. Callback APIs retain checked IOException. Repeated hasNext() prefetches at most one row and can expire the previous RowView. Call snapshot() before lookahead if needed. After EOF hasNext() stays false and next() throws NoSuchElementException. Iterating after early close or failure raises IllegalStateException. Configuration changes during a scan fail fast.

Each transform invokes its factory once and can filter, buffer or expand. Use try-with-resources on the outermost cursor. Do not interleave upstream and downstream consumption. AutoCloseable stages close downstream first on explicit close, with cleanup failures suppressed on the primary exception. Limit and report count source rows including lookahead. Cancellation checks cover consecutive derived outputs. Long-running user code must check independently.

The [split example](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java) preserves empty tokens. The optional [SQL Server adapter](../rowbind-mssql/README.md) used directly as `IteratorBulkData` borrows the iterator. Map zero-based array positions to one-based driver ordinals. Use a separate connection, cursor and bulk copy per worker. Windows limit output rows. The application owns commit and rollback independently of driver batches.

```java
try (RowCursor<Object[]> rows = RowBind.read(path, RecordSplitIterator.SourceRecord.class)
        .cursor().transform(RecordSplitIterator::new)) {
    IteratorBulkData data = new IteratorBulkData(rows, columns);
    data.addMappings(bulk);
    bulk.writeToServer(data);
}
```

## Lifetime and termination

- `RowBind.read(path, Type.class)` and `RowBind.raw(path)` support cursor, forEach, forEachBatch, saveBatches, read(n) and readAll. A cursor starts before the first row. Call next() after hasNext() returns true. Closing is idempotent. Limit counts accepted nonempty rows. Callback false stops normally. A batch callback receives its own list, including the last partial batch.
- Raw views expire at the next advance or close. Call `snapshot()` to retain one. Batches and materialized results already own raw snapshots. Beans are distinct. readAll consumes memory proportional to results unless limited.
- RowView exposes headers, number, size, kind, text, longValue, decimal, booleanValue and dateTime. Physical row numbers are one-based. Cells are zero-based. A missing cell has no source value. Excel BLANK is present without a value. STRING may be empty. CSV fields are text. Bean mapping skips empty values and preserves existing field defaults. Fully empty records are skipped.
- Readers check thread interruption without clearing it. Use cancellationCheck(Runnable) for additional checks, including a shared CancellationToken. See [containers](CONTAINERS.md).
- `progress(10000, 1000, listener)` samples every 10,000 nonempty records or approximately one second, with time sampled every 256 records. `report()` includes read, accepted, skipped, errors, samples, elapsedMillis, rowsPerSecond, tempBytes and reason. `tempBytes` measures peak logical shared-string spool bytes, including buffered writes, not physical filesystem allocation. Normal reasons are COMPLETED, LIMIT, CALLBACK_STOP and CLOSED. Failures propagate. No pre-scan or percentage estimate.

## Binding and policies

Use `RowBind.read(file, Item.class).autoMapping(false).map("id","ID")` to select only id. For a converter, use `.map(RowBind.field("name").from("Name").convert(String::trim))`. Conversion or formatting alone does not select a field. Switching back to `autoMapping(true)` restores implicit matches.

`ignore("name")` always wins, including over later explicit mappings. Repetitions are harmless. Use exact Java field names, including inherited fields. Unknown, static or final fields are rejected. Excluded fields keep their initializers and skip conversion. File-level formula and shared-string checks still run. Missing selected explicit headers or no matches fail. These settings are DTO-only and are copied into reader templates.

A cursor owns a single typed row buffer. Header compilation combines source-column requirements. Compatible XLSB numbers, booleans, dates and formula caches bind directly. XLSX and CSV numeric input can use character slices. Custom text converters, lexical consumers, uncertain floating-point conversions, exact decimals and boundary cases retain the text path. Native XLSB floating-point targets preserve negative zero. Negative Excel serials are supported. Fractional days round to milliseconds including rollover. Day 60 is rejected in the 1900 epoch. Raw RowView retains source kinds and text. `ReadReport.tempBytes` measures peak logical spill bytes including pending writes. See [measured filesystem allocation](../benchmarks/README.md).

`normalizeUnicode(java.text.Normalizer.Form.NFKC)` optionally normalizes headers and aliases before whitespace removal and case folding. Default duplicate policy rejects ambiguous matches. Ordered aliases, field-over-global conversion and converter-before-date behavior are unchanged. The last binding plan is cached until the header or mapping changes.

| ErrorPolicy | Field conversion failure |
|---|---|
| FAIL_FAST | Throw with row, column, field and cause. Default. |
| SKIP_ROW, COLLECT | Skip the malformed row. Both retain bounded samples with the configured limits. |
| USE_NULL | Set a reference field to null. A primitive field fails. |
| USE_DEFAULT | Keep the bean's initialized value and continue. |

Use `errorPolicy(RowBind.ErrorPolicy.COLLECT).errorLimits(50, 1000)` to retain up to 50 examples and fail on the 1,000th error. Defaults are 100 samples and no threshold. Samples include the source sheet, one-based position, header, field and up to 128 UTF-16 units of raw text. Empty slots have null raw text. The scan stops retaining samples at the configured count or an estimated 256 KiB sample budget, whichever comes first. Counting and the failure threshold continue independently.

**Diagnostic change.** Use `RowError.causeType` for the original exception class name. `cause` now holds a stackless summary with up to 256 UTF-16 units of message, without the original exception chain. Treat both raw text and messages as sensitive. Fail-fast and threshold exceptions preserve the original cause. Structural, I/O, formula policy and constructor failures propagate. A `CancellationException` from a converter or computed column propagates unchanged under every error policy and does not count as a bad row.

`formulaPolicy(RowBind.FormulaPolicy.REJECT)` is the default, including unbound columns. CACHED_VALUE is equivalent to allowFormulas(true). A cache can be stale. Missing, invalid or error caches fail. An empty cached text result is valid. FORMULA_TEXT returns the stored XLSX expression without a leading equals sign. Shared followers without an expression and XLSB formulas are unsupported in this mode. CSV remains literal.

## Resource limits

`sharedStrings(mode, bytes)` budgets an estimated 160 bytes per cache entry plus two bytes per UTF-16 unit. AUTO and HYBRID keep a prefix, then use a bounded two-probe cache and a disk-backed index. MEMORY fails at the budget. DISK spools immediately without an entry cache. The UTF-8 payload and 8-byte index records (12 bytes when the temporary limit exceeds 1 TiB or the cell limit reaches 2^24 characters) share the temporary budget. Two 64 KiB write buffers, up to two 8 KiB read pages, encoding scratch buffers, parser state, headers, row scratch space, batches, metadata and caller-held results are additional. Temporary files use java.io.tmpdir and delete-on-close.

`limits(new ReadLimits(columns, cellChars, recordBytes, entries, expandedBytes, tempBytes))` defaults to 16,384 columns, 1,048,576 characters per cell, 16 MiB per binary record or 16,777,216 decoded characters per retained row, 65,536 ZIP entries, 64 GiB of actual inflation across opened parts and 16 GiB of temporary string data. CSV counts characters including skipped fields. XLSB strings additionally cap at 65,535 units. XML external entities and DTDs are disabled. Choose lower values for smaller inputs. JDK ZIP metadata and a single oversized XML token may still require memory outside these limits.

## java.util.Date

DTO fields and typed projections accept `java.util.Date`. Local input defaults to the JVM system zone captured at reader creation. Set `reader.timeZone(ZoneId.of("Asia/Shanghai"))` to override it. Each result is independent with epoch millisecond precision. Java atZone moves gap times forward by the gap and takes the earlier offset during an overlap. Local types remain unchanged. Existing custom format, converter and Excel epoch rules apply.

`RowBind.dateFormat` specializes `yyyyMMdd`, `dd/MM/yyyy`, `MM/dd/yyyy`, `dd-MM-yyyy`, `yyyy/MM/dd` and `yyyy-MM-dd` alone or with a space and `HH:mm`, `HH:mm:ss` or `HH:mm:ss.SSS`. Other patterns, caller-provided formatters and columns with custom text conversion use the original formatter. Invalid calendar dates remain errors.

## Field and array migration

Keep `map("owner","Owner","Name")` for ordered aliases. Replace positional overloads
with `map(RowBind.field("due").prefix().duplicates(RowBind.Duplicate.FIRST).format("dd/MM/yyyy").convert(String::trim).from("Due"))`.
Use `RowBind.arrays(path, new ProjectedColumn("id", Long.class))` for owned arrays
in cursors, preview(n), first() and batches. Only reusingCursor borrows the array.

## File sessions

```java
Function<Path,RowBind<Item>> open = RowBind.read(sample,Item.class)
    .map("id","Record ID","ID").template();
List<String> sheets = open.apply(book).sheetNames();
List<String> headers = open.apply(book).sheet(0).headers();
try (RowCursor<Long> ids = open.apply(book).cursor()
        .filter(row -> row.id > 0)
        .<Long>mapMulti((row,emit) -> emit.accept((long)row.id))) {
    while (ids.hasNext()) consume(ids.next());
}
```

A template snapshots configuration. Each apply returns an independent reader.
Captured converters, progress listeners and cancellation checks remain shared.
File overloads delegate to Path. `RowBind.withInput(stream,".xlsx",maxBytes,
p -> RowBind.raw(p).preview(10))` stages bounded input on disk and deletes it
when the callback exits. The caller closes the stream. Never return a live cursor.
flatMap takes a function returning an iterator and closes AutoCloseable children.
mapMulti reuses one buffer for a source row, so use flatMap for unbounded splits.
Never retain the emitter or mutate already emitted values.

Native target conversion is selected at header binding. Whole Excel days go
directly to LocalDate and JDBC Date. Fractional days keep the millisecond
rounding and epoch rules. Binary Float falls back at rounding boundaries.
Rich-text escape removal compacts each additional run in place.

Shared cancellation tokens avoid a second interrupt check at the same checkpoint. Error sampling formats diagnostics only for retained examples. See [allocation regression probes](../benchmarks/README.md).
