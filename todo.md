# Remaining work

Open items only. Keep Java 8, a dependency-free core and optional SQL Server support.
Breaking changes are welcome. Reuse the parsers and projection plans. Update both
language guides, examples and tests with each change, then remove the finished item.
See [measurements](benchmarks/README.md) and [integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

## P1 — concurrency and ownership

- [ ] Document and stress pool starvation and lock cycles. Cover producers acquiring a second connection, database locks across queue waits, application locks held while joining and jobs awaiting children in the same saturated executor. Keep admission within connection and worker budgets.
- [ ] Define propagation and cleanup of MDC, user context and ThreadLocal state. Never transfer Spring transaction state or JDBC connections to a producer. Test class-loader release on redeploy and cleanup on interrupted or exceptional exits.



## P1 — measured hot paths

- [ ] Benchmark UTF-8 CSV byte scanning with fallback.
- [ ] Coalesce redundant cancellation checks without weakening stop latency. Reduce repeated malformed-row diagnostic cost. Add allocation regression checks to the benchmark suite.

## P2 — orchestration and experiments

- [ ] Measure stage times for read, parse, transform, queue wait and write. Evaluate sharing immutable plans across files without retaining class loaders.
- [ ] Benchmark a specialized XLSX tokenizer and UTF-8 byte parsing against existing parsers before adopting either. Evaluate selective shared-string loading and column-local dictionaries under strict memory limits.
- [ ] Compare batch object pooling, adaptive queue sizing, throughput-based backpressure, dynamic file concurrency and a lock-free SPSC queue against the bounded ArrayBlockingQueue baseline. Require measurable gains and equivalent shutdown behavior.
