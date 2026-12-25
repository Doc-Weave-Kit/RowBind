# Refactor status

Original plan and baseline [757b5f5](https://github.com/Doc-Weave-Kit/RowBind/commit/757b5f577f9111462deafd2528f9ea3e358876d3).

## Branch reconciliation (2026-12-26)

- [x] **Streaming components**. No new merge requested. Commit 90ee27f is already in main through PR #1 (9bfbef2). Its tree and that merge tree are identical.
- [x] **Numeric binding**. All 18 commits through 2370bc3 matched squash 6411c3e. Merge 193240f preserved ancestry and added checks for REAL precision. See [measurements](benchmarks/README.md).
- [x] **Bulk Copy**. Integrated five commits through 08610bb, including the recovered benchmark and large transform test. Preserved both design progress logs, the shared parser and Java 8 core without driver dependencies. See [implementation status](docs/STREAMING-BULK-COPY-DESIGN.md).
- [x] **Local acceptance**. Both languages updated for README, API and AI guidance. Java 8 Maven and the 32 MiB regression passed 417 checks. The optional adapter passed its offline checks on all three tested driver versions. Live SQL and branch cleanup remain separate.

## Implemented

- [x] Single synchronous pull engine for cursors, individual callbacks, owned batches and materialization. Preserve projection, aliases, precompiled conversion plans, header selection and worksheet switching.
- [x] Raw typed views and snapshots, Unicode matching, formula policies, bounded error retention and reports.
- [x] Caller-owned cancellation through Runnable alone, input and shared-string checks, configurable budgets, disk-backed offsets, four storage modes and cleanup tests.
- [x] Java 8 Maven checks, narrow versus full 100-column scans, generated 10M CSV and 1M Excel fixtures, JMH field assignment [measurements](benchmarks/README.md). Update [API](docs/API.md), [中文](docs/API.zh-CN.md) and AI guides.

- [x] XLSB integer shortcut for RK and REAL with overflow, precision, mixed-target and converter fallbacks. Java 8 Maven and verify.sh each passed 268 checks before cursor integration.
- [x] Logical spool peak, cancellation identity and reopening, heap-pool and GC measurements under 32 MiB. Verified 10M CSV and 1,048,575 rows per Excel format.

## Remaining

- [ ] Remote cleanup remains separate. Keep the excluded streaming component branch. Recheck ancestry, incoming work and open PRs before any future deletions. The current GitHub connector cannot delete refs.
- [ ] Run the [opt-in SQL Server suite](rowbind-mssql/README.md#verification) and verify Liberty pool and transaction behavior. Record actual waits, cancellation, throughput and CCI states. No test server configured.

- [ ] Benchmark a bounded async pipeline with a real database before adding a public concurrency API. Keep synchronous consumption by default.
- [ ] Evaluate further direct binary numeric binding where precision and existing conversion behavior are preserved (fractional values, other numeric targets and formulas still use text). Format readers stay package-private. Storage and conversion helpers use internal packages.
- [ ] Extend the hostile-input and high-cardinality matrix, including repeated-string workloads and actual filesystem allocation if needed.
