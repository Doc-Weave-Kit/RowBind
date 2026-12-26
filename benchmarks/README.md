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

### Joined cursor and transform, 2026-12-26

Run on HotSpot JDK 8 after checkout. The following uses only synthetic data and does not contact SQL Server.

```sh
sh verify.sh 10000000
sh verify.sh wide
javac -cp target/verify/classes -d target/verify/classes benchmarks/StreamingBenchmark.java
java -Xms32m -Xmx32m -XX:+UseSerialGC -cp target/verify/classes io.github.chrislee0.rowbind.StreamingBenchmark
```

Linux, Zulu 8u452. LargeRead validates IDs and names twice per input with a stateful iterator under -Xmx32m. The final three columns below refer to the separate 5,000-row batch and cancellation probes in the same run. The pool peak sum is not a simultaneous live heap measurement.

| Format | Source rows | Cursor outputs | Cursor seconds | Batch pool peak sum B | Logical spool B | Cancellation ms |
|---|---:|---:|---:|---:|---:|---:|
| CSV | 10,000,000 | 20,000,000 | 4.000 | 11,534,480 | 0 | 0.046 |
| XLSX | 1,048,575 | 2,097,150 | 3.536 | 13,426,608 | 26,151,876 | 0.121 |
| XLSB | 1,048,575 | 2,097,150 | 0.903 | 15,687,776 | 26,151,846 | 0.232 |

StreamingBenchmark uses one distinct 800,000-row CSV per worker, two fresh output arrays per source row and the same split and validation in each mode. Each combination has one warmup and three timed runs. Table values are independent medians except the maximum observed post-GC heap, taken across all three trials. GC notifications measure retained heap after collections, including potentially unreachable objects surviving a minor collection. This is a proxy for live memory. Allocations are worker-thread bytes divided by source rows.

| Workers | Mode | Source rows/s | B/source | Max after GC MiB | GC count | GC ms |
|---:|---|---:|---:|---:|---:|---:|
| 1 | Batch 5,000 | 1,922,515 | 483.1 | 1.96 | 43 | 55 |
| 1 | Cursor | 1,997,779 | 479.0 | 1.19 | 43 | 25 |
| 2 | Batch 5,000 | 2,156,575 | 483.1 | 30.50 | 87 | 196 |
| 2 | Cursor | 2,110,761 | 479.0 | 1.99 | 86 | 58 |
| 4 | Batch 5,000 | 1,826,309 | 483.1 | 30.56 | 186 | 742 |
| 4 | Cursor | 2,957,995 | 479.0 | 2.09 | 172 | 115 |

Median split plus validation worker time for batches was 100.7, 421.7 and 1,801.7 ms respectively, summed across workers. Cursor iteration interleaves parsing and splitting, so its zero batch timer is inapplicable. The cursor reduced retained heap in these trials. Throughput was slightly lower for two workers. File creation is excluded. No SQL save time, wait or rowgroup results were measured. Use the [opt-in adapter checks](../rowbind-mssql/README.md#verification) for those.

## Bulk adapter hot path

[BulkDataBenchmark.java](BulkDataBenchmark.java) calls next() and reads each array twice, checking identity and values. It uses an integer and a nullable text column including ASCII, Chinese and a surrogate pair. Under Zulu 8u452 with a 32 MiB fixed heap and Serial GC, each sample processed 500,000 rows. Medians of five trials after three warmups, with mssql-jdbc 13.6.2.jre8. The baseline was cab2a3a.

| Type | Before ms | After ms | Before → after allocated B/row |
|---|---:|---:|---:|
| varchar(64), UTF-8 | 61.55 | 28.38 | 276.80 → 40.00 |
| nvarchar(64) | 18.51 | 19.08 | 40.00 → 40.00 |

The remaining allocation includes a fresh array and boxed ID from the producer. Timings exclude setup, file parsing, network and database work. The allocation drop is specific to encoded varchar validation. The nvarchar result shows no speedup.

After installing core and building the adapter, set JDBC_JAR to the local driver JAR and run from the repository root on a HotSpot JDK.

```sh
mkdir -p target/bench
CP="target/classes:rowbind-mssql/target/classes:$JDBC_JAR"
javac -encoding UTF-8 -cp "$CP" -d target/bench benchmarks/BulkDataBenchmark.java
java -Xms32m -Xmx32m -XX:+UseSerialGC -cp "target/bench:$CP" io.github.chrislee0.rowbind.mssql.BulkDataBenchmark
```

## Output validation and direct projection

The historical hot-path comparison above uses per-value validation. The current [adapter benchmark](BulkDataBenchmark.java) runs all three levels. On Zulu 8u452, 32 MiB Serial GC, mssql-jdbc 13.6.2.jre8, 500,000 two-column outputs per sample, median of five after three warmups, one run measured the following times in milliseconds.

| Input | NONE | BASIC | STRICT |
| --- | ---: | ---: | ---: |
| UTF-8 varchar(64) | 11.80 | 7.03 | 26.93 |
| nvarchar(64) | 13.62 | 7.13 | 17.25 |

All modes allocated 40 B/row in this producer. Timing varies with JIT compilation and test order. NONE has no guaranteed advantage over BASIC. Only STRICT performs per-value checks.

[DirectImportBenchmark.java](DirectImportBenchmark.java) alternates DTO plus map and direct projection. Each sample parses 100,000 CSV records with an ID, owner, millisecond ISO timestamp and one ignored field, then consumes the adapter using BASIC. Same JVM settings, three warmups and five measured samples per path. The earlier core is d3ed6a4. The later core includes 22dc302.

| Path | Before date change, ms | After, ms | Before → after B/row |
| --- | ---: | ---: | ---: |
| DTO, map to fresh array | 128.69 | 36.34 | 2080 → 480 |
| Direct, reuse one array | 121.81 | 37.46 | 2048 → 448 |

Direct projection saved 32 B/row here. The measured time improvement is mainly from common ISO parsing in both paths. This narrow test shows no clear direct throughput advantage. Allocation volume differs from peak retained heap. These tests exclude JDBC writes and SQL Server. Run with the same CP and JDBC_JAR as above.

```sh
javac -encoding UTF-8 -cp "$CP" -d target/bench benchmarks/DirectImportBenchmark.java
java -Xms32m -Xmx32m -XX:+UseSerialGC -cp "target/bench:$CP" io.github.chrislee0.rowbind.mssql.DirectImportBenchmark
```

## Shared strings and spill I/O

Compile [StoreMatrix.java](StoreMatrix.java) against the classes from `sh verify.sh`. Use Zulu 8u452 with `-Xms64m -Xmx64m -XX:+UseSerialGC`. The 30,000-row XLSX files force an early spill with a 64 KiB estimated string budget. Each result is a median of three trials after two warmups. GC counts cover all three measured trials. Linux syscr counts process read calls including JVM and compressed input. They do not measure physical device reads. Linux stat on open spool descriptors at the first output measured 655,360 allocated bytes before and after, compared with 708,924 logical bytes including pending writes.

| Workload | Rows/s before → after | B/row | Read calls | GC |
| --- | ---: | ---: | ---: | ---: |
| 32 repeated IDs | 383333 → 451849 | 370 → 178 | 102 → 42 | 2 → 1 |
| Distinct IDs | 361041 → 398473 | 636 → 311 | 59280 → 142 | 3 → 2 |
| Ignore repeated name | 567323 → 520463 | 439 → 194 | 173 → 40 | 3 → 1 |

Skipping still validates new SST entries and spools them. It avoids repeated decoding via indexed character lengths. Fewer allocations did not guarantee a throughput gain for the skipped-column test. The old access-ordered map used boxed IDs and iterator eviction. After spill a direct-mapped cache keeps at most 65,536 slots under the configured estimate, bypasses oversized entries, replaces collisions and evicts cyclically under pressure. Aliasing workloads can miss more often. DISK keeps zero decoded entries. A spool reads pending writes in memory and caches one 8 KiB read page per file. Short encodings reuse bounded scratch buffers.

## Excel typed binding

[ExcelMatrix.java](ExcelMatrix.java) reads 12,000 rows with 82 columns. A projection takes ten date, numeric or text fields, one narrow ID or 80 mixed columns. Generation is excluded. Baseline f85efdf and the new reader ran on the same Zulu 8u452 environment, 64 MiB fixed heap with Serial GC. Reported throughput and thread allocation are medians of three trials after two warmups. GC counts span the three measured trials. These are local measurements with variable CPU availability.

| Format and projection | Rows/s before → after | B/row before → after | GC before → after |
| --- | ---: | ---: | ---: |
| XLSB date | 125469 → 203730 | 2378 → 580 | 4 → 2 |
| XLSB numeric | 166111 → 215165 | 588 → 338 | 1 → 1 |
| XLSB text | 145033 → 225934 | 1084 → 834 | 2 → 2 |
| XLSB narrow | 131291 → 277200 | 366 → 116 | 0 → 0 |
| XLSB wide | 103979 → 166234 | 3921 → 3671 | 7 → 7 |
| XLSX date | 21404 → 29055 | 5045 → 3248 | 11 → 6 |
| XLSX numeric | 21189 → 24280 | 3749 → 3005 | 7 → 6 |
| XLSX text | 22688 → 24051 | 3751 → 3501 | 8 → 7 |
| XLSX narrow | 24647 → 23118 | 3083 → 2783 | 6 → 5 |
| XLSX wide | 13094 → 21020 | 8563 → 6338 | 17 → 13 |

Narrow XLSX lost about 6% throughput in this run despite lower allocation. The StoreMatrix rich-text case uses 300 rows each containing 64 runs of 512 characters. Direct append and bounded scratch reuse reduced allocation from 269,741 to 68,389 B/row and GC from 14 to 3, with 4,367 → 7,129 rows/s. Reproduce both suites from the root on JDK 8.

```sh
sh verify.sh
javac -encoding UTF-8 -cp target/verify/classes -d target/verify/classes benchmarks/ExcelMatrix.java benchmarks/StoreMatrix.java
java -Xms64m -Xmx64m -XX:+UseSerialGC -cp target/verify/classes io.github.chrislee0.rowbind.ExcelMatrix
java -Xms64m -Xmx64m -XX:+UseSerialGC -cp target/verify/classes io.github.chrislee0.rowbind.StoreMatrix
```

## Bounded producer, offline

[AsyncImportBenchmark.java](AsyncImportBenchmark.java) reads 100,000 generated CSV rows, projects two columns and consumes IteratorBulkData in order. Zulu 8u452, 32 MiB fixed heap, Serial GC, two warmups and five measured trials. Throughput and combined producer/consumer allocation are medians. GC covers the five trials.

| Queue capacity | Rows/s | Allocated B/row | GC |
| --- | ---: | ---: | ---: |
| Synchronous | 3,901,706 | 72.8 | 4 |
| 64 | 2,007,218 | 117.8 | 7 |
| 1,024 | 2,127,414 | 119.5 | 7 |

Queue coordination and snapshots cost more than they saved for this cheap consumer. No JDBC calls or SQL waits were simulated. Test with real workloads before enabling async. Use CP from the adapter benchmark above.

```sh
javac -encoding UTF-8 -cp "$CP" -d target/bench benchmarks/AsyncImportBenchmark.java
java -Xms32m -Xmx32m -XX:+UseSerialGC -cp "target/bench:$CP" io.github.chrislee0.rowbind.mssql.AsyncImportBenchmark
```

## Java 8 offline comparison, 2026-12-26

Zulu 8u452, Serial GC. No network, database or driver writes. Compile
ImportWorkload.java like AsyncImportBenchmark.java. Run with -Xmx32m.
20,000 CSV rows, two 1,024-character Path segments per Details field, one
date per source row. Median of three runs after one warm-up. The slow sink
parks for 1 ms every 256 outputs. Counts and order are checked.

| Mode | Cheap output/s | Slow output/s | Cheap allocated B/output |
|---|---:|---:|---:|
| Sync | 262,332 | 125,814 | 4,388 |
| 512 separate rows | 130,121 | 182,627 | 4,457 |
| 8 × 64 rows | 172,594 | 186,485 | 4,444 |

The small difference between asynchronous modes with the slow sink needs
repeat trials. Keep synchronous execution as the default. The separate
100k-row cheap AsyncImportBenchmark at 64 MiB reported 6.58M/s sync,
2.68M/s for 1,024 individual rows and 2.29M/s for 16 × 64 blocks.
Allocation was 72.8, 120.8 and 97.3 B/row respectively, including the producer.

ExcelMatrix, 64 MiB, 12,000 rows. XLSX narrow moved from 24,473 to 26,705
rows/s, wide from 27,680 to 25,099 vs 35fae86. Allocations stayed at
2,783 and 6,338 B/row respectively. Separate runs varied substantially.
These samples do not establish a general XLSX speedup.

LargeRead with one million rows and a 32 MiB heap (default collector):

| Format | seconds | sum of heap pool peaks, bytes | GC count | cancel at row 500 incl cleanup, ms |
|---|---:|---:|---:|---:|
| CSV | 0.34 | 11,474,936 | 17 | 0.049 |
| XLSX | 2.58 | 13,232,008 | 26 | 0.211 |
| XLSB | 0.71 | 14,300,424 | 14 | 0.480 |

Pool maxima may occur at different times. The Excel fixtures also used
about 24.9 MB of logical shared-string temporary storage each.

### Compact index and dispatch probes

StoreMatrix now alternates indices 409 apart under a 65,536-byte cache budget.
With a second cache probe, allocation in the collision case fell from 313.9 to
178.0 B/row. Unique strings stayed at 311.3 B/row. Packing 40 offset bits and
24 length bits reduced the fixture's logical temporary bytes from 708,924 to
588,916. The larger 12-byte representation remains available for raised limits.

Strategies.java, Java 8, 64 MiB Serial GC, five measured trials after three
warm-ups, 300k iterations. Exploratory ns/op, not a substitute for JMH:

| Probe | Measurements |
|---|---|
| int setter | reflection 8.4, MethodHandle 4.8, method reference 2.8 |
| five-column snapshot | generic 60.3, fixed-shape prototype 30.5 |
| two ISO dates | JDK parsing 906.1, 16-slot cache 4.3 |
| enum | valueOf 4.6, map 10.0 |
| boolean | ignore case 3.1, exact only 2.8 |
| fractional double | decimal string 136.5, BigDecimal.valueOf 163.8 |

The lambda requires a real setter and the snapshot prototype assumes known
mutable columns. Exact-only booleans lose accepted input forms. The date loop
reuses two strings, unlike high-cardinality production files. Do not infer
end-to-end gains. A second ExcelMatrix run was slower across both formats
(XLSX narrow 17,771, wide 18,955 rows/s) with unchanged allocations.

## StAX profile and P0 conversion checks

XmlProfile.java measures the generated 3,000-row, 82-cell worksheet on Zulu
8u452 at 64 MiB with Serial GC. Median of five after two warm-ups. Compile
beside ExcelMatrix and the test fixtures. This isolates XML costs from mapping.

| Worksheet traversal | ms | B/row |
|---|---:|---:|
| ASCII start-cell counter, 32 KiB | 22.3 | 16.9 |
| StAX events and cell names | 117.4 | 21.4 |
| Also request cell type attributes | 119.2 | 2,630.9 |
| Also materialize text | 121.9 | 5,559.6 |

With attributes, 8/32/64 KiB buffers took 121.1/119.2/119.6 ms. Keep 32 KiB.
The ASCII counter recognizes only the fixture's opening cell tags. It cannot
validate formulas, namespaces, malformed content or entities. Its time is
a lower bound, not a parser replacement. The allocation difference is mainly
attribute and text materialization. Skipped cells still need type checks
to enforce shared-string limits and validate cached formulas.

ExcelMatrix paired snapshots (24e65e1 vs initial lambda prototype) showed
28,648 vs 26,801 rows/s narrow and 27,230 vs 24,028 wide. Both runs allocated
2,783 B/row narrow and 6,338 B/row wide. Throughput varied across trials.

The final byte-dispatch trial reported 22,923 narrow and 18,759 wide at
unchanged allocation. CPU contention makes isolated wall-clock samples
unreliable. This remains an observed regression, not a speedup.

## Allocation guard and cancellation pass

On Java 8 run ExcelMatrix with `-Drowbind.guardAllocations=true` for an
optional ceiling check using ThreadMXBean. Use the same 64 MiB Serial GC JVM
as above. DelimitedProbe requires a JDK with thread allocation counters.
The 150k fixture is one ASCII integer per record in a UTF-8 file. The byte
scanner falls back to a complete normal read on an unexpected byte. This
requires a replayable input with no side effects before fallback and cannot
safely replace streaming CSV callbacks. Only the benchmark contains this code.

LargeRead at 32 MiB after compact indexing, one million inputs each:

| Input | Seconds | Sum of heap pool peaks (bytes) | GC count | Row 500 cancellation incl cleanup (ms) |
|---|---:|---:|---:|---:|
| CSV | 0.79 | 11,378,848 | 17 | 0.042 |
| XLSX | 2.99 | 12,934,768 | 27 | 0.173 |
| XLSB | 0.91 | 14,367,280 | 14 | 0.168 |

Excel logical spill was about 20.9 MB per fixture. These checks do not
include JDBC, network calls or application callbacks that ignore cancellation.

DelimitedProbe medians with no quotes were 13.12 ms typed and 3.16 ms byte scan.
With a quoted last row, the full fallback took 16.39 ms vs 13.38 ms typed.
The typed path allocated 16.5 B/row in both cases. ExcelMatrix stayed inside
the specified allocation limits.

## P2 decisions and reproduction

Experiments below use Java 8 and generated inputs. They neither contact a
database nor implement a second production parser. From the repository root:

```sh
sh verify.sh
out=target/verify/classes
javac -encoding UTF-8 -cp "$out" -d "$out" benchmarks/XmlProfile.java \
  benchmarks/TokenProbe.java benchmarks/PlanProbe.java benchmarks/PipelineProbe.java \
  benchmarks/PairedExcel.java benchmarks/RedeployProbe.java benchmarks/DelimitedProbe.java \
  benchmarks/ExcelMatrix.java
for test in XmlProfile TokenProbe PlanProbe PipelineProbe DelimitedProbe ExcelMatrix; do
  java -Xms64m -Xmx64m -XX:+UseSerialGC -Drowbind.guardAllocations=true -cp "$out" \
    "io.github.chrislee0.rowbind.$test"
done
java -Xmx32m -cp "$out" io.github.chrislee0.rowbind.RedeployProbe
```

RedeployProbe requires a JVM allowing explicit GC. Its success indicates a
collectible DTO class loader in a standalone JVM. A real server can retain
application references independently. PlanProbe, TokenProbe and DelimitedProbe
also ran with a 32 MiB heap.

**Plans and dictionaries.** PlanProbe measured 400 opens of one tiny file.
A fresh template session cost 22.39 ms and 76,953 B/open. Reopening the same
reader with a matching layout took 12.15 ms and 76,636 B/open. This includes
the reader construction cost and favors tiny files. Keep the single-reader
layout cache and ClassValue metadata. A global plan could retain converters,
mutable output buffers and application classes. Template sessions compile
independently, including when header order changes.

The 256-slot post-decode dictionary retained 16 distinct string identities in
a 1,024-item low-cardinality batch instead of 1,024. Unique input retained
1,024 either way, plus dictionary overhead. This cannot remove initial decoding.
StoreMatrix's skip case allocated 193.6 B/row vs 311.3 for unique values.
Keep indexed length checks for skipped strings. Dropping unselected entries
during the first pass would break later backward references or force a replay.

**Tokenizer.** TokenProbe verified the same row, cell type and content checksum
in 22.46 ms for the fixed ASCII grammar vs 160.12 ms with StAX. The fixture
tokenizer omits namespace, entity, rich-text and formula handling, XML validity
and resource checks. Its large advantage on this workload cannot justify
accepting general user files. Keep StAX and the existing CSV parser.

**Same-process XLSX comparison.** Compile PairedExcel into both class
directories and run it with both directories as arguments, then reverse their
order. The probe alternates implementations on the same workbook, measures
current-thread CPU time and reports medians over seven trials. The 3,000-row
fixture used 82 source cells. With 24e65e1 loaded first, the old/new narrow
results were 125.87/122.23 ms and wide results 119.38/138.53 ms. Reversing
load order gave old/new narrow 142.50/170.56 and wide 160.28/164.43 ms.
Wide performance remains a concern. No improvement is claimed.

**Queue experiments.** PipelineProbe uses 60,000 integers, an ordered
checksum, a 256-entry queue and a variable simulated sink. Input-only read
was 1.24 ms. Parse includes file I/O. Handoff includes publication and waiting.
Sink includes verification and artificial delay. Medians overlap across
threads and do not sum to elapsed time. All values below are milliseconds.

| Variant | Total | Read + parse | Transform | Handoff | Simulated write |
|---|---:|---:|---:|---:|---:|
| ArrayBlockingQueue | 62.96 | 18.96 | 3.43 | 26.93 | 21.11 |
| 32-item block | 30.98 | 11.47 | 2.44 | 9.95 | 19.70 |
| Recycled 32-item block | 61.13 | 30.73 | 4.65 | 17.26 | 25.04 |
| Adaptive watermark | 213.21 | 12.05 | 3.13 | 194.04 | 17.65 |
| Rate-based watermark | 410.35 | 14.62 | 3.92 | 388.75 | 21.79 |
| SPSC ring | 51.25 | 10.82 | 3.20 | 27.68 | 17.55 |

The block cases can hold more payload at equal queue depth. Compare also
the equal-row-budget ImportWorkload results. Full and empty cancellation
probes passed, but the experimental queue lacks the production adapter's
transaction and failure matrix. The SPSC ring was slower in another run
(63.18 vs 60.74 ms). For four waves of four file scans, fixed 1/2/4 lanes
took 123/193/233 ms and feedback-driven concurrency 169 ms. A previous
run favored four lanes. Keep an explicit resource budget, bounded queues
and optional block handoff. No automatic tuning or new queue was enabled.

## Bulk Copy statistics overhead

[StatisticsBenchmark.java](StatisticsBenchmark.java) exercises a synchronous CSV import,
three projected columns out of four, BASIC validation, a counting sender and a no-I/O
printer every 50,000 driver rows. This excludes SQL Server, network and log storage.
The benchmark asserts all values and counts. Baseline is main at `dbea584` before
optional headers, statistics and validator selection.

OpenJDK 11.0.26, Linux x86-64, Microsoft JDBC 13.6.2.jre8. One pinned CPU, 800,000 rows,
five warmups and nine timed runs per JVM. Three JVMs per mode, in alternating order.
Values are medians of fork medians. Allocation and CPU are for the caller thread.

| Mode | Wall ms | Fork wall range ms | CPU ms | Bytes/row |
| --- | ---: | ---: | ---: | ---: |
| Baseline | 164.944 | 163.340–212.985 | 159.543 | 64.1215 |
| Off | 154.387 | 150.404–184.071 | 152.427 | 64.1215 |
| Simple | 173.538 | 166.643–173.711 | 159.972 | 64.2086 |
| Detailed | 191.640 | 191.009–196.940 | 186.201 | 64.2754 |

Simple and detailed wall medians were respectively 12.4% and 24.1% above off in
this reader-heavy test. The baseline and off ranges overlap. An earlier intermediate
implementation measured 137.259 ms baseline and 146.535 ms off, prompting a revision
to retain the original synchronous cursor calls. The spread prevents claiming
a speedup or proving zero overhead. No extra per-row allocation was visible with
statistics off at this precision. Repeat on the target JVM, files and logger.

Compile the benchmark once against the updated classes. For the baseline, use its own
core and adapter jars at runtime with the same benchmark class and `off`. Adjust the
CPU number for the host.

```sh
mkdir -p target/bench
javac --release 8 -cp "target/dist/all/*:$MSSQL_JDBC_JAR" -d target/bench benchmarks/StatisticsBenchmark.java
for mode in off simple detailed
do
    taskset -c 3 java -Xbatch -XX:-TieredCompilation -XX:+UseSerialGC -Xmx128m -Xms128m \
        -cp "target/bench:target/dist/all/*:$MSSQL_JDBC_JAR" \
        io.github.chrislee0.rowbind.mssql.StatisticsBenchmark "$mode" 800000
done
```
