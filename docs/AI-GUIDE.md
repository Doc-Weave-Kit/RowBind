# RowBind implementation guide

Read the [streaming contracts](API.md) and [mapping examples](../README.md). Use Java 8, one Maven module and no runtime dependencies.

- Use a small DTO for projection. The compiled mapping holds aliases, indexes, field access and conversions. Keep converters outside parser code. Field converters replace global converters. Dates are decoded last.
- Choose the synchronous cursor for pull consumers such as SQL Server Bulk Copy. Use RowBind.raw when no DTO is needed. Copy an escaping RowView with snapshot. Use forEachBatch for owned lists. Keep transactions and database calls in the application.
- Supply only cancellationCheck(Runnable). Keep callbacks outside conversion error handling. Test original exception identity, re-entry after failure, valid early stop and cleanup at every source boundary.
- Validate every visited formula even when a column is skipped. Reject by default. Never evaluate formula code or infer missing cached values.
- Check counts against actual inflated input. Test low budgets and malformed records with sh verify.sh, then run the [wide and large benchmarks](../benchmarks/README.md).
