# Unit 10 — Dynamic database catalog and schema discovery

> Current implementation: [Unit 11](11-sql-aggregation-and-grouping.md) adds bounded GROUP BY, COUNT, SUM, AVG, MIN, MAX and HAVING. The historical milestone and benchmark below record the SQL subset at the time of that unit.

## 1. Why this unit matters

Our earlier execution engine supported reusable SQL operations, but the seven Java enum constants defined the allowed tables and columns. Its local connection routing selected databases by backend type. MongoDB scanning was tied to a reviews collection. That made the runtime inappropriate for exploring a different business schema without Java changes.

We keep the existing validated SQL subset, typed rows, scan optimization, joins, queue, authentication and result persistence. The new boundary is an immutable catalog built from operator-configured connections at application startup. The same executable can now connect to independently configured PostgreSQL, MySQL and MongoDB sources, discover compatible tables and columns, and bind and execute SQL against the discovered snapshot. Source registration is controlled by an operator-provided configuration file; schema changes become visible after a restart. This is deliberately similar to configuring catalogs in a smaller distributed SQL engine. It does not require dynamic public connection registration or distributed worker coordination.

Our general execution path supports up to three tables and bounded source/intermediate rows. Large hex-order-ID datasets have the existing explicit partitioned strategy. General-purpose large-table partitioning and aggregation are separate next engine capabilities; no claim is made that every analytical query or data type is supported.

## 2. How catalog, schema and table names work

```mermaid
flowchart TD
  A[Operator config and environment secrets] --> B[ConfiguredSources at startup]
  B --> P[JDBC PostgreSQL metadata]
  B --> M[JDBC MySQL metadata]
  B --> N[MongoDB collection validators]
  P --> C[Immutable SourceCatalog]
  M --> C
  N --> C
  C --> V[SQL binder and agent catalog]
  C --> H[Authenticated catalog HTTP endpoint]
  V --> E[Existing query execution and result store]
```

A logical SQL name `ops_pg.operations.assets` contains **source alias**, **schema** and **table**. The source alias selects the configured connection, independent of backend type. For PostgreSQL the schema is a namespace within a database; MySQL's schema corresponds to a database; MongoDB's logical schema corresponds to a database containing collections. The logical name is the user-facing name and physical schema/table/field names are separately validated. The connection URL, credentials and internal database options stay in operator configuration and are absent from HTTP catalog responses.

`SourceTable` is now an immutable relation description. Its static small fixtures are retained only for older standalone demonstrations and deterministic tests, and the Spring application injects the discovered `SourceCatalog`. `SourceCatalog` builds a unique lookup by fully qualified name and a stable list of exposed relations. Every component (SQL planner, API, agent and connector routing) uses the same startup snapshot. This avoids a race in which a queued query is rebound against changing schema metadata during the process lifetime. Restart opens a new snapshot, and Unit 07 marks unfinished work interrupted. Existing completed results survive because their stored JSON columns/data remain independent of the live catalog.

## 3. Source configuration and discovery

The bundled `backend/src/main/resources/catalog.json` defines the local demo sources. An operator can provide another JSON file through `FQE_CATALOG_FILE` without recompiling the JAR. A JDBC source specifies alias, backend, JDBC URL, username, environment secret name, allowed schemas and optional hex-order partitioned table list. A MongoDB source specifies alias, server/port, authentication database, username, environment secret name, database, explicitly allowed collections, field aliases and optional partitioned table list. The two supported JDBC URL prefixes are checked against the configured backend. Duplicate aliases fail startup. Credentials are resolved from environment variables, not supplied in SQL or from HTTP users.

JDBC exposes schema metadata with `Connection.getMetaData()` and `DatabaseMetaData.getTables`, `getColumns` and `getPrimaryKeys`. We enumerate only base tables in explicitly allowed schemas, retain actual ordinal column order, map supported JDBC types and use primary-key order where discoverable. PostgreSQL's driver may report metadata for relations the account cannot actually read. The discovery step therefore uses an explicit zero-row SELECT over the selected fields, and skips permission-denied tables. Unexpected database errors fail discovery rather than publishing an incomplete successful snapshot. Identifiers are restricted to simple lower-case names and separately quoted for their source dialect. Numeric/date predicates remain parameter-bound and SQL inputs never become raw source identifiers. See [Java 21 DatabaseMetaData](https://docs.oracle.com/en/java/javase/21/docs/api/java.sql/java/sql/DatabaseMetaData.html).

MongoDB is flexible: different documents may have different fields or data types. Reading a few example documents and guessing their type would fail for empty collections or later heterogeneous documents. We discover the fields from the configured collection's enforced `$jsonSchema` validator instead. The reader role needs `listCollections` metadata access on the configured database and `find` on allowed collections. We require strict/error validation, read supported scalar BSON types (including int/long variants canonicalized to Java Long), recognize nullability, and skip unsupported shape types. An explicitly selected collection without a compatible schema fails startup. Physical `_id` can be mapped to a logical field such as the existing `record_id`. The reader selects the configured database and collection rather than hard-coding the source to reviews. The original static fixture constructors remain for earlier lessons. See [MongoDB schema validation](https://www.mongodb.com/docs/manual/core/schema-validation/) and [listCollections](https://www.mongodb.com/docs/manual/reference/command/listcollections/).

Supported discovered types are deliberately narrow: JDBC text, signed integral, exact decimal, date and Boolean; MongoDB string, int/long, decimal and Boolean. Optional or nullable scalar fields map to SQL null. Unsupported types are omitted from the catalog and cannot be queried; mixed BSON scalar types with incompatible representations are omitted. PostgreSQL's Boolean may be reported with the generic JDBC BIT type; detection of its native `bool` name is important. We retain decimal precision using `BigDecimal`, and Long/decimal wire values as JSON strings as before. Text and boolean filters can be evaluated locally when source semantics differ. Coordinator text equality and ordering follow Java String comparison; source-specific text collations are outside the supported generalized semantics. Source schema checks and credentials are under operator control, and live schema changes during a running server require restart.

## 4. Large data and the second domain

The existing execution engine scans up to 1,000 rows per ordinary input and bounds join intermediates, memory and the durable result. This makes it suitable for selective ad-hoc investigations on discovered tables. It rejects an unbounded oversized scan rather than silently returning partial data. For large Olist key ranges, the operator explicitly enables the existing 128 range specialization on compatible `order_id` tables. The new discovery checks the key field type and JDBC's actual hexadecimal key domain, and MongoDB's enforced validator pattern. Operators must maintain the corresponding binary ordering/domain guarantees. A partitioned query can only join other such inputs on order_id; arbitrary joins take the ordinary bounded path only when all participating inputs are ordinary. A general partition key/range strategy will require its own correctness work.

We expanded the real pinned Olist archive with `olist_order_items_dataset.csv`. It is loaded into MySQL as `billing.olist_items`. There are 112,650 item rows and seven fields: order_id, item_seq, product_id, seller_id, shipping_limit_date (date), price and freight_value. The CSV loader verifies the pinned archive hash, identifier shapes, exact money decimals, parent order references and unique keys; it uses idempotent inserts/upserts. The largest 128-range item bucket contains 963 rows, meeting the existing 1000-row cap. The historical footprint increases from 302,551 to 415,201 rows (four relations and 18 exposed columns). The extra Olist item query asks about delivered late orders with high-value items and freight above a threshold; it has an independent CSV oracle of 2,786 exact rows.

To test a genuinely unrelated domain, `infra/load_catalog_data.py` also constructs 600 synthetic IT assets in PostgreSQL, 800 service events in MySQL and 600 telemetry signals in MongoDB, plus two maintenance-window rows in PostgreSQL. Each main table has seven fields. They use numeric asset identifiers, different source aliases, independent records, date/decimal/boolean types, and an unrelated business vocabulary. The three-source investigation returns asset ID and region, event ID, cost, temperature and active state for critical assets with long events and high temperatures. Its independent Python oracle uses loops over the generated records, not the Java SQL engine. The expected result is 139 rows.

The dataset is deterministic synthetic information created for this project. The Olist data stays in ignored local storage under its noncommercial evaluation constraints. The unrelated domain can be used as an original synthetic public demo dataset later. An ungranted `operations.internal_notes` table deliberately tests metadata permissions without exposing its contents.

## 5. Java design and correctness tradeoffs

- A Java enum represents an exhaustive fixed set at compile time. A value object with data fields represents a discovered table at runtime. We keep immutable metadata and object identity within one catalog snapshot, preserving the earlier bound column indexes in execution.
- Source aliases route scans to configured connections even when aliases share the same backend technology. The existing one-lane-per-backend concurrency bound is retained, which protects all PostgreSQL or MySQL connections collectively and avoids multiplying concurrency when adding aliases.
- `JdbcCatalogDiscovery` uses an explicit native-to-Java type mapping. The JDBC reader uses typed `getLong`, `getBoolean`, `getBigDecimal`, `getString` and LocalDate conversion; for numeric/boolean primitives it checks `wasNull`, because SQL NULL would otherwise look like 0 or false. `MongoCatalogDiscovery` selects compatible enforced field schemas and maps physical field names. The physical SQL renderer quotes validated identifiers and applies source-specific order columns rather than assuming `order_id` exists on every table.
- A stable primary-key order is useful when available, but SQL only guarantees the user-requested ordering when an explicit ORDER BY is provided. In the ordinary engine the final order is computed centrally using typed comparisons.
- The agent now receives the configured catalog and generic SQL grammar, with optional Olist examples only if those historical tables exist. It validates statements against that same catalog. It rejects partition-incompatible joins, and the validated SQL can go through the same authenticated durable API. A context-size bound rejects an excessively wide catalog for the small local model; direct SQL remains independently usable. The agent should not invent business relationships; the engine cannot establish that a valid join reflects a user's intent.

## 6. Actual verification and benchmarks

### First recorded complete catalog workload, 20 December 2026

The Java database-integration build passed 57 unit tests and 13 real database integration tests. New cases covered typed runtime binding and execution over arbitrary fixture-independent names, boolean comparisons, rejection of invalid identifiers and duplicate logical names, and JDBC/BSON native-type mapping. The HTTP catalog returned 12 authorized discovered relations with 57 exposed columns across six configured logical aliases. The ungranted `operations.internal_notes` table was excluded, an invented column was rejected, and boolean maintenance-window values returned exactly `["1",true]` and `["2",false]`. The catalog discovery took 1511 ms within 6068.977 ms of application startup. The three independent server instances still use the existing Docker installation; the six logical connections are aliases/groups, not six server processes.

The benchmark uses the same packaged authenticated API, 192 MiB JVM heap cap, one warmup pair followed by three measured alternating baseline and optimized executions. Each generated result is reconstructed from persisted pages and compared to its independently computed oracle. Completion timing includes HTTP admission, execution, metadata publication and terminal-state polling. Source-row and source-cell counts are physical values returned from the scan plans.

| Workload | Metric | Baseline | Optimized | Change |
|---|---|---:|---:|---:|
| Olist late order items | Source rows | 212,091 | 44,533 | -79.00% |
| Olist late order items | Source cells | 1,186,314 | 216,130 | -81.78% |
| Olist late order items | Median HTTP completion | 2176.965 ms | 1837.936 ms | -15.57% |
| IT operations | Source rows | 2,000 | 1,303 | -34.85% |
| IT operations | Source cells | 14,000 | 4,501 | -67.85% |
| IT operations | Median HTTP completion | 134.002 ms | 104.091 ms | -22.32% |

Both Olist modes returned all 2,786 exact rows. Both operations modes returned all 139 exact rows. Olist used the verified order-ID range path, and operations used the ordinary bounded general execution path. Actual Olist completion samples were baseline 2260.569, 2176.965, 2151.793 and optimized 1928.500, 1785.304, 1837.936 ms. Engine median was 1997 ms baseline and 1690 ms optimized. The operations completion samples were baseline 128.933, 175.608, 134.002 and optimized 110.657, 100.884, 104.091 ms. Engine median was 38 ms baseline and 29 ms optimized. The sample sizes are small and machine-dependent.

### Dynamic registration and discovery experiment

The harness created a new authorized temporary table with columns `probe_id` and `device_ref` after the original server had started. The original snapshot rejected the table as unknown. It stopped the server, supplied a JSON configuration containing just one existing JDBC connection with a different logical alias `scratch_catalog`, then started the same executable. The restarted process discovered the new table and two existing authorized operations relations (three tables total) in 369 ms. It excluded the ungranted table and all unrelated Olist aliases. A query joined the new table's `device_ref` with the assets table's `asset_id`; it returned exactly `[["1","asset-0002"]]` in 492.934 ms observed completion and 55 ms engine time, without compilation. The harness stopped its process, removed its temporary configuration and dropped only its test-owned temporary table.

### Actual challenges

The original enum had a fixed table identity, JDBC source SQL assumed `order_id` and `payment_seq`, and MongoDB field mapping assumed a reviews-specific `_id` alias. Replacing those assumptions with runtime metadata allowed the new domain to use numeric IDs and its native field names. Discovery initially produced only three fields for the four-column maintenance table; its fourth column was PostgreSQL `bool`, reported through JDBC BIT. We added an explicit native-type mapping and Boolean comparison/literal support, then tested true/false data through the HTTP API. We also found that PostgreSQL metadata visibility does not necessarily imply SELECT permission, hence the zero-row probe and ungranted-table test. For MongoDB, collection validators already existed for reviews; we granted metadata listing privileges separately from find access and created the operation collection under its own authorized role.

### Full reproduction and previous-query regression

The first complete documented run passed both new-domain workloads and security checks but uncovered a historical execution regression: the old partition join assumed `order_id` was column zero in each table. Actual MongoDB validator discovery lists `_id` before `order_id`. The old static fixture happened to place order_id first, so the legacy Java tests did not expose the bug. The runtime returned a failed historical job instead of a partial result. We corrected the partitioned executor to locate the join key by discovered metadata and retain that position across the cardinality-ordered join stages, adding a regression case with non-first-position keys in both inputs.

The final `infra/verify-api.ps1` then completed end-to-end. It passed **58 unit tests and 13 database integration tests**, all source loads and schema checks, the custom registration test, the security verification, the original historical Olist HTTP workloads and restart recovery. The final discovered 12 tables/57 columns took 1465 ms during 6000.870 ms API startup. A custom JDBC-only snapshot discovered 3 relations in 340 ms and returned the expected differently named join key result.

| Workload | Baseline median completion (ms) | Optimized median completion (ms) | Exact rows both |
|---|---:|---:|---:|
| Expanded Olist items, final repeat | 2105.172 | 1738.714 | 2,786 |
| IT operations, final repeat | 76.838 | 107.332 | 139 |
| Original three-source Olist regression | 2703.954 | 2103.406 | 4,162 |

The final Olist item samples were baseline 2197.907, 2088.364, 2105.172 and optimized 1915.104, 1719.115, 1738.714 ms. Operations samples were baseline 78.509, 76.838, 76.353 and optimized 107.332, 88.101, 118.046 ms. The source counts and cell reductions were identical to the first run. The small operations workload had an optimized HTTP median higher than baseline on this final repeat, despite reduced source traffic and engine median (32 ms baseline vs 21 ms optimized). HTTP polling, scheduling and small sample sizes can dominate shorter queries, so a consistent latency improvement is unsupported for this domain. Olist item completion was lower in each recorded run.

The original three-source regression returned the same 4,162-row result and payload checksum `07b4c23afe33a6cd01de84c0d49c1787dacdfa847c7bf8de80c0645ede372e67`. Owner isolation, HTTP 401/404, payload limits, scoped replay, overload rejection, deadlines, cancellation and abrupt restart all passed. In particular two running and one queued jobs became INTERRUPTED, and the 4,162-row result survived. The exact workflow exited successfully.

### Real local AI smoke comparison over the discovered operations domain

The configured Qwen3 4B model received the new runtime catalog via the authenticated planning endpoint. Two questions were evaluated after the final build using `infra/verify_catalog_agent.py` (actual local CPU inference, model response and results retained locally in ignored `agent-smoke.json`).

| Question | Plan duration | Execution and complete retrieval | Outcome |
|---|---:|---:|---|
| Maintenance window ID and approval status | 70794.853 ms | 296.664 ms | Exact two rows and two requested columns; READY after reconsideration |
| Three-source IT operations evidence | 19888.230 ms | 292.063 ms | Valid SQL and 139 rows, incorrect projection: omitted `asset_id`; READY after reconsideration |

The agent used the discovered operations table names and respected the boolean type and equality join keys. The second proposal omitted a user-requested column although its SQL was syntactically valid, so the exact-result test recorded **1/2 correct AI answers**, distinct from the direct-SQL engine's exact results on both cases. This reinforces why the model remains a proposal assistant with review before execution. A structural SQL validator cannot independently infer every semantic requirement in natural language. Improving general natural-language intent accuracy without domain-specific hacks is a separate evaluation problem; this milestone focuses on dynamic catalogs and correctly executing submitted supported SQL. The first inference included a cold model load and clarification reconsideration, so these two times are smoke observations rather than statistically representative performance.

## 7. Interview questions

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-10-questions).
