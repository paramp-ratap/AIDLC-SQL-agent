# Technical design

## 1. System boundaries and implementation ownership

The application uses Java 21 with Maven Wrapper; start with plain Java core operators and introduce Spring Boot at the HTTP boundary. Apache Calcite handles SQL parsing and can assist with SQL validation, resolving identifiers and types against our catalog. Our constrained lowering layer produces a small relational algebra; our planner chooses supported physical operations; our executor implements the actual cross-source work. Use JDBC, official MongoDB Java driver (after the first gate) and HikariCP for transport and connection pools. Spring Boot provides REST, configuration, authentication integration and lifecycle. React renders evidence. DuckDB is an independent evaluation oracle. The [inception foundation](00-inception-foundation.md) defines implementation order, initial supported operations and go/no-go checks.

This combination avoids spending the project on a SQL grammar while preserving meaningful ownership of execution, optimization, joins, cancellation and resource control. If Calcite validation integration becomes disproportionately expensive, use its SQL AST and an explicitly scoped binder for the supported constructs. Decide through a small technical spike and document the result. Do not execute through Calcite or a Trino backend while attributing execution algorithms to our own engine.

References: [Calcite](https://calcite.apache.org/), [Calcite adapter design](https://calcite.apache.org/docs/adapter), [Trino coordinator and workers](https://trino.io/docs/current/overview/concepts.html), [Trino optimizer](https://trino.io/docs/current/optimizer/cost-based-optimizations.html), [Trino pushdown](https://trino.io/docs/current/optimizer/pushdown.html), [Spring SQL and HikariCP](https://docs.spring.io/spring-boot/reference/data/sql.html).

### Repository and package layout

```text
backend/
  pom.xml
  src/main/java/.../
    api/          HTTP DTOs, controllers, errors, ownership
    catalog/      source registry, logical schema, stats and snapshots
    connector/    contracts, JDBC and Mongo implementations
    sql/          Calcite integration, validation and type checking
    plan/         logical nodes, optimizer rules, physical planner
    execution/    runtime context, cursors, operators, scheduling
    jobs/         admission, query lifecycle, persistence, results
    agent/        structured tool calls and bounded proposal loop
    security/     authentication and source policies
    metrics/      run and operator measurements
  src/test/       unit and integration / oracle fixtures
frontend/        TypeScript React workbench
datasets/        seed generator, loader, manifests, fixtures and instructions
benchmarks/      query corpus, runner, configs and raw result examples
infra/           Docker Compose, deployment and environment template
docs/            design decisions, AI-DLC artifacts, runbook
```

Keep one backend module initially, with package boundaries for the engine and separately testable pure Java operators. Source connectors expose interfaces independent of HTTP. Avoid circular dependencies: `api → jobs → plan/execution`; `sql/plan → catalog/contracts`; `execution → connector/contracts`; `agent → catalog + SQL proposal service`. Do not couple the agent to live database credentials.

## 2. Deployment topology and flow

```mermaid
flowchart LR
  B[Browser or CLI] --> API[Spring Boot API]
  API --> J[Query jobs and admission]
  J --> C[Versioned catalog]
  J --> S[Parse, bind, lower]
  S --> P[Logical and physical optimizer]
  P --> E[Query coordinator]
  E --> W[Bounded connector tasks]
  W --> PG[(PostgreSQL)]
  W --> MY[(MySQL)]
  W --> MO[(MongoDB)]
  W --> OP[Local execution operators]
  OP --> RES[Bounded result store]
  E --> META[(Job metadata)]
  API --> AG[Natural-language proposal agent]
  AG --> C
  AG --> S
```

Coordinator owns one query context, pinned catalog version, deadline, memory account, cancellation signal and operator statistics. It schedules independent connector scans subject to per-query and global limits. Single JVM executes the intermediate join and aggregate operations, with backpressure between producer and consumer. Application metadata is stored in a separate logical PostgreSQL database with separate credentials; the query connector cannot see metadata tables. Results are immutable bounded artifacts indexed by job ID and owner.

For optional separate worker processes, introduce an authenticated coordinator/worker task contract only after local execution is correct. A task contains plan fragment ID, source alias, parameters and deadline; workers send sequenced bounded batches plus final statistics. Coordinator owns task leases, cancellation, attempt IDs, deduplication and terminal status. Network retry must avoid mixing partial outputs from different attempts. Demonstrate scale across worker processes with measured evidence before representing the execution layer as distributed.

## 3. Catalog and connector abstractions

Catalog snapshot contains sources, schemas, tables, logical columns, nullable/type metadata, primary/foreign key hints, capability flags, column statistics where measured and manual cross-source associations. Foreign key relationships across independent services are metadata hints rather than enforceable constraints. A published snapshot has monotonically versioned metadata and refresh time. Plan pins this snapshot; schema mismatch at run time fails safely with a catalog-stale code.

Illustrative connector contract (exact names to be finalized during construction):

```java
interface SourceConnector {
    ConnectorCapabilities capabilities();
    CatalogFragment discover();
    ScanEstimate estimate(ScanSpec spec);
    RowCursor scan(ScanSpec spec, QueryContext context);
}

interface RowCursor extends AutoCloseable {
    RowBatch nextBatch(); // bounded batch, end-of-stream explicitly encoded
    @Override void close();
}
```

`ScanSpec` contains stable source and relation IDs, typed selected column IDs, approved predicate expression IR and optional safe limit. It never accepts arbitrary SQL assembled from user strings. Connector renders only schema-resolved/quoted identifiers and supported expressions, passes literals as driver parameters, and enforces deadline and row limits. `RowBatch` carries schema and bounded rows; canonical value conversion occurs at connector boundary. Expose capability granularity for predicate types, collation, null behavior, projection and supported aggregates. Unknown capabilities cause local evaluation or explicit rejection.

PostgreSQL/MySQL discovery uses metadata APIs and read-only privileges, with catalog allowlists and optional bounded stats. JDBC streaming behavior, fetch size, cursor settings and driver cancellation must be verified for pinned versions; ensure driver doesn't silently prebuffer the entire table. MongoDB projects registered document fields to a canonical row schema, maps missing fields to SQL null where documented, and checks filter translation against SQL semantics. Restrict nested structures to flattened registered scalar paths. An unsupported array or mixed incompatible type is rejected or explicitly excluded from the logical table.

For the first public demo, sources are server-configured. Arbitrary hostnames, connection-string uploads and metadata exposure require a separately designed private mode. Isolate database network endpoints from public access.

## 4. SQL contract and logical planning

### Initial supported grammar

- Exactly one read-only SELECT. Canonical three-part names, aliases, qualified and unambiguous column references.
- `FROM` table; repeated `INNER JOIN ... ON left.column = right.column`, each condition identifies opposite input relations. No cartesian product in initial release.
- `WHERE` supported `< <= = >= > <>` comparisons and `IS NULL`/`IS NOT NULL`, combined with `AND`; typed literal or compatible column operands.
- `SELECT` column references, aliases and literals; explicitly support COUNT(*), COUNT(column), SUM, MIN, MAX and AVG for compatible types. No DISTINCT initially. `SELECT *` expands deterministic authorized columns or is explicitly rejected in first implementation.
- GROUP BY supported bound columns; aggregate projections must obey grouping. ORDER BY bound output columns or documented aliases with configurable explicit null ordering; LIMIT positive bounded integer. No OFFSET at first.
- Reject DML, DDL, SELECT INTO, stored routines, arbitrary function calls, external resources, unsupported subqueries/CTEs, dialect hints, union/cross/outer joins, ambiguous aliases and unsupported operators. Use AST validation, not keyword search.

### Semantics contract

Stable canonical types: NULL, BOOLEAN, INT64, DECIMAL, STRING, DATE and TIMESTAMP. Preserve exact decimals with `BigDecimal`; define supported precision/scale, overflow policy, AVG result scale and rounding explicitly before tests. Normalize only type-compatible operands; no implicit numeric/string ID conversion. Make equality and hash keys consistent (decimal normalization strips scale where equality treats it as insignificant). Use a documented binary/case-sensitive string ordering and equality for local evaluation, and do not push predicates to connectors with incompatible collation. Store timestamps with documented UTC normalization; reject ambiguous input where needed. Do not compare timestamps lexicographically.

Filter uses three-valued SQL logic. NULL comparisons return unknown; WHERE retains only true; IS NULL/IS NOT NULL return booleans. Inner join ignores NULL join keys and emits every matching duplicate pair. COUNT(*) counts rows, COUNT(column) ignores null, SUM/AVG/MIN/MAX return null for empty/non-null-free groups; global aggregate produces one row even on empty input, grouped aggregate produces no rows. Verify overflow and decimal division. ORDER BY ties have unspecified relative order unless full tie-break keys exist; paged results freeze one materialized order. Without ORDER BY any order is allowed. Do not infer a deterministic order from backend fetch order.

### Plan model

```text
Logical:  Scan(source, relation, fields)
          Filter(input, typedPredicate)
          Project(input, expressions)
          Join(left, right, equalityKeys)
          Aggregate(input, grouping, calls)
          Sort(input, keys)
          Limit(input, n)

Physical: ConnectorScan, LocalFilter, LocalProject,
          HashInnerJoin, HashAggregate, BoundedSort, Limit
```

Fields carry stable relation instance IDs and generation-aware column IDs to distinguish self-joins and aliases. Logical nodes retain typed output schemas. Plan validation checks referenced inputs exist, operator outputs are compatible, joins have eligible keys, limits and resource policies are present. Planner should be a pure deterministic component over bound input and snapshot stats. A unique plan/run ID and stable plan fingerprint track comparison runs.

Example logical shape for the three-source query in the product document:

```text
Limit(100)
  Sort(order_id, payment_seq, record_id)
    Project(order_id, payment_seq, record_id, amount, rating)
      Join(order_id = reviews.order_id)
        Join(orders.order_id = payments.order_id)
          Filter(status = 'delivered' AND delivered_date > estimated_delivery_date, Scan(pg.orders))
          Filter(amount > 0, Scan(mysql.payments))
        Filter(rating <= 2, Scan(mongo.reviews))
```

## 5. Physical optimization algorithms

The baseline uses identical local SQL semantics and fixed input join order, with eligible predicates evaluated locally. The optimized plan can push safe work to connectors and reorder safe inner joins. Both must produce equivalent multisets under identical seeded data. Connector filters and projections may reduce data fetched; they must never change results.

### Rules

1. Column pruning: walk required output/group/order/join/predicate field references backward; request only necessary scan fields. Keep fields until their last use. Preserve projection output order.
2. Predicate pushdown: split AND conjuncts; a filter referencing only one relation can move beneath inner joins and into its connector if the adapter supports equivalent type, null and collation behavior. Remaining predicates stay local. No unsafe rewrites across future outer joins, aggregate or limit.
3. Join ordering: identify connected inner-equi-join components, derive approximate cardinality using estimated table rows, filter selectivity and distinct-key counts; enumerate connected join trees up to four sources or use greedy fallback above that bound. Avoid disconnected cartesian products. Choose plan that minimizes configurable estimated scan/transfer plus intermediate cost. Sample estimates use bounded metadata; clamp/label uncertain estimates. Document missing-stat fallback (stable declared order, estimated smaller build side only with evidence). Record reasons and estimates in EXPLAIN.
4. Build-side selection: choose smaller estimated input by bytes where possible. At execution enforce actual memory limits instead of treating estimates as guarantees. Bag semantics preserve duplicates.
5. Limit: apply final global limit; only push a limit into a scan when the plan proves it cannot change permitted results (e.g. single-source compatible simple selection). Never push LIMIT below a join or aggregation by default. Sorting is final unless connector equivalence proven.
6. Aggregate pushdown is a stretch task for a safe single-source subset. Cross-source partial aggregation requires explicit algebraic correctness (e.g. AVG as sum/count) and careful grouping semantics; leave local in MVP.

Illustrative estimate: `filteredRows = max(0, tableRows × selectivity)`; for inner equality, `joinRows ≈ leftRows × rightRows / max(leftDistinct,rightDistinct,1)` subject to null adjustments and uncertainty. `estimatedTransferBytes = projectedRows × estimatedRowWidth`; cost score combines bytes moved, expected scanned rows and intermediate rows. It is a heuristic, with experiment-derived weights later. Use no asserted exact latency when estimates are uncertain. Join DP search O(3^n) for subsets and splits is intentionally bounded; greedy fallback keeps planning cost predictable.

## 6. Execution algorithms, concurrency and resources

### Scan and streaming

Connector scans open a read-only connection, apply query timeout, stream bounded batches (initial 256 rows), check query cancellation and close on all terminal paths. Producer-consumer channels use a bounded buffer (e.g. four batches), and block/yield producers under pressure. Limit output closes upstream operators promptly where safe. Store operator counts (rows received/emitted, batches, source time, measured transfer bytes if reliably instrumented). Distinguish measured canonical bytes from actual network wire bytes.

### Hash join

For compatible equality keys, materialize the chosen build side into a map from normalized canonical key to list of rows. Skip null keys. Stream the probe side and emit every matching build row pair in schema order. Expected time O(B + P + O) where B/P are build/probe rows and O is output rows; memory O(B) plus bounded queues and accounting overhead. Validate multi-column key support before enabling it. Observe cancellation during build/probe. If build memory exceeds budget, fail with a resource-limit error in initial release. A future grace hash join can partition both inputs to temporary files with quotas, but spill is a substantial separate deliverable. Avoid silently switching algorithms midway to an inconsistent result.

### Grouping and sorting

Hash aggregate stores one accumulator set per group, with correct null and decimal policies; expected O(N) time and O(G) state. Treat NULL grouping keys as equivalent grouping values. Global aggregate has a preallocated empty accumulator. Group count and bytes are budgeted. Full sort has O(N log N) time and O(N) retained rows; bounded top-k heap for a compatible sort+limit is a later optimization with O(N log K) time and O(K) heap. Sorting, aggregation and materialized output honor shared query memory and result limits. Cancellation polling between batches bounds delay.

### Scheduling and backpressure

Use a bounded queue for accepted query jobs; dedicated query coordinators and separate connector I/O executors avoid nested worker starvation. For a join, build-side scan gets priority and completes/streams into hash state before probe can drain. Prefetch probe only when its bounded buffer and independent connector permits are available. Parallelize genuinely independent leaf work with explicit stage ordering; never block every connector worker on full producer queues while a downstream consumer waits for one of those same workers. A job may acquire/release a source permit for the life of a scan, never hold multiple permits while waiting on another scan. Use named bounded executors and semaphores initially; evaluate virtual threads separately because JDBC pooling and source caps still apply. Verify no deadlock with 1 worker, a full queue, cancellation or same-source joins.

Global admission controls active jobs and total accounted intermediate memory; per-source semaphores protect each pool, and each query has a memory/resource budget. Whole-query deadline includes queue, planning, execution and result persistence. Context propagates monotonic deadline and a thread-safe cancellation token; operations check at boundaries and connector cancellation closes statements/cursors. Cancel queued jobs atomically; running jobs enter cancelling state and release resources before terminal. Hard container memory limit protects against unaccounted objects. Do not promise exact heap caps from application estimates alone.

Retry metadata operations and transient connection establishment only within a fixed attempt/deadline budget. An execution attempt that emitted rows is never resumed by appending a retried stream. Failed whole jobs can be restarted as a new run and result artifact; the new run may observe newer source state. Integration tests inject errors before first row, after first batch and during result finalization.

### Consistency and caching

Each source uses its best supported read-only statement snapshot; separate databases do not share a common transaction or point in time, so a live federated result can combine different source snapshots. Initial demo uses immutable seed snapshots, records dataset version/source timestamps and explicitly describes live consistency. No writes or distributed transaction protocol.

MVP optionally caches immutable seeded-demo results only, keyed by normalized bound SQL, parameters, catalog version, dataset version, mode and access scope. Recheck authorization on every retrieval. Disable live result cache initially to avoid stale cross-service results; catalog metadata may have bounded TTL and refresh invalidation. Keep plan/metadata cache bounded. Introduce Redis only if profiling and multi-instance needs support it.

## 7. API and state persistence

All public job endpoints check authentication/ownership. Demo visitors receive restricted sessions and seeded source access. OpenAPI documents limits, supported errors and examples. Result data is serialized with typed columns; fixed decimals are JSON strings or a documented exact representation. IDs are opaque, server generated. Requests limit body/SQL length and avoid including credentials.

| Method and path | Semantics |
|---|---|
| GET `/v1/sources` | List authorized source summaries/status |
| GET `/v1/catalog` | Versioned logical catalog and supported capabilities |
| POST `/v1/catalog/refresh` | Admin-only asynchronous refresh |
| POST `/v1/plans` | Validate SQL and return logical/physical plan or typed client error |
| POST `/v1/proposals` | Natural-language proposal or clarification; never execute as an implicit side effect |
| POST `/v1/queries` | Submit SQL with plan mode and optional idempotency key; returns 202/job ID |
| GET `/v1/queries/{id}` | Lifecycle, timings, terminal error and result availability |
| GET `/v1/queries/{id}/plan` | Actual pinned plan/metrics |
| GET `/v1/queries/{id}/results?cursor=...&limit=...` | Paginated completed result; scoped expiring cursor |
| POST `/v1/queries/{id}/cancel` | Idempotent cancel request |
| GET `/v1/queries/{id}/events` | Optional server-sent status/metric events; polling works in first version |

Example request: `{ "sql": "SELECT order_id FROM pg.commerce.orders LIMIT 20", "mode": "OPTIMIZED", "catalogVersion": 7 }`. Response: `{ "queryId": "...", "status": "QUEUED", "statusUrl": "/v1/queries/..." }`. Client may omit catalog version for latest; a submitted stale version is either pinned if still retained or rejected explicitly. Mode selects comparable baseline/optimized planner. Status codes: 400 malformed/unsupported SQL; 401/403 auth; 404 inaccessible job; 409 stale/conflicting operation; 429 bounded admission; 503 unavailable service. Execution failures are persistent status values, not hidden inside successful result views.

```mermaid
stateDiagram-v2
  [*] --> QUEUED
  QUEUED --> PLANNING
  PLANNING --> RUNNING
  RUNNING --> SUCCEEDED
  QUEUED --> CANCELLED
  PLANNING --> CANCELLING
  RUNNING --> CANCELLING
  CANCELLING --> CANCELLED
  PLANNING --> FAILED
  RUNNING --> FAILED
  QUEUED --> TIMED_OUT
  PLANNING --> TIMED_OUT
  RUNNING --> TIMED_OUT
```

Terminal outcomes are immutable. Cancellation or timeout racing completion resolves via atomic persisted compare-and-set; result artifact is published only after a successful transition. Failed/cancelled attempts clean or expire temporary output. In-flight work recovered on process restart is marked interrupted/failed with a retry action; do not pretend the JVM continued execution. Queued jobs may be safely re-enqueued if deadlines and ownership remain valid; first release may mark queued jobs interrupted, documented and tested. A new submission uses its own job ID unless the same scoped idempotency key repeats the same input.

Metadata schema proposal: `sources(source_id, alias, kind, config_ref, enabled)`, `catalog_versions(version, created_at, payload_hash, metadata)`, `query_jobs(id, owner_id, request_hash, catalog_version, mode, state, deadline, created_at, started_at, finished_at, error_code, error_detail, plan_json, stats_json, version)`, `query_results(job_id, artifact_ref, row_count, bytes, checksum, expires_at)`, `idempotency(owner_id, key, request_hash, job_id, expires_at)`, `agent_proposals(id, owner_id, catalog_version, question_hash, sql, assumptions, status, created_at)`. Store source secret references only, separate from user-accessible API fields. Transactional transition/version check prevents concurrent terminal updates. Define indexes on owner/time, state/deadline, result expiry, and scoped unique idempotency keys.

## 8. Agentic capability

Use a provider-independent model API interface with structured output. A small tool-using agent owns intent interpretation and proposes SQL; deterministic validators, optimizer and execution engine own correctness constraints. Multi-agent handoffs are optional after evidence shows value. Tool outputs include only schema and allowed summary statistics (no raw review text or credentials).

Tools: `listSources`, `describeTable`, `findJoinHints`, `getSupportedSqlFeatures`, `validateSql`, `explainSql`. The agent may call tools iteratively, choose relevant tables, regenerate after a useful validation error, or return a clarification if a term is ambiguous. Agent returns typed `READY`, `CLARIFICATION_REQUIRED` or `UNSUPPORTED`, SQL if applicable, cited source IDs, assumptions and concise explanation. System instruction constrains schema, operations and cost; actual enforcement occurs in query validator and authorization path. Initial budget: at most 2 repair attempts after first draft, bounded total tool calls/tokens and 20-second model deadline configurable separately. Provider outage leaves SQL mode working.

Example flow: question “Which orders arrived late, have a positive recorded payment and received a low review?” → inspect order, payments and review schemas → clarify calendar-day and rating semantics, including evidence rows versus distinct orders → propose explicit joins and predicates → parse/bind/validate → show SQL, plan and assumptions → user submits through the same query service. A model may not bypass schema checks, read-only policies, timeouts or query limits. Invalid unknown columns can trigger one targeted catalog lookup and repair; unsafe SQL and unsupported grammar return a clear error or clarification. No automatic repeated execution of expensive queries. Record tool-step summaries, model identity, timing, token counts and final typed output, without exposing prompts containing sensitive material.

Evaluate natural language separately from execution. Use human-reviewed questions and expected answer sets; count valid SQL, correct results, clarification precision, unsupported handling, model calls and latency. SQL that executes with wrong business grain is an incorrect result. Compare a schema-naive baseline to the grounded agent using the same provider and cases.

## 9. Isolation, operational behavior and observability

- Enforce single read-only statement via AST and canonical IR; connectors use read-only accounts and parameterized filters. No raw arbitrary connector SQL or arbitrary table access. Restrict allowed logical sources, columns, and functions.
- Secrets from environment/service config outside Git; use example placeholders. Use TLS on hosted HTTP and database connections as appropriate. Separate database roles for seeding, metadata and querying.
- Limit body, query complexity (AST depth and join count), source scans, queued jobs, concurrency, result size, retention and model calls. Enforce owner isolation and never expose internal credentials or raw exception stacks. Use CORS narrowly. Public demo source admission configured by server; egress allowlist if external model endpoint is enabled.
- Logs correlate query ID, stage ID, source alias, duration, row counts and error category. Avoid logging raw values or credential-bearing URLs. Expose health/readiness, queue depth, active jobs, durations, failure counters, connector pool waits, cancellation, accounted memory and budget exhaustion. Metrics should not use job IDs as labels.
- Result artifact stored in private location, checksum and ownership verified, TTL sweeper idempotent. Persist result metadata only after final output success; startup cleans orphaned temp artifacts safely within configured result directory. If store unavailable, fail rather than marking success without result access.

## 10. Architectural decisions to record during inception

| ADR | Decision and evidence required |
|---|---|
| ADR-001 | Calcite AST/validator integration versus small explicit binder; spike supported SQL shapes |
| ADR-002 | Canonical type and null semantics; executable examples and decimal policies |
| ADR-003 | Local operators and bounded concurrency; executor/connection-pool tests |
| ADR-004 | Catalog and source logical naming; cross-source relation hints |
| ADR-005 | Plan costs, safe rewrite rules and estimated/actual metric distinction |
| ADR-006 | Result lifecycle, persistence and cancellation races |
| ADR-007 | Agent policy and deterministic validation boundary |
| ADR-008 | Public demo data, security and deployment trade-offs |
| ADR-009 | Optional distributed execution or spill, justified by measured limitations |
