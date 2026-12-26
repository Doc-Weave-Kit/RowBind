# Remaining work

## P0 — Safe SQL Server connection unwrapping

- [ ] Resolve the Microsoft JDBC connection before constructing `SQLServerBulkCopy`, supporting native connections and JDBC pool/container wrappers (Spring, HikariCP, Tomcat, Liberty). Prefer a direct compatible connection or standard JDBC `unwrap` to a driver-supported type. Do not add mandatory container dependencies.
- [ ] Avoid recursive wrapper traversal. If fallback traversal is needed, use an iterative loop with identity-based visited tracking and a hard maximum depth (e.g. 16); fail fast on self-return, cycles, null, unsupported wrappers or depth exhaustion. Never retry the same wrapper/type indefinitely. Preserve original exceptions and report wrapper/driver class and classloader details without credentials. Document that a broken third-party unwrap implementation may itself recurse internally; do not attempt unbounded recovery.
- [ ] Keep original connection ownership and transaction semantics: use the resolved native connection only for Bulk Copy; never independently close it, change its transaction settings or acquire a replacement connection. Commit/rollback/close via the original lease for locally owned transactions; leave borrowed/managed transactions to their owner. Diagnose driver classloader mismatch rather than unsafe casts or blind reflection.
- [ ] Add offline regression tests for native pass-through, successful wrapper unwrap, unsupported unwrap, null/self-return, cyclic/deep wrappers where applicable, exception propagation and connection ownership. Update English and Chinese import/container guides; document that real Liberty/SQL Server compatibility requires deployment verification.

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

## P1 — Optional Bulk Copy source headers

- [ ] Add immutable fluent `BulkColumn.optional()` for direct file projections. Keep required source-header matching as the default. If no alias matches an optional column, supply null and apply the existing typed default/required rules; if a header matches, decode normally. Preserve alias precedence and duplicate-header errors; do not suppress conversion errors or ambiguous matches.
- [ ] Define `optional()` as source-header optionality only, independent of SQL nullability and `.required()` value validation. Missing optional headers must not allocate a source slot or invoke a text converter. Preserve `.constant(...)`, `.computed(...)` and custom map/transform behavior. Reject an import with no matched source headers unless the existing explicit constant/computed-only policy allows it.
- [ ] Add CSV/XLSX/XLSB tests for present/missing optional headers, aliases, defaultValue, required, duplicate headers, invalid values, and mixed required/optional projections. Update English and Chinese import guides with `varchar("dataType", 255).optional()` and `.optional().defaultValue("Unknown")` examples.

## P1 — Safe constant and default value coercion

- [ ] Share a type-aware coercion mechanism between `BulkColumn.constant(Object)` and `defaultValue(Object)`. Normalize values to the declared JDBC/Java target type once during configuration or plan compilation, never per row. Preserve null and already-compatible values.
- [ ] Accept safe numeric conversions, including `tinyint("dataType").constant(0)` and `smallint(...).constant(1)` to Short, `bigint(...).constant(100)` to Long, and numeric 0/1 to Boolean for bit. Reject overflow, fractional values for integral targets, non-finite numbers, invalid bit values and silent truncation or unintended precision loss. Validate tinyint range 0–255 independently of Java Short range. Preserve existing schema, charset, length, precision and scale validation semantics.
- [ ] Keep coercion independent of per-row validation level for invalid numeric conversions; provide clear configuration errors naming the column, target type and reason. Do not change custom map/transform output contracts. Add boundary, null, exact conversion, invalid conversion and default/constant parity tests, and update English/Chinese import documentation.

## P1 — Post-projection mapped row transformations

- [ ] Add `RowBindBulkCopy.transformMapped(Function<Iterator<Object[]>, Iterator<Object[]>>)` and companion `mapMapped(Function<Object[], Object[]>)`, returning a fluent source supporting DataSource/Connection and Path/configured raw reader writes. Preserve existing raw RowView map/transform APIs. Share implementation where practical.
- [ ] Execute the existing compiled BulkColumn projection first (header aliases, typed decoding, constants, defaults, optional headers when available, computed fields, and other projection rules), then invoke the mapped transformation, then validate/send final arrays. Document that computed values are calculated before transformation and are not automatically recomputed after changed fields. Output positions follow columns() declaration order, not source header order.
- [ ] Memory safety: mapped transformations must receive independently owned Object[] arrays, never a reused/borrowed projection buffer. Prefer producing one owned array per source row directly rather than allocating then cloning; preserve existing buffer reuse for direct imports without transformations. Ensure mutable JDBC values (byte[], Date, Timestamp and other supported mutable values) cannot be overwritten by subsequent source reads; document shallow clone aliasing and output ownership. Permit in-place one-to-one mapping and transferring the original array for the final split output. Require fresh/independently owned output arrays for retained or multiple outputs, no mutation after handoff, and retain async snapshot guarantees. Do not accumulate entire files or require intermediate lists.
- [ ] Preserve cursor closure, cancellation checks, producer-thread ownership, error propagation, source/output counters, transaction boundaries and final output validation across synchronous and async writes. Support zero-to-many outputs and lazy lookahead; transformation factory invoked once per scan. Test repeated hasNext(), lookahead, retained source arrays across advances, mutation isolation, null/mutable values, one-to-one in-place mapping, zero/one/many outputs, final-array transfer, async handoff, cancellation/failures and reader reuse. Verify no extra allocation regression for ordinary direct projection. Update English/Chinese import guides with a 40-column Details/Path split example and ownership contract.

See [measurements and experiment decisions](benchmarks/README.md),
[container deployment](docs/CONTAINERS.md) and
[integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

The wide XLSX trials did not demonstrate a speedup. Real SQL Server and
Liberty behavior remains unverified.
