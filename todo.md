# Remaining work

## P1 — Optional Bulk Copy source headers

- [ ] Add immutable fluent `BulkColumn.optional()` for direct file projections. Keep required source-header matching as the default. If no alias matches an optional column, supply null and apply the existing typed default/required rules; if a header matches, decode normally. Preserve alias precedence and duplicate-header errors; do not suppress conversion errors or ambiguous matches.
- [ ] Define `optional()` as source-header optionality only, independent of SQL nullability and `.required()` value validation. Missing optional headers must not allocate a source slot or invoke a text converter. Preserve `.constant(...)`, `.computed(...)` and custom map/transform behavior. Reject an import with no matched source headers unless the existing explicit constant/computed-only policy allows it.
- [ ] Add CSV/XLSX/XLSB tests for present/missing optional headers, aliases, defaultValue, required, duplicate headers, invalid values, and mixed required/optional projections. Update English and Chinese import guides with `varchar("dataType", 255).optional()` and `.optional().defaultValue("Unknown")` examples.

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
