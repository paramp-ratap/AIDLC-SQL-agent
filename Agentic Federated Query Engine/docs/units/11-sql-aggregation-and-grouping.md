# Unit 11 — SQL aggregation and grouping

## 1. Why this matters

Earlier units returned individual evidence rows. A person investigating late deliveries and unhappy customers might instead ask how many matching payment/review records exist per rating, their total payment amount, and average amount. The IT operations team might ask the same type of summary about service costs per region. Both use the same generic engine operators and metadata. The domain and column names are discovered by Unit 10.

```sql
SELECT r.rating, COUNT(*) AS evidence_count,
       SUM(p.amount) AS total_amount, AVG(p.amount) AS avg_amount
FROM pg.commerce.olist_orders o
JOIN mysql.billing.olist_payments p ON o.order_id = p.order_id
JOIN mongo.feedback.olist_reviews r ON o.order_id = r.order_id
WHERE o.status = 'delivered' AND o.delivered_date > o.estimated_delivery_date
  AND p.amount > 0 AND r.rating <= 2
GROUP BY r.rating
HAVING COUNT(*) > 100
ORDER BY r.rating;
```

One group corresponds to one distinct rating. A join creates a row for every compatible combination. An order with two payments and three reviews produces six combinations. As a result, the count represents matching combinations and the summed payment amount is weighted by that multiplicity. It cannot be interpreted as unique orders or overall revenue. A business-grain decision must precede the SQL.

## 2. The SQL fundamentals

The execution sequence is source scans and joins, `WHERE`, grouping, aggregate calculation, `HAVING`, ordering, limit and final projection. `WHERE` removes individual rows. `HAVING` evaluates the completed group. With no `GROUP BY`, a query containing an aggregate summarizes the entire filtered input as one group.

| Function | Input | Empty input result |
|---|---|---|
| `COUNT(*)` | Every row | 0 |
| `COUNT(column)` | Non-null values | 0 |
| `SUM(column)` | Non-null numeric values | NULL |
| `AVG(column)` | Non-null numeric values | NULL |
| `MIN(column)` / `MAX(column)` | Non-null comparable values | NULL |

Grouped empty input returns zero rows. A null grouping key forms a single group for rows with that key. A comparison involving a null aggregate has unknown SQL truth, so it does not pass HAVING. Unlike join equality, group equality intentionally collects all null keys together. See [PostgreSQL aggregate semantics](https://www.postgresql.org/docs/current/functions-aggregate.html) and [SELECT processing](https://www.postgresql.org/docs/current/sql-select.html).

## 3. How our Java implementation works

Read these files in order, under `backend/src/main/java/io/github/jainam2808/fqe`.

1. `sql/SqlPlanner.java` uses Apache Calcite's parsed SQL syntax and `AggregateBinder` to resolve group columns, aggregate arguments and comparison literals against the catalog. A selected plain column must be grouped. Each aggregate expression is deduplicated and assigned a typed slot. Hidden aggregates used only by HAVING or ORDER BY also receive slots.
2. `sql/AggregationPlan.java` describes grouping keys, aggregate functions, output names, HAVING filters and sort slots with Java records. `QueryPlan` carries this typed stage alongside the existing row-query representation. Invalid statements fail at admission before any database reads.
3. `sql/ScanPlanner.java` computes the required source columns. It retains grouping columns and every aggregate argument, plus join and filter dependencies. A count-only scan retains one anchor field to preserve source row multiplicity. Existing predicate and projection pushdown still operate before grouping.
4. `execution/GroupAccumulator.java` maps each typed grouping `Row` to a mutable per-group `State` with value states. A map lookup finds or creates the group. For every aggregate, the state stores a count and the running value. `BigDecimal` preserves exact numeric addition and normalizes group keys across equivalent decimal scales. AVG divides the final sum by its count using six fractional decimal places and half-even rounding. Integer SUM is also a decimal, so adding two large Java long values cannot wrap around a signed 64-bit integer.
5. `execution/QueryExecutor.java` applies the stage after joins and filters. `execution/HistoricalExecutor.java` feeds partition outputs into one shared accumulator. This avoids retaining all qualifying evidence when a small summary is requested.
6. `jobs/ResultCodec.java` exposes group keys, functions and ordering in the explain plan and aggregation input/group/state metrics. The existing durable jobs, authorization and result paging continue to apply; large integers and decimals use string representations at the JSON boundary to preserve precision.
7. `agent/QueryPlanningAgent.java` informs the local model about the newly supported SQL grammar. Generated queries go through the same deterministic parser/binder and resource controls.

### Worked example of state

For group rating 1 and numeric inputs 10.00, NULL and 20.00, the accumulator tracks three rows, two non-null amounts, sum 30.00, min 10.00 and max 20.00. AVG is 15.000000. If a second historical partition supplies amount 6.00, the same group becomes four rows, three numeric inputs, sum 36.00 and AVG 12.000000. Averaging the two partition averages would produce the wrong answer because their denominators differ.

The expected time for hash accumulation is O(N × A) for N filtered rows and A aggregate expressions, assuming bounded hash lookup cost. With G groups, the retained accumulation state is proportional to G × (key width + A). Final ordering is O(G log G). A limit is applied after finalization, so it cannot stop accumulation early. Every historical partition still needs to be scanned.

## 4. Memory, correctness and limits

The existing 128-range historical strategy continues to bound source and join batches. A single group accumulator survives all ranges. It rejects more than 10,000 groups and tracks state and finalization within a 16 MiB row-accounting budget. These are conservative accounting controls for the modeled rows, distinct from measured JVM heap. The engine checks cancellation/deadlines while accumulating and finalizing. Up to 32 distinct aggregate expressions are supported. No external spill or distributed merge, source-side aggregate pushdown, DISTINCT, window functions, arbitrary expressions, outer joins or subqueries are implemented. Ordinary scan limits and the specialized historical key contract remain in place.

## 5. Live benchmark on actual databases

Reproduce with `infra/verify-api.ps1`. The script `infra/verify_aggregation.py` checks the pinned Olist archive hash, calculates reference results in Python from CSV with Decimal, and independently summarizes the synthetic operations reference. It submits authenticated durable API jobs to actual PostgreSQL, MySQL and MongoDB. It validates every result cell, runs one warm-up plus three alternating measured pairs for both execution modes, and records timings and instrumentation in `benchmarks/runs/aggregation/latest.json` (ignored local output).

The first verified run produced the following exact Olist results.

| Rating | Matching rows | Total amount | Average | Minimum | Maximum |
|---|---:|---:|---:|---:|---:|
| 1 | 3,577 | 635234.56 | 177.588639 | 0.23 | 2751.24 |
| 2 | 585 | 88484.04 | 151.254769 | 1.74 | 3184.55 |

The unrelated operations query produced four exact groups: west 38, north 35, south 35 and east 31, totaling 139 matching rows. The global order query produced 99,441 orders, 96,476 non-null delivered dates, from 2016-10-11 through 2018-10-17. That last query demonstrates the difference between COUNT(*) and COUNT(column).

| Local workload | Baseline median | Optimized median | Source rows baseline / optimized | Source cells baseline / optimized |
|---|---:|---:|---:|---:|
| Olist three-source summary | 2,219.558 ms | 1,943.941 ms | 302,551 / 124,987 | 1,106,318 / 263,044 |
| IT operations summary | 110.038 ms | 98.696 ms | 2,000 / 1,303 | 14,000 / 3,909 |

A separate full regression rerun measured Olist 2,357.961 ms baseline and 2,210.133 ms optimized, and operations 89.742 ms baseline and 102.449 ms optimized. Exact results and source-row/cell counts were unchanged. The small query was faster without optimization in that rerun. These are observed submit-to-success medians from one laptop and seeded local sources. The existing optimizations reduced source transfers. The grouping stage itself is identical in both modes. The small operations timing is sensitive to scheduling, JDBC, polling and persistence. Treat repeated results as workload measurements.

The optimized Olist aggregation consumed 4,162 filtered combinations, retained two groups, and reported 1,376 bytes of peak group state accounting. The summary response payload was 108 bytes. The corresponding evidence query returned 4,162 rows with a 255,768 byte payload. The separate historical retained-byte metric was 3,203 for the summary versus 4,674,444 for evidence. The query answers are different and these figures illustrate the resource effect of asking for a summary. The global count retained one group with 384 bytes of peak group state accounting. The real high-cardinality order-ID grouping failed with `RESOURCE_LIMIT`, with no successful result to retrieve. The complete rerun passed 67 Java unit tests and 13 database integration tests, along with runtime catalog, security, persistence, restart and cancellation regressions.

### Local agent verification

The optional `infra/verify_aggregation_agent.py` run used Qwen3 4B with local Ollama. The model produced valid grouped SQL on its first attempt. Its five rating counts were 11,424, 3,151, 8,179, 19,142 and 57,328, exactly matching the independent CSV oracle. Planning took 56,700.152 ms and execution plus retrieval took 2,483.343 ms. This is a single cold local-model smoke sample; it establishes end-to-end feasibility for this prompt and highlights the large inference latency compared with direct SQL.

## 6. Interview preparation

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-11-questions).

## 7. Next milestone

Build a practical query workbench with a catalog explorer, direct SQL and natural-language entry, validated SQL, asynchronous job status, cancellation, results and explain metrics. Then reproduce the entire demo using the free deployment accounts. Keep the SQL operator scope grounded in actual workloads.
