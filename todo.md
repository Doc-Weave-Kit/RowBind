# Refactor status

Original plan and baseline [757b5f5](https://github.com/Doc-Weave-Kit/RowBind/commit/757b5f577f9111462deafd2528f9ea3e358876d3).

## P0 — Branch reconciliation and cleanup (mandatory first task)

Do not start any other TODO implementation until this branch reconciliation is complete. Recheck remote refs, ancestry, diffs and open PRs before acting; the counts below are the snapshot from 2026-12-26, not assumptions about future state. Preserve all unique work and commit progress after every completed step.

- [x] **1. Verify streaming components.** The tip of `refactor/streaming-java-components` (90ee27f, PR #1) is an ancestor of 2f57b3b with zero unique commits. No open PR depends on it. No rewrite needed.
- [ ] **Remote branch deletion.** Delete only after rechecking ancestry and open PRs. The GitHub connector lacks branch deletion, Git push has no credentials and the browser is signed out. Retain verified refs until authenticated deletion is available.

- [ ] **2. Reconcile `refactor/numeric-hot-path` into main before finishing Bulk Copy.** At the snapshot it was 18 commits ahead and 2 behind main. Review all unique commits and their actual diffs, including Mapping, RowScan, RowCursor, SharedStrings, StringStore, XLSB, tests, CI and documentation. Synchronize with current main, retain valid optimizations, resolve conflicts deliberately and eliminate redundant or obsolete implementations. Refactor APIs if necessary; backward compatibility with unpublished APIs is not required. Verify Java 8, zero third-party dependencies in core, correctness, numeric precision, resource cleanup, cancellation, memory and performance regressions. Merge into main only after applicable tests pass; verify integration and delete the remote feature branch only when no unique work would be lost.
- [ ] **3. Reconcile and finish `feat/streaming-bulk-copy`.** Inspect its existing commits and implementation before changing anything. Synchronize with the stabilized main, preserve valid work and follow [STREAMING-BULK-COPY-DESIGN.md](docs/STREAMING-BULK-COPY-DESIGN.md) in P0 then P1 order. Reuse the existing parser/cursor and lazy iterator transformations (including row expansion); avoid unnecessary intermediate collections and repeated conversions. Keep the SQL Server driver outside the dependency-free core. Run unit, regression, performance and memory tests, and real SQL Server integration tests when an environment exists. Explicitly mark unavailable integration tests as unverified, never passed. Merge verified work into main and remove the feature branch only after confirming all intended changes are preserved. Track any outstanding integration validation separately.
- [ ] **4. Final acceptance and cleanup.** Confirm main contains all intended changes, Java 8 compatibility, dependency-free core, CSV/XLSX/XLSB regression coverage, large-file and numeric hot-path benchmarks, memory/resource and cancellation tests, and synchronized English/Chinese API and AI guidance documentation. Verify the remote branch list; target main only, but retain any branch with unresolved unique work or active dependencies and record the blocker. Update this TODO and design progress after every stage and commit immediately. Remove completed items only after verification; do not silently discard existing pending tasks. Then proceed with the remaining TODO items below.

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
