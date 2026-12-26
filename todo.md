# Remaining work

Open items only. Keep Java 8, a dependency-free core and optional SQL Server support.
Breaking changes are welcome. Reuse the parsers and projection plans. Update both
language guides, examples and tests with each change, then remove the finished item.
See [measurements](benchmarks/README.md) and [integration status](docs/STREAMING-BULK-COPY-DESIGN.md).

## P2 — orchestration and experiments

- [ ] Measure stage times for read, parse, transform, queue wait and write. Evaluate sharing immutable plans across files without retaining class loaders.
- [ ] Benchmark a specialized XLSX tokenizer and UTF-8 byte parsing against existing parsers before adopting either. Evaluate selective shared-string loading and column-local dictionaries under strict memory limits.
- [ ] Compare batch object pooling, adaptive queue sizing, throughput-based backpressure, dynamic file concurrency and a lock-free SPSC queue against the bounded ArrayBlockingQueue baseline. Require measurable gains and equivalent shutdown behavior.
