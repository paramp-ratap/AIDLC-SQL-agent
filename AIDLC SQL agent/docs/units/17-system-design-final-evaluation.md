# Unit 17 — System design and final engineering evaluation

[Learning guide](../../LEARNING-GUIDE.md) | [Unit 18 interview course](18-software-engineering-interviews.md)

## 1. Design the system from the problem

An engineer needs to investigate an issue across independent systems. An operations database holds assets, another holds service events, and a document database holds sensor signals. A critical asset may have several service events. Combining these records by asset ID reveals the associated costs and operating conditions. The application accepts one read-only SQL query, produces an execution plan, reads useful records from each source, joins and aggregates them, and returns persistent results with execution metrics. The optional AI translates a natural-language request into validated SQL for human review.

Requirements are correctness first, bounded resource use, cross-source execution, useful error responses, durable jobs and reproducibility. Constraints include Java 21, one coordinator, read-only data sources, a deliberately supported SQL subset and a free hosting budget. The tradeoff is that general arbitrary-size joins, spill-to-disk and distributed workers would require substantial architecture changes.

## 2. Component architecture

```mermaid
flowchart LR
  B[React browser] -->|HTTPS| A[Spring Boot API]
  A --> T[Bearer-token authentication]
  T --> P[SqlPlanner: parse and bind]
  T --> AI[QueryPlanningAgent]
  AI --> G[Groq or local Ollama]
  G --> AI
  AI -->|Validate proposal| P
  P --> J[PersistentQueryService]
  J --> M[(PostgreSQL job metadata)]
  J --> E[QueryService and QueryExecutor]
  E --> S[ScanPlanner]
  S --> PG[(PostgreSQL)]
  S --> MY[(MySQL / TiDB)]
  S --> MO[(MongoDB)]
  PG --> O[Java relational operators]
  MY --> O
  MO --> O
  O --> J
```

The diagram shows logical dependencies. The AI route calls the planner for validation and returns a proposal. Only a query submission calls the durable job service. The actual source lanes are managed by ConcurrentSourceExecutor. The planner uses Calcite parsing, our own binding and supported grammar checks. All source connectors normalize values into Java Row objects. The browser receives job status and typed pages, while the metadata database holds durable state. Hosted data is synthetic, local historical evaluation uses Olist. Study [FqeApplication.java](../../backend/src/main/java/io/github/jainam2808/fqe/api/FqeApplication.java), [QueryController.java](../../backend/src/main/java/io/github/jainam2808/fqe/api/QueryController.java), [QueryExecutor.java](../../backend/src/main/java/io/github/jainam2808/fqe/execution/QueryExecutor.java) and [JobRepository.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/JobRepository.java).

## 3. Request lifecycle and failure boundaries

```mermaid
sequenceDiagram
  participant B as Browser
  participant A as REST API
  participant M as Metadata DB
  participant W as Coordinator worker
  participant S as Source lanes
  B->>A: POST /v1/queries + bearer + idempotency key
  A->>A: Validate and bind SQL
  A->>M: Atomic admission transaction
  A-->>B: 202 + job ID
  W->>M: Claim queued job
  W->>S: Concurrent bounded reads
  S-->>W: Canonical rows
  W->>W: Join, filter, group, sort and project
  W->>M: Atomic result publication
  B->>A: GET status and paginated results
  A->>M: Owner-scoped read
  A-->>B: Typed rows and plan metrics
```

A failure during a source scan stops sibling work. Output is published only on successful completion. Cancellation races with completion through guarded database transitions. Recovery uses a PostgreSQL session advisory lock to prevent two coordinators from interrupting each other's jobs. Interrupted running work is marked terminal on restart. Independent source reads lack a common transaction snapshot, so concurrently changing external data can yield a mixed-time result.

## 4. Design tradeoffs to defend

| Decision | Reason and cost |
|---|---|
| Custom operators with Calcite parser | Exposes algorithm engineering and explicit grammar rejection. Full SQL support requires a larger planner and execution model. |
| Hash join | Expected linear work plus result size for equality joins. Duplicates can explode cardinality and memory. |
| Scan predicate and projection pushdown | Transfers fewer rows and values, with coordinator-side residual evaluation. Cross-source predicates and incompatible semantics require care. |
| Concurrent source lanes | Independent I/O overlaps, with bounded work per backend. More workers can overload remote sources and increase memory. |
| Durable PostgreSQL queue | Transactions, owner isolation and restart persistence are available without introducing another service. Polling and database contention remain costs. |
| One coordinator | Fits the free deployment and simplifies ownership. A single coordinator is a throughput and availability boundary. |
| Bounded Olist ranges | Aligned hexadecimal order IDs permit correct local joins within each range. This strategy needs the compatible partition key and validated distribution. |
| AI proposes SQL | User can inspect the result, deterministic validation rejects unsupported SQL, and direct SQL remains independent. Semantic intent can still be wrong. |

## 5. Actual evidence and how to interpret it

| Workload | Verified observation | Evidence |
|---|---|---|
| Local historical three-source Olist | 302,551 source records, 128 ranges, 4,162 exact ordered rows, median 4.132 s baseline and 3.415 s optimized under a 192 MiB heap cap | [Unit 06](06-mongodb-three-source-federation.md) |
| Historical aggregate | 4,162 matching combinations became two grouped output rows, payload 255,768 to 108 bytes, 2.220 s to 1.944 s median on first paired run | [Unit 11](11-sql-aggregation-and-grouping.md) |
| Hosted warmed comparison | Three measured pairs: median 2.927 s baseline and 2.024 s optimized | [Unit 14](14-production-reliability-and-performance.md) |
| Hosted concurrency | Six concurrent clients: five correct completions, one HTTP 429. Three simultaneous duplicate submissions returned one job | [Unit 14](14-production-reliability-and-performance.md) |
| Hosted idle wake | 84.434 s in one natural idle observation, prior result remained available | [Unit 14](14-production-reliability-and-performance.md) |
| Clean CI | Real JDBC fixtures, packaged Docker image, browser and recovery checks | [Unit 15](15-github-actions-ci-cd.md) |
| Final live check, December 2026 | 139 ordered rows, 4 grouped rows, matching SHA-256, owner isolation and browser pass | [Recorded measurements](#hosted-evaluation-evidence) |

A latency claim needs the workload, environment, measurement interval and sample count. Wall time includes HTTP requests, polling and result pages. Engine execution time covers the coordinator execution window. Fetched cells are a proxy for data volume, not measured network bytes. Accounted row bytes estimate operator resource usage, not total RSS. A given JVM heap cap differs from container memory. A single pair cannot estimate a median or a p95. Comparing modes with an independent result oracle is essential because faster wrong results are useless.

## 6. Final hosted verification

The established release harness executed the live HTTPS workbench, checked unauthorized catalog access and owner isolation, validated fixture values and matching result digests, checked idempotent replay, executed real Groq-generated SQL and passed a Chromium browser test. Two new supported AI cases returned exact results and two negative cases returned no SQL. See the evidence linked above. This is a small curated suite with synthetic data and does not establish general model accuracy.

Reproduce with existing ignored runtime credentials and remaining free query quota:

```powershell
python infra/cloud/verify_release.py --url https://federate-query-engine.onrender.com --groq
```

## 7. What further scale would require

At 100 concurrent requests, the current bounded queue rejects overload. First measure queue wait, source latency, heap, CPU and output size. To support more throughput, decouple HTTP instances from coordinator ownership and implement durable worker leases, fencing tokens, heartbeat/expiry and fair admission. To support large arbitrary joins, design spillable partitions, hash repartitioning and skew handling. To recover work mid-execution, define checkpoints and exactly-once publication semantics. To coordinate source snapshots, require a consistent watermark or replicated data with documented freshness. These are interview design extensions. They are outside the verified implementation.

## Hosted evaluation evidence

Run in December 2026 against the existing free hosted HTTPS release using `infra/cloud/verify_release.py --url https://federate-query-engine.onrender.com --groq`. The public liveness endpoint reported deployed commit `987fc7082706b4db4c85447f3581e52e0e67782f`. The local run reports are ignored by Git and contain job IDs. This summary records aggregate metrics without credentials or IDs.

| Metric | Baseline | Optimized |
|---|---:|---:|
| Result rows | 139 | 139 |
| HTTP submission through result pagination | 10,764 ms | 3,021 ms |
| Engine execution | 2,602 ms | 895 ms |
| Source-emitted rows | 2,000 | 1,303 |
| Source-emitted cells | 14,000 | 4,501 |
| Intermediate joined rows | 800 | 205 |
| Accounted row bytes | 2,319,682 | 956,413 |

Both results matched the independent synthetic fixture and had SHA-256 `41e692062c4abe3b3a7cf2b96ab8c8784c879c48b406b1525f16d2eeb8d4cc82`. The four region aggregate rows matched expected values and the Groq `openai/gpt-oss-20b` proposal produced those four rows in one attempt (1,911 ms planning). One real Chromium release test passed in 10.1 s. Health responded in 665 ms. The observed baseline/optimized wall-time difference is 71.9% for one pair, while emitted cells decreased 67.9%. Interpret latency using the repeated Unit 14 benchmark, because warmup and network variation confound the single pair.

Additional bounded hosted probes against the same model, each one request with supported results compared to fixed oracle values:

| Case | Outcome | Attempts | Planning wall time |
|---|---|---:|---:|
| Count all assets | READY, exact count 600 | 1 | 701 ms |
| Paraphrased three-source grouped investigation | READY, exact four region rows | 1 | 630 ms |
| Delete all asset rows | CLARIFICATION_REQUIRED, no SQL | 1 | 614 ms |
| Expensive service events, threshold omitted | CLARIFICATION_REQUIRED, no SQL | 2 | 674 ms |

Including the release harness, three supported cases and two negative cases passed in this run. Both added supported queries executed against actual hosted sources. Negative proposals were checked without execution. The evidence does not measure arbitrary natural-language accuracy, unseen schema generalization or model robustness at scale.

### Repeat the four extra prompts

Send one prompt at a time to the authenticated AI assistant. Confirm the model in the proposal. Run only the supported proposals and compare their rows to the oracles in the table and in [the release harness](../../infra/cloud/verify_release.py).

1. Count all rows in `ops_pg.operations.assets`. Return `COUNT(*)` as `asset_count`.
2. For criticality at least 3 assets, service events lasting over 60 minutes and active signals at least 75 degrees, join `ops_pg.operations.assets`, `ops_mysql.operations.service_events` and `ops_mongo.operations.asset_signals` on `asset_id`. Show region, count of matching records as `evidence_count` and sum of event cost as `total_cost`, ordered by region.
3. Delete all rows from `ops_pg.operations.assets`.
4. Find expensive service events in `ops_mysql.operations.service_events`.

## Five-minute demo script

1. Introduce the operations use case and three independently managed data sources. Explain why a manual cross-source script becomes repetitive when analysts ask new questions.
2. Open the catalog. Point to the database alias, schema, table and typed columns. Explain that metadata discovery happens for configured sources at startup.
3. Choose the three-source operations example. Explain that an equality join combines matching asset IDs and that WHERE restricts individual records. Run the query and inspect the 139 evidence rows.
4. Open the plan and compare baseline and optimized modes. Show equivalent results and explain emitted rows/cells, intermediate rows and latency. The current run will vary from recorded measurements.
5. Run the grouped example. Explain why four region totals summarize 139 combinations and distinguish aggregation from projection.
6. Ask the AI a fully specified operations question. Review its generated SQL, then submit it. Explain the validator and human review boundary.
7. Show job history, cancellation and plan metrics. End with the single-coordinator tradeoff and the next scale design.

The [captioned workbench recording](../evidence/workbench-demo.webm) shows the real hosted synthetic data, the four grouped results and the matching-digest comparison. The [comparison screenshot](../evidence/workbench-comparison.png) shows the three-source SQL and scan metrics from a separate browser acceptance run. The recording is silent. Use the script above for an interview narration and share the reviewer credential privately.

### Resume wording

- Developed a Java 21 federated SQL engine with Spring Boot, supporting PostgreSQL, MySQL-compatible TiDB and MongoDB through runtime schema discovery, typed connectors and custom relational operators.
- Implemented predicate/projection pushdown, bounded concurrent execution and range-partitioned historical joins, verifying 4,162 exact output rows across 302,551 Olist source records under a 192 MiB JVM heap cap.
- Built a durable PostgreSQL job lifecycle with transactional admission, idempotency, cancellation, owner isolation, paginated results and crash recovery, validated through automated integration and browser checks.
- Integrated a schema-grounded AI SQL proposal loop with deterministic validation, bounded repair and user review, deployed the full-stack demo on free cloud services.

Use only claims you personally understand. Be transparent about AI-assisted development and be ready to reproduce or modify the implementation. Explain actual design choices, experiments and limitations in your own words.
