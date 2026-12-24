# Refactor status

Original plan and baseline [757b5f5](https://github.com/Doc-Weave-Kit/RowBind/commit/757b5f577f9111462deafd2528f9ea3e358876d3).

## Implemented

- [x] Single synchronous pull engine for cursors, individual callbacks, owned batches and materialization. Preserve projection, aliases, precompiled conversion plans, header selection and worksheet switching.
- [x] Raw typed views and snapshots, Unicode matching, formula policies, bounded error retention and reports.
- [x] Caller-owned cancellation through Runnable alone, input and shared-string checks, configurable budgets, disk-backed offsets, four storage modes and cleanup tests.
- [x] Java 8 Maven checks, narrow versus full 100-column scans, generated 10M CSV and 1M Excel fixtures, JMH field assignment [measurements](benchmarks/README.md). Update [API](docs/API.md), [中文](docs/API.zh-CN.md) and AI guides.

## Remaining

- [ ] Benchmark a bounded async pipeline with a real database before adding a public concurrency API. Keep synchronous consumption by default.
- [ ] Expand direct binary numeric binding where precision is preserved. The current decoders still convert numeric payloads through text. Format readers stay package-private. Storage and conversion helpers use internal packages.
- [ ] Capture peak memory, GC, disk and cancellation latency across a larger hostile-input and high-cardinality matrix. Validate a production SQL Server adapter separately. The dependency-free core contains no JDBC driver.
