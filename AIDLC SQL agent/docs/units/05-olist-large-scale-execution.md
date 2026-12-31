# Unit 05 — Large-scale historical Olist query execution

This lesson records the original two-source historical feasibility unit. [Unit 06](06-mongodb-three-source-federation.md) extends the same historical range execution to MongoDB and three-source connected join planning.

## 1. Why we need this unit

The earlier engine verified real cross-database SQL using tiny fixtures, then measured optimization and concurrency with 800 orders and 800 payments. Its first execution strategy materialized each entire source scan in Java and applied a 1,000-row cap. The actual Olist archive has approximately 100,000 rows in each of the two target relations. Reading both tables in one operation would breach those explicit safety limits. Raising the limits indiscriminately would undermine the reliability unit and leave the coordinator sensitive to large intermediate results.

Our next implementation lets the engine process the full two-source historical workload in bounded ranges. It reuses the existing SQL parser, optimizer, query service, JDBC reader, hash join and residual filters. The new physical strategy splits the input by a known distribution of order identifiers, runs one range at a time, joins locally, retains bounded output and produces the globally correct SQL result.

The current unit measures the downloaded historical data on local databases only. The archive is a separately sourced public dataset used for the local noncommercial evaluation described in the inception document. The public hosted demo will use original synthetic data as planned. Customer identifiers, review text, the raw archive and generated historical SQL data remain outside this repository's version control.

## 2. The real dataset and source schema

The pinned `datasets/raw/olist-v2.zip` archive is 44,717,580 bytes, SHA-256 `967e41e04fc306fe604e2a693f488995a8b41e5047418f8a5c8e4abd6deca784`. The loader rejects a different archive. The original archive contains nine CSV files. In this two-source milestone we load the orders and payments files. Reviews remain available in the archive for the next source integration.

| Source | File | Rows | Registered SQL relation |
|---|---|---:|---|
| PostgreSQL | `olist_orders_dataset.csv` | 99,441 | `pg.commerce.olist_orders` |
| MySQL | `olist_order_payments_dataset.csv` | 103,886 | `mysql.billing.olist_payments` |
| Future MongoDB source | `olist_order_reviews_dataset.csv` | 99,224 | Planned |

The loader projects only the fields required for the current investigation, preserving their applicable business semantics:

| Original CSV field | Database field | Database type | Java canonical type |
|---|---|---|---|
| orders.order_id | order_id | VARCHAR(32), primary key | String |
| orders.order_status | status | VARCHAR(32) | String |
| orders.order_delivered_customer_date | delivered_date | DATE, nullable | LocalDate |
| orders.order_estimated_delivery_date | estimated_delivery_date | DATE, required | LocalDate |
| payments.order_id | order_id | VARCHAR(32), compound primary key | String |
| payments.payment_sequential | payment_seq | BIGINT, compound primary key | Long |
| payments.payment_value | amount | DECIMAL(18,2) | BigDecimal |

We take the calendar-date part of the original delivered and estimated timestamps. An empty delivered timestamp becomes SQL NULL. The source does not supply an explicit time zone for those timestamps, so the calendar-date comparison is the agreed investigation definition. Money remains exact fixed-point decimal, expressed in BRL. Order identifiers strictly follow 32 lowercase hexadecimal characters. PostgreSQL defines the key with `COLLATE "C"`; MySQL uses the ASCII binary collation. This constrains range and equality comparisons to a compatible ordering over the validated identifier domain.

An order can have multiple payment records. The MySQL key is `(order_id, payment_seq)` so each distinct payment sequence is preserved. A foreign key could enforce a relationship inside one database, but these tables are deliberately on independently managed database servers. The loader checks referential membership independently across the CSVs; the current archive has no payment order ID missing from the orders file. It does not create a cross-database foreign key.

## 3. Data ingestion — how it works

Data ingestion takes source data in one representation and loads it into a database schema that the application knows how to query. CSV is a text representation. Each field initially arrives as text. A database needs typed values, null handling, key validation and transactional writes.

`infra/olist/load_olist.py` uses only Python's standard library (`zipfile`, `csv`, `decimal`, `datetime`, `hashlib` and `subprocess`). Java remains the engine. A Python preparation script is a straightforward way to validate the historical data and construct an independent reference result that does not reuse our Java executor.

1. Calculate and verify the entire archive's SHA-256 before reading CSV members.
2. Read the ZIP members directly without extracting arbitrary archive paths. Validate order-ID format, uniqueness, required dates, order status format, positive integer sequences, unique composite payment keys, order references, and exact nonnegative DECIMAL values.
3. Independently calculate expected counts and exact result digests in Python, from the CSV data rather than the databases or Java engine.
4. Generate local, Git-ignored PostgreSQL and MySQL SQL input files and an oracle properties file under `datasets/generated/olist/`.
5. In PostgreSQL, use `COPY FROM STDIN` into a temporary staging relation in one transaction, then upsert into the dedicated indexed historical relation. `COPY` is a bulk loading command designed for data ingestion and avoids issuing one SQL statement per input row.
6. In MySQL, use batches of 1,000 validated literal tuples in a transaction, with a primary-key upsert. This reduces database round trips relative to inserting one payment at a time. The loader writes its internal SQL only from fixed validated identifiers and typed values.
7. Grant SELECT to the already restricted reader accounts and refresh optimizer statistics using `ANALYZE`. The loader uses the local Docker database administrator environment. The Java engine and benchmark use read-only reader credentials.

The loader creates dedicated Olist relations alongside, and separately from, the original tiny and 800×800 synthetic fixture tables. Repeated loads of the same pinned archive converge to the same key/value records through upserts. Each source load has its own transaction; this is not a distributed transaction. If one source load fails, re-run the command before benchmarking. The result oracle and source-count checks will fail if historical execution does not see the expected input.

Actual initial source load verified `COPY 99441`, 99,441 PostgreSQL rows and 103,886 MySQL rows. No source data values are printed into the Git history, and the raw and generated paths are ignored.

### Why the database indexes matter

The primary key is indexed automatically by PostgreSQL and MySQL. An index provides an ordered lookup structure so a database can locate a key interval efficiently. PostgreSQL uses a B-tree primary-key index. InnoDB organizes its table by the composite primary key, where `order_id` is the leading field. The historical scans specify a half-open range on `order_id`, giving both databases a usable index access predicate. Filtering on the leading key is important for our composite MySQL primary key.

We ran actual `EXPLAIN (ANALYZE, BUFFERS)` in PostgreSQL and `EXPLAIN ANALYZE` in MySQL as the restricted reader user against the first range `[00,02)`, after refreshing source statistics on the real loaded tables. Both used indexes rather than repeatedly scanning the full table for that range.

| Database | Observed physical operator | Rows in key range | Rows after date/amount filter | Database-side timing |
|---|---|---:|---:|---|
| PostgreSQL | Bitmap Index Scan on `olist_orders_pkey` followed by Bitmap Heap Scan and Sort | 769 | 50 | Execution 3.996 ms |
| MySQL | Index range scan using `PRIMARY`, followed by Filter | 793 | 792 | Filter end time 1.01 ms |

PostgreSQL's planner estimated 311 rows after the date comparison but observed 50. MySQL estimated 264 filtered rows but observed 792. Statistics-based cardinality estimation is approximate, especially for correlated or cross-column expressions. Our smaller-build rule uses the rows actually received in each range, so this part of execution does not depend on the source optimizer's estimated row counts. The measured physical plans are one range on this local database and exclude JDBC connection/network overhead.

The PostgreSQL reader privilege check returned SELECT true, INSERT false, UPDATE false. MySQL `SHOW GRANTS FOR CURRENT_USER()` listed only SELECT grants on the three registered payment tables plus USAGE. The historical reader therefore retains the least-privilege separation from the loader.

## 4. Independent reference result and why it matters

If the baseline and optimized engine produce identical results, that demonstrates consistency between two execution strategies. They may still share the same bug. An independent oracle gives us an additional correctness check.

The CSV preparation script constructs a dictionary of order IDs and their dates/status. It independently selects late delivered orders and matches positive payment rows, preserving payment-sequence multiplicity. It sorts those evidence rows by `(order_id, payment_seq)` and hashes the precise canonical text representation of each row:

```text
order_id|payment_seq|amount_with_two_decimal_places\n
```

This digest compares every ordered value without publishing the actual historical rows. The Java benchmark uses its own SHA-256 calculation over engine output and also checks both engines' exact row and column equality.

| Oracle value from the pinned CSV archive | Count |
|---|---:|
| Orders | 99,441 |
| Payments | 103,886 |
| Late orders, comparing calendar dates | 6,535 |
| Positive payments | 103,877 |
| Joined rows before filters in baseline | 103,886 |
| Joined rows after pushed date and positive-amount filters | 6,787 |
| Final delivered, late, positive-payment evidence rows | **6,786** |

The single-record difference between 6,787 candidate pairs and 6,786 final evidence pairs is a real reason to preserve the coordinator's residual status condition. The optimizer keeps string status comparisons local, following the verified collation policy in Unit 03.

The final ordered evidence digest is `728a102c11d4e5c7fc99156015c3c2e52b480a5ff7d0271fcf359d49f6b0f263`. The independent highest-ten digest (by payment amount descending and deterministic ID/sequence tie keys) is `3625f8b69140110704ba8f8dac83fc0a2e2e73dbca3906c2344c54401f77de8c`.

## 5. From basic batching to a bounded physical join algorithm

**Batching** divides work into bounded groups. **Streaming** processes input progressively instead of retaining the complete input. JDBC can provide actual cursor-based streaming when correctly configured and tested; our current implementation achieves bounded progressive materialization through disjoint SQL key ranges. Each individual source query returns no more than 1,000 rows into Java. We do not enable or claim driver cursor streaming of a full source table in this unit.

The dataset has a useful property: order IDs are uniformly distributed-looking hexadecimal strings. The first byte has 256 possible values from `00` to `ff`. Grouping two consecutive prefix values yields 128 half-open ranges, for example `[00,02)`, `[02,04)`, through `[fe,g)`. The final upper bound `g` is greater than all valid lowercase hexadecimal keys under the registered collations. Each legal identifier belongs to exactly one range. The oracle computed a maximum of 849 orders and 900 payments in any range. Both fit the pre-existing 1,000-row scan cap.

The range is an internal physical-scan parameter, never interpolated from user SQL. `SourceScan.OrderIdRange` carries lower inclusive and upper exclusive bounds. `JdbcSourceQuery` generates `order_id >= ? AND order_id < ?` and passes typed JDBC parameters. The source retains its read-only credential, timeout and 2 MiB estimated row budget. Every range is retrieved using the same two bounded concurrent source lanes from Unit 04.

```mermaid
flowchart TD
    SQL[Historical SQL] --> B[Bind catalog columns and order_id join]
    B --> R[Generate 128 disjoint order_id ranges]
    R --> S[Read one range at a time]
    S --> P[(PostgreSQL range scan)]
    S --> M[(MySQL range scan)]
    P --> H[Hash join smaller input]
    M --> H
    H --> F[Recheck WHERE predicates]
    F --> K[Bounded global result / top-K candidates]
    K --> N{More ranges?}
    N -->|Yes| S
    N -->|No| O[Global ORDER BY and projection]
```

The partitioned join is correct because the join key is exactly `order_id` on both historical inputs. Two rows with equal join keys necessarily belong to the same range. No valid equality match crosses a range boundary. We can concatenate the matches from all ranges without losing or duplicating a pair. The historical executor rejects joins mixing fixture and historical relations or joining on another field before opening any database connection. Such inputs would need a different partitioning or join algorithm.

The fixed 128 range plan is a deliberate specialization for the pinned archive and its verified distribution. It does not dynamically repartition for arbitrary skew or arbitrary key domains. If a range exceeds a safety cap, the query fails rather than returning a truncated result. A production-grade engine would need costed dynamic partitioning, a spill strategy, or genuine streaming operators, depending on the workload and memory limit.

## 6. Smaller-build hash join

Recall that a hash join builds an index of one relation's join-key values and probes it using the other input. For build size B, probe size P and result multiplicity O, the expected time is O(B + P + O), and the hash table stores O(B) items. Each key maps to a list of rows so duplicate payment rows are retained.

In earlier units `HashJoin.innerJoin` always indexed the right logical input. Historical execution reads the sizes of both inputs after the source predicates, then `innerJoinSmaller` chooses the smaller materialized input as its build input for that range. A smaller build relation reduces hash-index work and memory. If a PostgreSQL range contains 50 late orders and MySQL returns 800 positive payments, the hash table indexes approximately 50 input rows. If the right side is smaller or the sizes tie, we use the original right-build strategy.

Physical build/probe order is independent of logical left/right SQL order. When we build on the left, we still concatenate row values as logical left followed by logical right. The binder's row indexes therefore remain correct. The historical unit test exercises the left-build case with two distinct payments for one order, verifies both joined pairs and their column order, and verifies a late partition containing the globally largest payment.

The result exposes `PartitionMetrics` including the number of completed batches, peak rows received from an individual source range, peak rows in the chosen hash build input, summed build rows across ranges, count of batches built on the logical left, and peak accounted batch and retained-result data. The benchmark reports those values alongside the original row/cell metrics.

## 7. Global ordering, limits and resource accounting

The example query returns 6,786 rows. Each range's output is below the previous intermediate join cap, but the union is larger than the ordinary 1,000-row query output budget. Historical execution adds a separate global retained output cap of 10,000 rows with a 16 MiB estimated row budget. It also resets the existing 16 MiB per-range coordinator accounting budget at each boundary. This keeps source/join work bounded while allowing the verified evidence result.

`ORDER BY` describes the overall result. Sorting each range and taking only its local first rows would be insufficient for a global top-N query. For an ordered `LIMIT K`, our accumulator combines the retained best K candidates with the new range's filtered rows, sorts these candidates according to the complete requested ordering and discards all but K. The next range repeats the procedure. Any discarded row already has at least K candidates from the processed ranges ahead of it, so it cannot become a top-K result when more rows arrive. The next range can displace an earlier top-K row. This version uses repeated bounded sorting for simplicity; a heap-based top-K implementation could reduce repeated sort work for small K. For LIMIT without ORDER BY, it retains the first K encountered rows. We still process all ranges, simplifying verification and accounting.

The accumulator releases accounting for rows it discards, while maintaining the existing cumulative per-batch accounting inside each local join. It retains required sort fields even when they are not projected. After processing all ranges, it sorts the retained rows globally and performs final projection using the original bound row positions. For an unbounded result exceeding 10,000 retained rows or 16 MiB of accounted data, the engine explicitly rejects the query instead of silently truncating it.

The range executor performs 128 consecutive batches, each with one PostgreSQL and one MySQL query for the two-source case. At most two ordinary scans overlap, still subject to the query service's source lanes. Cancellation/deadline is checked between ranges and passed into every JDBC operation. The output remains private within the query worker until all ranges and final projection succeed.

Reported total accounted row bytes sum the batch accounting across 128 ranges plus the final retained/projected row accounting. This total can exceed 16 MiB because old batch materializations are released between ranges. It is a cumulative allocation/work estimate, not peak memory. `peakBatchAccountedBytes` and `peakRetainedAccountedBytes` report the two bounded accounting scopes. Actual heap also includes JVM and JDBC objects, hash table and list structures, cached objects and any retained caller results, so the benchmark additionally samples Java heap usage.

## 8. Reproduce the historical data workflow

Start the local Docker databases as described in `infra/README.md` and place the previously downloaded pinned archive under `datasets/raw/olist-v2.zip`. Then run from the project root in PowerShell:

```powershell
python .\infra\olist\load_olist.py --prepare-only
python .\infra\olist\load_olist.py
.\infra\verify-federation.ps1 -OlistBenchmark
```

The first command reads and validates the archive and generates the local SQL input and independent oracle without writing database data. The second loads the dedicated Olist relations. The third runs existing tests/demos, repeats the idempotent load and executes the historical benchmark in a separate Java JVM under `-Xmx192m` with a one-active-query service and a 60-second per-query deadline for local evaluation.

The historical SQL query is:

```sql
SELECT o.order_id, p.payment_seq, p.amount
FROM pg.commerce.olist_orders o
JOIN mysql.billing.olist_payments p ON o.order_id = p.order_id
WHERE o.status = 'delivered'
  AND o.delivered_date > o.estimated_delivery_date
  AND p.amount > 0
ORDER BY o.order_id, p.payment_seq
```

It can be submitted directly through our standard query service. For an ordered top-ten monetary evidence query, replace the ORDER BY clause with `ORDER BY p.amount DESC, o.order_id, p.payment_seq LIMIT 10`. The benchmark verifies both forms against the independent CSV oracle.

The benchmark uses identical range partitioning, smaller-side hash build selection, source scan concurrency and row limits for both BASELINE and OPTIMIZED modes. The only strategy variable is eligible source predicate/projection pushdown. It parses SQL once, executes one warm-up pair and three measured pairs in an alternating order, measures from submission through full result receipt, and compares every result to both the digest and the expected source/intermediate cardinalities. It samples the whole JVM heap every 25 milliseconds and records the sampled maximum per run. This captures observed JVM usage under the heap cap; it does not measure exact per-query allocation or container/process RSS, and sampling can miss short-lived peaks.

## 9. Actual historical benchmark results — 20 December 2026

The full verification passed 39 unit tests and 10 real JDBC integration tests, in addition to the historical harness. The historical query ran in a separate Java 21 process with an observed maximum heap setting of 192.0 MiB, against the local PostgreSQL 17.12 and MySQL 8.4.13 sources. All four pairs (one warm-up and three measured pairs) and both global top-ten executions produced exactly the expected CSV oracle digest and cardinalities.

| Metric | Baseline range execution | Optimized range execution | Reduction |
|---|---:|---:|---:|
| PostgreSQL source rows | 99,441 | 6,535 | 93.43% |
| MySQL source rows | 103,886 | 103,877 | 0.009% |
| Total source-emitted rows | 203,327 | 110,412 | **45.70%** |
| Total source-emitted cells | 709,422 | 337,771 | **52.39%** |
| Joined rows before coordinator filtering | 103,886 | 6,787 | **93.47%** |
| Final evidence rows | 6,786 | 6,786 | Exact parity |
| Peak build rows in one range | 849 | 69 | 91.87% |
| Total chosen hash build rows across all ranges | 99,441 | 6,535 | 93.43% |
| Peak range account for materialized row data | 1,026,714 bytes | 311,515 bytes | 69.66% |
| Peak retained-result account, including projection | 5,721,280 bytes | 5,721,280 bytes | Same output |
| Total accounted bytes across ranges and retained results | 125,114,474 | 41,945,745 | 66.47% |

Both strategies completed 128 ranges. The largest individual source response was 900 rows in both modes, because the payment positivity filter retained nearly all payment rows. The chosen hash build input was the left (order) input in all 128 ranges for both strategies. The observed optimized hash build total of 6,535 compares with 103,877 fetched payment rows that would have been the build input if we had retained the original fixed-right policy; that is a 93.71% difference in expected indexed rows for the optimized strategy. We did not run a separate fixed-right latency benchmark, so this difference is an algorithmic count comparison rather than an isolated measured time improvement.

One crucial reason for recording each source separately: the date filter is highly selective while positive payment amount is almost universal (only nine payment records have zero amount). Optimizing PostgreSQL has far more effect on this particular query's transfer volume than pushing down the MySQL predicate. A realistic workload rarely has equally selective filters at every source.

### Timing and sampled heap measurements

| Strategy | Measured elapsed seconds | Median | Min–max | Sampled whole-JVM heap peak MiB per measured run |
|---|---|---:|---:|---|
| Baseline | 5.028, 4.154, 3.815 | 4.154 s | 3.815–5.028 s | 45.3, 45.0, 44.8 |
| Optimized | 4.968, 4.276, 3.433 | 4.276 s | 3.433–4.968 s | 44.1, 43.1, 44.5 |

The warm-up pair took 8.920 s baseline and 5.518 s optimized. The optimized measured median in the final run was 2.94% slower despite lower transfer and join accounting. The measured durations overlap. We should claim the deterministic reduction in rows, cells and join work with exact result parity rather than a consistent historical-query latency speedup.

Each full historical query opens 128 PostgreSQL and 128 MySQL JDBC connections. Both modes pay this repeated connection and statement cost. JDBC connection setup, per-range round trips, JVM warmup, garbage collection, source caches and host scheduling can obscure gains from transferring and joining fewer rows on this local system. A connection reuse benchmark and a broader range of workload selectivities are natural follow-up experiments. The current observations do not isolate how much time each of these factors contributes.

The initial full verification run (before improving the benchmark's heap sampling result retention) recorded baseline samples of 4.069, 3.757 and 3.833 s, and optimized samples of 4.391, 3.693 and 3.286 s. Its medians were 3.833 and 3.693 s. Both full runs produced the same deterministic metrics in the table above. The change in relative runtime across runs emphasizes why we report a small repeated sample transparently rather than cherry-picking a favorable elapsed time. For final heap observations, the benchmark retains only scalar timing and heap measurements across pairs, allowing earlier large result lists to become collectible instead of holding all previous output until the experiment finishes. Heap sampling still includes the whole JVM and GC state.

### Global top ten

The additional query with `ORDER BY p.amount DESC, o.order_id, p.payment_seq LIMIT 10` passed the independent top-ten digest in both modes. In the final run baseline took 3.554 s and optimized took 3.704 s. The optimized execution still processed all 128 ranges and retained only the evolving global candidates. Its peak retained-result account was **45,707 bytes (44.6 KiB)** compared with 5,721,280 bytes (5.46 MiB) for the full evidence query, a 99.20% reduction in that accounting scope. The source row counts and per-range hash metrics remained identical to the corresponding full-query mode. This verifies correct bounded global output on the historical data; LIMIT alone does not necessarily reduce source data or wall time when we must rank every candidate.

## 10. Challenges and design reasoning

**Data cardinality and the earlier resource cap.** The pinned archive has more than 200,000 source rows, far beyond the 1,000-row scan cap. Raising scan and join caps to the dataset sizes would allow larger heap pressure and weaken earlier reliability guarantees. Inspection of the actual archive revealed a maximum range size under 1,000 for 128 aligned ranges. The new physical strategy and loader validate the key domain and keep the per-scan limits. The real full baseline and optimized results both completed under a configured 192 MiB Java heap.

**Expected result count versus intermediate count.** The optimized date/payment scan yields 6,787 joined pairs, one more than the 6,786 delivered evidence pairs predicted by the CSV oracle. Our residual coordinator status filter matters and prevents an incorrect result. Comparing the full ordered digest confirmed not only row count but also keys, sequences, values and output order.

**Global ordering with bounded results.** Range-local processing alone cannot justify a local LIMIT for a global amount-based ORDER BY. The unit test puts the largest value in the last range, and the historical top-ten test verifies the actual global result. Retaining and trimming candidates after each batch keeps global ranking correct without holding every evidence row for a limited query.

**Benchmarking memory honestly.** Summed accounted row bytes are different from simultaneously retained data, and Java heap samples include objects outside our own row representation. The first benchmark implementation retained each previous result object alongside its duration. We changed the final harness to store only durations and heap peaks between pairs so completed query rows can become collectible. The final process still has a configured 192 MiB heap and measured peaks well below the cap in this run; these are observations on the local historical workload, not a production heap guarantee.

**Latency versus work reduction.** The observed baseline and optimized timings are close and their relative ordering changed between the two runs. We preserved the unfavorable final result. The measured source transfer, build rows and intermediate rows fell substantially, which supports a precise backend tradeoff claim and identifies performance questions worth profiling independently.

## 11. Java and database concepts to understand for interviews

| Concept | How it appears here |
|---|---|
| `HexFormat` | Formats a byte as a two-digit hexadecimal boundary for each partition. |
| Half-open interval | Ensures adjacent partitions share a boundary without overlapping: `lower <= key < upper`. |
| `Map.merge` | Sums fetched row and cell counts across multiple scans of the same logical source. |
| `ArrayList.subList` | Identifies excess top-K candidates, releases their accounted data, and clears them from the retained list. |
| `MessageDigest` | Computes a SHA-256 fingerprint of canonical ordered results for oracle verification. |
| `BigDecimal.setScale` | Normalizes exact monetary evidence to two decimal places before digest comparison. |
| B-tree range access | Allows sources to retrieve the current order-ID interval through the business key index. |
| Transaction and upsert | Makes repeated imports converge on a known historical source relation without appending duplicates. |
| Heap cap and sampled usage | A JVM process constraint and a measured runtime observation, separate from application row accounting. |

### Interview questions and answers

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-05-questions).

## 12. Current limits and next steps

The two-source historical feasibility result is now verified on the pinned archive. The original small fixtures, optimization cases, concurrency and JDBC reliability tests still pass. The current historical engine batches indexed key ranges, with one local coordinator. It supports the registered historical relations and compatible order-ID equality joins. It has bounded range and retained-result sizes and no automatic spilling or full-table JDBC cursor streaming. It opens fresh connections per range and assumes the historical sources remain stable during evaluation; there is no global cross-source snapshot. Large, skewed or changed datasets would require new planning/partitioning work. The historical archive remains local. The next extension can load reviews into MongoDB and support three-source evidence queries, then refine connection reuse and scalable scheduling, before adding durable HTTP jobs/results and the natural-language agent.
