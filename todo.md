# RowBind Refactoring Roadmap

Status: proposed work; inspect existing implementation before changing anything. Preserve completed features, simplify APIs freely before release, retain Java 8 compatibility and zero third-party runtime dependencies. Keep a single Maven module.

## P0 — Core architecture and bounded resource usage

- [ ] Separate public API, read engine, binding engine, XLSX/XLSB/CSV parsers and IO/storage. Parsers must not know Java beans; binding must not depend on source format. Keep implementation in internal packages; minimize public APIs and defer SPI until justified.
- [ ] Compile a BindingPlan once per header/schema: resolve aliases, column indexes, target types, setters, converters and date formats before row processing. Use indexed arrays on hot paths; benchmark reflection, MethodHandle and direct method references rather than assuming winners.
- [ ] Unify readAll, forEach, forEachBatch and closeable cursor around one streaming engine. Preserve sheet switching by name/index, configurable header row, row limits and callback-based early stop. Provide raw row access without bean binding; support SQL Server Bulk Copy integration without a JDBC runtime dependency. Document readAll as unbounded by row count unless explicitly limited.
- [ ] Push column projection into parsers: skip unnecessary value decoding, allocations and conversions where format permits; preserve formula-policy semantics explicitly.
- [ ] Bound XLSX/XLSB shared string storage: MEMORY, DISK, HYBRID and AUTO modes; configurable memory budget; UTF-8 data file plus offsets and bounded cache, including index memory in budget. Consider disk-backed indexes for extreme cardinality. Clean up temporary files on success, failure and early stop.
- [ ] Implement cooperative cancellation using only a user-supplied zero-argument, void callback (Runnable or equivalent functional interface). Suggested API: cancellationCheck(Runnable check). Default absent/no-op. User owns cancellation state, interrupt checks and exception type; RowBind must not introduce CancellationToken, CancellationSource, Future ownership, automatic interrupt checks or mandatory cancellation exception. Invoke at bounded intervals during row/cell parsing, shared string initialization, decompression/copy loops and other potentially long operations, including before/after batches where appropriate. Consider configurable check frequency and benchmark overhead. Propagate the original unchecked exception without routing it through row-error policies; release owned streams, ZIP handles, temporary files and worker resources in finally/try-with-resources. Do not clear interrupt state. Callback-based normal early stop remains separate. Blocking IO or user JDBC callbacks cannot be guaranteed to stop immediately; document cooperative semantics and resource ownership.
- [ ] Add ReadLimits and defensive parsing: ZIP bomb limits, disable XML external entities/DTD, bound cell/record/column lengths, guard integer overflow and malformed XLSB records, prevent infinite loops, enforce temporary storage limits and cleanup. Do not trust declared dimensions or archive metadata alone.
- [ ] Establish benchmark baseline before refactoring and compare after each major change.

## P1 — Data model, correctness and usability

- [ ] Unified internal cell representation: MISSING, BLANK, STRING, NUMBER, BOOLEAN, ERROR, FORMULA. Distinguish absent cells, blanks, empty strings, zero and false where the source format permits. Avoid universal String conversion and per-cell object allocation; use reusable row buffers and direct typed conversions where safe. Verify numeric precision, Excel date systems and date conversion behavior.
- [ ] Add RowView with typed getters and explicit callback/current-row lifetime; snapshot() returns independently owned data. Never silently reuse user beans or expose reused batches as owned lists.
- [ ] Header matching: configurable case handling, whitespace removal (including line breaks), Unicode normalization and ordered aliases. Default to rejecting ambiguous normalized headers; retain first matching alias according to documented priority. Compile normalization once.
- [ ] Preserve field/global converter precedence: field converter replaces global converter, global receives raw text and header, custom text conversion precedes date parsing; cache compiled date formats with correct thread ownership.
- [ ] Error policies: FAIL_FAST default, SKIP_ROW, USE_NULL, USE_DEFAULT, COLLECT with bounded error retention and optional threshold. Include sheet, row, column, header, target field, bounded raw value and cause. Never swallow cancellation callback exceptions, structural corruption or fatal resource failures as recoverable row errors.
- [ ] FormulaPolicy: REJECT default, CACHED_VALUE (reject missing cache unless explicit error policy allows), FORMULA_TEXT where supported; distinguish missing cache from blank cached result. Document stale cache risk and format limitations; do not implement a formula calculation engine.
- [ ] Progress listener with configurable row/time interval, processed rows and throughput. Do not pre-scan solely for percentages. ReadReport includes rows read/accepted/skipped, error count, elapsed time and normal termination reason (completed, row limit, callback stop). Cancellation exceptions propagate; do not require returning a report after an exception.

## P2 — Optional asynchronous pipeline

- [ ] Consider an opt-in bounded producer/consumer batch pipeline for parsing and database writes. Keep synchronous default. Explicit queue capacity/backpressure, order, batch ownership, exception propagation, user cancellation checks, worker shutdown and resource cleanup. No unbounded queues or hidden executor lifetime. Benchmark end-to-end before making this public.

## Proposed package layout

Public api, mapping, conversion, cursor, exception; internal.engine, internal.binding, internal.format.xlsx, internal.format.xlsb, internal.format.csv, internal.cell, internal.storage, internal.io, internal.security. Add SPI only for proven extension requirements. Adapt actual package names after source review; avoid unnecessary public abstractions.

## Verification and documentation

- [ ] JMH (benchmark/test scope only) and end-to-end tests: 10M CSV rows; 1M XLSX/XLSB rows; repeated vs unique strings; 100 columns projected to 10; sequential sheets; cancellation latency during initialization and parsing; constrained 128 MiB heap; malformed files and high error rates. Record throughput, elapsed time, peak heap, GC, disk usage and cancellation latency. Use generated fixtures and reproducible JVM/settings.
- [ ] Test all termination paths, caller-owned vs library-owned streams, original cancellation exception identity, suppressed cleanup exceptions, temp file removal, alias ambiguity, formula/cache behavior, numeric/date edge cases, batch ownership, and repeated open/close. Verify no retained rows in streaming modes.
- [ ] Keep public conventions aligned with SheetWeave/PDFWeave where useful: simple cancellation check callback, progress listener, options, result/report, AutoCloseable and builders; document thread safety and lifecycle. Do not introduce a shared Maven runtime dependency merely for these conventions.
- [ ] Update all examples, English-first README/API documentation, Chinese documentation and AI guidance to match actual APIs. Record implemented versus deferred items, compatibility changes and benchmark results; do not claim tests not run.

Success criterion: bounded reader memory as row count grows under streaming consumption and bounded caches, without sacrificing correctness. Caller-retained rows, readAll and explicitly unbounded memory modes are excluded. Prioritize measured improvements over feature count.
