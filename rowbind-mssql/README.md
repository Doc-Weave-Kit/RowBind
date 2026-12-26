# RowBind SQL Server adapter

From the repository root, run `mvn clean install` then `mvn -f rowbind-mssql/pom.xml clean install`. Applications using Bulk Copy can depend on `io.github.doc-weave-kit:rowbind-mssql:0.1.0-SNAPSHOT` alone. It brings in core and Microsoft JDBC 13.6.2.jre8. Ordinary readers use only `rowbind`, which has no dependency on this artifact or the driver. To test another driver, add `-Dmssql.version=12.8.1.jre8` to the adapter build. Align the driver's version in the application too. No URL switch is required for explicit bulk copy.

## Start with RowBindBulkCopy

See the [file import guide](../docs/IMPORT-GUIDE.md) or [中文导入指南](../docs/IMPORT-GUIDE.zh-CN.md) for complete examples. With static imports from BulkColumn and a Path, use the following pattern.

```java
RowBindBulkCopy copy = RowBindBulkCopy.into("dbo.ImportTemp")
        .columns(bigint("recordId").from("Record ID"),
                 nvarchar("owner", 100).from("Owner"),
                 datetime2("dueDate", 3).from("Due Date"));
long sent = copy.write(pool, file);
```

A dedicated local DataSource defaults to one transaction for the file. Chain `.commitEvery(n)` for independent output windows. A borrowed Connection keeps its transaction settings and rejects `commitEvery`. Both paths close the cursor. Defaults are 262,144 rows per driver batch, 600 seconds for Bulk Copy, keep nulls enabled, table lock and internal transactions disabled. Each setting returns a new configuration.

Pass `RowBind.raw(file).sheet("Import")` instead of the Path to configure reading. Direct imports require headers by default, using the destination name unless overridden. Use `varchar("dataType", 255).optional().defaultValue("Unknown")` to allow a missing header while still validating present input. Direct varbinary reads standard Base64. One array per cursor is reused across driver batches and commit windows. Inspection of SQLServerBulkCopy.writeBatchData in 12.8.1, 13.2.1 and 13.6.2 (jre8) found local array access and synchronous column consumption before the next advance. Retest this assumption when upgrading drivers. A live direct round trip is included in the optional suite.

For custom calculations use `copy.write(pool, reader, mapper)` or pass `reader.cursor().map(mapper)`. For filtering and expansion pass `reader.cursor().transform(factory)`. To apply `from`, typed defaults and computed columns first, use `copy.mapMapped(fn).write(pool, file)` or `copy.transformMapped(factory).write(conn, reader)`. These callbacks receive owned arrays in destination order. See the [40-column split example](../docs/IMPORT-GUIDE.md#24-edit-or-split-after-projection).

Numeric constants and defaults are converted once. For example, `tinyint("dataType").constant(0)` accepts an integer literal. Custom output arrays still require Short for tinyint. JDBC wrappers are resolved only for Bulk Copy. See [connection ownership](../docs/CONTAINERS.md).

### Composing a writer

`into` and all four transformation methods return `RowBindBulkCopy`. Recompile callers after upgrading. Keep the result of each configuration call. For example, `copy.mapMapped(clean).transformMapped(split).mapMapped(finish).batchSize(5000)` appends stages without changing `copy`. Declare columns anywhere before writing. One initial `map` or `transform` replaces file projection. DTO mappers, array cursors and cursor factories accept only mapped stages. See [terminal overloads](../docs/API.md#bulk-copy-stage-order).

### Bounded imports

`copy.async(256).write(pool, file)` adds one producer per write. To create an entire pipeline on that thread pass `copy.async(256).write(pool, () -> reader.cursor().transform(factory))`. Use `async(capacity, threadFactory)` to customize the thread. Queued arrays are copied. The producer snapshots mutable binary, date, timestamp and RowView values and rejects unknown value types. Consumers own JDBC. An active local transaction attempts rollback after failure. Committed windows remain durable. A borrowed Connection remains external. A five-second join timeout leaves producer termination unconfirmed. See [cancellation, ownership and interruption](../docs/IMPORT-GUIDE.md#optional-bounded-pipeline). The [offline benchmark](../benchmarks/README.md) favors synchronous execution for a cheap consumer.

### Validation levels

Statistics are disabled by default. Use `copy.printSimpleStatistics(50_000, log::info)` for periodic and final totals or `copy.printDetailedStatistics(log::info)` for final diagnostics only. Each line carries a task ID. See [statistics and interpretation](../docs/IMPORT-GUIDE.md#import-statistics-and-bottleneck-diagnostics) and [offline measurements](../benchmarks/README.md#bulk-copy-statistics-overhead).

Default `BulkValidation.BASIC` checks only array presence and width. `copy.validation(BulkValidation.NONE)` skips all output checks. Opt into `copy.validation(BulkValidation.STRICT)` for previous per-value validation. Low-level constructors accept a validation level after the optional output limit and an optional VARCHAR charset after the level. Declaration checks, input decoding and conversion errors are independent of these levels. Configure STRICT when silent coercion would be costly. Always verify the destination.

The configuration shares immutable column definitions, projected decoders and ordinals. Only STRICT allocates reusable varchar encoding buffers per window. `next()` applies the selected checks once per output. `getRowData()` returns the cached array. See [allocation measurements](../benchmarks/README.md).

## Low-level adapter with an external transaction

The example assumes an application-owned, non-enlisted Microsoft JDBC connection and a trusted destination. The caller owns the connection and the outermost cursor. Pass a fresh connection with auto-commit disabled. The adapter borrows the iterator. Use one connection, bulk copy, cursor and adapter per worker. Only immutable metadata may be shared.

```java
import com.microsoft.sqlserver.jdbc.*;
import io.github.chrislee0.rowbind.RowCursor;
import io.github.chrislee0.rowbind.mssql.*;
import java.sql.Connection;
import java.util.*;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

class ImportFile {
    static final List<BulkColumn> COLUMNS = Collections.unmodifiableList(Arrays.asList(
        integer("recordId"), nvarchar("itemId", 64), nvarchar("calculated", 100)));

    static void write(Connection conn, RowCursor<Object[]> rows) throws Exception {
        if (conn.getAutoCommit()) throw new IllegalArgumentException("Disable auto-commit first");
        try {
            try (SQLServerBulkCopy bulk = new SQLServerBulkCopy(conn)) {
                SQLServerBulkCopyOptions options = new SQLServerBulkCopyOptions();
                options.setTableLock(false);
                options.setBatchSize(262144);
                options.setBulkCopyTimeout(120);
                options.setKeepNulls(true);
                options.setUseInternalTransaction(false);
                bulk.setBulkCopyOptions(options);
                bulk.setDestinationTableName("dbo.ImportTemp");
                IteratorBulkData data = new IteratorBulkData(rows, COLUMNS);
                data.addMappings(bulk);
                bulk.writeToServer(data);
            }
            conn.commit();
        } catch (Exception | Error failure) {
            try { conn.rollback(); }
            catch (Exception rollback) { failure.addSuppressed(rollback); }
            throw failure;
        }
    }
}
```

The batch size controls driver batches. One commit here covers the entire file. For bounded transactions use an outer `while (rows.hasNext())` loop with a new bulk copy and `new IteratorBulkData(rows, COLUMNS, 262144)` for each write and commit. A window counts **output** rows and never advances beyond its boundary, even mid-expansion. Keep the same cursor open. If a write fails, roll back the current transaction, discard that cursor and reconcile the staging table and checkpoint before restarting. Previous commits survive. A lost commit acknowledgement may leave the outcome unknown. Never replay automatically.

## Data contract

Each call to next advances once. Repeated getRowData returns the same array until the next advance. It throws before the first row, after failure and at EOF. Supply a fresh array per output. Column names drive explicit one-based ordinal-to-name mappings. Use null for SQL NULL. Use setKeepNulls(true) when a destination default should not replace it. No schema discovery or coercion is performed here.

| Factory | Java value | STRICT value checks and declared limits |
| --- | --- | --- |
| tinyint, smallint | Short | 0–255 and −32768–32767 respectively. Direct conversion always checks the range. |
| integer, bigint, bit | Integer, Long, Boolean | Exact wrapper type |
| decimal | BigDecimal | Precision 1–38 and scale 0–precision. Excess fractional scale fails even for trailing zeros |
| datetime | java.sql.Timestamp | From 1753-01-01 through the last representable tick in year 9999. Reject rounding overflow. |
| date, datetime2 | java.sql.Date, java.sql.Timestamp | datetime2 scale 0–7. Reject sub-scale nanos. Allow room for Timestamp's fractional text |
| nvarchar, nvarcharMax | String | UTF-16 code units, 1–4000 or MAX. A supplementary character takes two units |
| varchar, varcharMax | String | 1–8000 bytes or MAX. Reject unencodable text. |
| varbinary, varbinaryMax | byte[] | 1–8000 bytes or MAX. Direct files use standard Base64. |

`varchar("owner", 100)` and `varcharMax("details")` inherit `.varcharCharset(charset)` from the writer, defaulting to UTF-8. Pass an explicit charset last to override either declaration. This controls STRICT byte validation only. See [the import guide](../docs/IMPORT-GUIDE.md#varchar-encoding-and-sql-server-types).

For Microsoft JDBC 13.6.2, MAX uses JDBC VARCHAR or VARBINARY with precision Integer.MAX_VALUE. SQLServerBulkCopy uses precision above 8000 for its large-value path. Both datetime factories report TIMESTAMP. Legacy datetime reserves 29 characters for Timestamp text and uses scale 3. The driver consults the destination type in binary mode. Test both temporal modes with your actual server.

Local checks reflect source metadata. Destination collation, code page, temporal conversion, nullability, truncation and server limits require a real database test. Use Unicode types when unsure. Each MAX value occupies memory as a String or byte array. Encoding buffers are bounded. Do not serialize a live adapter even though the driver interface extends Serializable.

## Operations

Use a cancellationCheck callback to throw from row production. It cannot interrupt blocked JDBC I/O. Configure bulk and connection timeouts, and use only cancellation supported by your driver and pool. On worker failure signal peers, wait for actual termination and verify rollback before staging cleanup or publication. Never switch incomplete data. Start with 1, 2 and 4 files. Test heap and CCI locking separately.

The Microsoft constructor accepts specific driver connection implementations. Test Liberty pool wrappers and transaction enlistment in deployment. Do not blindly unwrap, close a physical connection, or call local commit/rollback under a container-managed transaction. This example does not manage JTA.

[Bulk copy](https://learn.microsoft.com/en-us/sql/connect/jdbc/using-bulk-copy-with-the-jdbc-driver) · [Columnstore loading](https://learn.microsoft.com/en-us/sql/relational-databases/indexes/columnstore-indexes-data-loading-guidance)

## Verification

Run `mvn clean install` at the repository root and `mvn -f rowbind-mssql/pom.xml clean test`. The test runner checks offline connection ownership, simulated commits and rollbacks, metadata, validation, exception propagation and output windows that split a single source row across calls. Without `ROWBIND_SQLSERVER_TEST_URL` it prints an explicit integration skip.

Set that environment variable to a complete JDBC URL via a private test environment only. Never commit credentials. Rerun the adapter tests on a disposable SQL Server with local temp table and clustered columnstore support and access to session waits and tempdb rowgroup metadata. The optional test creates session-local tables, verifies reordered columns, nulls, Unicode, datetime2, legacy datetime rounding, small integer and bit values, MAX text and binary, rollback and source cancellation. It runs 1/2/4 workers with separate tables at 11,000, 102,400 and 262,144 rows each. It checks row totals, logs actual rowgroup states and reports per-worker wall time including commit, source time and session wait deltas. Source timing includes iteration and conversion. The remainder includes validation, driver, network and SQL work. These are independent tempdb loads and do not model concurrent writes to a shared staging table or a Liberty pool.

See [projection and transform examples](../docs/IMPORT-GUIDE.md) and [container shutdown](../docs/CONTAINERS.md).
