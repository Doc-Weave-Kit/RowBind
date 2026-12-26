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

See [measurements and experiment decisions](benchmarks/README.md),
[container deployment](docs/CONTAINERS.md) and
[integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

The wide XLSX trials did not demonstrate a speedup. Real SQL Server and
Liberty behavior remains unverified.
