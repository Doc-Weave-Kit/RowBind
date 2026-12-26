# RowBind implementation guide

Read the [streaming contracts](API.md) and [mapping examples](../README.md). Use Java 8, a standalone core Maven artifact and no third-party core dependencies.

- Use a small DTO for projection. The compiled mapping holds aliases, indexes, field access and conversions. Keep converters outside parser code. Field converters replace global converters. Dates are decoded last.
- Choose the synchronous cursor for pull consumers such as SQL Server Bulk Copy. Use RowBind.raw when no DTO is needed. Copy an escaping RowView with snapshot. Use saveBatches for application persistence and forEachBatch for early stops. Keep JDBC out of core.
- Supply only cancellationCheck(Runnable). Keep callbacks outside conversion error handling. Test original exception identity, re-entry after failure, valid early stop and cleanup at every source boundary.
- Validate every visited formula even when a column is skipped. Reject by default. Never evaluate formula code or infer missing cached values.
- Check counts against actual inflated input. Test low budgets and malformed records with sh verify.sh, then run the [wide and large benchmarks](../benchmarks/README.md).

## Performance and resource reporting

Reuse the per-cursor RowBuffer and compiled column requirements. Native numeric, temporal, boolean and cached formula paths must preserve precision and errors. Keep raw views, mixed lexical consumers and converters on original text. Capture the system zone at reader creation for java.util.Date. Use ExcelMatrix and StoreMatrix to compare throughput, allocation, GC and disk usage.

## Streaming imports

- Reuse RowSource, RowScan and ScanSession. Keep a single parser per format. Use RowCursor.hasNext()/next() with try-with-resources on the outermost cursor. Invoke each transform factory once. See [RecordSplitIterator](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java).
- Isolate the driver in [rowbind-mssql](../rowbind-mssql/README.md). Test mid-expansion window boundaries, cancellation, cleanup and exception identity. Run mvn clean install for core and mvn clean test separately for the adapter. Report offline checks separately from SQL Server runs.
- Follow the [import guide](IMPORT-GUIDE.md). Prefer RowBindBulkCopy.write, which owns the cursor. Commit only on dedicated local DataSource connections. Leave borrowed Connection state and lifetime intact. Apply the selected checks in next and return the current array from getRowData. Share only immutable metadata. Run sh verify-core.sh to check driver isolation.
- For DTOs use `autoMapping(false)` for opt-in binding. Exclusions always win. Keep raw RowView separate from the owned arrays in `mapMapped` and `transformMapped`. Coerce constants and defaults at configuration time. Keep JDBC unwrap separate from transaction ownership.
- Compose immutable RowBindBulkCopy configurations. Allow one initial raw stage. Apply mapped stages exactly once to file or array inputs. Preserve per-scan iterators, direct buffer reuse and coverage of each terminal overload.
- Use `BulkColumn.from` and `write(pool, file)` for direct imports. Confine reusable arrays to one projection cursor. Keep map and transform available. Avoid duplicate cancellation checks in maps. Default BASIC checks array structure only. NONE skips output checks. Only STRICT scans values and creates encoding buffers. Preserve source error policies, limits and header rules at every level.
- Async is opt-in in the adapter. The producer owns upstream work and the caller owns JDBC. Snapshot queue values. Test both failure directions, interruption, backpressure, transaction boundaries and termination.

## Measurement policy

Keep experimental tokenizers, dictionary and queue variants outside runtime artifacts. Use [the benchmark suite](../benchmarks/README.md) and separate simulated waits from driver timings. Use [container configuration](CONTAINERS.md) for managed execution and per-job cleanup.
