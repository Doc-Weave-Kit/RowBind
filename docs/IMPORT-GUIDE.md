# File import guide

[简体中文](IMPORT-GUIDE.zh-CN.md) · [Reader reference](API.md) · [SQL Server adapter](../rowbind-mssql/README.md)

| Use case | Declare only | Main call | Transaction owner |
| --- | --- | --- | --- |
| Read and save with MyBatis, JPA, JDBC or a service | `rowbind` | `reader.saveBatches(5000, mapper::insertBatch)` | Application |
| Stream to SQL Server with a dedicated local connection | `rowbind-mssql` | `copy.write(pool, file)` | RowBind, one commit per file by default |
| Stream to SQL Server in an existing transaction | `rowbind-mssql` | `copy.write(conn, file)` | Connection owner or transaction manager |

Both paths share CSV, XLSX and XLSB parsers, field conversion and cancellation checks. Use the same Java 8 DTO and UTF-8 sample for both examples. For workbooks, optionally add `.sheet("Import")` after `read(file)`. Use one reader per thread.

```csv
Record ID,Owner,Due Date
101,Chris,2026-12-25T09:30:00
102,李明,
```

## 1. Read and save batches

Run `mvn clean install` at the repository root when building from source. Add the following application dependency.

```xml
<dependency>
    <groupId>io.github.doc-weave-kit</groupId>
    <artifactId>rowbind</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

Core neither resolves nor loads the SQL Server driver. The root build leaves the adapter out. To trace a driver supplied by another dependency, run `mvn dependency:tree -Dincludes=com.microsoft.sqlserver:mssql-jdbc`. Run `sh verify-core.sh` to build with an empty Maven cache, check for unexpected driver resolution and compile and run an application with just the core JAR.

Save as `BatchImport.java`. Supply your implementation of `Mapper` or substitute your own mapper interface.

```java
import io.github.chrislee0.rowbind.RowBind;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

public final class BatchImport {
    public static final class Record {
        public Long recordId;
        public String owner;
        public LocalDateTime dueDate;
    }

    public interface Mapper {
        int insertBatch(List<Record> rows) throws SQLException;
    }

    public static RowBind<Record> read(Path file) {
        return RowBind.read(file, Record.class)
                .map("recordId", "Record ID", "ID")
                .map("owner", "Owner")
                .map("dueDate", "Due Date");
    }

    public static long run(Path file, Mapper mapper) throws IOException, SQLException {
        return read(file).saveBatches(5000, mapper::insertBatch);
    }
}
```

- Preview with `read(file).read(10)`. Saving starts again at the beginning. Avoid `readAll()` on large files. Explicit mappings require the header. Empty cells may still yield null. Declare just the fields you need.
- `saveBatches` delivers distinct nonempty lists synchronously. With 12,001 accepted rows this delivers 5,000, 5,000 and 2,001. Alternatively use `reader.batchSize(5000).saveBatches(mapper::insertBatch)`. The default is 1,000. Keeping old lists grows memory usage.
- A checked writer exception stops the scan and propagates unchanged. A method reference's return value is discarded, including int or boolean. Check affected rows in your callback and throw if required. A successful call returns the delivered count. For a normal early stop, use `forEachBatch` and return false after the last wanted batch.
- The application handles SQL execution, ORM flushing, commits, rollbacks and retries. A later failure leaves committed batches in place. For full refreshes, consider verifying counts and rejected rows in a staging table before publishing.

## 2. Stream with SQL Server Bulk Copy

Run `mvn clean install` then `mvn -f rowbind-mssql/pom.xml clean install` from the root. Applications using Bulk Copy can declare just the adapter.

```xml
<dependency>
    <groupId>io.github.doc-weave-kit</groupId>
    <artifactId>rowbind-mssql</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

This brings in core and `mssql-jdbc:13.6.2.jre8`. Align an existing driver version through a direct dependency or `dependencyManagement`. For container drivers, verify class loading, connection wrappers and enlistment. Explicit Bulk Copy works independently of `useBulkCopyForBatchInsert`.

The target must already exist. This example DDL illustrates a clustered columnstore index (CCI) in a test database. The writer appends rows and never creates, truncates or switches tables.

```sql
CREATE TABLE dbo.ImportTemp (
    recordId bigint NOT NULL,
    owner nvarchar(100) NULL,
    dueDate datetime2(3) NULL,
    INDEX CCI_ImportTemp CLUSTERED COLUMNSTORE
);
```

RowBind accepts native Microsoft connections and resolves compatible pool wrappers using JDBC `unwrap`. Pass the transaction-bound Connection for Spring/JTA. Only Bulk Copy uses the resolved handle. RowBind never opens a replacement connection. Verify rollback on the deployed pool and driver. See [container diagnostics](CONTAINERS.md).

### 2.1 Direct file import

Use `DirectImport.java` when each input produces one output with header matching and type conversion. It is independent of the earlier DTO and Mapper. Call `DirectImport.run(file, dataSource)`. Pass a configured `RowBind.raw(file)` for sheet, header row, charset, cancellation or global text conversion. A caller-owned Connection can replace DataSource.

```java
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.mssql.BulkValidation;
import io.github.chrislee0.rowbind.mssql.RowBindBulkCopy;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import javax.sql.DataSource;

public final class DirectImport {
    static final RowBindBulkCopy COPY = RowBindBulkCopy.into("dbo.ImportTemp")
            .columns(
                    bigint("recordId").from("Record ID"),
                    nvarchar("owner", 100).from("Owner"),
                    datetime2("dueDate", 3).from("Due Date"))
            .validation(BulkValidation.BASIC);

    public static long run(Path file, DataSource pool) throws IOException, SQLException {
        return COPY.write(pool, file);
    }

    public static long workbook(Path file, DataSource pool, Runnable cancel)
            throws IOException, SQLException {
        return COPY.validation(BulkValidation.STRICT).write(pool,
                RowBind.raw(file).sheet("Import").headerRow(3).cancellationCheck(cancel));
    }
}
```

- `from` tries aliases in order, defaulting to the destination name. Headers are required and case insensitive by default. Keep the returned immutable configuration.
- `varchar("dataType", 255).optional()` accepts an absent header as null without calling text converters. With `varchar("dataType", 255).optional().defaultValue("Unknown")`, defaults precede any `required()` value check. SQL constraints are unchanged. Duplicate resolution and conversion errors still apply to present headers.
- At least one declared source column must match. A purely constant/computed schema remains valid. Raw map/transform stages handle their own inputs.
- The reader resolves the header once and decodes projected values. It reuses one array per cursor without constructing DTOs, assigning fields reflectively or accumulating lists. Empty cells yield null. Text retains whitespace by default. Direct `varbinary` and `varbinaryMax` input uses standard Base64.
- `date` yields JDBC Date. Both `datetime` and `datetime2` yield Timestamp. Common ISO dates and timestamps with seconds and optional fractions take a faster conversion path with calendar and time checks. Excel serials use the workbook epoch. Verify actual precision against the target column.
- All levels validate declarations. Direct imports always resolve required headers and decode types. An invalid bigint still fails with `NONE`. Conversion errors abort by default. If explicitly skipping errors, reconcile `reader.report()` before publishing.

| Output validation | Work in `next()` |
| --- | --- |
| `NONE` | Trust the producer. Skip structure and value checks. |
| **`BASIC` (default)** | Require a non-null array of the declared width. Allow null cells and skip per-value checks. |
| `STRICT` | Also check non-null Java types, text and binary lengths, encoding, decimal precision and temporal scale. |

**Migration**. Select `.validation(BulkValidation.STRICT)` to keep the earlier per-value checks. The low-level equivalent is `new IteratorBulkData(rows, columns, BulkValidation.STRICT)`. Even strict mode cannot verify actual server constraints. In looser modes, some values may be coerced or rounded without an exception.

#### VARCHAR encoding and SQL Server types

Use the imports from `DirectImport` above. This example assumes UTF-8 target columns except for a GBK legacy code. Match the settings to the actual column collations.

```java
RowBindBulkCopy copy = RowBindBulkCopy.into("dbo.ImportTemp")
    .columns(
        varchar("owner", 100).from("Owner"),
        varcharMax("details"),
        varchar("legacyCode", 50, java.nio.charset.Charset.forName("GBK")),
        tinyint("severity"), smallint("score"), bit("active"),
        datetime("created"), datetime2("updated", 3),
        varbinary("hash", 32), varbinaryMax("payload"))
    .varcharCharset(java.nio.charset.StandardCharsets.UTF_8)
    .validation(BulkValidation.STRICT);

long written = copy.write(pool, file);
```

**Encoding precedence** is explicit column charset, then the immutable writer's `varcharCharset`, then UTF-8. Both `varchar(name, bytes)` and `varcharMax(name)` inherit. Both also accept a final non-null `Charset`. Reuse the returned writer for multiple files. Changing its default leaves earlier writers unchanged.

Only `STRICT` checks encodability and counts bytes. For example, `中` occupies three bytes in UTF-8 and two in GBK. The setting leaves CSV decoding (`RowBind.raw(file).charset(...)`), NVARCHAR, JDBC transport and SQL Server collation unchanged. Test non-ASCII values against the actual driver and server.

| Factory | Value in a custom `Object[]` | Rules |
| --- | --- | --- |
| `tinyint(name)` | `Short`, e.g. `(short) 255` | 0 through 255. A Java byte cannot represent the upper half. |
| `smallint(name)` | `Short` | −32768 through 32767 |
| `bit(name)` | `Boolean` | Direct input accepts 1, 0, true or false, ignoring case. |
| `varchar(name, bytes)`, `varcharMax(name)` | `String` | 1–8000 bytes or MAX |
| `varbinary(name, bytes)`, `varbinaryMax(name)` | `byte[]` | 1–8000 bytes or MAX. Direct input uses standard Base64. |
| `datetime(name)`, `datetime2(name, scale)` | `java.sql.Timestamp` | Both accept Excel serials and `.format(...)` on direct input. Only datetime2 requires alignment to the declared scale (0–7) in STRICT. |

Use null for SQL NULL. Direct integer decoding rejects fractions and overflow at every level. Supply the same Java types in defaults and computed columns. Custom arrays receive value checks only under `STRICT`. Check ranges before any cast in your mapper because an earlier narrowing conversion can discard information.

Legacy `datetime` accepts dates from 1753-01-01. Its last stored time is 9999-12-31 23:59:59.997. STRICT rejects values that would round into year 10000. RowBind passes the original timestamp through. The driver or server rounds to 1/300-second ticks. Check fractional inputs with the deployed driver's temporal text or binary mode.

MAX declares up to 2,147,483,647 bytes. Validation uses bounded encoding buffers. Each string or byte array still resides in memory. Allow room for decoded Base64, asynchronous snapshots and file reader limits. Check actual LOB round trips before deployment.

For low-level use, pass `new IteratorBulkData(rows, columns, BulkValidation.STRICT, charset)` or `new IteratorBulkData(rows, columns, limit, BulkValidation.STRICT, charset)`. The same precedence applies.

Both `constant(value)` and `defaultValue(value)` copy byte arrays, SQL dates and timestamps when configured. Later edits to the caller's objects cannot change the writer. Treat values passed to computed columns as read-only.

Both `constant(value)` and `defaultValue(value)` convert compatible numbers once during configuration, even with validation disabled. Examples include `tinyint("dataType").constant(0)`, `smallint("score").defaultValue(1)`, `bigint("batch").constant(100)` and `bit("active").constant(1)`. Only 0 and 1 convert to Boolean. Fractional integers, overflow, tinyint outside 0–255 and non-finite values fail early. Use `new BigDecimal("0.1")` for decimal fractions because floating-point conversion preserves the exact binary value. STRICT still checks precision, scale and lengths. Custom array and computed outputs must already use the target Java types. A default fills null cells and still needs a matching source header.

### 2.2 One-to-one business mapping

Use a DTO for business rules, required values or custom date formats. Your mapper supplies the array. The `from` option applies only to direct file imports.

Compile `BulkImport.java` alongside `BatchImport.java` above. Call `BulkImport.run(file, pool)`. Use trusted table and column names.

```java
import io.github.chrislee0.rowbind.mssql.RowBindBulkCopy;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import javax.sql.DataSource;

public final class BulkImport {
    private static final RowBindBulkCopy COPY = RowBindBulkCopy.into("dbo.ImportTemp")
            .columns(bigint("recordId"), nvarchar("owner", 100), datetime2("dueDate", 3))
            .batchSize(262144)
            .timeoutSeconds(600)
            .keepNulls(true)
            .tableLock(false);

    private static Object[] values(BatchImport.Record row) {
        if (row.recordId == null) throw new IllegalArgumentException("Missing Record ID");
        return new Object[] { row.recordId, row.owner,
                row.dueDate == null ? null : Timestamp.valueOf(row.dueDate) };
    }

    public static long run(Path file, DataSource pool) throws IOException, SQLException {
        return COPY.write(pool, BatchImport.read(file), BulkImport::values);
    }

    public static long inTransaction(Path file, Connection conn) throws IOException, SQLException {
        return COPY.write(conn, BatchImport.read(file).cursor().map(BulkImport::values));
    }
}
```

**Mapping.** Match `Object[]` positions to `columns` in order. One-based ordinals map to destination names regardless of physical table order. Supply a fresh array for each output. Use Long for bigint, up to 100 UTF-16 units for nvarchar(100) and a millisecond-aligned Timestamp for datetime2(3). The example converts LocalDateTime explicitly. STRICT rejects excess precision. Use null for SQL NULL. Check the actual schema, collation and nullability on the server.

**Transactions.** The configuration is immutable. Chain or retain the result of each option. Reuse the configuration across imports with independent cursors and driver instances.

| Call | Behavior |
| --- | --- |
| `COPY.write(pool, reader, mapper)` | Dedicated local connection only. Empty input returns zero without acquiring a connection. Disables auto-commit, commits on success, attempts rollback on write failure and closes the connection. |
| `COPY.commitEvery(524288).write(pool, reader, mapper)` | Commit each 524,288 output rows and the final partial window. Previous commits survive later failures. |
| `COPY.write(conn, reader, mapper)` | Leaves auto-commit, commit, rollback and closing to the caller. Rejects `commitEvery`. Establish an outer transaction first for atomicity. |

`write` consumes and closes the cursor. Its return value counts output rows. With Connection, completion still depends on the outer transaction. After a lost commit acknowledgement, reconcile staging and checkpoints before any replay. Test Liberty or JTA connection wrappers with your driver. Avoid local commits in managed transactions and blind unwrapping.

**Batching and memory.** The example spells out the defaults. `batchSize(262144)` controls driver batches without accumulating 262,144 objects in RowBind. `commitEvery` sets transaction boundaries and `reader.limit(n)` counts accepted source rows before splitting. For CCI, tune against actual partitioning, tail batches, rowgroup states and log usage. Measure database performance separately.

### 2.3 One source row to many outputs

Use a mapping function or `reader.cursor().map(BulkImport::values)` for one-to-one conversion. For filtering, expansion and stateful calculations, use `transform`. Copy or replace the [sample iterator](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java) from test sources. This fragment targets a separate table named `dbo.ImportItems`.

```java
RowBindBulkCopy items = RowBindBulkCopy.into("dbo.ImportItems")
        .columns(integer("recordId"), nvarchar("itemId", 64), nvarchar("calculated", 100));
long written = items.write(pool, RowBind.read(file, RecordSplitIterator.SourceRecord.class)
        .cursor().transform(RecordSplitIterator::new));
```

One factory call creates a single iterator per scan. The example computes shared values once per source and emits one ID at a time without a child list. A commit window can divide the IDs of one input, so the source count alone cannot resume a partially committed load.

### 2.4 Edit or split after projection

File imports start with alias matching, typed decoding, constants, defaults and computed columns in `columns(...)` order. Below, `mapMapped` trims Details, `transformMapped` splits each row, and a second `mapMapped` normalizes Path separators. Each stage consumes only the preceding output. Computed values are not recalculated after edits. The selected validation applies to the final outputs.

The first 38 columns are id and c1 through c37. Details and Path occupy the last two positions. Only the first 39 headers are needed. Copy [DetailsSplitIterator](../rowbind-mssql/src/test/java/io/github/chrislee0/rowbind/mssql/DetailsSplitIterator.java) from the test sources and adjust its package. Two lines in Details, `a|/1` and `b|/2`, produce two rows with separate Details and Path values. Null or empty Details emits no rows. Malformed entries fail.

```java
BulkColumn[] columns = new BulkColumn[40];
columns[0] = integer("id").from("Record ID", "ID");
for (int i = 1; i < 38; i++) columns[i] = nvarchar("c" + i, 100);
columns[38] = nvarcharMax("Details");
columns[39] = nvarcharMax("Path").constant(null);

RowBindBulkCopy base = RowBindBulkCopy.into("dbo.ImportItems")
        .columns(columns)
        .mapMapped(row -> {
            if (row[38] != null) row[38] = ((String) row[38]).trim();
            return row;
        });

RowBindBulkCopy split = base.transformMapped(DetailsSplitIterator::new)
        .batchSize(262144)
        .mapMapped(row -> {
            row[39] = ((String) row[39]).replace('\\', '/');
            return row;
        })
        .validation(BulkValidation.STRICT);
long count = split.write(pool, file);
```

The factory runs once per scan. Either a DataSource or an existing Connection works with a Path or a configured `RowBind.raw(file)`. In async mode the producer transforms rows and snapshots them again at handoff. Counts and commit windows refer to outputs. Source counts include lookahead.

Each projected input owns its array. Binary, date and timestamp values are isolated across inputs. Emit a distinct array per output. The example streams entries, using `row.clone()` for earlier outputs and transferring the original array for the last one. A shallow clone shares mutable elements. Copy any such elements before editing them separately. Never mutate an output after handoff. Ordinary direct imports still reuse one array.

### 2.5 Reuse and migration

`into`, `map`, `transform`, `mapMapped` and `transformMapped` all return an immutable `RowBindBulkCopy`. Change any intermediate writer variable types to `RowBindBulkCopy` and recompile all callers. Keep the returned value from each call. Above, `base` only trims Details. The derived `split` also expands rows and normalizes paths.

- Configure `columns`, `validation`, `async` and other settings before or after transformations. Declare columns before writing. The last call replaces the entire schema. Check index-based callbacks if the order changes.
- At most one raw `map` or `transform` may appear, as the first transformation. It consumes RowView and replaces file projection. The columns still define destination metadata and final validation. For example, use `RowBindBulkCopy.into("dbo.Ids").map(v -> new Object[]{v.longValue(0)}).columns(bigint("id"))`.
- Four workers can share `base` and each call `base.transformMapped(splitterFactory).write(pool, file)`. Use independent readers, cursors and connections. Create a stateful iterator per scan. Shared callbacks and factories must be safe for concurrent calls. Give each job its own token for independent cancellation.
- Raw outputs and external arrays are snapshotted before the first mapped stage. Subsequent stages can edit transferred arrays in place. Supported mutable values are detached before each mapped stage. Never emit the same array twice or accumulate all rows inside a callback.

### Driver calls and caching

| Method | Work |
| --- | --- |
| `next()` | Advance one output, apply the selected checks and retain the array. |
| `getRowData()` | O(1) access to that array. Repeated calls skip copying, conversion and validation. Fails before the first advance, after failure and at EOF. |
| `getColumnOrdinals()` and metadata | Share immutable ordinals and column definitions across writes of one configuration. Index directly by ordinal. Register mappings per Bulk Copy instance. |
| `varchar` validation | Only STRICT uses a per-column encoder and character and byte buffers within each output window. Mutable state stays local. `nvarchar` uses string length. |

[Offline measurements](../benchmarks/README.md) show a drop from 276.8 to 40 allocated bytes per row for UTF-8 varchar. Nvarchar stayed at 40. Actual call counts vary by driver. For custom driver options, use [IteratorBulkData](../rowbind-mssql/README.md) directly and close the cursor yourself.

### Failures, cancellation and acceptance

One-to-one maps share source checks. Transforms check before each output. Long-running custom code should check independently. Throw from `cancellationCheck(Runnable)` on the reader to cancel. File I/O errors during iteration surface as UncheckedIOException. Blocked JDBC calls need driver timeouts or supported cancellation. `reader.report()` measures source rows. Verify commits separately. With parallel imports, use independent connections and publish only after all workers stop and results reconcile.

Java 8 offline checks have run. **Live SQL Server, CCI rowgroups, database rollback and Liberty pooling remain unverified.** Set `ROWBIND_SQLSERVER_TEST_URL` for a disposable database and follow the [integration instructions](../rowbind-mssql/README.md#verification).

## Optional bounded pipeline

Synchronous is the default and was faster with an inexpensive offline consumer. Test async when computation can overlap database writes. Choose one of these examples.

```java
long count = DirectImport.COPY.async(256).write(pool, file);
```

```java
long count = items.async(256).write(pool, () ->
        RowBind.read(file, RecordSplitIterator.SourceRecord.class)
                .cursor().transform(RecordSplitIterator::new));
```

- One extra thread opens, maps, transforms and closes the source per import. Pass a cursor factory to initialize on that thread. An already-open cursor transfers exclusive ownership. Use `async(capacity, threadFactory)` to supply a new unstarted thread. The calling thread owns JDBC.
- One producer and one consumer exchange ordered rows through an ArrayBlockingQueue with backpressure. Capacity counts outputs, plus rows being produced, prefetched and sent. The producer copies arrays, byte arrays, Date, Timestamp and borrowed RowView values. Unsupported objects fail. Never share an active reader or mutable input concurrently. Callbacks cannot assume caller ThreadLocal or transaction context.
- Failure on either side aborts the operation. The first published cause wins, with secondary errors suppressed where possible. Producer open I/O errors use UncheckedIOException. Interrupting the caller requests cancellation. Source close precedes completion and EOF publication cannot block on a full queue. Local transactions attempt rollback. Borrowed connections remain external. Previous commits survive. Reconcile outcomes if commit is already in progress or connectivity fails.
- Queue waits use 50 ms intervals. Shutdown interrupts the producer and waits up to five seconds by default (shutdownTimeout) for termination. A timeout leaves termination unconfirmed. Do not publish or clean up staging before reconciliation. Uninterruptible user code or blocked JDBC can delay cancellation. Configure supported timeouts. Four parallel async imports use four additional producer threads.

## Managed execution

See [container setup and shutdown](CONTAINERS.md) for profile-free Spring wiring and bounded file groups.

### Ordered groups, progress and history

Submit one job per file. Groups start in declaration order. Files within a group are claimed in list order and can finish in any order. The next group starts only after every job in the previous group has returned successfully and its workers have exited the group. No worker blocks waiting for its peers. Use a single shared counter **after** splitting to keep output IDs of different groups separate. Finish all writes before each job returns.

```java
// At startup, e.g. in @PostConstruct
imports.restoreAverageMinutes(history.loadAverageMinutes());

// Submit one plan
ImportTask task = imports.plan()
        .group("GroupA", jobsA)
        .group("GroupB", jobsB)
        .onSuccess(status -> {
            publishStaging();
            history.saveAverageMinutes(status.completedAverages());
        })
        .submit();

// From the controller, even before the first run
ImportStatus page = imports.current().snapshot();
for (ImportStatus.Group group : page.groups) {
    Double last = group.lastAverageMinutesPerFile;
}
```

- An untagged `group(jobs)` or `submit(jobs, onSuccess)` uses `default`. Tags are trimmed, case-sensitive and unique in a plan. Empty groups are rejected. A plan reserves up to the width of its largest group within the manager's available worker budget. The reservation spans all groups. The caller owns the executor.
- Use one manager per independently monitored import and prevent overlapping runs on shared staging tables. `current()` always refers to the latest submission. Keep the returned task to monitor a particular run. `task.cancel()` requests cancellation of the whole plan. A cancelled or failed group skips subsequent groups. Earlier commits survive. Check `isTerminated()` before reusing staging resources.
- `restoreAverageMinutes(Map<String,Double>)` accepts positive finite minutes before the first submission. Start with an empty map if the database has no records. Before the first run, the IDLE snapshot lists restored tags only. Query `groups` for the list and call `getGroup(tag)` only for a known tag. Unknown tags throw. A successful callback updates the in-memory history. Application code owns persistence. If you publish and save history separately, reconcile partial success before retrying.
- The immutable snapshot exposes state, current group, total, completed and active file counts, percentage, current mean, ETA and ordered group rows. Group rows separate the observed `averageMinutesPerFile` from the most recent successful `lastAverageMinutesPerFile`. Cancellation and failure keep the previous successful averages. Unknown measurements are JSON null. Legacy numeric task getters return -1 when unavailable.
- Optional `initialAverageMinutes("GroupB", 20)` after declaring B overrides its starting estimate for this run. The historical or supplied estimate fades out over the first round of completed files in that group. With four workers, one completion uses 25% observed and 75% previous, and four use only observations. Without history, ETA starts at the first completion. The displayed current average always uses measured job time alone.
- Each group accounts for concurrent workers, elapsed time of active jobs and incomplete final rounds. Group estimates round up to minutes. The total adds the sequential estimates and stays unknown if any unfinished group lacks an estimate. With four workers and ten files in each group, 12 and 20 minutes per file yield 36 + 60 = 96 minutes. No row sampling or pre-scan is needed.
- File progress can be 100% and ETA zero in `FINALIZING`. The callback runs once outside the task lock and cannot be cancelled. A callback failure marks the plan `FAILED` even if all file jobs succeeded. The overall outcome comes from `state`.

### Waiting and failure callbacks

```java
ImportStatus result = imports.plan()
        .group("A", jobsA)
        .group("B", jobsB)
        .onError((status, cause) -> logFailure(status, cause))
        .submit()
        .await();
publishStaging(); // on the original calling thread
```

- `await()` returns the successful final snapshot; `await(Duration)` additionally throws `TimeoutException` when the wait expires. Both throw `ExecutionException` with the original failure, `CancellationException` on cancellation, or `InterruptedException` when the waiting thread is interrupted. Neither timeout nor interruption cancels the import. `awaitTermination()` waits without interpreting the outcome; the existing timed variant returns a boolean. Awaiting success on the IDLE sentinel throws `IllegalStateException`.
- `onError(Consumer<Throwable>)` and `onError(BiConsumer<ImportStatus,Throwable>)` run once for a FAILED task, after file jobs stop, including failures from `onSuccess`. Cancellation alone does not invoke them. The callback runs outside the task lock on the finalizing thread (not necessarily the submitter); its exception is suppressed on the original cause. Termination is signalled only after callbacks and manager release. Use `isTerminated()`, not terminal state alone, before reusing staging. Do not await the same task inside a job or callback or from a saturated shared executor. Admission rejection before a task exists throws from `submit()` and cannot invoke the callback; executor rejection after admission follows the task failure path, and first-stage dispatch may also throw from `submit()`.

## Direct projection rules

```java
RowBindBulkCopy.into("dbo.ImportTemp").columns(
    bigint("id").from("Record ID","ID").required(),
    nvarchar("owner",100).trim().emptyAsNull().defaultValue("Unknown").truncate(),
    datetime2("due",3).from("Deadline","Due").convert(String::trim).format("dd/MM/yyyy"),
    bigint("batchId").constant(42L),
    nvarchar("label",150).computed(row -> row[0]+" / "+row[1])
).write(pool,file);
```

First matching alias wins. Duplicates follow reader policy. Local text conversion
overrides global, then typed decoding, string trim, emptyAsNull, typed default,
required and optional UTF-16-safe nvarchar truncation run in order. Blank source cells already decode as null.
Computed columns run last in declaration order with a borrowed read-only array.
Explicit arrays bypass these rules. Use `copy.map(row -> new Object[]{row.longValue(0)}).write(pool,file)`
or `copy.transform(MyIterator::new).write(pool,file)` to control all output columns.

### Optional block handoff

`writer.threadFactory(factory).asyncBlocks(8,64,262144)` queues eight blocks
of at most 64 rows with a 256 KiB estimated payload per block. One additional
block can be filling and another draining, plus an incoming row. Oversize rows
fail. This estimate is not a JVM memory cap. Block shells are recycled, rows
are independent snapshots. Avoid blocks if producing a row needs a previous
row to be acknowledged. See [measurements](../benchmarks/README.md).

Location tracking for STRICT validation or progress and final reports adds one
small object per queued row outside the payload estimate. Changing reporting
does not affect the row size limit. At each `commitEvery(n)` boundary the
producer flushes a partial block. After the cancellation and failure checks,
the consumer commits a full window without waiting for the next output.
The producer can still read ahead. Within a block, keep rows independent.

### Counters and ownership

Use `writer.progress(10000, listener).onReport(finalListener)`. The JDBC caller
publishes periodic snapshots after validation and at confirmed commits. Read and
transformed counts may be ahead of driverRows. Committed rows exclude borrowed
transactions. In STRICT mode and with reporting, an async row carries the last
source location and split ordinal. Arbitrary iterators may read ahead or reorder
rows, so retain your own keys for exact attribution in that case. Never treat
a server exception as proof of a single offending row.

The producer snapshots byte arrays, supported dates and RowView. Nested arrays
and unrecognized mutable objects are rejected. Transform them to scalar values
before enqueue. Do not mutate retained objects from another thread during copy.

### Import statistics and bottleneck diagnostics

```java
// Pick one immutable configuration. Only the last statistics setting applies.
RowBindBulkCopy regular = writer.printSimpleStatistics(50_000, log::info);
RowBindBulkCopy investigate = writer.printDetailedStatistics(log::info);
investigate.write(pool, file);
```

Both methods accept either a printer alone (final only) or a positive interval and a printer.
Statistics are off by default. The writer selects the plain, simple or detailed input once per
execution. Each driver window selects its final validator once. NONE trusts arrays, BASIC checks
width, STRICT also validates non-null values. Source conversion still runs in every mode.

- Every N validated **driver rows** triggers a periodic report. A split emitting ten rows counts
  ten times. A commit triggers no additional statistics. A final report follows cleanup on success,
  failure or cancellation, even at an exact multiple or with no data. A zero-row final interval
  has rate `na`. Average and interval rates use driver rows and elapsed wall time.
- Each line is a separate synchronous call on the JDBC caller. The process-local task ID keeps
  shared-writer logs separable. Use a thread-safe sink. To add a safe file label, use
  `line -> log.info("[{}] {}", importId, line)`. RowBind omits paths, cell values, exception messages
  and credentials. A throwing printer cannot change the transaction result or replace the import
  exception. Later lines are still attempted. Slow printers can affect throughput and timeouts.
  Existing `progress` and `onReport` callbacks retain their own behavior.
- Source counts precede filtering, output counts follow transformation, driver counts follow
  validation. Async counters can lead the driver and periodic snapshots are approximate.
  `committedRows` counts confirmed local commits only. LOCAL can include earlier successful
  windows after a failure. CALLER_MANAGED leaves completion to the caller. Reconcile UNKNOWN
  before retrying. NOT_STARTED means input construction failed before execution. Check
  `producerTerminated` and `resourceStage` when cleanup could not be confirmed.

Example final report excerpt with illustrative values (simple mode prints just the first line).

```text
rowbind task=7 report=final status=success outcome=LOCAL sourceRows=800000 outputRows=800000 driverRows=800000 committedRows=800000 elapsedMs=40000.000 avgRowsPerSec=20000.000 intervalRowsPerSec=20000.000
rowbind task=7 batchRows=262144 timeoutSeconds=600 commitEveryRows=0 validation=BASIC async=rows capacity=256 queueUnit=rows blockRows=1 blockBytes=0 intervalRows=0
rowbind task=7 jdbcInclusiveMs=37500.000 writes=1 commitMs=1400.000 commitAttempts=1 rollbackMs=0.000 jdbcCleanupInclusiveMs=32.000 inputCleanupInclusiveMs=0.100
rowbind task=7 fullWaitMs=18500.000 fullEvents=7200 emptyWaitMs=15.000 emptyEvents=8 offerAttempts=800000 pollAttempts=800001 depthSamples=50000 meanDepth=239.200 sampledPeak=256
rowbind task=7 assessment=consumer_jdbc_side confidence=medium evidence=full_wait_high_depth_high_jdbc_high action=check_sys.dm_exec_requests_and_sys.dm_os_waiting_tasks
```

**Reading a detailed final report**

- Elapsed time starts before opening the input and ends before final printing. Setup includes
  cursor open and stage factories, including any eager consumption. Factory timing covers the
  whole supplied factory. A pre-opened cursor excludes earlier work. Header includes preamble
  and mapping compilation. JDBC includes iterator pulls, driver and network work. Cleanup can
  include rollback or joining the producer. Source close can occur at EOF inside an iterator pull.
  Timings nest and async stages overlap. Never sum them or interpret JDBC time as server CPU.
- `EstMs` extrapolates one sample per 64 calls, with distinct counters for physical data records,
  output pulls, validation, snapshots and enqueue attempts. `na` means unavailable. Read/decode
  measures the parser. Binding includes typed projection or DTO/raw construction and reader
  callbacks. Transform measures outer iterator work excluding nested parser/binding time.
  Periodic workloads can bias samples. Queue depths are sampled before every 16th offer in rows
  or blocks. The peak is sampled. Offer time excludes the timed retry after a full queue.
  Full/empty waits include scheduling time after a failed immediate operation. Retries during
  one continuous wait count as one event.
- Treat conclusions as hypotheses. Fewer than 1,024 driver rows, under 100 ms, reported errors
  or inadequate samples suppress diagnosis. Commit time at least half of elapsed suggests checking
  commit windows and log flush waits. Repeated empty waits with low depth suggest profiling
  reading and mapping. Full waits with high depth and long JDBC calls point to the consumer.
  Inspect SQL Server request and wait DMVs independently. Compare queue sizes or row/block mode
  for backpressure, and compare a counting sink for mixed results. No local metric identifies
  server CPU, blocking, memory grants or a network fault.
