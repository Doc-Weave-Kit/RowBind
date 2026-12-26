# Remaining work

## P1 — DTO field mapping controls

- [ ] Add fluent `RowBind<T>.autoMapping(boolean enabled)` with `true` as the backward-compatible default. `autoMapping(true)` retains implicit field-name matching plus explicit `map(...)` overrides; `autoMapping(false)` maps only explicitly selected DTO fields. Unselected fields retain Java initializers/defaults. A field-level converter or format alone should not implicitly opt a field into explicit-only mode; require an explicit source mapping.
- [ ] Add fluent `RowBind<T>.ignore(String... fields)` to exclude named Java DTO fields from binding, including implicit matches. Define ignore as taking precedence over explicit mappings regardless of call order; reject unknown or non-bindable field names with a clear configuration error. Repeated ignores are idempotent. Ignored fields retain initializers/defaults.
- [ ] Integrate both controls into header-plan compilation and cache invalidation; avoid decoding, converting or assigning excluded fields, while preserving existing file-level validation (including formulas and shared-string references). Preserve explicit alias, duplicate, prefix, case, whitespace and missing-header rules for selected fields. Reject a configuration/header with no selected matching fields instead of silently producing empty DTOs. Scope controls to DTO binding, not raw RowView or explicit BulkColumn projections.
- [ ] Add CSV/XLSX/XLSB regression tests for default automatic mapping, explicit-only mapping, re-enabling automatic mapping, ignored implicit/explicit/inherited fields, conflicts and invalid field names, missing headers, retained initializers and reader reuse after configuration changes. Update English and Chinese API guides/README with examples and precedence rules.

```java
RowBind.read(file, SourceRecord.class)
    .autoMapping(false)
    .map("recordId", "Record ID")
    .map("owner", "Owner Name");

RowBind.read(file, SourceRecord.class)
    .autoMapping(true)
    .ignore("status", "remarks");
```

## P1 — VARCHAR charset configuration

- [ ] Add `BulkColumn.varchar(String name, int bytes)` while retaining the existing `varchar(String name, int bytes, Charset charset)` overload. The two-argument overload inherits the writer-level VARCHAR charset; the three-argument overload always overrides it for that column.
- [ ] Add immutable fluent `RowBindBulkCopy.varcharCharset(Charset charset)` to configure the default for all VARCHAR columns without an explicit charset. Use UTF-8 as the documented library default (never the JVM platform default); callers must configure the charset of their actual SQL Server column collation. Reject null configuration. Keep this independent of the source CSV charset and NVARCHAR handling.
- [ ] Resolve the effective charset once per writer schema/configuration, preserve all column rules and immutable configuration copies, and keep encoder/buffer state local to each import. Ensure direct projection, custom array transformations, synchronous/async imports and low-level IteratorBulkData use consistent effective charsets (provide a charset-aware low-level overload if needed). Preserve existing validation modes; STRICT validates encoded byte length and rejects unencodable characters. Do not imply that the charset changes the server collation or JDBC wire encoding.
- [ ] Add tests for UTF-8 defaults, writer-level charset, explicit per-column override, byte length versus character length, unmappable characters, immutable writer reuse and unaffected NVARCHAR/CSV behavior. Update English and Chinese documentation.

```java
RowBindBulkCopy.into("dbo.ImportTemp")
    .columns(
        varchar("owner", 100),
        varchar("details", 8000),
        varchar("legacyCode", 50, Charset.forName("GBK"))
    )
    .varcharCharset(StandardCharsets.UTF_8)
    .write(dataSource, file);
```

## P1 — SQL Server DATETIME support

- [ ] Add `BulkColumn.datetime(String name)` for legacy SQL Server DATETIME columns, without a scale argument. Retain the existing `datetime2(name, scale)` and `date(name)` APIs unchanged.
- [ ] Reuse the Timestamp-based projection and conversion path, including custom formats and Excel serial dates. Verify the driver's bulk-copy source metadata and temporal encoding compatibility; JDBC TIMESTAMP alone does not distinguish DATETIME from DATETIME2. Keep an explicit internal distinction where needed for validation.
- [ ] In STRICT mode, validate the DATETIME range (1753-01-01 through 9999-12-31 23:59:59.997, accounting for server rounding). Allow normal fractional-second rounding to SQL Server's approximately 1/300-second ticks; do not apply DATETIME2 scale-alignment checks or silently round in Java unless required and documented. Reject overflow, including rounding past the maximum. Preserve BASIC/NONE behavior.
- [ ] Cover direct projection and transformed Object[] inputs, nulls, boundary dates, fractional seconds, and unchanged DATETIME2 behavior with offline tests. Document server-side rounding and the need to verify real SQL Server/JDBC compatibility; update English and Chinese API guides.

```java
.columns(
    datetime("importDate"),
    datetime2("updatedAt", 3)
)
```

## P1 — Additional SQL Server BulkColumn types

- [ ] Add `varcharMax(String name)` and `varcharMax(String name, Charset charset)` for VARCHAR(MAX), using the same writer-level charset inheritance and explicit override rules as VARCHAR(n). Verify the Microsoft JDBC bulk-copy MAX/LOB metadata and length representation. In STRICT mode, validate encoding and byte length incrementally with bounded reusable buffers; never allocate a buffer proportional to the declared MAX capacity. Preserve existing VARCHAR(n) behavior.
- [ ] Add `tinyint(String name)` and `smallint(String name)`. SQL Server TINYINT is unsigned (0–255), while SMALLINT is signed (-32768–32767). Use a Java representation that can hold the full TINYINT range (e.g. Short, not Byte), with JDBC-compatible metadata and documented Object[] types. Validate range before narrowing in direct projections and in STRICT custom-array validation; do not silently wrap or truncate.
- [ ] Retain the existing `varbinary(String name, int bytes)` for VARBINARY(n), and add `varbinaryMax(String name)` for VARBINARY(MAX). Reuse byte[] and Base64 decoding for direct input, verify MAX/LOB metadata, and avoid allocating buffers based on the declared maximum. Document that a single large value still occupies memory and that this does not promise intra-cell LOB streaming.
- [ ] Cover direct file projections, custom Object[] inputs, nulls, boundary lengths/ranges, non-ASCII VARCHAR(MAX), unencodable characters, Base64 errors, and sync/async imports. Preserve validation modes, immutable schemas and Java 8 compatibility. Add English/Chinese API documentation and flag actual SQL Server/JDBC LOB interoperability as requiring live validation.

```java
.columns(
    varcharMax("details"),
    tinyint("severity"),
    smallint("score"),
    varbinary("hash", 32),
    varbinaryMax("payload")
)
```

See [measurements and experiment decisions](benchmarks/README.md),
[container deployment](docs/CONTAINERS.md) and
[integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

The wide XLSX trials did not demonstrate a speedup. Real SQL Server and
Liberty behavior remains unverified.
