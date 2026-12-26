# Remaining work

## P0 — Integration verification

- [ ] Run the [opt-in SQL Server suite](rowbind-mssql/README.md#verification) and verify Liberty pool and transaction behavior. Record actual waits, cancellation, throughput and CCI states. No test server configured.

## P1 — Date type compatibility

- [ ] Support `java.util.Date` as a mapped DTO field and typed projection for CSV, XLSX and XLSB. Reuse existing date parsing, custom formats, converters and Excel epoch handling. Define configurable time-zone semantics for timezone-less input, document the default and daylight-saving behavior, preserve millisecond precision, and avoid sharing mutable Date instances. Add regression tests and update API documentation.

## P1 — Performance (Excel first)

- [ ] Excel native date serial fast paths: prioritize XLSB binary numeric dates and XLSX numeric text dates. Share a serial conversion engine, avoid String and BigDecimal intermediates where safe, and construct target date/time types directly where possible. Preserve 1900/1904 epochs, rejection of fictitious 1900-02-29, negative serials, millisecond rounding and day rollover; fall back to exact decimal conversion at uncertain boundaries and preserve custom converter behavior. Benchmark date-heavy workbooks and test DTO and direct Bulk Copy projection. Coordinate with java.util.Date support. Complete Excel performance work before CSV-specific optimizations.
- [ ] XLSB: bind floating-point values directly from binary records where precision and existing conversion semantics are preserved. Evaluate other numeric targets and formula results under the same constraints. Keep format readers package-private and storage/conversion helpers internal.
- [ ] CSV: parse numeric values directly from character buffer slices without intermediate Strings where possible. Preserve overflow, malformed-input, quoting and cross-buffer behavior; fall back to text for custom converters.
- [ ] Bounded asynchronous pipeline: benchmark a two-thread producer/consumer design (one additional producer thread, calling thread consumes), with reading and Map/Transform on the producer and Bulk Copy or other consumption on the caller. Start with ArrayBlockingQueue, configurable capacity, backpressure, safe ownership of reused arrays, exception propagation, cancellation, deterministic cleanup and transaction safety. Benchmark with a real database before adding a public concurrency API; keep synchronous consumption by default.

## P2 — Performance

- [ ] Date parsing fast paths: optimize common fixed date/time formats beyond the existing ISO improvements; preserve strict parsing and fall back to the existing formatter for unsupported patterns or custom converters.
- [ ] Shared String hot cache: evaluate a bounded cache of decoded strings for spilled XLSX/XLSB shared string tables; benchmark repeated and high-cardinality workloads, memory usage and disk reads. Avoid unbounded caches.

## Other remaining work

- [ ] Remote cleanup remains separate. Keep the excluded streaming component branch. Recheck ancestry, incoming work and open PRs before any future deletions. The current GitHub connector cannot delete refs.
- [ ] Extend the hostile-input and high-cardinality matrix, including repeated-string workloads and actual filesystem allocation if needed.
