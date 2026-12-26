# Remaining work

## P1 — Optional Bulk Copy source headers

- [ ] Add immutable fluent `BulkColumn.optional()` for direct file projections. Keep required source-header matching as the default. If no alias matches an optional column, supply null and apply the existing typed default/required rules; if a header matches, decode normally. Preserve alias precedence and duplicate-header errors; do not suppress conversion errors or ambiguous matches.
- [ ] Define `optional()` as source-header optionality only, independent of SQL nullability and `.required()` value validation. Missing optional headers must not allocate a source slot or invoke a text converter. Preserve `.constant(...)`, `.computed(...)` and custom map/transform behavior. Reject an import with no matched source headers unless the existing explicit constant/computed-only policy allows it.
- [ ] Add CSV/XLSX/XLSB tests for present/missing optional headers, aliases, defaultValue, required, duplicate headers, invalid values, and mixed required/optional projections. Update English and Chinese import guides with `varchar("dataType", 255).optional()` and `.optional().defaultValue("Unknown")` examples.

## P1 — Unify Bulk Copy fluent transformation configuration

- [ ] Refactor all four public transformation methods (`map`, `transform`, `mapMapped`, `transformMapped`) to return immutable `RowBindBulkCopy` configurations, not `Source`. Remove the public `Source` intermediate type; breaking API changes are acceptable. Keep existing function parameter types and terminal write overloads where applicable.
- [ ] Store an immutable ordered transformation pipeline in the writer configuration. Allow mapped stages to compose repeatedly in declaration order, with ordinary writer settings (`columns`, `batchSize`, `async`, `validation`, etc.) usable before or after stages. Preserve configuration across every copy/configuration method. An optional raw RowView map/transform may appear only once at the start; otherwise start from the existing typed BulkColumn projection. Reject incompatible stage ordering explicitly rather than silently ignoring stages. Define behavior for all terminal write/tryWrite overloads: apply applicable stages exactly once and reject unsupported input/stage combinations clearly.
- [ ] Preserve existing mapped-row independent ownership, mutable-value isolation, final-array transfer, async snapshots, ordinary direct-import buffer reuse, lazy streaming, cancellation, cursor closure, source/output counters, validation, error and transaction semantics. Do not introduce per-row configuration allocation or intermediate materialized lists. Keep transformation state per scan, with factories invoked once per scan.
- [ ] Add regression tests for fluent configuration ordering, multiple mapped stages around one-to-many expansion, raw-to-mapped composition, invalid stage ordering, immutable configuration reuse, synchronous/asynchronous execution and all applicable terminal overloads. Update English/Chinese guides and examples; remove references to the public Source type.

See [measurements and experiment decisions](benchmarks/README.md),
[container deployment](docs/CONTAINERS.md) and
[integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

The wide XLSX trials did not demonstrate a speedup. Real SQL Server and
Liberty behavior remains unverified.
