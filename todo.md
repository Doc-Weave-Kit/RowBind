# Remaining work

- [ ] Remote cleanup remains separate. Keep the excluded streaming component branch. Recheck ancestry, incoming work and open PRs before any future deletions. The current GitHub connector cannot delete refs.
- [ ] Run the [opt-in SQL Server suite](rowbind-mssql/README.md#verification) and verify Liberty pool and transaction behavior. Record actual waits, cancellation, throughput and CCI states. No test server configured.
- [ ] Benchmark a bounded async pipeline with a real database before adding a public concurrency API. Keep synchronous consumption by default.
- [ ] Evaluate further direct binary numeric binding where precision and existing conversion behavior are preserved (fractional values, other numeric targets and formulas still use text). Format readers stay package-private. Storage and conversion helpers use internal packages.
- [ ] Extend the hostile-input and high-cardinality matrix, including repeated-string workloads and actual filesystem allocation if needed.
