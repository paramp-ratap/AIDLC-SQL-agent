# Unit 06 — MongoDB and three-source federated SQL

> Current application: Unit 10 replaces the fixed application catalog with startup discovery of configured JDBC and validator-backed MongoDB schemas. This lesson records its original milestone; see [Unit 10](10-dynamic-catalog-and-schema-discovery.md) for the current runtime architecture and unrelated operations-domain evidence.

## 1. What real problem are we solving?

Orders, payments and customer feedback are managed in separate systems. An analyst investigating customer experience wants the payment evidence for orders delivered after their estimated date and associated with low customer ratings. They need information from PostgreSQL, MySQL and MongoDB. Our Java query coordinator generalizes this three-system investigation through a single supported SQL statement. It keeps the sources independent, retrieves eligible data, joins matching order identifiers and returns complete evidence rows.

In Unit 05 our historical query joined 99,441 orders with 103,886 payments. This unit loads all 99,224 historical review records into a third independent database and supports three distinct inputs joined by two connected inner equality edges through the existing query service. Our total historical input population is now **302,551 records**. Only the fields required by the current query catalog are loaded. The original source archive remains local for future evaluation.

## 2. MongoDB from first principles

PostgreSQL and MySQL organize data into relational tables with rows, columns, constraints and SQL queries. MongoDB organizes data into databases, collections and BSON documents. A collection resembles a logical group of records, and a document is a structured set of fields and values. BSON is a typed binary representation of document data, supporting types such as strings, integers, arrays and embedded documents. JSON is a useful human-readable representation of those fields.

MongoDB gives every document a unique `_id` field. Documents in a collection may normally have flexible field shapes; our SQL coordinator requires consistent relational-like fields, so we explicitly define validation rules for the historical collection. This constrains the source schema sufficiently for deterministic column binding, type conversion and predicate pushdown.

The registered SQL name is `mongo.feedback.olist_reviews`. `mongo` identifies the source, `feedback` identifies the MongoDB database, and `olist_reviews` identifies the collection. The SQL catalog represents the collection as a typed relation. Our connector maps its fields to the same canonical Java `Row` used for JDBC values. The MongoDB Java synchronous driver exposes collection queries, BSON filters and cursors through its official API. [MongoDB Java driver guide](https://www.mongodb.com/docs/drivers/java/sync/current/get-started/)

## 3. Actual Olist review schema and duplicates

The loader reads the review CSV from the same verified Olist version 2 archive used in Unit 05. It scans the original CSV in order and assigns its one-based data record ordinal as MongoDB `_id`. The SQL catalog exposes this field as `record_id`.

| MongoDB stored field | Original source | SQL field | Canonical Java type |
|---|---|---|---|
| `order_id` | CSV order identifier | `order_id` | `String` |
| `_id` | Stable CSV record ordinal | `record_id` | `Long` |
| `review_id` | Original CSV review identifier | `review_id` | `String` |
| `rating` | CSV `review_score` | `rating` | `Long` |

The collection validator requires all fields, validates both identifier formats as 32 lowercase hexadecimal strings, requires a positive integer `_id`, and restricts rating to integers from 1 to 5. The loader verifies that every review links to a known order. The original `review_id` is retained for audit but is **not unique** in the input. The loader measured 789 distinct review identifiers that repeat and 814 surplus occurrences beyond the first occurrence of each identifier. Using `review_id` as the unique MongoDB document ID would overwrite or reject legitimate review records. The record ordinal avoids that data loss on this pinned, immutable archive.

| Rating | Review count |
|---:|---:|
| 1 | 11,424 |
| 2 | 3,151 |
| 3 | 8,179 |
| 4 | 19,142 |
| 5 | 57,328 |

The table sums to 99,224. The low-rating group (1 or 2) contains 14,575 records. The loader deliberately omits titles, review comments, dates and other fields outside this query catalog. It does not send review text to a model or external service. Generated JSON Lines and database import files remain ignored locally.

## 4. Set up a real, isolated MongoDB source

We pulled the Docker official MongoDB 8.0 image and pinned its verified repository digest in `infra/compose.yaml`. The running server reported version 8.0.40. Its optional Compose profile is `mongo`. The container exposes the database only on loopback `127.0.0.1:17017` and keeps its data in the dedicated `reviews-data` Docker volume. The already running PostgreSQL and MySQL database services and data volumes are retained.

`infra/mongo/init/01-reviews.js` creates the validated `feedback.olist_reviews` collection and a compound index on `{ order_id: 1, _id: 1 }` with simple binary collation. The first field supports the existing half-open order-ID range scans, and the second field supports deterministic ordering within each order. The script creates a custom `fqe_reviews_reader` MongoDB role with the single `find` action restricted to this collection. The Java connection uses that role's `fqe_reader` user. The loader uses a separate local admin credential. The original four local database passwords remain preserved and two generated MongoDB passwords were added to the existing Git-ignored environment file. The tracked `.env.example` records placeholder names only. [Official MongoDB Docker image](https://hub.docker.com/_/mongo/)

The preparation script writes `reviews.jsonl` containing a generated JSON object for each review. `mongoimport` reads JSON Lines through the local container, using `_id`-based upserts so re-running the same archive does not append duplicates. PostgreSQL/MySQL have their own transaction-based load procedures; MongoDB document upserts are independent writes. Each source is independently owned, and we do not attempt an atomic cross-source import transaction. Always verify the expected cardinals and fingerprints before accepting benchmark results.

The actual MongoDB reader counted 99,224 documents after loading. We checked its privileges through `connectionStatus`, observed only collection-scoped `find`, and deliberately attempted an update using an impossible `_id` (-1). MongoDB rejected the update with authorization error code 13. This verifies that the live query user cannot update the historical collection.

## 5. The three-source business query and independent oracle

```sql
SELECT o.order_id, p.payment_seq, r.record_id, p.amount, r.rating
FROM pg.commerce.olist_orders o
JOIN mysql.billing.olist_payments p ON o.order_id = p.order_id
JOIN mongo.feedback.olist_reviews r ON o.order_id = r.order_id
WHERE o.status = 'delivered'
  AND o.delivered_date > o.estimated_delivery_date
  AND p.amount > 0
  AND r.rating <= 2
ORDER BY o.order_id, p.payment_seq, r.record_id
```

The query retrieves payment/review evidence combinations for matching order IDs. Positive recorded payments indicate payment rows, not necessarily that an order was fully settled. If an eligible order has two positive payments and two low reviews, the inner joins produce four evidence rows for that order. SQL's bag semantics preserve those combinations. Counting evidence rows gives a different measure from counting distinct orders.

`load_olist.py` independently reads orders, payments and review rows, matches the required order IDs, multiplies payment/review evidence combinations and applies the business conditions in Python. It sorts the matches by order ID, payment sequence and review record ID and hashes each canonical line:

```text
order_id|payment_seq|record_id|amount_with_two_decimal_places|rating\n
```

This test is independent of the Java parser, connector, join algorithm and physical source execution. The generated oracle records the relevant cardinalities and the full ordered SHA-256 digest. The benchmark also compares the two Java strategies' actual complete ordered values.

| Oracle measurement | Actual archive count |
|---|---:|
| Orders | 99,441 |
| Payment records | 103,886 |
| Review records | 99,224 |
| Late orders before status recheck | 6,535 |
| Positive payment records | 103,877 |
| Low review records | 14,575 |
| Final baseline three-way join before coordinator filters | 103,677 |
| Final optimized three-way join before coordinator filters | 4,162 |
| Business evidence rows | **4,162** |
| Distinct order IDs in the evidence | **3,985** |

The independent ordered evidence result hashes to `fb2a5c10ecc33d7a3fe9a134c6942b4bbd3b16b3247caa99301a3358299568ed`. The independent ordered global top-ten query hashes to `59d848c53cf8aba670aa8cbab84ca930c3b602c1d014b991194dab8685add766` when ordered by highest payment amount and then the original ID/sequence/record tie keys. Preserving the original review record ordinal ensures even reviews sharing the same original review ID are represented separately.

## 6. Connecting SQL to BSON using the Java driver

The connector uses the pinned official `mongodb-driver-sync` version 5.13.0. The existing JDBC connectors run prepared SQL against their databases. MongoDB is accessed through a `MongoClient`, a database handle and a `MongoCollection<Document>`. These are typed Java APIs for issuing MongoDB queries, not a generated JavaScript query string. `MongoFixtureSources` owns one Mongo client with a pool configured for one application connection per server and delegates relational scans to the existing JDBC reader. The query service uses a separate source worker for MongoDB, so at most one ordinary MongoDB scan can run at a time within the local service. The driver may also have its own monitoring connections. [Java driver connection pool documentation](https://www.mongodb.com/docs/drivers/java/sync/current/connection/specify-connection-options/connection-pools/)

`SourceTable.Backend` identifies `POSTGRES`, `MYSQL` or `MONGODB`. The `ScanPlanner` uses this classification when checking whether a predicate can safely be pushed into a source. For MongoDB, the currently verified subset is a registered integer field compared to a non-null integer literal using `=`, `>`, `>=`, `<` or `<=`. Reversed comparisons are translated explicitly (for example, `2 >= rating` becomes `rating <= 2`). Text comparisons, NULL comparisons, column-to-column comparisons and `<>` remain coordinator-side. MongoDB has type bracketing, document fields can be missing in flexible schemas, and `$ne` may select documents without a field. Our required scalar field validator and conservative pushdown rules make the supported comparisons compatible with the coordinator's SQL semantics. All original predicates are still rechecked in Java. [MongoDB query filter builders](https://www.mongodb.com/docs/drivers/java/sync/current/builders/filters/)

The connector resolves logical `record_id` to the physical `_id` field and converts a projected BSON `int` or `long` to Java `Long`. String fields must be BSON strings. Missing or incompatible required fields cause the scan to fail; the adapter does not silently invent a value. MongoDB may represent small numeric ordinals and ratings as BSON Int32, though the Java SQL engine uses Long consistently.

For the first optimized range, the connector builds a filter and projection equivalent to this MongoDB query:

```javascript
db.olist_reviews.find(
  { order_id: { $gte: "00", $lt: "02" }, rating: { $lte: 2 } },
  { _id: 1, order_id: 1, rating: 1 }
).sort({ order_id: 1, _id: 1 })
```

The actual adapter uses typed `Filters`, `Projections` and `Sorts` builder methods rather than executing the illustrative JavaScript. The full scan projects all four registered logical fields. The optimized query projects just the identifier, record ordinal and score because it does not consume the original review ID. For a query that does not need `record_id`, the adapter explicitly excludes `_id` because MongoDB normally includes `_id` in an inclusive projection. [MongoDB Java projection builders](https://www.mongodb.com/docs/drivers/java/sync/current/builders/projections/)

`find()` returns a driver `MongoCursor`. Instead of loading all records with `into()`, the adapter retrieves batches of at most 128 requested documents, checks the query control signal, maps a bounded list of rows and uses try-with-resources to close the cursor on success, failure or cancellation. It applies a 1,001-result source limit to detect an extra row beyond the 1,000-row cap, and the same 2 MiB materialized row budget as JDBC. Local connection selection, socket/connect and pool-wait timeouts are configured at five seconds; the server operation is given `maxTime` bounded by the remaining query deadline. The query worker checks its cancellation signal before opening the cursor, during iteration and afterward. This is cooperative cancellation plus driver timeouts and cursor cleanup. The adapter does not issue JDBC `Statement.cancel` to MongoDB and does not claim a measured server-side MongoDB cancellation latency. [MongoDB Java cursor lifecycle](https://www.mongodb.com/docs/drivers/java/sync/current/crud/query-documents/cursor/)

The real MongoDB integration suite verified that the BSON range and `rating<=2` projection emitted the same values as manually filtering the unoptimized MongoDB range in Java. A reversed `2>=rating` condition returned the same records. A deliberately unbounded review scan failed on the row cap, and a new bounded scan succeeded afterward. The tests also submit a complete three-source historical SQL statement through `QueryService` against the three real databases.

### Actual storage-engine plan

We executed `explain("executionStats")` with the restricted MongoDB reader on the first real optimized review range `[00,02)` and inspected the actual plan:

| Observed stage or metric | Value |
|---|---|
| `IXSCAN` | `order_id_1__id_1` compound index |
| `FETCH` | Applies `rating <= 2` |
| `PROJECTION_SIMPLE` | Returns `_id`, `order_id`, `rating` |
| Index keys examined | 766 |
| Documents examined | 766 |
| Documents returned | 125 |
| Execution time | 7 ms |

The index provides the key-range access and source ordering. MongoDB examines all 766 documents in that interval, but sends only the 125 matching documents to the Java cursor. This illustrates an important distinction between storage-engine examined rows and connector-emitted rows. The measured `executionTimeMillis` is local database execution for one range, separate from full query and network timing.

## 7. From one join to a connected join graph

The earlier `QueryPlan` represented a single two-table equality join. We now store an ordered list of up to two `Join` edges for up to three distinct tables. The parser still uses Apache Calcite's abstract syntax tree. The binder recursively walks the left-hand JOIN tree, resolves each new right-hand table and binds the ON expression against the visible inputs. An ON equality must connect the newly introduced relation to a previously visible relation of the same column type. A join referring only to already-introduced tables, a repeated table/alias, a fourth table, an outer join or a non-equality ON condition is rejected. This creates a connected left-deep logical join chain rather than an accidental Cartesian product.

The original table ordering determines the bound `rowOffset` for every field. For the business query the offsets are:

| Logical input | Number of columns | Logical row positions |
|---|---:|---|
| Orders (`o`) | 4 | 0–3 |
| Payments (`p`) | 3 | 4–6 |
| Reviews (`r`) | 4 | 7–10 |

`r.record_id` is at combined index 8 and `r.rating` at 10. The scan planner now collects fields required by every join edge as well as SELECT, WHERE and ORDER BY. This ensures a narrow projected source still returns its unselected join key. The generic non-historical executor can consume a connected chain in written SQL order. Historical execution adds physical range and join-order planning below.

## 8. Three-source concurrent range execution

We reuse the 128 disjoint hexadecimal order-ID ranges from Unit 05. Review IDs are unrelated to order IDs, but each review document has the validated `order_id` field, so the same range predicates can apply to all three relations. The archive inspection measured a maximum of 845 review records per range and a maximum of 902 final three-way baseline joined records per range. These are inside the pre-existing 1,000-row caps. A payment/review pair cannot match across boundaries when all three join edges equate the common order ID. Historical execution rejects mixed historical/fixture joins and history joins using a different key because the range-local correctness proof would not apply.

```mermaid
flowchart TD
  Q[Three-table submitted SQL] --> B[Bind and validate connected join edges]
  B --> P[128 order-ID ranges and source pushdown]
  P --> PG[PostgreSQL lane]
  P --> MY[MySQL lane]
  P --> MO[MongoDB lane]
  PG --> X[Observed cardinalities for the current range]
  MY --> X
  MO --> X
  X --> J[Join two smallest inputs by order_id]
  J --> K[Join remaining input]
  K --> L[Restore logical row layout and recheck filters]
  L --> R[Bounded global result and top-K]
```

`ConcurrentSourceExecutor` now owns a third independent one-worker source lane. A deterministic latch-based unit test proves that all three source calls can start together and complete in original logical input order even when their arrival order differs. The local service still admits two active queries and four queued queries by default. Each ordinary source lane permits one scan at a time. Its pending queue capacity is now three tasks per active query, so the default configuration can queue six pending scan tasks per source instead of four. The one-worker per-database limit is unchanged. The historical benchmark configures one active query and four waiting slots. No paid services or cloud credentials are required for these local tests.

## 9. Cardinality-based connected join planning

Three tables create a choice about which two should join first. For inner equality joins across the same non-null order ID, the connected graph guarantees that all participating IDs are equal. Equality is transitive, and multiplying matching rows is independent of the physical association. This permits us to reorder the inner joins without changing the valid result combinations. This equivalence does not automatically hold for outer joins or unrelated join keys. Those shapes are outside our supported range execution.

Our historical executor retrieves each bounded set of source rows, then knows their actual cardinalities after source filters. For a three-relation range it sorts the three inputs by received row count (ties by original logical input index), joins the smallest two, and joins the third into that intermediate relation. Each hash join still chooses the smaller build input at its own stage. This is a simple physical heuristic based on observed cardinalities, not a full cost-based optimizer. It does not account for all possible join selectivities, data widths, skew, CPU cost or network cost. For two historical relations, the previous logical join order and smaller-build rule remain in place.

For the optimized Olist query, the total late-order input is 6,535 rows, low-review input 14,575, and positive-payment input 103,877 rows. Joining orders with low reviews first produces 4,000 actual expected order/review pairs. The query's written order (orders joined with positive payments first) would instead produce 6,787 initial pairs. Selecting the smaller observed inputs aims to reduce intermediate join work before the large payment input. The independent Python oracle computes expected first-stage cardinalities for each range using the source CSV counts; the benchmark checks the Java measured first-stage cardinality against this reference.

Physical row layout poses a real implementation challenge. In the SQL the logical order is Orders, Payments, Reviews. When the physical order is Orders, Reviews, Payments, the intermediate concatenated row positions differ. `HistoricalExecutor.logicalLayout` constructs a permutation mapping each original logical column offset to its current physical offset. We use the existing projection operator to restore the original row layout before evaluating residual predicates and final output. This preserves the binder's column positions without rewriting the query plan or breaking monetary and review values. The three-way unit test uses one order, three payments and two reviews, checks all six evidence combinations, and asserts that the physically chosen Orders → Reviews → Payments plan returns the original SQL column order.

`PartitionMetrics` records the count of range batches, source and build peaks, summed chosen build rows across join stages, first-join row count, observed physical join-order frequencies, and accounted batch/retained-row data. `leftBuildBatches` now records whether the first join in a range indexed its logical physical-left input; for a two-source join this is the same definition as the prior unit. Both historical benchmarks use the same observed-cardinality rule in baseline and optimized modes so the main experimental comparison changes eligible predicate/projection pushdown. Pushdown changes input populations and therefore can also change the chosen physical order. The separate comparison with written SQL order is a derived intermediate-row count comparison and not an isolated timing experiment.

## 10. Reproduce all three-source tests and benchmarks

The new profile starts the authenticated MongoDB service alongside the existing relational databases. The local environment file contains six generated credentials; on a fresh setup, complete all six placeholders in `infra/.env.example` as described by the infrastructure README.

```powershell
docker compose --env-file infra/.env -f infra/compose.yaml --profile mongo up -d --wait
python .\infra\olist\load_olist.py --with-reviews
.\infra\verify-federation.ps1 -ThreeSourceBenchmark
```

The final verification script automatically repeats the idempotent historical load before the MongoDB integration tests, injects the reader credentials into the Java process without printing them, runs the existing fixtures and tests, then executes the three-source historical benchmark. To verify the previous two-source historical result and the new three-source result in one run:

```powershell
.\infra\verify-federation.ps1 -OlistBenchmark -ThreeSourceBenchmark
```

The `OlistBenchmark` harness now has two-source and three-source modes. It runs a separate Java 21 process with `-Xmx192m`, one active query and the three-source-capable scheduler. Each case parses its SQL once and executes one warm-up and three measured baseline/optimized pairs, alternating order. It records wall-clock time from query submission through completed results and samples the whole JVM heap every 25 milliseconds. Exact ordered digests, output rows, source rows and fetched field counts, first and final join cardinalities, range caps and distinct evidence orders are checked against the independent oracle for the three-source case. A separate ordered top-ten query is also checked in both modes. Each historical query processes all 128 ranges; its ordinary source scans are bounded and independent. The Mongo client and its connection pool are reused throughout its benchmark process while the earlier JDBC connectors open fresh connections for each range.

## 11. Actual three-source historical benchmark — 20 December 2026

The final verification command passed **44 unit tests and 13 real database integration tests**, both original tiny fixture demos, the full historical two-source benchmark regression and the new three-source benchmark. The historical MongoDB integration tests were enabled and all three passed. The benchmark JVM reported a maximum heap of 192.0 MiB. Both modes returned 4,162 evidence rows (3,985 distinct order IDs) with the exact independent ordered SHA-256 digest in every warm-up and measured run. Both modes also passed the independent top-ten digest.

| Metric | Baseline | Optimized | Reduction |
|---|---:|---:|---:|
| PostgreSQL source rows | 99,441 | 6,535 | 93.43% |
| MySQL source rows | 103,886 | 103,877 | 0.009% |
| MongoDB source documents | 99,224 | 14,575 | 85.31% |
| Total emitted source rows/documents | 302,551 | 124,987 | **58.69%** |
| Total emitted source cells | 1,106,318 | 381,496 | **65.52%** |
| First-stage joined rows | 99,224 | 4,000 | **95.97%** |
| Final joined rows before coordinator filter | 103,677 | 4,162 | **95.99%** |
| Total chosen hash build rows across both join stages | 198,377 | 10,535 | **94.69%** |
| Peak build rows in a batch | 845 | 69 | 91.83% |
| Peak batch-accounted row data | 2,904,154 bytes | 431,278 bytes | 85.15% |
| Peak retained result accounting | 5,107,292 bytes | 4,674,444 bytes | 8.48% |
| Total accounted row data across batches and retained output | 342,931,852 bytes | 53,077,007 bytes | 84.52% |
| Evidence output rows | 4,162 | 4,162 | Exact parity |

The optimized review source emitted 43,725 fields (three selected fields × 14,575 documents), compared with 396,896 fields in the baseline (four × 99,224). SQL's `review_id` is needed for catalog completeness but unused by this investigation, allowing its projection to be eliminated. Despite identical final projected output, the optimized retained full logical rows omit the unused review ID value and account for less row data while accumulating results. These are canonical field-count and row-accounting metrics. Neither measures raw protocol bytes or exact memory allocated by the process.

All 128 ranges stayed under the 1,000-row individual scan limit; the maximum source result remained 900 in both modes because positive payments are nearly the entire MySQL relation. The optimized peak hash build was only 69 rows. Both modes continued to use the previously established per-scan and per-batch byte budgets, and the retained-result scope stayed under the historical 16 MiB estimate. Total accounted row bytes sum cumulative batch work, so that value is allowed to exceed the instantaneous per-batch budget.

### Observed physical join order

| Strategy | Chosen physical input sequence | Ranges |
|---|---|---:|
| Baseline | Reviews → Orders → Payments | 85 |
| Baseline | Orders → Reviews → Payments | 43 |
| Optimized | Orders → Reviews → Payments | 128 |

The baseline sometimes encounters fewer review rows than order rows in a range, so the two smallest inputs begin with reviews in 85 ranges. In the optimized workload the late-order source has the smallest population in every range. The first join emits 4,000 late order/low review pairs, then the second emits 4,162 matching payment/review combinations. If we had followed SQL's written order in the optimized query, the independent CSV reference predicts 6,787 late order/positive payment pairs before joining reviews. Our observed order therefore reduces the first-stage row count by 2,787 (41.06%) relative to that reference. We did not run a separate fixed-written-order elapsed-time experiment, so the 41.06% describes intermediate cardinality and not a measured isolated latency improvement.

### Actual latency and sampled heap

| Strategy | Measured seconds | Median | Min–max | Sampled whole-JVM heap peaks per run |
|---|---|---:|---:|---|
| Baseline | 4.253, 4.132, 4.002 | 4.132 s | 4.002–4.253 s | 40.4, 40.7, 40.4 MiB |
| Optimized | 3.415, 3.142, 3.715 | 3.415 s | 3.142–3.715 s | 39.6, 40.0, 40.4 MiB |

The warm-up pair took 9.798 s baseline and 3.993 s optimized. The measured median for the optimized three-source query was **17.35% lower** in this local run. The measured samples do not overlap in this small experiment. Both modes still use 128 range queries at every source, so database/network round-trip overhead remains. The timing does not isolate the contribution of each rule or guarantee the same latency in cloud deployment. Whole-JVM heap sampling observed peaks around 40 MiB under the configured 192 MiB cap, including driver/JVM objects and garbage collection effects. It is not a per-query heap allocation measurement or container memory benchmark.

For the global top ten query, baseline took 3.767 s and optimized took 3.095 s with exact ordered digest parity. Its optimized peak retained-result data estimate was 45,047 bytes (44.0 KiB), versus 4,674,444 bytes (4.46 MiB) for the full 4,162-row result. The top-ten query processes the same source and join populations, so this verifies bounded global ranking rather than reduced source scans.

### Previous two-source regression in the same final run

The two-source full query still produced its original 6,786 exact evidence rows and independent SHA-256 fingerprint. Its 128 ranges, 203,327/110,412 baseline/optimized source row counts, 103,886/6,787 intermediate count, and 99,441/6,535 chosen build totals matched the previous milestone. The final regression measured baseline/optimized medians of 4.093 s and 3.630 s. The original two-source top-ten fingerprint also matched in both modes. Adding the third source preserved the existing historical and fixture behavior.

## 12. Challenges and design decisions from the implementation

**Identity and duplicate handling.** The actual Olist review identifier repeats. We used the stable CSV ordinal as a unique Mongo document key and preserved the original review identifier as a separate field. After the new join, the 4,162 rows represent payment/review combinations rather than 4,162 unique orders. We independently checked 3,985 distinct order identifiers to make the interpretation explicit.

**A relational planner meets a document database.** MongoDB's driver returns BSON documents and BSON numeric values. A generic JDBC reader cannot interpret them. We constructed typed BSON range predicates, selected field projections and mapped physical `_id` to logical `record_id`. Int32 and Int64 numeric values normalize to Java Long. A collection validator, read-only role and conservative predicate capability rules make the adapter's relationship to SQL explicit.

**Preserving bound indexes while reordering physical execution.** Our earlier two-input executor could always concatenate left then right. With a third source, selecting Orders → Reviews → Payments produces a different intermediate field arrangement than the SQL's Orders → Payments → Reviews. We implemented a logical-layout permutation and verified all six payment/review combinations in the synthetic unit test after actual physical reordering, then verified every historical result value against the CSV oracle.

**Avoiding accidental unbounded joins.** Every ON edge must attach one new table to the existing plan. Reordering is enabled only for historical inner equality chains on the validated common `order_id` domain. We measured maximum history range size and final three-way output per range independently before executing; cursor and join limits remain enforced if the actual input grows or becomes skewed.

**Interpreting query plans and benchmarks.** The live MongoDB explain showed 766 index/document examinations and only 125 emitted documents for the first filtered range. Thus an 85% reduction in returned review documents for the full workload does not imply that MongoDB examined 85% fewer documents internally. Our source-count, stage-cardinality, accounting and latency results are separate measures, each with its documented meaning. Across the actual three-source benchmark this combination preserves exact evidence and reduces both emitted data and coordinator work.

## 13. Java and database concepts to learn

| Concept | Application in this unit |
|---|---|
| BSON and `Document` | Read MongoDB's typed document representation and extract known fields |
| MongoDB `_id` | Stable canonical identity for every review record |
| Enum source routing | A `Backend` enum routes the same physical scan representation to the correct database worker |
| `MongoClient` and connection pool | One owned reusable client, a one-connection application pool, and controlled closure after query-service cleanup |
| `MongoCursor` | Bounded iterative access with explicit cleanup on errors or caps |
| BSON filter and projection builders | Translate compatible bound predicates and required SQL fields using typed operators |
| Recursive AST binding | Walk the chain of JOIN nodes and bind each ON expression with its visible inputs |
| Equality transitivity | Prove connected inner joins on a common order-ID key can be reordered while preserving multiplicity |
| Comparator and integer index permutation | Choose physical input order from actual row counts and reconstruct logical SQL column positions |
| `Map.merge` | Aggregate the frequency of join orders across the 128 batches |
| Database index execution statistics | Distinguish examined keys/documents from data emitted to the coordinator |

## 14. Interview questions and answers

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-06-questions).

## 15. Where this puts the project

The original three-source historical investigation is now verified on actual Olist data with all three independent database types, bounded source concurrency, SQL binding, predicate/projection pushdown, cardinality-based range join planning, global ordering and exact independent result verification. We have a measured local performance claim and evidence for source type differences, duplicate handling, resource controls and indexed access.

The engine remains a single Java coordinator with independent database services. The supported SQL subset does not include DISTINCT/aggregation or arbitrary multi-join graphs; historical joins are restricted to the common order-ID equality domain for range correctness. Source data is assumed stable during the benchmark and cross-source snapshot coordination is not implemented. The 128-range physical plan applies to the verified Olist corpus, and general dynamic partitioning/spill execution remain future work. JDBC connection reuse, durable HTTP query/result lifecycle, broader SQL grammar, the AI query proposal interface and free hosted deployment are subsequent milestones. The actual Olist data stays local for the planned evaluation; the public demo will use original synthetic data.
