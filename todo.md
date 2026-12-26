# Remaining work

## P0 — Integration verification

- [ ] Run the [opt-in SQL Server suite](rowbind-mssql/README.md#verification) and verify Liberty pool and transaction behavior. Record actual waits, cancellation, throughput and CCI states. No test server configured.

## P1 — Date type compatibility

- [ ] Support `java.util.Date` as a mapped DTO field and typed projection for CSV, XLSX and XLSB. Reuse existing date parsing, custom formats, converters and Excel epoch handling. Define configurable time-zone semantics for timezone-less input, document the default and daylight-saving behavior, preserve millisecond precision, and avoid sharing mutable Date instances. Add regression tests and update API documentation.

## P1 — Performance (unified representation first, Excel before CSV)

- [ ] Unified internal typed row representation (foundation for Excel performance; implement first). Refactor RowScan's existing String/integer/type buffers into a package-private, per-cursor reusable RowBuffer, with explicit type tags, primitive payloads (e.g. long[] for integers, boolean and raw double bits), and text references. Allocate only needed storage; avoid per-cell wrapper objects and sentinel collisions. Preserve missing/blank/empty, source cell kind, formula/error handling, resource limits, row accounting and error locations. Compile per-column conversion requirements at header mapping time, including multiple targets for the same source and custom converters. Keep raw RowView behavior, public cursor/map/transform and Bulk Copy contracts unchanged; never let borrowed text slices or mutable buffers escape their lifetime or cross async boundaries.
  - [ ] XLSB native binding: extend existing exact-integer fast path to floating-point, boolean and other numeric targets, including cached formula results where equivalent. Preserve precision, signed zero and existing text conversion semantics; fall back when needed.
  - [ ] XLSX typed binding: parse numeric values directly from StAX character slices where safe; handle fragmented events and buffer lifetime. Preserve lexical text for string mappings, converters, multiple target mappings and exact decimal semantics.
  - [ ] Shared numeric conversion engine: range-checked primitive parsing for byte/short/int/long and appropriate floating-point/boolean conversions, with exact decimal/scientific notation fallback where required.
  - [ ] Shared Excel date serial engine: prioritize XLSB binary dates and XLSX numeric text dates; avoid String and BigDecimal intermediates where safe, construct target date/time types directly, and coordinate with java.util.Date support. Preserve 1900/1904 epochs, fictitious 1900-02-29 rejection, negative serials, millisecond rounding and day rollover; fall back to exact decimal conversion at uncertain boundaries and preserve converter behavior.
  - [ ] CSV integration after Excel performance work: reuse the typed buffer and common numeric parsers directly on character slices; preserve overflow, malformed input, quoting, cross-buffer fields and textual representations, with fallback for converters.
  - [ ] Validate incrementally: retain Java 8 and zero core dependencies; test DTO, raw RowView and direct Bulk Copy projection, mixed types, multiple target mappings, formulas, converters and boundary values. Benchmark date-heavy, numeric-heavy, text-heavy, narrow and wide workbooks before/after, including allocation, GC and throughput. No performance claims without measurements.
- [ ] Excel unmapped strings: avoid unnecessary shared-string retrieval, decoding and allocation where possible while preserving index validation, formula checks, nonempty-row semantics and resource limits.
- [ ] Excel large text: profile and reduce buffer expansion, redundant copying and rich-text concatenation; bound retained scratch capacity after unusually large fields.
- [ ] Bounded asynchronous pipeline: benchmark a two-thread producer/consumer design (one additional producer thread, calling thread consumes), with reading and Map/Transform on the producer and Bulk Copy or other consumption on the caller. Start with ArrayBlockingQueue, configurable capacity, backpressure, safe ownership of reused arrays, exception propagation, cancellation, deterministic cleanup and transaction safety. Benchmark with a real database before adding a public concurrency API; keep synchronous consumption by default.

## P2 — Performance

- [ ] Date parsing fast paths: optimize common fixed date/time formats beyond the existing ISO improvements; preserve strict parsing and fall back to the existing formatter for unsupported patterns or custom converters.
- [ ] Shared String hot cache: optimize the existing bounded decoded-string cache for spilled XLSX/XLSB shared string tables; evaluate indexing/boxing overhead, eviction and oversized-entry policy. Benchmark repeated and high-cardinality workloads, memory usage and disk reads. Avoid unbounded caches.
- [ ] Shared String spill I/O: profile offset and payload reads/writes, buffering and UTF-8 encoding/decoding; reduce redundant I/O and allocations without breaking bounded memory, random access, cancellation or cleanup. Measure actual filesystem allocation and throughput.

## Other remaining work

- [ ] Remote cleanup remains separate. Keep the excluded streaming component branch. Recheck ancestry, incoming work and open PRs before any future deletions. The current GitHub connector cannot delete refs.
- [ ] Extend the hostile-input and high-cardinality matrix, including repeated-string workloads and actual filesystem allocation if needed.
