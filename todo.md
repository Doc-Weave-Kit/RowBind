# Remaining work

## P1 — Performance (unified representation first, Excel before CSV)

### Typed binding on the shared RowBuffer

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
