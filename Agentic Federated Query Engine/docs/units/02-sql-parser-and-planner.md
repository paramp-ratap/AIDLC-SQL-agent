# Unit 02 — From submitted SQL to executable operations

> Current implementation: [Unit 11](11-sql-aggregation-and-grouping.md) adds bounded GROUP BY, COUNT, SUM, AVG, MIN, MAX and HAVING. The historical milestone and benchmark below record the SQL subset at the time of that unit.

> Current application: Unit 10 replaces the fixed application catalog with startup discovery of configured JDBC and validator-backed MongoDB schemas. This lesson records its original milestone; see [Unit 10](10-dynamic-catalog-and-schema-discovery.md) for the current runtime architecture and unrelated operations-domain evidence.

This lesson describes the original baseline strategy. After Unit 03, optimized source scans are the default. Set `$env:FQE_SCAN_MODE = 'BASELINE'` before running the demo to reproduce the row counts in this lesson. See [Unit 03](03-query-optimization.md) for the optimized measurements.

## What changed and why

The first unit demonstrated that Java can join rows fetched from PostgreSQL and MySQL. It knew which tables, key positions and filters to use ahead of time. This unit lets a caller supply these decisions as SQL. The engine validates the supported query shape and runs its own operators against the appropriate databases.

Our example asks which delivered orders arrived after their promised date and had positive payments. It returns payment evidence for investigation.

```sql
SELECT o.order_id, p.payment_seq, p.amount
FROM pg.commerce.orders o
JOIN mysql.billing.payments p ON o.order_id = p.order_id
WHERE o.status = 'delivered'
  AND o.delivered_date > o.estimated_delivery_date
  AND p.amount > 0
ORDER BY o.order_id, p.payment_seq
```

## How the engine thinks about SQL

1. **Parsing.** Apache Calcite turns the text into an abstract syntax tree (AST). The tree identifies a SELECT, a JOIN, column identifiers, literal values and comparison operators. A parser understands grammar, so it can identify missing keywords or invalid syntax.
2. **Catalog.** `SourceTable` records logical table names, physical tables, column order and Java types. `pg.commerce.orders` directs our engine to PostgreSQL. `mysql.billing.payments` directs it to MySQL.
3. **Binding.** `SqlPlanner` walks the AST, resolves aliases such as `o` and `p`, checks every name and comparison type, and rejects unsupported syntax. An unqualified `order_id` is ambiguous when both sources are present.
4. **Plan.** `QueryPlan` represents the resolved instructions through immutable Java records. Each column reference records its source-local position and its position in the joined row. The first orders row occupies positions 0–3. Payments begin at position 4. This makes `p.payment_seq` position 5 and `p.amount` position 6. The executor can read those positions directly.
5. **Execution.** `JdbcFixtureSources` reads the registered relations using read-only JDBC connections. `QueryExecutor` joins on source-local key positions, filters combined rows, sorts, applies the optional limit and projects the selected columns. The output includes the number of rows fetched per source.

```mermaid
flowchart TD
    SQL[SQL text] --> AST[Calcite syntax tree]
    AST --> B[Our validation and binding]
    C[Source catalog] --> B
    B --> P[Typed QueryPlan]
    P --> R[Read registered source tables]
    R --> PG[(PostgreSQL)]
    R --> MY[(MySQL)]
    PG --> J[Java hash join]
    MY --> J
    J --> F[Filter and sort]
    F --> L[Limit and projection]
    L --> O[Rows and source counts]
```

We use Calcite for grammar. The coordinator's catalog, type checks, binding, row representation, hash join, filtering, sorting and source retrieval are our code. Our first physical strategy reads complete registered relations sequentially and uses an in-memory hash join with row limits. This provides the baseline for the optimizer.

## Java concepts to learn

| Concept | Where we use it |
|---|---|
| `enum` | The finite source catalog and comparison operators |
| `record` | Typed plan data and query result |
| Sealed interface | `Operand` represents a column or literal, enabling exhaustive pattern matching |
| Generics | `Class<?>` records the expected type and `List<Row>` represents source rows |
| Functional interface | `SourceReader` lets the executor receive a JDBC reader or an in-memory test lambda |
| Stream | Converts projected column references to their integer row positions |
| Comparator | Sorts by one or more columns, with ASC nulls last and DESC nulls first |
| `SQLException` | Checked exception for failures during source access |

The executor evaluates WHERE using SQL's three-valued logic. Any comparison with NULL yields UNKNOWN, which the filter excludes. Money uses `BigDecimal` to preserve numeric precision, and scale differences such as `10.0` and `10.00` compare as equal.

## Limits and supported grammar

This milestone supports one registered table or an inner equality join across the two registered tables, explicit column selection, aliases, AND-connected comparisons, ORDER BY and LIMIT (1–1000). Source and intermediate join rows have a hard 1000-row ceiling. Unsupported clauses, unknown names, ambiguous names and incompatible types fail during planning. The JDBC adapter constructs its SQL from registered names and reads only these known tables. User-supplied SQL is interpreted by the binder and coordinator.

## Run the actual query locally

Start the local databases using `infra/README.md`. In PowerShell from the project root, with Java available on PATH:

```powershell
.\infra\verify-federation.ps1
```

To submit a different supported query using the same verification script:

```powershell
$env:FQE_SQL = 'SELECT order_id FROM mysql.billing.payments WHERE amount >= 1000 ORDER BY amount DESC LIMIT 1'
.\infra\verify-federation.ps1
Remove-Item Env:FQE_SQL
```

The default demo returned these exact results from two real Docker-hosted databases:

| o.order_id | p.payment_seq | p.amount |
|---|---:|---:|
| A101 | 1 | 500.00 |
| A101 | 2 | 250.00 |
| C103 | 2 | 1500.00 |

PostgreSQL supplied 5 rows and MySQL supplied 6. All 11 source rows reached the coordinator. The integration test also verifies that an independent single-source SQL query returns C103 using sorting and LIMIT.

## Actual challenge encountered

Calcite produced an unresolved tagged literal for `DATE '2026-06-10'` at the syntax stage. Our original binder expected an already typed date literal, so the new date test failed. We inspected Calcite's API and explicitly recognized the DATE tag, converting its text to Java `LocalDate` and rejecting invalid dates. This illustrates why parsing and binding are distinct responsibilities.

## Interview questions

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-02-questions).
