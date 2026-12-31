# Unit 03 — Query optimization and measured tradeoffs

## 1. The performance problem

Our SQL engine reads from independent databases. Each source has its own CPU, memory and indexes. JDBC sends result data to our Java process, where we join and filter it. Reading every row and every column wastes network bandwidth and allocates unnecessary Java objects when the query requests a small subset.

Suppose a business engineer investigates late deliveries with payments over 1,000. They would write this query, using our reproducible benchmark relations:

```sql
SELECT o.order_id, p.amount
FROM pg.commerce.benchmark_orders o
JOIN mysql.billing.benchmark_payments p ON o.order_id = p.order_id
WHERE o.delivered_date > o.estimated_delivery_date
  AND p.amount >= 1000
ORDER BY o.order_id, p.payment_seq
```

The logical SQL specifies the result. The physical plan specifies how we obtain it. We support two physical strategies for the same bound query, so we can verify correctness and measure the impact of each optimization.

## 2. Predicate pushdown — fewer rows

A predicate is a condition that evaluates to TRUE, FALSE or UNKNOWN. `p.amount >= 1000` is a predicate. The baseline reads all 800 payments then evaluates the condition in Java. Pushdown delegates that condition to MySQL, so only matching payments cross the JDBC connection.

For an inner equality join with AND-connected filters, a predicate referring only to one input can be applied before the join. Filtering `orders.delivered_date > orders.estimated_delivery_date` before the join preserves the eligible joined rows. Both sides of a comparison must have equivalent semantics at the source and in our Java executor. Filters referring to both inputs normally require the coordinator to see both rows.

## 3. Projection pushdown — fewer columns

Projection selects fields. Even when SQL selects only the order ID and amount, our coordinator requires the order date fields for the residual filter, the payment-side order ID for the join, and `p.payment_seq` for ordering. It must keep these dependencies too.

| Field | Orders | Payments |
|---|---|---|
| Output | order_id | amount |
| Join | order_id | order_id |
| Filter | delivered_date, estimated_delivery_date | amount |
| Sort | order_id | payment_seq |
| Actual source scan | 3 columns | 3 columns |

The source projections omit `o.status` in this query. In a projection-only query selecting `o.order_id`, with the same join and ordering, the required columns are `o.order_id`, `p.order_id`, and `p.payment_seq`. The optimizer walks every place that can consume a field before choosing what to pull from each source.

```mermaid
flowchart LR
  subgraph Baseline
    A[(Orders 800)] --> J[Join 800]
    B[(Payments 800)] --> J
    J --> F[Coordinator filter]
    F --> R[80 results]
  end
  subgraph Optimized
    C[(Orders)] --> D[Source filter and projection: 80 rows]
    E[(Payments)] --> G[Source filter and projection: 80 rows]
    D --> H[Join 80]
    G --> H
    H --> I[Coordinator recheck]
    I --> K[80 results]
  end
```

The optimized physical source queries generated for the example have this shape:

```sql
-- PostgreSQL
SELECT order_id, delivered_date, estimated_delivery_date
FROM commerce.benchmark_orders
WHERE delivered_date > estimated_delivery_date
ORDER BY order_id
```

```sql
-- MySQL (the parameter value is 1000 as a BigDecimal)
SELECT order_id, payment_seq, amount
FROM billing.benchmark_payments
WHERE amount >= ?
ORDER BY order_id, payment_seq
```

## 4. How the Java implementation works

1. `SqlPlanner` turns user SQL into `QueryPlan`. Binding resolves identifiers to source-local and joined-row indexes and assigns canonical Java value types such as `BigDecimal`, `LocalDate` and `Long`.
2. `ScanPlanner.plan` receives the same bound query and a mode (`BASELINE` or `OPTIMIZED`). It emits a `SourceScan` for each input. A baseline scan requests every catalog column and has zero pushed predicates.
3. For optimized scans, a `TreeSet<Integer>` collects required source column positions. A set deduplicates fields that appear in multiple clauses. Tree ordering ensures a stable ascending set of column positions, so results remain reproducible.
4. The optimizer checks predicates against the referenced table and supported scalar semantics. Text filters and other unsupported values stay at the coordinator.
5. `JdbcSourceQuery` generates source SQL using registered table and column names, fixed comparison operators, and `?` placeholders for typed literal values. `JdbcRowReader` calls `PreparedStatement.setObject` with those values. This cleanly separates SQL structure and data.
6. `JdbcFixtureSources` receives a compact source `ResultSet` containing the chosen fields in scan order. The executor maps the fields back to catalog positions. This preserves the joined-row indexes originally computed by the binder. Omitted slots use null placeholders inside the executor; all columns that can actually be read by operators were selected. These placeholders are never returned as projected query values.
7. The existing hash join runs with smaller inputs when predicates are selective. All original WHERE predicates are evaluated again, then the executor sorts, applies LIMIT and projects the requested result. Rechecking catches false positives but cannot recover rows a source incorrectly excluded, so eligibility decisions remain important.

The optimization is a rule-based physical scan transformation. It does not estimate costs or select adaptive join strategies. We retain the 1,000-row scan and join cap in both modes. An optimized query may succeed at that cap when an equivalent baseline would exceed it, since the cap applies to materialized data.

## 5. Correctness and the engineering tradeoffs

String comparison is a real federated-query challenge. MySQL text comparisons can be case-insensitive depending on collation. The coordinator compares Java `String` values with case-sensitive semantics. Pushing `order_id = 'a101'` could have a different result at the source. We conservatively keep all text predicates local.

Our catalog types match PostgreSQL DATE and MySQL BIGINT or DECIMAL(18,2). The optimizer permits same-source typed numeric/date comparisons, bounds decimal literals to the catalog's exact monetary precision and accepts DATE literals in years 1–9999. Decimal thresholds with excess fractional digits and NULL comparisons remain local. This is intentionally conservative. These rules apply to the registered schemas and verified connectors.

SQL NULL means unknown. When `delivered_date` is NULL, `delivered_date > estimated_delivery_date` evaluates to UNKNOWN. Source WHERE and coordinator filtering both exclude that row. Duplicate payments still produce one joined row per matching pair because the existing hash join preserves multiplicity.

Tests verify:

- Exact ordered result and column equality for the original two-source investigation.
- Source-level emitted row counts, projected cell counts and intermediate join cardinality.
- Preservation of fields required for joins, filters and sorting despite a narrower projection.
- Real JDBC parity for date literals on either side of a comparison, NULL, case-sensitive text, a decimal and integer compound comparison, and a decimal literal excluded from pushdown.

The small fixture contains five orders and six payments. The original query still returns three evidence rows. Baseline source rows total 11. Optimized source rows total 8 (three PostgreSQL plus five MySQL) and the join produces three rows before the coordinator rechecks filters. The four integration tests and 26 unit tests pass.

## 6. Benchmark design

The benchmark has isolated, deterministic tables in the same two local database services. It generates 800 original synthetic orders and 800 payments, with a single payment per order. Every tenth order is late and has a payment of 1,000, every tenth-plus-one has a NULL delivery date, and other orders arrive on time and have payments of 50. No Kaggle data or credentials are included.

Three cases exercise different tradeoffs:

| Workload | Why include it | Expected result rows |
|---|---|---:|
| Selective | Both date and payment filters retain 10% of the source rows | 80 |
| Projection-only | All rows pass through, but only three total source columns are needed | 800 |
| Low-benefit | All source columns required, and the numeric predicate matches every payment | 800 |

The benchmark parses and binds each SQL query once, then runs the same plan three warm-up pairs and nine measured pairs in the same Java process. A pair contains one baseline run and one optimized run. Their order alternates to reduce systematic cache bias. Each run opens fresh JDBC connections, including MySQL TLS, reads the sources, creates its physical scans, joins, filters, sorts and projects the results. `System.nanoTime()` measures elapsed time. Before recording a sample, the harness verifies exact ordered result equality and expected deterministic row and cell counts. The median is the middle of the nine sorted measured durations. Minimum and maximum expose variation.

One source cell means one projected scalar slot delivered to the JDBC adapter, including NULL. Cells quantify transferred field count. They do not measure protocol bytes or database-side scanned rows. The intermediate row count measures materialized rows immediately before coordinator filtering. Wall-clock duration includes connections and the execution work but excludes benchmark table setup and parsing. This is a local Windows/Docker measurement with Java 21 and PostgreSQL 17.12/MySQL 8.4.13, so results will vary with deployment topology and load.

## 7. Actual benchmark, 19 December 2026

All 36 execution pairs (72 executions including warmups) passed exact output parity and expected cardinality checks.

| Workload | Mode | Source rows | Source cells | Intermediate rows | Output rows | Median ms | Min–max ms |
|---|---|---:|---:|---:|---:|---:|---:|
| Selective | Baseline | 1,600 | 5,600 | 800 | 80 | 38.064 | 32.310–42.744 |
| Selective | Optimized | 160 | 480 | 80 | 80 | 33.416 | 29.039–35.991 |
| Projection-only | Baseline | 1,600 | 5,600 | 800 | 800 | 29.268 | 26.394–39.581 |
| Projection-only | Optimized | 1,600 | 2,400 | 800 | 800 | 30.450 | 26.390–36.527 |
| Low-benefit | Baseline | 1,600 | 5,600 | 800 | 800 | 30.211 | 26.768–52.580 |
| Low-benefit | Optimized | 1,600 | 5,600 | 800 | 800 | 30.077 | 26.668–50.895 |

The selective query transferred 1,440 fewer source rows (90%), 5,120 fewer cells (91.43%), and produced 90% fewer intermediate join rows. The observed median latency was 12.21% lower. Projection-only reduced transferred cells by 57.14%, but its observed median was 4.04% higher. The low-benefit query had identical data-transfer counts and nearly equal observed medians. Local round-trip and connection costs, JVM allocations, database caches, and timing variation can obscure benefits from reducing narrow row values at this scale. The measured reductions in row and cell counts are deterministic; the timing percentages are observations from this one run.

Individual measured durations (ms), kept for reproducibility:

| Workload | Mode | Samples in execution order |
|---|---|---|
| Selective | Baseline | 39.160, 42.744, 38.506, 40.269, 37.381, 38.064, 33.328, 32.310, 33.415 |
| Selective | Optimized | 33.805, 32.273, 35.991, 34.941, 33.416, 35.746, 31.994, 31.535, 29.039 |
| Projection-only | Baseline | 39.581, 28.593, 33.730, 39.148, 26.394, 29.268, 27.202, 32.882, 27.543 |
| Projection-only | Optimized | 31.562, 33.090, 29.336, 30.450, 27.685, 30.932, 36.527, 27.826, 26.390 |
| Low-benefit | Baseline | 31.865, 28.440, 29.695, 35.434, 52.580, 33.343, 30.211, 28.611, 26.768 |
| Low-benefit | Optimized | 50.895, 28.218, 29.315, 33.888, 33.976, 30.077, 36.742, 26.812, 26.668 |

## 8. Reproduce it yourself

Bring up the local databases following `infra/README.md`, then from the project root in PowerShell:

```powershell
.\infra\verify-federation.ps1 -Benchmark
```

The script runs all tests and both demos, initializes the separate benchmark tables idempotently via the local Docker database administrator accounts, grants SELECT to the limited reader, and runs the paired benchmark. Existing demo tables are separate. The benchmark JVM receives only reader passwords through the existing local environment setup.

To compare the tiny fixture manually, use:

```powershell
$env:FQE_SCAN_MODE = 'BASELINE'
.\infra\verify-federation.ps1
$env:FQE_SCAN_MODE = 'OPTIMIZED'
.\infra\verify-federation.ps1
Remove-Item Env:FQE_SCAN_MODE
```

The SQL demo defaults to OPTIMIZED and prints its selected source columns and pushed predicates, returned result rows, fetched source rows/cells and intermediate row count.

## 9. Interview preparation

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-03-questions).

## 10. Remaining engineering work

The next stage can extend the engine's memory and admission model to handle larger or concurrent queries and test real historical data. The Olist dataset remains pending. Current integration and benchmark coverage uses separate local databases with small deterministic fixtures and an explicit 1,000-row materialization cap. Full network-byte accounting, database-side query plans, concurrent execution, cost-based join ordering, and hosted performance evaluation remain future work.
