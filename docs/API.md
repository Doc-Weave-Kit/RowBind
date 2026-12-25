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

For SQL Server Bulk Copy implement the driver's ISQLServerBulkData adapter in the application. Its next method advances the cursor. Its getRowData method reads the current row by zero-based index in the destination mapping order. Keep JDBC types, precision, scale, transaction boundaries, statement cancellation and driver exception conversion in the adapter. Close both cursor and bulk copy on failure.

## Lifetime and termination

- `RowBind.read(path, Type.class)` and `RowBind.raw(path)` support cursor, forEach, forEachBatch, read(n) and readAll. A cursor starts before the first row. Call next() after hasNext() returns true. Closing is idempotent. Limit counts accepted nonempty rows. Callback false stops normally. A batch callback receives its own list, including the last partial batch.
- Raw views expire at the next advance or close. Call `snapshot()` to retain one. Batches and materialized results already own raw snapshots. Beans are distinct. readAll consumes memory proportional to results unless limited.
- RowView exposes headers, number, size, kind, text, longValue, decimal, booleanValue and dateTime. Physical row numbers are one-based. Cells are zero-based. A missing cell has no source value. Excel BLANK is present without a value. STRING may be empty. CSV fields are text. Bean mapping skips empty values and preserves existing field defaults. Fully empty records are skipped.
- The single cancellation API is `cancellationCheck(Runnable)`. A caller decides whether to inspect interrupt state and which unchecked exception to throw. Checks run during input, row and wide-column processing, shared strings and batches. A thrown check escapes all row policies. A blocked read, application callback or JDBC call may delay shutdown. Use a separate supported unblock mechanism in the application.
- `progress(10000, 1000, listener)` samples every 10,000 nonempty records or approximately one second, with time sampled every 256 records. `report()` includes read, accepted, skipped, errors, samples, elapsedMillis, rowsPerSecond, tempBytes and reason. `tempBytes` measures peak logical shared-string spool bytes, including buffered writes, not physical filesystem allocation. Normal reasons are COMPLETED, LIMIT, CALLBACK_STOP and CLOSED. Failures propagate. No pre-scan or percentage estimate.

## Binding and policies

XLSB literal RK/REAL integers in the existing exact decimal range (±(2^53−1)) bind directly to byte, short, int or long fields and wrappers when all consumers of a source column qualify and no text converter or explicit date format is configured. Overflow falls back to the existing decoder and error policy. Raw rows, mixed target types, fractions, dates and formulas retain the text path.

`normalizeUnicode(java.text.Normalizer.Form.NFKC)` optionally normalizes headers and aliases before whitespace removal and case folding. Default duplicate policy rejects ambiguous matches. Ordered aliases, field-over-global conversion and converter-before-date behavior are unchanged. The last binding plan is cached until the header or mapping changes.

| ErrorPolicy | Field conversion failure |
|---|---|
| FAIL_FAST | Throw with row, column, field and cause. Default. |
| SKIP_ROW, COLLECT | Skip the malformed row. Both retain bounded samples with the configured limits. |
| USE_NULL | Set a reference field to null. A primitive field fails. |
| USE_DEFAULT | Keep the bean's initialized value and continue. |

Use `errorPolicy(RowBind.ErrorPolicy.COLLECT).errorLimits(50, 1000)` to retain up to 50 examples and fail on the 1,000th error. Defaults are 100 samples and no threshold. Samples include the source sheet, one-based position, header, field, up to 128 raw characters and cause. Treat these as potentially sensitive. Structural, I/O, formula policy, constructor and cancellation failures always propagate.

`formulaPolicy(RowBind.FormulaPolicy.REJECT)` is the default, including unbound columns. CACHED_VALUE is equivalent to allowFormulas(true). A cache can be stale. Missing, invalid or error caches fail. An empty cached text result is valid. FORMULA_TEXT returns the stored XLSX expression without a leading equals sign. Shared followers without an expression and XLSB formulas are unsupported in this mode. CSV remains literal.

## Resource limits

`sharedStrings(mode, bytes)` budgets an estimated 160 bytes per cache entry plus two bytes per UTF-16 unit. AUTO and HYBRID keep a prefix, then use a bounded LRU and a disk-backed index. MEMORY fails at the budget. DISK spools immediately without an entry cache. The UTF-8 payload and 12-byte index records share the temporary budget. Two fixed 64 KiB I/O buffers, parser state, headers, row scratch space, batches, metadata and caller-held results are additional. Temporary files use java.io.tmpdir and delete-on-close.

`limits(new ReadLimits(columns, cellChars, recordBytes, entries, expandedBytes, tempBytes))` defaults to 16,384 columns, 1,048,576 characters per cell, 16 MiB per binary record or 16,777,216 decoded characters per retained row, 65,536 ZIP entries, 64 GiB of actual inflation across opened parts and 16 GiB of temporary string data. CSV counts characters including skipped fields. XLSB strings additionally cap at 65,535 units. XML external entities and DTDs are disabled. Choose lower values for smaller inputs. JDK ZIP metadata and a single oversized XML token may still require memory outside these limits.
