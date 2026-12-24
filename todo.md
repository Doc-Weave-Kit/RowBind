# Refactor status

Original plan and baseline [757b5f5](https://github.com/Doc-Weave-Kit/RowBind/commit/757b5f577f9111462deafd2528f9ea3e358876d3).

## Implemented

- [x] Single synchronous pull engine for cursors, individual callbacks, owned batches and materialization. Preserve projection, aliases, precompiled conversion plans, header selection and worksheet switching.
- [x] Raw typed views and snapshots, Unicode matching, formula policies, bounded error retention and reports.
- [x] Caller-owned cancellation through Runnable alone, input and shared-string checks, configurable budgets, disk-backed offsets, four storage modes and cleanup tests.
- [x] Java 8 Maven checks, narrow versus full 100-column scans, generated 10M CSV and 1M Excel fixtures, JMH field assignment [measurements](benchmarks/README.md). Update [API](docs/API.md), [中文](docs/API.zh-CN.md) and AI guides.

## Follow-up implementation (not yet build-verified)

- [ ] Exact XLSB RK/REAL literal integer direct binding for primitive and boxed byte/short/int/long, with text fallback for other targets/converters/formulas and overflow. Added regression tests; run and compare benchmarks before closing.
- [ ] Logical temporary spool peak in ReadReport, heap-pool peak/GC/cancellation measurements in LargeRead, cancellation exception propagation hardening. Added checks; run under Java 8 and larger matrices before closing.

## Remaining

- [ ] Benchmark a bounded async pipeline with a real database before adding a public concurrency API. Keep synchronous consumption by default.
- [ ] Evaluate further direct binary numeric binding where precision and existing conversion behavior are preserved (fractional values, other numeric targets and formulas still use text). Format readers stay package-private. Storage and conversion helpers use internal packages.
- [ ] Run the new resource measurements; extend the hostile-input and high-cardinality matrix, including repeated-string workloads and actual filesystem allocation if needed. Validate a production SQL Server adapter separately. The dependency-free core contains no JDBC driver.
