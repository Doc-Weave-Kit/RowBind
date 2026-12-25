# Refactor status

Original plan and baseline [757b5f5](https://github.com/Doc-Weave-Kit/RowBind/commit/757b5f577f9111462deafd2528f9ea3e358876d3).

## P0 — Branch reconciliation and cleanup (mandatory first task)

Do not start any other TODO implementation until this branch reconciliation is complete. Recheck remote refs, ancestry, diffs and open PRs before acting; the counts below are the snapshot from 2026-12-26, not assumptions about future state. Preserve all unique work and commit progress after every completed step.

- [x] **1. Verify streaming components.** The tip of `refactor/streaming-java-components` (90ee27f, PR #1) is an ancestor of 2f57b3b with zero unique commits. No open PR depends on it. No rewrite needed.
- [ ] **Remote branch deletion.** Delete only after rechecking ancestry and open PRs. The GitHub connector lacks branch deletion, Git push has no credentials and the browser is signed out. Retain verified refs until authenticated deletion is available.

- [x] **2. Numeric reconciliation.** Reviewed the 18 commits through 2370bc3. The entire tree matched the prior squash 6411c3e on main, including CI, tests and docs. Recorded ancestry without duplicating implementation. Added REAL boundary tests. See [measurements](benchmarks/README.md). Remote deletion tracked above.

- [ ] **3. Reconcile and finish `feat/streaming-bulk-copy`.** Inspect its existing commits and implementation before changing anything. Synchronize with the stabilized main, preserve valid work and follow [STREAMING-BULK-COPY-DESIGN.md](docs/STREAMING-BULK-COPY-DESIGN.md) in P0 then P1 order. Reuse the existing parser/cursor and lazy iterator transformations (including row expansion); avoid unnecessary intermediate collections and repeated conversions. Keep the SQL Server driver outside the dependency-free core. Run unit, regression, performance and memory tests, and real SQL Server integration tests when an environment exists. Explicitly mark unavailable integration tests as unverified, never passed. Merge verified work into main and remove the feature branch only after confirming all intended changes are preserved. Track any outstanding integration validation separately.
- [ ] **4. Final acceptance and cleanup.** Confirm main contains all intended changes, Java 8 compatibility, dependency-free core, CSV/XLSX/XLSB regression coverage, large-file and numeric hot-path benchmarks, memory/resource and cancellation tests, and synchronized English/Chinese API and AI guidance documentation. Verify the remote branch list; target main only, but retain any branch with unresolved unique work or active dependencies and record the blocker. Update this TODO and design progress after every stage and commit immediately. Remove completed items only after verification; do not silently discard existing pending tasks. Then proceed with the remaining TODO items below.

## Implemented

- [x] Single synchronous pull engine for cursors, individual callbacks, owned batches and materialization. Preserve projection, aliases, precompiled conversion plans, header selection and worksheet switching.
- [x] Raw typed views and snapshots, Unicode matching, formula policies, bounded error retention and reports.
- [x] Caller-owned cancellation through Runnable alone, input and shared-string checks, configurable budgets, disk-backed offsets, four storage modes and cleanup tests.
- [x] Java 8 Maven checks, narrow versus full 100-column scans, generated 10M CSV and 1M Excel fixtures, JMH field assignment [measurements](benchmarks/README.md). Update [API](docs/API.md), [中文](docs/API.zh-CN.md) and AI guides.

- [x] XLSB integer shortcut for RK and REAL with overflow, precision, mixed-target and converter fallbacks. Java 8 Maven and verify.sh each passed 268 checks before cursor integration.
- [x] Logical spool peak, cancellation identity and reopening, heap-pool and GC measurements under 32 MiB. Verified 10M CSV and 1,048,575 rows per Excel format.

## Remaining

- [ ] Benchmark a bounded async pipeline with a real database before adding a public concurrency API. Keep synchronous consumption by default.
- [ ] Evaluate further direct binary numeric binding where precision and existing conversion behavior are preserved (fractional values, other numeric targets and formulas still use text). Format readers stay package-private. Storage and conversion helpers use internal packages.
- [ ] Run the new resource measurements; extend the hostile-input and high-cardinality matrix, including repeated-string workloads and actual filesystem allocation if needed. Validate a production SQL Server adapter separately. The dependency-free core contains no JDBC driver.
