# Remaining work

Open items only. Keep Java 8, a dependency-free core and optional SQL Server support.
Breaking changes are welcome. Reuse the parsers and projection plans. Update both
language guides, examples and tests with each change, then remove the finished item.
See [measurements](benchmarks/README.md) and [integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

## P0 — shutdown and failure handling first

- [ ] Exercise delayed pool acquisition and blocked abort against controlled fakes. Supply a bounded acquisition strategy for pools without a configured wait limit.
- [ ] Exercise stuck rollback and close. Track late JDBC cleanup without returning an in-use connection to its pool.
- [ ] Track producers beyond a timed-out join and expose live workers and stalled stages. Stress uncooperative I/O and failed abort.

## P0 — common APIs

- [ ] Add a report-returning terminal covering synchronous factory-open and producer startup failures as well as the existing onReport delivery.

## P0 — throughput and allocation

- [ ] Measure compiled snapshot strategies for stable schemas against the generic checked copier. Retain mutable-value isolation.
- [ ] Profile remaining XLSX StAX event and tag allocation, especially on wide sheets. Repeat the wide regression measurement.
- [ ] Move remaining per-cell type decisions into compiled column converters. Benchmark DTO reflection cost separately. Reduce XLSB floating-point/decimal intermediates, create JDBC temporal values directly where safe and avoid redundant large-text substring/copy operations. Preserve precision, epoch, system-zone defaults and explicit zone overrides.

## P1 — concurrency and ownership

- [ ] Separate immutable reusable read configurations from per-file mutable sessions and test concurrent reuse.
- [ ] Document and stress pool starvation and lock cycles. Cover producers acquiring a second connection, database locks across queue waits, application locks held while joining and jobs awaiting children in the same saturated executor. Keep admission within connection and worker budgets.
- [ ] Define propagation and cleanup of MDC, user context and ThreadLocal state. Never transfer Spring transaction state or JDBC connections to a producer. Test class-loader release on redeploy and cleanup on interrupted or exceptional exits.
- [ ] Specify snapshot ownership for nested arrays, mutable custom values and reused row views. Reject unsafe values or require explicit copiers. Test mutation after enqueue and reuse after cancellation.

## P1 — everyday workflows

- [ ] Add lazy filter, flatMap and Java 8 mapMulti conveniences alongside transform. Test zero, one and many outputs without per-row collections.
- [ ] Add headers() and sheetNames() shortcuts. Define File and InputStream overloads, close ownership, repeatability and temporary-file cleanup on every exit.
- [ ] Separate read, transform, driver and committed progress. Include source file, sheet, input row, split ordinal and destination column in actionable diagnostics.

## P1 — measured hot paths

- [ ] Avoid full-width missing-column scans. Test stale values across sheets and row reuse.
- [ ] Measure non-integral XLSB decimals and evaluate an opt-in bounded repeated-date cache. Compare enum and boolean lookup strategies.
- [ ] Measure shared-string cache collisions and repeated UTF-8 decoding after spill. Compact the on-disk index, tune XLSX ZIP buffers and benchmark UTF-8 CSV byte scanning with fallback.
- [ ] Coalesce redundant cancellation checks without weakening stop latency. Reduce progress clock reads and repeated malformed-row diagnostic cost. Add allocation regression checks to the benchmark suite.

## P2 — orchestration and experiments

- [ ] Provide immutable templates for per-file reader settings.
- [ ] Measure stage times for read, parse, transform, queue wait and write. Compare MethodHandle and LambdaMetafactory with reflection, and evaluate sharing immutable plans across files without retaining class loaders.
- [ ] Benchmark a specialized XLSX tokenizer and UTF-8 byte parsing against existing parsers before adopting either. Evaluate selective shared-string loading and column-local dictionaries under strict memory limits.
- [ ] Compare batch object pooling, adaptive queue sizing, throughput-based backpressure, dynamic file concurrency and a lock-free SPSC queue against the bounded ArrayBlockingQueue baseline. Require measurable gains and equivalent shutdown behavior.
