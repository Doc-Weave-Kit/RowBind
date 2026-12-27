# RowBind

[简体中文](README.zh-CN.md)

[Build JARs offline or with GitHub Actions](docs/BUILD.md)

Read CSV, XLSX and XLSB files into Java objects using the same API. Java 8+, no third-party dependencies. The CSV parser reads logical records across character buffers. Excel readers open individual ZIP entries. XLSX uses JDK StAX and XLSB streams binary records directly.

[Streaming API, cancellation and errors](docs/API.md) · [AI guide](docs/AI-GUIDE.md)

[Batch saving and Bulk Copy guide](docs/IMPORT-GUIDE.md)

## Read and save batches

Run `mvn clean install` in the repository root, then add this dependency to your application’s `pom.xml`.

```xml
<dependency>
    <groupId>io.github.doc-weave-kit</groupId>
    <artifactId>rowbind</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

## Start here

Build with `mvn package`, or copy the Java sources under `src/main/java` into your project. Use a regular class with a no-argument constructor and writable fields.

```java
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowBind.Duplicate;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

class ImportUsers {
    static class User {
        long id;
        String name;
        String department;
    }

    static long run(Path path, Consumer<List<User>> save) throws IOException {
        RowBind<User> reader = RowBind.read(path, User.class)
                .ignoreWhitespace(true)
                .map("id", "User ID", "Employee ID", "ID")
                .map(RowBind.field("name").duplicates(Duplicate.FIRST).from("Full Name", "Name"))
                .map(RowBind.field("department").prefix().duplicates(Duplicate.LAST).from("Department", "Dept"));

        List<User> preview = reader.read(10);
        return reader.saveBatches(5000, save::accept);
    }
}
```

Extension selects the parser. CSV defaults to UTF-8. Use `.charset(Charset.forName("GB18030"))` for another encoding. CSV supports a leading BOM, commas, CR/LF/CRLF, quoted line breaks and doubled quotes. Embedded quotes in unquoted fields are rejected.

## Reading and stopping

Every terminal operation reopens the file and starts at the beginning of the selected sheet or CSV. Streams and temporary files close automatically, including on cancellation and exceptions. Keep one reader per thread. Configure between reads, outside callbacks.

| Call | Behavior |
| --- | --- |
| `reader.read(20)` | First 20 data rows in a list. This cap applies to one call. |
| `reader.readAll()` | Collect all data rows within the configured limit. Memory grows with the result. |
| `reader.forEach(row -> process(row))` | Stream one object at a time. Return false to stop. |
| `reader.saveBatches(5000, mapper::insertBatch)` | Save distinct batches synchronously. Checked exceptions propagate. Returns rows delivered and ignores writer results. |
| `reader.forEachBatch(5000, batch -> save(batch))` | Stream independent lists, including the last partial batch. Return false to stop after the current batch. |
| `reader.batchSize(5000).forEachBatch(batch -> save(batch))` | Set the persistent batch size. Default 1,000. |
| `reader.limit(12000).forEachBatch(5000, batch -> save(batch))` | Deliver 5,000 + 5,000 + 2,000 if enough rows exist and all callbacks return true. |
| `reader.limit(Long.MAX_VALUE)` | Remove the persistent limit. |
| `reader.headerRow(3)` | Use Excel row 3 or CSV logical record 3 as the header. Default 1. |

Here `process` and `save` are application methods returning boolean. forEach and forEachBatch return the number of rows delivered, including the row or batch that stopped the scan. A stop prevents parsing subsequent records. Input buffers can already contain later bytes. To stop at an individual row, use `forEach`.

## Streaming expansion and SQL Server Bulk Copy

Ordinary imports use just `rowbind` and fetch no SQL Server driver. Bulk Copy applications use `rowbind-mssql`, which brings in core and the driver. Write directly into an existing table without a DTO.

```java
long written = RowBindBulkCopy.into("dbo.ImportTemp")
        .columns(BulkColumn.bigint("recordId").from("Record ID"),
                 BulkColumn.nvarchar("owner", 100).from("Owner"),
                 BulkColumn.datetime2("dueDate", 3).from("Due Date"))
        .write(dataSource, file);
```

Default `BulkValidation.BASIC` checks output array presence and width. Add `.validation(BulkValidation.STRICT)` before `write` for the previous per-value checks. Use `NONE` only for trusted arrays. Header matching and file decoding always run. For business logic use `cursor().map(...)` or `cursor().transform(...)`.

Use `BulkColumn.varchar("owner", 100)` and `BulkColumn.varcharMax("details")` without repeating a charset. Set `.varcharCharset(charset)` after `.columns(...)` for all inherited VARCHAR checks in STRICT. Explicit column settings override the writer default (UTF-8). See [SQL Server types](docs/IMPORT-GUIDE.md#varchar-encoding-and-sql-server-types) for tinyint, smallint, bit, datetime and varbinaryMax.

A dedicated DataSource uses one commit per file by default. With a Connection, the caller controls the transaction. See the [Batch saving and Bulk Copy guide](docs/IMPORT-GUIDE.md).

The [split example](src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java) calculates common fields once per source row and emits a fresh array per ID. It creates one splitter for the file.

```java
try (RowCursor<Object[]> rows = RowBind.read(path, RecordSplitIterator.SourceRecord.class)
        .limit(800000).cursor().transform(RecordSplitIterator::new)) {
    while (rows.hasNext()) {
        Object[] output = rows.next();
        // Consume output here.
    }
}
```

Migrate boolean next() and get() to hasNext() and next(). Consume and close only the outermost cursor. The limit counts accepted source rows before transformation. Pass rows to the optional [rowbind-mssql](rowbind-mssql/README.md) adapter for database writes. Core requires no driver.

Writes are synchronous by default. `copy.async(256).write(dataSource, file)` adds one producer and a bounded queue of output rows. JDBC and transactions stay on the caller thread. Async was slower in the offline test. Measure with your actual database before enabling it. See [ownership and failure handling](docs/IMPORT-GUIDE.md#optional-bounded-pipeline).

`into` and all four transformations return a new `RowBindBulkCopy`. Recompile callers after upgrading. Chain `base.mapMapped(clean).transformMapped(split).mapMapped(finish).batchSize(262144)` to clean, split and finalize rows while retaining the original configuration. See the [40-column split example](docs/IMPORT-GUIDE.md#24-edit-or-split-after-projection).

## Excel worksheets

```java
RowBind<User> book = RowBind.read(path, User.class);
book.sheet(0).saveBatches(5000, mapper::insertBatch);
book.sheet("Archive").forEach(user -> process(user));
List<User> sample = book.sheet(2).read(10);
```

Indices start at zero in workbook order, including hidden worksheets and skipping chart sheets. The first worksheet is selected by default. Names match exactly. A sheet selection persists until changed. CSV rejects sheet selection.

## Mapping rules

- `autoMapping(false).map("id","ID")` binds only explicitly selected fields. The default is `autoMapping(true)`. A field spec needs `.from(...)` in explicit-only mode.
- `ignore("name","department")` wins over implicit and explicit matches in any order. Excluded fields keep their initial values. These controls apply only to DTOs.
- Writable instance fields, including inherited and private fields, match by Java field name by default. Static, final and synthetic fields are skipped. Reflective access must be permitted. Setters are not called.
- `map("id", "Employee ID", "ID")` replaces the default for `id`. The first alias present wins, even if another alias is farther left. Empty cells never trigger a per-row fallback. Explicit mappings are required. Unmatched implicit fields retain their defaults. A header with no matches is an error.
- Matching is case-insensitive by default. `caseSensitive(true)` enables exact case. `ignoreWhitespace(true)` removes whitespace, including spaces, tabs and line breaks, from both headers and aliases. Data strings are unchanged.
- `map(RowBind.field("name").prefix().from("User"))` matches headers beginning with User. `prefix(true)` enables prefix matching globally, including implicit field names.
- Multiple columns matching the winning alias fail by default, including normalized or prefix collisions. Use `duplicates(Duplicate.FIRST)` or `duplicates(Duplicate.LAST)` globally. Override it with field.duplicates(...).
- DTO metadata is cached per class. Each reader caches the last compiled header layout, including column indices, fields and decoders. A different header order or changed matching rule triggers recompilation.
- All-empty data records are skipped. Missing or empty cells preserve field initializers. Spaces count as content. Conversion failures report a one-based row, column and field name.

## Text converters and date formats

Use `headerRow(3)` to skip two introductory rows. The default is row 1. In CSV, a quoted line break stays within one logical record. The selected header and earlier records never go through converters.

```java
static class Task {
    String name;
    long id;
    java.time.LocalDate due;
    java.time.LocalDateTime updated;
}

static RowBind<Task> tasks(Path path) {
    return RowBind.read(path, Task.class)
            .headerRow(3)
            .globalConverter((text, header) ->
                    "ID".equals(header) ? text.replace("#", "").trim() : text.trim())
            .map(RowBind.field("name").convert(String::trim).from("Owner", "Name"))
            .map(RowBind.field("due").format(RowBind.dateFormat("dd/MM/yyyy")).convert(text -> text.replace("Due=", "").trim()).from("Deadline", "Due Date"))
            .map(RowBind.field("updated").prefix().duplicates(Duplicate.LAST).format(RowBind.dateFormat("yyyy-MM-dd HH:mm")).from("Updated"));
}
```

- A field-level `Function<String, String>` receives the raw cell text. It replaces the global converter entirely. For example, `Due=25/12/2026` becomes `25/12/2026` before parsing as a LocalDate.
- Otherwise the reader's global `BiFunction<String, String, String>` receives the raw text and the actual selected header, preserving its case, spaces and line breaks. This applies to implicit mappings such as `id` and fields with only a date format, such as `updated`.
- Missing and empty input cells skip conversion. Returning null or an empty string keeps the field initializer. Conversion and parsing exceptions include row, column and field, with the original cause attached.
- Use `RowBind.field("due").format("dd/MM/yyyy").from("Due")` for field-specific rules.
- `RowBind.dateFormat(pattern)` creates a strict formatter once, accepting `yyyy` and `uuuu`. You can also pass your own DateTimeFormatter. Formats apply to LocalDate, LocalTime and LocalDateTime. A date alone maps to midnight for LocalDateTime. An explicit format parses the converted text in CSV, XLSX and XLSB. For Excel serial dates, omit the format to use automatic epoch conversion.

DTOs and typed projections support `java.util.Date` at millisecond precision. Local input uses the JVM system zone when the reader is created. Override with `.timeZone(ZoneId.of("Asia/Shanghai"))`. Excel serials follow workbook epochs. See [conversion rules](docs/API.md).

## Excel formulas

Both Excel readers reject formula cells by default. To accept stored results, enable the option before reading.

```java
RowBind<User> reader = RowBind.read(path, User.class)
        .sheet("Users")
        .allowFormulas(true);

reader.forEachBatch(5000, batch -> save(batch));
```

| Encountered cell | Default | With `allowFormulas(true)` |
| --- | --- | --- |
| Literal value | Read | Read |
| Formula with a valid stored result | Throw IOException | Pass the result through the usual conversion pipeline |
| Missing or malformed result, or Excel error such as `#DIV/0!` | Throw IOException | Throw IOException |

The exception identifies the worksheet and cell, for example `Formula at Users!AA4`. The check runs while streaming each visited row, including introductory rows, headers and unmapped columns. Other sheets and records after a stop are not scanned. Earlier batches may already have been delivered. Use a transaction or staging table if you require atomic imports.

RowBind never runs formula code or refreshes external links. It cannot detect stale cached values, including placeholder zeros. Recalculate and save the workbook first if freshness matters. A cached empty string is a valid text result and follows the empty-cell rule. Literal text beginning with `=` is unchanged, including in CSV. Call `allowFormulas(false)` to restore the default.

## Types and limits

Supported field types include String, Object (raw string), byte/short/int/long/float/double/boolean and their wrappers, BigInteger, BigDecimal, enums, LocalDate, LocalTime and LocalDateTime, plus java.util.Date. Use ISO local dates and times, enum constant names, and true/false or 1/0 for booleans. Excel date targets also accept serials with the workbook's 1900 or 1904 epoch, rounded to milliseconds. The fictitious 1900-02-29 is rejected.

Both Excel readers support inline and shared strings, rich text content, numbers, booleans and date serials. RowBind does not render styles, propagate merged cells, or read legacy XLS or encrypted workbooks. Numeric strings reflect stored values, so use text cells for IDs with leading zeros.

For large inputs use callbacks. Heap usage depends on the largest record, current batch, workbook metadata and cached strings. Each Excel reader advances shared strings on demand. Beyond the default estimated 1 MiB cache budget it backs strings and offsets with temporary files under `java.io.tmpdir`. A high string index can require reading much of that table even for a short preview. Allow disk space for the UTF-8 payload and 8 bytes per indexed string under default limits (12 for larger limits). These resource estimates assume ordinary, trusted input files.

## Large files and column selection

Use a DTO with only the fields you need. Header matching still includes implicit matches for every writable field. For example, a DTO containing just `id` and `name` reads those two fields even when the source has hundreds of columns. No separate projection API is required.

The reader compiles the header into a column-to-slot lookup. Each scan owns a reusable buffer with one slot per distinct mapped column. Multiple fields may read the same raw value and apply independent converters. Unmapped literal cells can skip text allocation. Shared string references and formulas are still validated, and a row with data only in unmapped columns still produces an object with its initial field values. Each callback batch gets its own list.

## Verify

Run `sh verify.sh` with a JDK. The standalone checks require no test framework. For a constrained-heap run use `sh verify.sh 12000000`. It generates temporary input files and verifies each object in 5,000-row batches under `-Xmx32m`. XLSX and XLSB data sets are each capped at 1,048,575 rows plus a header. Maven runs the core checks during the test phase.

Run `sh verify.sh wide` for a 96 MiB heap benchmark of 50,000 rows and 100 columns per format, mapping 10 or all 100 columns. Each case warms up twice and reports the median of five scans. Time includes row verification and excludes input generation and database writes. CPU time and allocated bytes refer to the reading thread, with -1 for unavailable counters. Allocated bytes per row measure allocation volume, not peak memory. Compare versions using the same JVM, machine and benchmark sources.

## License

This project is licensed under the [Apache License 2.0](LICENSE). Third-party components retain their respective licenses.
