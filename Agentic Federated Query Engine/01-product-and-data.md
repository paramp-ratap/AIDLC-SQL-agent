# Product requirements and data plan

## 1. User problem

An engineer or analyst investigates operational issues across independently managed systems. The showcase partitions historical marketplace data into a PostgreSQL order service, a MySQL payment service and a MongoDB review service to examine late deliveries and negative feedback against positive payment records. The engine exposes a common schema, minimizes unnecessary source data transfers, bounds workload on sources, and returns answer rows with explainable execution evidence. See the [verified foundation](00-inception-foundation.md) for product validation and measured dataset populations.

The user supplies SQL or a question, selects the included sources, and sees what ran, where it ran, what each stage returned and how long it took. The agent can ask a clarification when business semantics are ambiguous. All demonstration databases use read-only credentials for query execution.

## 2. User journeys

1. Open seeded demo; inspect connected source catalogs, columns, supported operations, row count estimates and refresh status.
2. Enter SQL; validate bindings and data types; show physical plan and estimated costs; execute asynchronously; inspect results, duration and per-stage row counts.
3. Ask a natural-language question; review the proposed SQL and assumptions; run the validated query; inspect its evidence or receive a clarification.
4. Toggle baseline and optimization modes; run identical queries; compare actual rows fetched, bytes transferred where instrumented, latency and result equivalence.
5. Simulate a protected demo failure (e.g. injected source timeout); see progress, clear failure state, cancellation and retry behavior. A failed query never displays a partial result as complete.
6. Export bounded results and share a reproducible query example via copyable SQL. Private credentials and raw user data do not appear in links or logs.

## 3. Functional requirements and acceptance

| ID | Requirement | Acceptance criteria |
|---|---|---|
| FR-01 | Catalog discovery | PostgreSQL/MySQL schema refresh exposes names, types, keys and capability flags; MongoDB uses a registered logical schema; unknown fields identified before execution |
| FR-02 | Direct SQL | Qualified identifiers, aliases and supported SELECT operations bind consistently; parser rejects unsupported statements and unknown columns |
| FR-03 | Federation | Join PostgreSQL orders with MySQL payment records; later add MongoDB reviews and return exact rows defined by the common model |
| FR-04 | Operator execution | Implement local scan, filter, project, hash inner join, grouped aggregate, sort and limit; correct nulls, duplicate keys and decimals |
| FR-05 | Optimization | Projection and eligible predicate pushdown reduce fetched rows/columns where practical; alternative plan results equal baseline |
| FR-06 | Plan inspection | Explain includes logical and physical tree, connector operations, estimated cardinalities, join strategy, rationale and actual execution metrics after completion |
| FR-07 | Query lifecycle | Asynchronous submit/status/result endpoints; explicit cancel, timeout, rejection and failed states; bounded queue and admission |
| FR-08 | Natural language | Schema-aware structured output, validated read-only SQL, visible assumptions, clarification on ambiguity and a bounded correction loop |
| FR-09 | Equality and accuracy | Golden datasets and external reference SQL return matching normalized results for every query in the support matrix |
| FR-10 | Result access | Stable paging for a materialized completed result, bounded export, ownership enforcement and result expiry |
| FR-11 | Deployable demo | Reproducible seed, documented run instructions, limited public read-only access and a direct SQL path usable without AI |
| FR-12 | Benchmark evidence | Repeatable script records dataset sizes, query IDs, plan mode, result hashes, row/byte measurements, timing and failure conditions |

## 4. Dataset strategy and provenance

### A. Public default: deterministic original commerce generator

Generate fictional customers, orders, products, payments and reviews with a seeded PRNG. Preserve stable natural/surrogate IDs, predictable foreign keys, controlled duplicates, missing reviews, multiple payments per order and explicit currencies. Start with a small human-auditable fixture and scale using configured counts. Publish the generator and dataset manifest with dataset version, seed, logical schema version, timestamp, row counts and source checksums. The default hosted instance uses these data so it can be recreated without a Kaggle credential.

Initial scale cases (targets, to be adjusted based on memory): Tiny hand-checked fixture; Public demo 1,000 orders; Small local 10,000; Local showcase 100,000; optional local stress 1,000,000. Payment and review cardinalities vary by deterministic distribution. Seed negative cases separately: missing join key, null rating, repeated payments, duplicated reviews, skewed keys, timeout, decimals with cent precision.

### B. Real dataset: Olist commerce

[Olist's public dataset](https://www.kaggle.com/datasets/olistbr/brazilian-ecommerce) contains 99,441 anonymized orders from 2016–2018 in the downloaded snapshot, with associated customers, items, payments, products, sellers, geolocation and reviews. It uses CC BY-NC-SA 4.0. Version 2 was downloaded via official Kaggle MCP and inspected locally; its archive hash, exact row counts and data quality findings are recorded in [00-inception-foundation.md](00-inception-foundation.md). Keep the archive/CSV outside Git and use the original synthetic generator for the public demo. Review redistribution and noncommercial obligations before any change to that policy.

| File | Destination | Fields and purpose |
|---|---|---|
| olist_orders_dataset.csv | PostgreSQL `commerce.orders` | order_id PK, customer_id FK, status, purchase/delivery timestamps and nullable delivered/estimated calendar dates derived from original text |
| olist_customers_dataset.csv | PostgreSQL `commerce.customers` | customer_id PK, customer_unique_id, city, state |
| olist_order_items_dataset.csv | PostgreSQL `commerce.order_items` | order_id + item_id key, product_id, price, freight_value |
| olist_products_dataset.csv | PostgreSQL `commerce.products` | product_id PK, category, selected dimensions |
| olist_order_payments_dataset.csv | MySQL `billing.payments` | order_id + payment_sequential key, type, installments, payment_value |
| olist_order_reviews_dataset.csv | MongoDB `feedback.reviews` | distinct record_id derived from CSV row ordinal, original review_id, order_id, score, timestamps, optional text; 789 review IDs repeat in the verified dataset |
| optional sellers and translations | PostgreSQL reference tables | seller key and English category display |

An order may have several payments and items. `customer_id` relates customer record to order and `customer_unique_id` represents the repeat customer. Multiple reviews are possible. Use the real dataset currency (Brazilian real), explicitly identify monetary amounts as BRL in the showcase, and avoid presenting rupee totals for Olist. Preserve decimals as fixed-point/BigDecimal; keep dates and time zones explicit and document source timestamp assumptions. Exclude review text from default model context and UI unless deliberately enabled.

Ingestion validates headers, parse errors, key uniqueness where required, null representation, row counts, unmatched foreign keys and decimal/timestamp conversions. Preserve the original raw files locally, produce a manifest, and load in bounded batches. Source schemas and seed loaders run with administrative setup credentials; the application uses separate read-only credentials. Compare each loaded count against source CSV records. Reject or record malformed rows; never silently coerce invalid IDs or numeric values. Seeders are repeatable against disposable demo databases using explicit, scoped initialization; avoid modifying external databases.

### C. TPC-H-derived evaluation data

[DuckDB TPC-H extension](https://duckdb.org/docs/current/core_extensions/tpch) supports generating relations at scale factors 0.01, 0.1 and 1 and provides reference answers for standard queries. Use a pinned DuckDB version to generate and export specified relations, split relations across source databases, and run supported query variants in both the federated engine and the same dataset in DuckDB. Record seed/scale, versions, row counts, expected outputs and query semantics. Prefer exact comparison with our oracle queries. This is an exploratory subset workload; do not claim official compliant TPC-H scores or coverage of all standard queries. The documented DuckDB generator has differences from official TPC-H generation; use a compliant generator only if a future benchmark explicitly targets that standard.

Example distribution: orders/customer in PostgreSQL; lineitem and selected supplier-related relations in MySQL; represent a bounded logical relation in MongoDB only where types and semantics are equivalent. Some TPC-H queries use unsupported operators; label these outside supported subset.

## 5. Logical schema and business semantics

Source-qualified table syntax uses three parts: `pg.commerce.orders`, `mysql.billing.payments`, `mongo.feedback.reviews`.

| Relation | Field | Canonical type |
|---|---|---|
| orders | order_id, customer_id, status | STRING |
| orders | purchase_time, delivered_time | TIMESTAMP with documented source interpretation, nullable delivered_time |
| orders | delivered_date, estimated_delivery_date | DATE derived from the original calendar date, nullable delivered_date |
| customers | customer_id, customer_unique_id, state | STRING |
| order_items | order_id, item_id, product_id | STRING, INT64, STRING |
| order_items | price, freight | DECIMAL |
| payments | order_id, payment_seq, payment_type | STRING, INT64, STRING |
| payments | amount | DECIMAL(18,2), currency metadata |
| reviews | record_id, review_id, order_id, rating | STRING, STRING, STRING, INT64 nullable |

Canonical semantics dictionary defines gross item revenue as `SUM(order_items.price)`, paid value as `SUM(payments.amount)`, and negative review as rating <= 2 unless user specifies otherwise. These are different business metrics. Do not conflate payments with item sales or deduplicate records merely because amounts match. Review aggregation is per review unless the query explicitly asks per order. For cases involving repeated customer IDs, use `customer_unique_id` to identify actual repeat customers in Olist.

### First demo question

“Which orders were delivered after their estimated date, have a positive recorded payment and received a low review rating?” This historical investigation returns payment-level and review-level evidence pairs. A distinct order count requires an explicitly supported deduplication or grouping operation. Start with the two-source query in the foundation and add reviews after the core feasibility gate.

```sql
SELECT o.order_id, p.payment_seq, r.record_id, p.amount, r.rating
FROM pg.commerce.orders AS o
JOIN mysql.billing.payments AS p ON o.order_id = p.order_id
JOIN mongo.feedback.reviews AS r ON o.order_id = r.order_id
WHERE o.status = 'delivered'
  AND o.delivered_date > o.estimated_delivery_date
  AND p.amount > 0 AND r.rating <= 2
ORDER BY o.order_id, p.payment_seq, r.record_id
LIMIT 100
```

For recurring business questions about order or customer totals, avoid many-to-many multiplication by aggregating each one-to-many input at the correct grain prior to joining. Derived tables and CTEs are a later SQL extension, so the initial agent should explain when a requested query needs an unsupported pre-aggregation. A stretch implementation supports the correct SQL shape rather than generating a plausible but incorrect sum.

### Query progression

| ID | Query | Purpose |
|---|---|---|
| Q01 | Filter delivered orders with projection and limit | Parse, filter, projection, source scan |
| Q02 | Orders joined with payments, known fixture output | Cross-source hash join and duplicate multiplicity |
| Q03 | Orders joined with reviews and payments, filters and deterministic sort | Three sources and pushdown |
| Q04 | Group payment totals by customer state, joining orders/customers/payments | Decimal aggregation and multi-join correctness |
| Q05 | Count reviews by rating | Mongo logical model, missing/null handling |
| Q06 | Sort order totals in descending order with ties | Sort, deterministic presentation, limits |
| Q07 | Join on nullable keys and compare known result | SQL null semantics |
| Q08 | Wrongly qualified field, ambiguous column and unsupported aggregate | Clear validation errors |
| Q09 | Large join/skew, high cardinality groups and memory limit | Resource controls |
| Q10 | Source connection timeout and client cancel | Recovery and terminal states |

## 6. Scope boundaries and quality targets

Initial query language is deliberately finite: read-only SELECT, inner equi-joins, column and literal projections, comparison predicates combined by AND, common aggregates, GROUP BY, ORDER BY and LIMIT. Direct SQL and natural language share one authorization and execution pipeline. Add left joins, OR/NOT, CTEs, derived tables, HAVING, broader functions or spill-to-disk only when supported semantics and acceptance cases are designed. Unsupported operations return structured errors.

Public demo defaults are starting configuration, subject to measurements under the 512 MB free hosting limit: query duration 15 seconds, queue 4, active queries 1, source concurrency 1, result rows 1,000, page size 50, per-query memory budget 16 MiB for accounted operator state, output/artifact byte cap and 15-minute retention. Values must be sized to observed hosting resources. A process/container hard memory limit backs application estimates. Local benchmark mode uses an explicitly reported different configuration and can evaluate the entire historical workload.

Quality goals: exact golden results on every supported acceptance case, no unbounded query execution or materialized results, reproducible seed and local setup, meaningful errors, no writes to demo sources, terminal state persisted, cancel observed, measured query and plan performance. Numerical improvement targets are hypotheses until actual baselines exist.

## 7. Public demo interface

Four screens: Query workbench (SQL/question, submit, result table), Source catalog (tables/fields, health and refresh), Explain/Run detail (tree, timings, row counts, error), Benchmark comparison (select example and compare baseline vs optimized). Include visible supported SQL features, dataset mode, query deadline, access restrictions and exact error messages. Demo has preloaded examples and synthetic source data so a reviewer can exercise it immediately.
