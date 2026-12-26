# Pull-based cursors and streaming SQL Server Bulk Copy

## Reconciliation log

- 2026-12-26. Unpublished stress tests and benchmark saved on the feature branch at 08610bb. PR #1 already integrated the synchronous streaming engine. Verified ancestry and zero outstanding PRs. Remote ref cleanup is pending authenticated deletion. On main, Java 8 sh verify.sh and Maven test passed 262 checks.

- Numeric PR #2 was already present as squash 6411c3e. Verified the tree against 2370bc3, retained the commit ancestry and added REAL boundary coverage. Java 8 Maven and verify.sh passed 268 checks. The constrained heap run completed for all three formats.

## Implementation progress

1. **P0 cursor** implemented. CSV, StAX XLSX and BIFF12 XLSB already implement resumable RowSource.next through RowScan. Reused that engine. Configuration changes during a scan now fail fast. On Zulu JDK 8u452, sh verify.sh and mvn test (Ant runner) passed 330 checks each at 32 MiB including lookahead, EOF, limits, early close and deferred I/O failure.
2. **P0 transform** implemented on cursor(). One factory per stage, source limit before expansion, cancellation on derived reads, reverse close with suppressed failures. See RecordSplitIterator in test sources. Zulu 8u452 sh verify.sh and mvn test passed 401 checks each at 32 MiB including filtered runs, empty tokens, once-per-source calculation, chained cleanup and cancellation.
   - **API revision after P0** (breaking change authorized). One public RowCursor implements Iterator and AutoCloseable. Replace boolean next()/get() with hasNext()/next(). Removed the interim rows()/RowIterator bridge. ScanSession retains checked I/O for callbacks. Repeated sh verify.sh and Maven test phase on Java 8, both passed 401 checks.
3. **P1 adapter** implemented as the independent [rowbind-mssql](../rowbind-mssql/README.md) Maven artifact. Core mvn test passed 401 checks. Inspected ISQLServerBulkData with javap and reviewed Microsoft driver code for temporal and string handling. On Zulu 8u452, mvn -f rowbind-mssql/pom.xml clean test -Dmssql.version=VERSION passed 53 offline checks each for 12.8.1.jre8, 13.2.1.jre8 and 13.6.2.jre8. Window limits count output rows. SQL Server and Liberty integration unverified.
4. **P1 validation and guides** verified offline. Recovered the two previously local test changes. On Zulu 8u452, sh verify.sh 10000000 passed 401 checks and validated 20,000,000 CSV outputs and 2,097,150 outputs per Excel format under 32 MiB. StreamingBenchmark completed 1, 2 and 4 worker CSV runs at 800,000 source rows per worker. The merged sources passed 417 core checks under Zulu 8u452, including empty input, header-only files and numeric boundaries. The adapter passed 53 checks plus a split-window test on each of the three drivers. Updated both READMEs, API references and AI guides. See [results](../benchmarks/README.md) and [integration instructions](../rowbind-mssql/README.md#verification).
5. **Application batches and optional Bulk Copy** (2026-12-26). [Import guide](IMPORT-GUIDE.md) · [中文导入指南](IMPORT-GUIDE.zh-CN.md). Implemented checked saveBatches (5289ae9), separate dependency graphs and a clean-cache smoke check (cab2a3a), cached schema and per-window encoding buffers (7fe3eab), lazy map (648ffaf) and RowBindBulkCopy (4656085). A DataSource owns local commits by file or output window. Passing Connection keeps the transaction external. The high-level writer closes the cursor. The low-level iterator adapter borrows it.
6. **Regression**. Java 8 passed 486 core checks and a core-JAR-only import with no driver resolution. The 32 MiB run processed 10M CSV and 1,048,575 rows per workbook with two outputs each. The 96 MiB wide benchmark completed for each format. All three drivers above passed 65 adapter and 29 writer checks each, using simulated connections for transaction checks. See [offline measurements](../benchmarks/README.md). Both guides use the same Java 8 examples. The ordinary example ran and the Bulk Copy examples compiled.
7. **Direct import** (2026-12-26). Shipped NONE, default BASIC and opt-in STRICT (a86a365), consolidated cancellation checks (d1fe6d3), shared projected array cursors (f4ce163), direct file and raw reader overloads with from mappings (d3ed6a4) and faster date conversion (22dc302). Use the [current guide](IMPORT-GUIDE.md) for direct, map and transform examples. Each projection owns a reusable array. Driver bytecode inspection covers the three listed Java 8 builds.
8. **Current verification**. Java 8 passed 561 core checks, the isolated core-only application and 76 adapter, 41 writer and 16 direct import checks per driver. Compiled both guides. The [offline CSV benchmark](../benchmarks/README.md) reports separate DTO and direct results.
9. **Typed row buffer and Excel optimization**. A reusable RowBuffer, signed numeric slices, cached formula binding and shared Excel date conversion cover canonical DTO and direct projection cases. java.util.Date uses the system zone captured when creating the reader. See [API](API.md) and [allocation and spill measurements](../benchmarks/README.md).
10. **Optional async delivery**. One producer per import owns traversal and copies rows before publication. The caller retains JDBC. Synchronous is still the default. The [guide](IMPORT-GUIDE.md#optional-bounded-pipeline) supersedes the earlier queue proposal. Java 8 passed 882 core checks and 16 direct, 49 async, 45 writer and 76 adapter checks per tested driver. Simulated rollback and failure cases do not establish database behavior.
11. **Unverified** SQL Server tests explicitly skipped (ROWBIND_SQLSERVER_TEST_URL unset). No claims about wire compatibility, throughput, waits, rowgroups, database cancellation, transactions or Liberty.

The sections below retain the original design requirements and illustrative signatures.

## Goal and constraints

Enable large CSV, XLSX and XLSB imports into SQL Server (including clustered columnstore indexes, CCI) with bounded Java heap usage. Support arbitrary stateful row transformations (zero, one or many output rows per source row) without requiring an intermediate List or a new child iterator per source row. Preserve Java 8 compatibility and zero third-party dependencies in RowBind core. MSSQL integration must be optional and isolated. Keep callback semantics. The cursor migration above supersedes the original compatibility constraint.

Representative workload: large files up to 800,000 source rows each, expensive independent per-row matching/calculation, sometimes multiple output rows per source row. Use synthetic data only in repository examples; no production data or credentials.

## P0 — Pull cursor in core

- Add a closeable cursor, e.g. `RowCursor<T> extends Iterator<T>, AutoCloseable`, opened via `RowBind.read(path, Dto.class).cursor()`. Exact package/names may follow existing conventions.
- Inspect current CSV logical-record parser, StAX XLSX parser and binary XLSB parser. Refactor around resumable, pull-based reading; reuse existing parsing and binding implementation rather than creating duplicate parsers. Do not implement an iterator by collecting a file or starting a hidden background producer thread.
- Open lazily or at cursor creation; preserve all mapping, header/sheet, formula, limit, conversion, error-location, shared-string spill and cancellation behavior. Define source limit as applied before transform.
- One row lookahead at most for iterator semantics; repeated hasNext() must not skip or duplicate rows. next() after EOF throws NoSuchElementException. Define checked IO failures consistently, e.g. UncheckedIOException during iteration with original cause/location, preserving existing checked exceptions for existing callback methods.
- Cursor owns all underlying resources; close is idempotent and closes ZIP entries, parser, shared-string temp files and workbook resources. Close on EOF, failure and explicit cancellation/early termination; try-with-resources required in examples. No use after close except harmless close; document behavior. No concurrent calls on the same cursor. Snapshot configuration or reject mutation during an active scan.
- Preserve existing callback behavior and row counts, preferably share cursor engine where practical. No regression to low-memory tests.

## P0 — Iterator-to-iterator transform

Public API (abbreviated):

    public final class RowCursor<T> implements Iterator<T>, AutoCloseable {
        public <R> RowCursor<R> transform(
            Function<? super Iterator<T>, ? extends Iterator<R>> transformer);
        public ReadReport report();
        @Override public void close();
    }

    try (RowCursor<Object[]> rows = RowBind.read(path, SourceRecord.class)
            .cursor()
            .transform(RecordSplitIterator::new)) {
        // Consume rows lazily.
    }

Call transformer exactly once per transform stage, not once per source row. A transformed cursor owns its upstream cursor; chain close downstream to upstream, including when transformer construction fails. If returned iterator owns resources, define and implement its close behavior (AutoCloseable or explicit cursor contract), preserving primary exceptions and suppressed cleanup errors. Reject null transformer/results. No materialization or implicit parallelism. Cancellation checks must also work while emitting many derived rows from one source row.

Business transformer example (generic synthetic IDs):

    final class RecordSplitIterator implements Iterator<Object[]> {
        private final Iterator<SourceRecord> source;
        private SourceRecord current;
        private String ids;
        private int offset;
        private boolean ready;
        private String calculated;

        RecordSplitIterator(Iterator<SourceRecord> source) {
            this.source = source;
        }

        public boolean hasNext() {
            if (ready) return true;
            if (!source.hasNext()) return false;
            current = source.next();
            ids = current.ids;
            offset = 0;
            calculated = calculateOnce(current); // common matching/calculation
            ready = true;
            return true;
        }

        public Object[] next() {
            if (!hasNext()) throw new NoSuchElementException();
            String id = null;
            if (ids == null || ids.isEmpty()) {
                ready = false;
            } else {
                int end = ids.indexOf(',', offset);
                if (end < 0) {
                    id = ids.substring(offset).trim();
                    ready = false;
                } else {
                    id = ids.substring(offset, end).trim();
                    offset = end + 1;
                }
            }
            return new Object[] { current.id, id, calculated };
        }
    }

Illustrative business semantics: null/empty IDs produce one null output, empty comma-separated tokens are preserved. Actual applications may filter or calculate fields differently. Compute source-level values once and target-specific values for each emitted row. Support arbitrary filtering, expansion and stateful operations via the iterator contract; no new ArrayList per row. Default to fresh output arrays; do not assume JDBC retains no references without verifying the driver contract. Do not embed application-specific matching rules in core.

## P1 — Optional MSSQL adapter

Prefer separate artifact/module rowbind-mssql (or separately buildable optional adapter if needed to preserve current root artifact and build compatibility). Keep core artifact dependency-free. Inspect actual repository build and choose a compatible layout; document any migration. Verify public interfaces against the selected Java 8-compatible mssql-jdbc version (including 12.8.x / 13.x where practical), rather than relying on hypothetical signatures.

Implement IteratorBulkData adapting Iterator<Object[]> to ISQLServerBulkData. Implement driver-required column metadata methods (1-based ordinals, name, JDBC type, precision, scale) plus next() and getRowData(). next() advances once, getRowData() returns current row; validate row width and clear current row on EOF. Immutable metadata shared safely across workers; one adapter/cursor/connection per worker. Explicit source-to-destination mappings, support nullable data and common SQL types including datetime2, Unicode and large strings. Validate precision/scale and byte/character lengths against real driver behavior. Preserve original exceptions; document cancellation and timeouts. Avoid direct driver dependencies in core.

Illustrative usage (adapt signatures after implementation):

    try (Connection conn = dataSource.getConnection();
         RowCursor<Object[]> rows = RowBind.read(path, SourceRecord.class)
             .cursor().transform(RecordSplitIterator::new);
         SQLServerBulkCopy bulk = new SQLServerBulkCopy(conn)) {
        conn.setAutoCommit(false);
        try {
            SQLServerBulkCopyOptions opts = new SQLServerBulkCopyOptions();
            opts.setBatchSize(262144);
            opts.setTableLock(false);
            opts.setUseInternalTransaction(false);
            bulk.setBulkCopyOptions(opts);
            bulk.setDestinationTableName("dbo.ImportTemp");
            bulk.addColumnMapping(1, "recordId");
            bulk.addColumnMapping(2, "itemId");
            bulk.addColumnMapping(3, "calculated");
            bulk.writeToServer(new IteratorBulkData(rows, columns));
            conn.commit();
        } catch (Exception e) {
            try { conn.rollback(); } catch (Exception rollback) {
                e.addSuppressed(rollback);
            }
            throw e;
        }
    }

This example commits one file as an external transaction; do not confuse batch size with transaction size. For independent bounded transactions use a tested internal-transaction mode with a suitable connection configuration, or bounded output-row cursor windows across successive writeToServer calls with explicit commit/rollback. Window boundaries must preserve cursor position and not discard derived rows. Clarify ownership, partial-commit behavior and retry policy. Never silently retry partially committed input. Verify Liberty/container-managed JDBC wrapping and transaction restrictions; avoid blindly unwrapping pooled connections or closing a borrowed physical connection. Do not require JDBC URL changes for explicit BulkCopy.

## SQL Server performance guidance

- Nonpartitioned CCI as initial target, no secondary indexes during load where practical, TableLock=false for concurrent CCI bulk loading. Heap has different locking behavior.
- Actual server bulk batches of at least 102,400 rows per target partition can go directly to compressed rowgroups, subject to server conditions. Smaller batches generally go to delta store. BatchSize=262144 is an initial test value, not a guaranteed optimum; a short final batch may go to delta store. Actual rowgroup size depends on memory, dictionaries and server behavior.
- Cursor must not hold 262,144 rows just because JDBC batch size is 262,144. Memory depends on parser resources, largest record, current transformed state and JDBC buffers. No claim of constant total JVM memory or exact speedup without testing.
- Start with file-level concurrency: one fixed executor, 2 or 4 workers, one file/cursor/transformer/connection/BulkCopy per task. No BlockingQueue or poison pills required for direct pull mode. Optional producer/consumer adapter only if benchmark demonstrates a need; keep queue bounded, handle failure/cancellation. If one task fails, cancel peers, cancel/timeout database activity where supported, wait for actual termination before clearing staging or publishing. Do not SWITCH incomplete data. Existing transaction/log recovery configuration is not to be changed automatically.

## P1 — Tests and documentation

- Test all formats for empty files, headers, final record, repeated hasNext, limits, zero/one/many outputs, consecutive empty outputs, chained transforms, early close, failure during initialization/iteration/close, cancellation, and resource cleanup including temp files.
- Ensure transform invoked once, no eager full-file reading, and no intermediate per-source list required. Verify common calculations once per source row in synthetic example.
- Constrained heap regression: existing verify.sh and Maven tests; add large cursor/transform tests under 32 MiB or a documented appropriate heap for representative wide rows. Measure allocated bytes, peak live heap, GC and throughput; no strict speedup promise.
- MSSQL adapter unit tests with fake iterator and metadata; optional real SQL Server integration tests with environment-configured connection (no secrets committed), verifying column mapping, null/Unicode/date/large text, transaction rollback, cancellation and rowgroup state for 11,000 vs 102,400 vs 262,144 actual rows. If no server available explicitly mark integration tests unrun.
- Benchmark existing callback batch vs direct cursor vs optional bulk streaming, 1/2/4 workers. Measure end-to-end throughput, conversion time, save time, memory, SQL waits and rowgroup quality; distinguish Java-only results from database integration results.
- Update English README, Chinese README, API and AI guide with cursor ownership, transform example and optional adapter usage. Keep existing examples working.
- Implement in phases: core cursor; transform; optional adapter; tests/docs. Commit each verified phase separately; record outstanding items and test results here before stopping. Do not mark completed without evidence.

## Original work handoff

Read this document and inspect the current code before editing. Implement P0 first, then P1. Avoid unrelated refactors. Retain Java 8 and existing core artifact compatibility. Report actual changes, test commands/results, integration limitations and commit IDs.

## Managed execution

Implemented profile-free JNDI resolution, bounded fail-fast file groups and cooperative reader interruption. Java 8 fake naming and executor tests passed. Real server shutdown remains unverified. See [deployment](CONTAINERS.md).

Bulk Copy now accepts shared cancellation, a caller-only check, Duration timeouts, opt-in dedicated JDBC abort and per-operation reports. The commit gate separates earlier confirmed windows from uncertain commits. Pool timeouts remain deployment settings.

Fluent field rules replace positional overloads. Owned projection arrays, direct Bulk Copy aliases, computed columns and lazy map/transform shortcuts passed Java 8 offline tests across the three driver versions.

Bounded blocks, sparse reset, shared native date decoding, decimal slices and cell attribute scanning are implemented. [Offline results](../benchmarks/README.md) include mixed throughput results. No server claim follows from these runs.

Java 8 proxy tests now cover acquisition after timeout, blocked rollback, close, rejected abort and late producer exit. Dedicated cross-thread local pools may opt into bounded resource waits. See [deployment restrictions](CONTAINERS.md).

Reader templates now create independent file sessions. Metadata-only sheet enumeration, header reads, bounded input staging, filter, flatMap and mapMulti passed the Java 8 workflow suite.

Import progress now separates source, transformed, handed-off and committed rows. Checked asynchronous output carries source coordinates. Arbitrary reordering limits attribution.

The default spill index now uses eight bytes. Two cache probes avoid alternating-slot misses. Sparse projections visit populated slots only for one-to-one layouts without defaulting. Large limits retain the wide index. Java 8 tests cover both encodings.

P0 follow-up completed. Native converters are selected per layout. XLSB cent
values and unambiguous float values avoid decimal text. Integral serial dates
skip time construction. Timestamp retains the JDK local-time conversion for
DST and precision. See [allocation profiles and wide results](../benchmarks/README.md).
No general speedup is claimed.

PoolChecks covers blocked admission, same-pool waits, simulated connection starvation and lock cycles, including cancellation. Scoped context cleanup is tested on normal, failing and interrupted jobs. A retained successful task no longer holds job callbacks. The separate RedeployProbe observed a disposable DTO class loader being collected. No server was involved.

P1 hot paths verified with the constrained-heap suite. Token checks are coalesced only at the same checkpoint. Diagnostic text is produced only when a sample is retained. The UTF-8 byte-scan experiment remains outside the library.

## Experiment decisions

The P2 evaluation is complete. Retain the existing parsers, ClassValue DTO
metadata, per-session layout plans and bounded queue. Do not auto-select
parallelism or retain per-column dictionaries. See [comparisons and limits](../benchmarks/README.md).
Wide XLSX CPU time rose in the paired measurements. The thread and JDBC
checks are offline simulations. Real Liberty shutdown, redeployment, connection
wrapper behavior and SQL Server CCI throughput remain unverified.
