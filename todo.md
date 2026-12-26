# Remaining work

Open items only. Keep Java 8, a dependency-free core and optional SQL Server support.
Breaking changes are welcome. Reuse the parsers and projection plans. Update both
language guides, examples and tests with each change, then remove the finished item.
See [measurements](benchmarks/README.md) and [integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

## P0 — shutdown and failure handling first

- [ ] Add a shared CancellationToken and default non-clearing interrupt checks to synchronous reads, batch callbacks and Bulk Copy. Retain the no-argument Runnable check and expose it on the writer. Define callback thread affinity and checkpoints around long transforms, split output and batch boundaries.
- [ ] Extend the existing async(capacity, ThreadFactory) path with explicit threadFactory(...) configuration and deployment examples. Use Spring profiles for a Spring-owned bounded executor on standalone Tomcat and JNDI ManagedExecutorService on Liberty. Prefer synchronous writes inside submitted file tasks. For pipelining use Liberty ManagedThreadFactory or tracked local producers. Fail fast on missing managed resources. Never close server pools or silently create unmanaged threads in managed mode.
- [ ] Add ImportTask.cancel(), awaitTermination(Duration), isTerminated(), getState(), getProgress(), onCancel(...) and ImportManager.cancelAll()/shutdown(Duration). Stop admission before cancelling active imports. Handle simultaneous submit/stop, repeated cancellation, rejected starts and one shared shutdown deadline.
- [ ] Check shared cancellation on each timed full-queue offer and empty-queue poll. Wake both sides on failure or cancellation, including while draining buffered rows. Fail sibling imports promptly, preserve the first cause and attach cleanup failures. Restore interrupt status after cleanup.
- [ ] Bound connection acquisition separately from the current 600 s bulk timeout. Provide an independent, driver-supported cancellation path for blocked JDBC writes on stop or producer failure. Respect ownership of borrowed connections. Document limits for uninterruptible I/O and user callbacks.
- [ ] Coordinate cancellation with commitEvery and final commit. Prevent new commits after cancellation wins, distinguish in-flight/unknown outcomes and earlier committed batches, and bound rollback/close waits within the remaining deadline.
- [ ] Replace the fixed 5 s producer wait with shutdownTimeout(Duration). Track late exits and report unconfirmed termination, live workers and stalled stages. Test blocked I/O, ignored interrupts, stuck rollback, failed cancellation and thread leaks with controlled fakes and bounded waits.

## P0 — common APIs

- [ ] Replace the map/mapPrefix overload family with one fluent field specification for aliases, prefix matching, conversion and formatting. Unify DTO, raw and Object[] entry points across preview, cursor and batch reads.
- [ ] Add writer.map(...).write(...) and writer.transform(...).write(...) shortcuts over the existing cursor pipeline. Preserve lazy one-to-one and one-to-many iteration, cancellation and cursor ownership.
- [ ] Extend BulkColumn.from(...) to ordered aliases with explicit ambiguity rules. Add per-column format(...) and convert(...) using the shared conversion plan.
- [ ] Return an ImportReport with source, transformed, handed-to-driver and confirmed committed counts, errors and elapsed time. Distinguish unknown and caller-managed commits. Make partial reports available on failure.

## P0 — throughput and allocation

- [ ] Establish repeatable narrow and wide XLSX baselines, including the observed roughly 6% narrow regression. Measure realistic long Details, dates, split transforms, cheap consumers and slow sinks. Record throughput, allocation per row, peak heap, GC and cancellation latency. Keep offline sink results separate from SQL Server measurements.
- [ ] Compare per-row handoff with bounded reusable blocks and batch dequeue. Compile snapshot strategies per schema, retain mutable-value isolation and FIFO order, cap retained bytes and flush partial blocks on EOF. Check early failure and cancellation under backpressure.
- [ ] Profile XLSX StAX event, element-name and attribute costs. Reduce redundant lookups and allocations, especially for skipped cells. Verify sparse, formula and rich-text behavior.
- [ ] Move remaining per-cell type decisions into compiled column converters. Benchmark DTO reflection cost separately. Reduce XLSB floating-point/decimal intermediates, create JDBC temporal values directly where safe and avoid redundant large-text substring/copy operations. Preserve precision, epoch, system-zone defaults and explicit zone overrides.

## P1 — concurrency and ownership

- [ ] Make reader admission atomic and reject configuration changes while active. Separate immutable reusable read configurations from per-file mutable sessions and test concurrent reuse.
- [ ] Document and stress pool starvation and lock cycles. Cover producers acquiring a second connection, database locks across queue waits, application locks held while joining and jobs awaiting children in the same saturated executor. Keep admission within connection and worker budgets.
- [ ] Define propagation and cleanup of MDC, user context and ThreadLocal state. Never transfer Spring transaction state or JDBC connections to a producer. Test class-loader release on redeploy and cleanup on interrupted or exceptional exits.
- [ ] Specify snapshot ownership for nested arrays, mutable custom values and reused row views. Reject unsafe values or require explicit copiers. Test mutation after enqueue and reuse after cancellation.

## P1 — everyday workflows

- [ ] Support constant importDate/batchId and computed columns, defaultValue, required, trim, emptyAsNull and opt-in truncate. Define operation order and validation interactions.
- [ ] Add lazy filter, flatMap and Java 8 mapMulti conveniences alongside transform. Test zero, one and many outputs without per-row collections.
- [ ] Add first(), preview(n), headers() and sheetNames() shortcuts. Define File and InputStream overloads, close ownership, repeatability and temporary-file cleanup on every exit.
- [ ] Separate read, transform, driver and committed progress. Include source file, sheet, input row, split ordinal and destination column in actionable diagnostics.

## P1 — measured hot paths

- [ ] Clear only dirty slots in sparse rows and avoid full-width missing-column scans. Test stale values across sheets and row reuse.
- [ ] Optimize decimal and scientific notation paths including BigDecimal(char[], offset, length). Compile boolean and enum lookups. Reuse parsed dates across targets and evaluate an opt-in bounded cache for repeated dates.
- [ ] Measure shared-string cache collisions and repeated UTF-8 decoding after spill. Compact the on-disk index, tune XLSX ZIP buffers and benchmark UTF-8 CSV byte scanning with fallback.
- [ ] Coalesce redundant cancellation checks without weakening stop latency. Reduce progress clock reads and repeated malformed-row diagnostic cost. Add allocation regression checks to the benchmark suite.

## P2 — orchestration and experiments

- [ ] Provide reusable column/import templates and Duration-based timeout settings. Add bounded multi-file orchestration with shared cancellation and a single completion callback after all workers exit. Run success-only follow-up work only on full success.
- [ ] Measure stage times for read, parse, transform, queue wait and write. Compare MethodHandle and LambdaMetafactory with reflection, and evaluate sharing immutable plans across files without retaining class loaders.
- [ ] Benchmark a specialized XLSX tokenizer and UTF-8 byte parsing against existing parsers before adopting either. Evaluate selective shared-string loading and column-local dictionaries under strict memory limits.
- [ ] Compare batch object pooling, adaptive queue sizing, throughput-based backpressure, dynamic file concurrency and a lock-free SPSC queue against the bounded ArrayBlockingQueue baseline. Require measurable gains and equivalent shutdown behavior.
