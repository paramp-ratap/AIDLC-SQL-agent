# Project scope, Trino and BigQuery — from the basics

## What data do we actually have?

The teaching example in [PROJECT-EXPLAINED.md](PROJECT-EXPLAINED.md) shows three records per system to make a join understandable by hand. The real historical benchmark uses a deliberately narrow projection of the public Olist marketplace data.

| Source | Historical logical relation | Rows | Exposed columns |
|---|---|---:|---|
| PostgreSQL | `pg.commerce.olist_orders` | 99,441 | order_id, status, delivered_date, estimated_delivery_date |
| MySQL | `mysql.billing.olist_payments` | 103,886 | order_id, payment_seq, amount |
| MongoDB | `mongo.feedback.olist_reviews` | 99,224 | order_id, record_id, review_id, rating |
| MySQL | `mysql.billing.olist_items` | 112,650 | order_id, item_seq, product_id, seller_id, shipping_limit_date, price, freight_value |

The original 302,551-row workload remains our regression benchmark. Unit 10 added 112,650 actual order-item rows, bringing the historical footprint to 415,201 rows across four relations and 18 columns. It also added a separate original synthetic IT operations domain with 600 assets, 800 service events, 600 sensor records and two maintenance windows. The runtime discovers 12 accessible relations and 57 columns on our seeded local instance, including the two earlier fixture and two synthetic benchmark tables. This is a chosen subset of the Olist archive and a second domain for independent verification. The source topology is constructed for our demo.

The large historical workload verified 4,162 evidence rows, representing 3,985 distinct orders, against an independent CSV calculation. A narrow table schema can still generate a meaningful multi-source workload, but row count and schema breadth are different dimensions of complexity.

## Is the engine hard-coded to one business question?

The SQL parser accepts an explicit read-only subset over the registered catalog, and the reusable executor can handle different projections, filters, inner equijoins, ordering and limits. For example:

```sql
SELECT order_id, status FROM pg.commerce.olist_orders
WHERE status='canceled' ORDER BY order_id LIMIT 15
```

```sql
SELECT p.order_id, p.amount, r.rating
FROM mysql.billing.olist_payments p
JOIN mongo.feedback.olist_reviews r ON p.order_id=r.order_id
WHERE p.amount>100 AND r.rating<=2
ORDER BY p.order_id LIMIT 20
```

These are different questions and source combinations. The planner resolves each statement at runtime, and the existing relational operators execute it. Our AI agent uses the discovered runtime catalog and can propose alternatives from natural language. The direct SQL path can bind configured, readable tables from both domains.

The runtime catalog is now built at startup from operator-configured JDBC sources and validator-backed MongoDB collections. New authorized schemas, aliases and tables using supported types can be discovered without Java changes, as the new-table restart experiment demonstrates. The SQL subset retains a maximum of three distinct tables, typed columns, `SELECT`, `INNER JOIN` with equality, `AND` comparisons, ordering and limits. The ordinary execution path is bounded by 1,000 source rows per scan and intermediate-size limits; the optional specialized historical strategy uses compatible hexadecimal order identifiers. Unit 11 supports `COUNT`, `SUM`, `AVG`, `MIN`, `MAX`, `GROUP BY` and comparison-based `HAVING` with bounded coordinator state. `DISTINCT`, outer joins, subqueries, wildcard, arbitrary expressions, and a general large-data partition strategy remain outside current scope. User-submitted arbitrary connection URLs are not exposed. See [Unit 10](docs/units/10-dynamic-catalog-and-schema-discovery.md).

## What is Trino?

Trino is an open-source SQL query engine designed to execute analytics across multiple storage systems. Imagine a business with orders in PostgreSQL, payments in MySQL, clickstream events in an object store, and customer documents in MongoDB. Trino supplies connectors for many source systems. An operator configures catalogs, and users query supported tables through a common SQL interface. Its coordinator plans queries and schedules stages across separate workers. Workers scan data, exchange partitions and execute joins and aggregations; the coordinator returns results to the client. Trino can expose data where it already lives and supports substantially broader SQL, source integrations and distributed execution than our current engine. [Trino overview](https://trino.io/docs/current/overview.html), [Trino architecture and concepts](https://trino.io/docs/current/overview/concepts.html), [connectors](https://trino.io/docs/current/develop/connectors.html).

## What is BigQuery?

BigQuery is Google's managed analytical data warehouse and query service. A company can load large datasets into BigQuery storage and run SQL reports while Google operates the underlying distributed compute. It can also query external data sources. For example, an analytics team may keep historical sales in BigQuery but join them with current records obtained from a connected PostgreSQL service using `EXTERNAL_QUERY`. That returns external results as a temporary relation for the BigQuery query. BigQuery supports ingestion, managed storage, distributed analytics, external tables, permissions and many other services. Its federation feature shares the conceptual goal of querying independently stored data. [BigQuery overview](https://docs.cloud.google.com/bigquery/docs/introduction), [federated queries](https://docs.cloud.google.com/bigquery/docs/federated-queries-intro), [external sources](https://docs.cloud.google.com/bigquery/docs/external-data-sources).

## How do the three compare?

| Area | Our project | Trino | BigQuery |
|---|---|---|---|
| Main purpose | Cross-source engineering portfolio engine, with AI proposals | SQL analytics across configured storage systems | Managed analytics warehouse and query service |
| Storage | Source DBs retain their records; PostgreSQL persists query metadata/results | Connectors access configured systems | Native analytical storage and external sources |
| Execution | One Java coordinator with bounded concurrent threads | Coordinator and multiple worker servers | Google-managed distributed compute |
| Source discovery | Startup discovery of configured JDBC and validator-backed MongoDB schemas | Configured catalogs with connector metadata | Configured datasets, tables and connections |
| SQL capabilities | Explicit read-only subset | Broad ANSI SQL-based language | Broad GoogleSQL language |
| AI | Optional local natural-language proposal and validator loop | Engine primarily exposes SQL and clients | Managed analytics service with additional features |
| Evidence | Olist and independent IT operations correctness, dynamic catalog, resource limits, lifecycle and AI evaluations | Mature production platform | Mature production service |

Our implementation learns the same fundamental mechanisms — catalog resolution, source-specific scans, predicate/projection pushdown, physical joins, resource management and result handling. We built the execution logic ourselves rather than delegating it to Trino or a warehouse. There is no claim of comparable scale, production maturity or commercial differentiation. The result is an original focused portfolio implementation whose tradeoffs are visible and measurable.

## Where this should go next

Unit 10 implemented the dynamic connector catalog, schema discovery, wider Olist relation and an unrelated business domain with measured reference results. Unit 11 implemented bounded SQL aggregation with exact reference results across both domains. The [aggregation lesson](docs/units/11-sql-aggregation-and-grouping.md) explains the SQL semantics, Java state and benchmark. General key/range partitioning and additional SQL operators can be considered according to actual workloads. Unit 12 implemented the interactive [React workbench](docs/units/12-react-query-workbench.md), verified through the real local backend, including the unrelated operations domain. Free public deployment remains the next release milestone.

Return to the [reading guide](LEARNING-GUIDE.md) when ready to proceed.
