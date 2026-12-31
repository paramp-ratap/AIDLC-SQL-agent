# Unit 19 — Bounded disk spill for hash joins

[Learning guide](../../LEARNING-GUIDE.md) | [Interview handbook](18-software-engineering-interviews.md#spill-join-questions)

## What changed

A hash join normally builds a map from join key to matching right-side rows. Before this unit, ordinary scans and the hash index both had a 1,000-row cap. Narrow configured-source scans can now read up to 10,000 rows under the existing 2 MiB per-scan and 16 MiB coordinator accounting limits. If the right input exceeds 1,000 rows, the coordinator uses the spill path. The historical Olist range executor keeps its 1,000-row batches and existing physical join strategy. The output cap for an ordinary join is still 1,000 intermediate rows, so a query can exceed it before WHERE or LIMIT finishes.

## Walk through the implementation

1. [SourceScan.java](../../backend/src/main/java/io/github/jainam2808/fqe/sql/SourceScan.java) determines the connector row cap. JDBC and Mongo apply that cap and read one extra row to detect overflow.
2. [QueryExecutor.java](../../backend/src/main/java/io/github/jainam2808/fqe/execution/QueryExecutor.java) chooses the path using the right input's observed row count.
3. [SpillHashJoin.java](../../backend/src/main/java/io/github/jainam2808/fqe/execution/SpillHashJoin.java) normalizes keys using the same rules as the in-memory join. It counts 32 hash partitions and calculates byte offsets in a temporary file. Each disk record is a four-byte index into the already materialized right input.
4. The coordinator reads one partition into a hash index and probes it with matching left keys. It preserves duplicate matches and skips NULL keys. It assembles output in original left-row order and retains original right-row order within each key.
5. A hot partition above 1,000 build rows or an output over budget fails explicitly. Cancellation and deadlines are checked during partitioning, index build and probing. Try-with-resources closes and removes the file on normal and exceptional exits. An abrupt process kill can leave a temporary file.

This design spills build-index membership. Source rows remain materialized, output remains bounded, and we make up to 32 passes over the left input. With P partitions and B, L, K build, left and matching rows, expected operator work is O(B + P × L + K), excluding output-order map operations. The active hash index is bounded by the largest permitted partition. Supporting arbitrarily wide or larger scans would require streaming both sides into disk-backed batches and handling skew and total disk budgets.

## Measured operator benchmark

Local Windows, Java 21, 192 MiB maximum JVM heap. Input is synthetic Java rows so this isolates join work from networking. The left input contains 1,000 rows and each case produces 500 matches. Four warm-up pairs preceded nine measured pairs per case. Each pair alternated ordering, used the same input and byte accounting, and checked complete ordered rows against a separately constructed oracle. The comparison baseline deliberately raises the build-index limit in the benchmark so both implementations can complete.

| Right input | In-memory median | Spill median | Peak indexed rows with spill | Temporary bytes |
| ---: | ---: | ---: | ---: | ---: |
| 2,000 | 0.925 ms | 14.557 ms | 63 | 8,000 |
| 8,000 | 0.653 ms | 46.636 ms | 250 | 32,000 |
| 10,000 | 0.374 ms | 57.761 ms | 313 | 40,000 |

The 10,000-row workload indexed 96.9% fewer rows at once. That percentage measures build-index entries, separate from total process memory. Repeated probes and file seeks are visible costs. Small-row in-memory timings also vary with JVM warmup. The readings characterize this specific local workload, and do not establish hosted or real-database latency.

From the project root:

```powershell
Set-Location backend
.\mvnw.cmd -B -ntp test
java -Xmx192m -cp 'target/classes;target/test-classes' io.github.jainam2808.fqe.execution.SpillJoinBenchmark
```

All 73 Java tests passed locally. New regression coverage compares exact output on NULL, duplicate and decimal keys, verifies skew, type and output failures, and invokes normal SQL execution with an 8,000-row synthetic source reader.
