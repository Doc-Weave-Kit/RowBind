# Remaining work

## P1 — Date type compatibility

- [ ] Support `java.util.Date` as a mapped DTO field and typed projection for CSV, XLSX and XLSB. Reuse existing date parsing, custom formats, converters and Excel epoch handling. Define configurable time-zone semantics for timezone-less input, document the default and daylight-saving behavior, preserve millisecond precision, and avoid sharing mutable Date instances. Add regression tests and update API documentation.

## P1 — Performance (unified representation first, Excel before CSV)

### Typed binding on the shared RowBuffer

  - [ ] XLSB native binding: extend existing exact-integer fast path to floating-point, boolean and other numeric targets, including cached formula results where equivalent. Preserve precision, signed zero and existing text conversion semantics; fall back when needed.
  - [ ] XLSX typed binding: parse numeric values directly from StAX character slices where safe; handle fragmented events and buffer lifetime. Preserve lexical text for string mappings, converters, multiple target mappings and exact decimal semantics.
  - [ ] Shared numeric conversion engine: range-checked primitive parsing for byte/short/int/long and appropriate floating-point/boolean conversions, with exact decimal/scientific notation fallback where required.
  - [ ] Shared Excel date serial engine: prioritize XLSB binary dates and XLSX numeric text dates; avoid String and BigDecimal intermediates where safe, construct target date/time types directly, and coordinate with java.util.Date support. Preserve 1900/1904 epochs, fictitious 1900-02-29 rejection, negative serials, millisecond rounding and day rollover; fall back to exact decimal conversion at uncertain boundaries and preserve converter behavior.
  - [ ] CSV integration after Excel performance work: reuse the typed buffer and common numeric parsers directly on character slices; preserve overflow, malformed input, quoting, cross-buffer fields and textual representations, with fallback for converters.
  - [ ] Validate incrementally: retain Java 8 and zero core dependencies; test DTO, raw RowView and direct Bulk Copy projection, mixed types, multiple target mappings, formulas, converters and boundary values. Benchmark date-heavy, numeric-heavy, text-heavy, narrow and wide workbooks before/after, including allocation, GC and throughput. No performance claims without measurements.
- [ ] Excel unmapped strings: avoid unnecessary shared-string retrieval, decoding and allocation where possible while preserving index validation, formula checks, nonempty-row semantics and resource limits.
- [ ] Excel large text: profile and reduce buffer expansion, redundant copying and rich-text concatenation; bound retained scratch capacity after unusually large fields.
- [ ] Thread-safe bounded asynchronous pipeline (opt-in; synchronous by default): one additional producer thread owns the upstream reader and Map/Transform; the calling thread owns consumption and JDBC resources. Start with ArrayBlockingQueue, configurable capacity and backpressure. Guarantee safe publication and ownership of queued rows; snapshot reused arrays, mutable values and borrowed views as required, or explicitly reject unsupported ownership patterns. The pipeline coordination must be thread-safe (single producer/single consumer; not concurrent arbitrary cursor calls). Any failure on either side must fail the entire operation, publish the first cause atomically, request peer cancellation, wake blocked queue operations, prevent successful completion/commit, and preserve secondary failures as suppressed. Handle normal EOF, early close, interruption, cancellation, startup failures and deterministic owner-thread cleanup; do not rely on an end marker that can block on a full queue. Use cooperative interruption and bounded waits, document limitations for uninterruptible callbacks/I/O/JDBC and never claim termination or rollback before confirmation. Preserve caller-owned transaction semantics; roll back library-owned active transactions on failure, and document partial commits. Test both failure directions, full/empty queues, races, ordering, ownership, cancellation, cleanup and thread leaks using deterministic offline tests and simulated consumers; benchmark bounded throughput, allocation and GC without requiring a real SQL Server or Liberty environment. Clearly distinguish offline verification from unverified integration behavior.

## P2 — Performance

- [ ] Date parsing fast paths: optimize common fixed date/time formats beyond the existing ISO improvements; preserve strict parsing and fall back to the existing formatter for unsupported patterns or custom converters.
- [ ] Shared String hot cache: optimize the existing bounded decoded-string cache for spilled XLSX/XLSB shared string tables; evaluate indexing/boxing overhead, eviction and oversized-entry policy. Benchmark repeated and high-cardinality workloads, memory usage and disk reads. Avoid unbounded caches.
- [ ] Shared String spill I/O: profile offset and payload reads/writes, buffering and UTF-8 encoding/decoding; reduce redundant I/O and allocations without breaking bounded memory, random access, cancellation or cleanup. Measure actual filesystem allocation and throughput.

## Other remaining work

- [ ] Extend the hostile-input and high-cardinality matrix, including repeated-string workloads and actual filesystem allocation if needed.
