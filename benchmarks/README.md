# Streaming measurements

Linux, Zulu 8u442. Run `sh verify.sh 10000000` for generated data verified in 5,000-row batches at -Xmx32m. One run reported CSV 10,000,000 in 1.35 s, XLSX 1,048,575 in 1.22 s and XLSB 1,048,575 in 0.52 s. Input generation and external databases are excluded. Heap settings are limits, not observations of peak use.

Run `sh verify.sh wide` at -Xmx96m. Each format contains 50,000 rows of 100 fields. Median of five scans after two warmups.

| Input | 10 columns | 100 columns | Thread allocation per row, 10 / 100 |
|---|---:|---:|---:|
| CSV | 151.2 ms | 378.5 ms | 871 / 7,943 bytes |
| XLSB | 163.2 ms | 422.2 ms | 1,143 / 8,199 bytes |
| XLSX | 1,165.3 ms | 1,313.0 ms | 4,384 / 11,439 bytes |

## Setter microbenchmark

[BindingBenchmark](BindingBenchmark.java) is independent of the library build. Put JMH core and annotation processor 1.37, jopt-simple 5.0.4 and commons-math3 3.6.1 in a local directory referenced by JMH_LIB.

```sh
mkdir -p target/jmh
javac -cp "$JMH_LIB/*" -d target/jmh benchmarks/BindingBenchmark.java
java -cp "$JMH_LIB/*:target/jmh" org.openjdk.jmh.Main BindingBenchmark -jvmArgs '-Xmx128m'
```

One fork with three one-second warmups and five one-second measurements gave 1.55 ns/op for a typed method reference, 2.85 for an exact MethodHandle, 2.74 for Field.setInt and 3.91 for Field.set with boxing. These are monomorphic assignments to a single primitive field. The production mapper supports private fields without requiring setters. A heterogeneous end-to-end comparison is necessary before switching it.

## Resource measurements

`sh verify.sh 10000000` now also prints the sum of JVM heap memory-pool peaks (an upper bound, not a simultaneous heap peak), GC count/time deltas, and peak logical shared-string spool bytes (including buffers; not filesystem blocks). The generated Excel fixtures use unique strings. After each full scan a cooperative cancellation probe requests stop in a row callback and measures time to exception return, including reader cleanup. It verifies original exception identity and reopening. This does not measure cancellation while blocked in external IO or JDBC. Run on the same JVM/host before and after the numeric optimization; do not compare unverified figures against the historical baseline.

### Numeric branch verification, 2026-12-26

Compared 9bfbef2 and the code at 2f57b3b on Linux, Zulu 8u452, 96 MiB fixed heap and Serial GC. Ran WideRead with the format loop restricted to XLSB in temporary checkouts. Two JVMs per version in new/old/old/new order, each reporting a median of five scans after two warmups. Same generated 50,000 × 100 fixture.

| Projection | Old ms | Direct integer ms | Old → new allocated B/row |
|---|---|---|---|
| 10/100 | 361.2, 377.6 | 386.8, 302.6 | 1,127 → 775 |
| 100/100 | 1,117.0, 1,401.7 | 630.4, 695.9 | 8,199 → 4,679 |

Allocation fell in both cases. Narrow timing overlapped. Shared-host timings vary, so use these as observations only. The 32 MiB regression read 10M CSV, 1,048,575 XLSX and 1,048,575 XLSB records. Their logical spool peaks were 0, 26,151,876 and 26,151,846 bytes. All cancellation probes preserved the thrown exception and reopened successfully.
