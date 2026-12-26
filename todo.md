# Remaining work

## P1 — Optional Bulk Copy source headers

- [ ] Add immutable fluent `BulkColumn.optional()` for direct file projections. Keep required source-header matching as the default. If no alias matches an optional column, supply null and apply the existing typed default/required rules; if a header matches, decode normally. Preserve alias precedence and duplicate-header errors; do not suppress conversion errors or ambiguous matches.
- [ ] Define `optional()` as source-header optionality only, independent of SQL nullability and `.required()` value validation. Missing optional headers must not allocate a source slot or invoke a text converter. Preserve `.constant(...)`, `.computed(...)` and custom map/transform behavior. Reject an import with no matched source headers unless the existing explicit constant/computed-only policy allows it.
- [ ] Add CSV/XLSX/XLSB tests for present/missing optional headers, aliases, defaultValue, required, duplicate headers, invalid values, and mixed required/optional projections. Update English and Chinese import guides with `varchar("dataType", 255).optional()` and `.optional().defaultValue("Unknown")` examples.

See [measurements and experiment decisions](benchmarks/README.md),
[container deployment](docs/CONTAINERS.md) and
[integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

The wide XLSX trials did not demonstrate a speedup. Real SQL Server and
Liberty behavior remains unverified.
