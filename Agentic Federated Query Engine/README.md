# Agentic Federated Query Engine

Primary portfolio project · Construction · 20 December 2026

Start with the maintained [reading guide](LEARNING-GUIDE.md), which orders all lessons from fundamentals to advanced topics. The [source-code reading course](docs/SOURCE-CODE-READING-GUIDE.md) then guides you through the Java classes, tests, frontend and infrastructure in dependency order.

Start with [What are we building? — 20-point plain-language project explanation](PROJECT-EXPLAINED.md) for the problem, the user, the reason for cross-database querying, and a worked example.

## Project at a glance

- **Backend** — Java 21 and Spring Boot service with durable, owner-scoped query jobs, idempotent admission and paginated results.
- **Engine** — supported read-only SQL across PostgreSQL, MySQL and MongoDB, with runtime schema discovery, pushdown and bounded execution.
- **Verification** — 4,162 exact ordered matches on a historical Olist workload covering 302,551 source records under a 192 MiB JVM heap cap. The hosted synthetic operations demo verifies a separate 139-row result.
- **Project walkthrough** — [system design and measured evidence](docs/units/17-system-design-final-evaluation.md), [demo script and résumé bullets](docs/units/17-system-design-final-evaluation.md#five-minute-demo-script), and [interview course](docs/units/18-software-engineering-interviews.md).

## Live demo

[Watch the captioned demo](docs/evidence/workbench-demo.webm)

![Live workbench comparing baseline and optimized executions](docs/evidence/workbench-comparison.png)

The [live React workbench](https://federate-query-engine.onrender.com) uses Render Free, Neon, TiDB, Atlas and Groq. The reviewer token is supplied privately. The hosted acceptance test returned 139 exact evidence rows and four grouped rows, with the optimized query completing in 4.073 s versus 10.381 s baseline. See the [deployment lesson](docs/units/13-free-cloud-deployment.md) for measurements and architecture.

The subsequent [reliability evaluation](docs/units/14-production-reliability-and-performance.md) measured a 2.024 s optimized median versus 2.927 s baseline across three warmed pairs. Six concurrent clients produced five correct completions and one HTTP 429. Three concurrent duplicate submissions converged on one job. Isolated local network faults and an abrupt process restart verified failed-result isolation, cancellation and the durability of a completed 139-row result. A natural idle wake on Render took 84.434 s and the same persisted result remained retrievable.

<details>
<summary>Implementation history and measurements by milestone</summary>

submitted SQL runs through our parser, binder, predicate/projection optimizer, bounded query scheduler, concurrent JDBC and BSON scans and Java hash joins against local PostgreSQL, MySQL and MongoDB. The three-source historical Olist evaluation processed 302,551 source records using 128 bounded ranges, returned 4,162 ordered evidence rows matching an independent CSV oracle, and measured 58.7% fewer source-emitted rows, 96.0% fewer final intermediate joined rows and a median latency reduction from 4.132 s to 3.415 s in the local selective workload. The experiment completed with a 192 MiB JVM heap cap. The durable Spring Boot REST API now persists job status, plans and row-paginated results in a separate PostgreSQL database. Its historical HTTP benchmark verified the same 4,162 rows and measured median submit-to-success latency of 2.613 s baseline and 2.248 s optimized under the 192 MiB heap cap. Cancellation, bounded admission and abrupt restart recovery passed. A local agent translates natural-language Olist questions into validated SQL with bounded repair. After revising the structured model contract, Qwen3 4B answered all 4 supported development questions exactly and returned no executable SQL for 3 negative requests; the smaller 1.7B model answered 3 of 4 supported requests exactly. The final 4B regression also passed the three re-evaluated holdout cases and one additional negative case, for seven exact supported and four no-SQL negative cases across the two curated suites. The 4B model generated the complete 4,162-row three-source result. The local API now requires a bearer token and persists job ownership, with two-user isolation verified across status, plan, results and cancellation. The protected catalog median was 14.113 ms (8.602 ms on a separate repeat) versus the preceding anonymous catalog median of 15.266 ms in sequential local samples; this is a workload measurement rather than isolated security overhead. Unit 10 discovers 12 readable relations with 57 columns across six configured logical source aliases. The expanded Olist item query returned 2,786 exact rows, and an unrelated IT operations query returned 139 exact rows. A new source alias and table were discovered by restarting the same executable with a new configuration. A local-model smoke evaluation over the new domain returned one exact answer out of two; the direct SQL engine matched both independent reference workloads. Unit 11 added bounded grouping and aggregation. The exact Olist grouping returned two summary rows across 4,162 matching combinations, reducing the requested result payload from 255,768 bytes for evidence to 108 bytes for the summary. The optimized Olist aggregation median was 1.944 s versus 2.220 s baseline in the first paired run. The React/TypeScript workbench now exposes the discovered catalog, SQL and AI query flow, asynchronous job monitoring, typed results, plan and performance information, cancellation, owner-scoped history and paired mode comparison. Five real browser scenarios passed, including independent real aggregate results for the Olist and unrelated operations domain, with the local Qwen model also exercised. See the learning path and measured benchmark results below.

</details>

## Executive decision

Build a workload-aware read-only federated SQL engine in Java. It exposes a common interface for independent databases, produces a visible execution plan, and uses our own operators, query planner and bounded scheduler to reduce unnecessary source data transfers and protect sources under contention. An AI assistant translates natural-language requests into validated SQL using schema discovery and bounded correction. Direct SQL remains independently usable. Start with a two-source feasibility gate before expanding the engine.

The target audience is a backend engineer who needs to retrieve a business result from isolated systems without copying entire datasets into a central warehouse. Our portfolio audience is an SDE hiring team looking for implementation depth in algorithms, databases, concurrency, APIs and failure handling.

### Primary problem anchor

Smart India Hackathon 2023 problem SIH1459 concerned unifying retrieval across AICTE databases. Its enterprise information-fragmentation problem is the motivation for our engine. This is an independent portfolio implementation inspired by that challenge. We will use reproducible public and synthetic commerce data because internal AICTE databases are unavailable. We also use the federated-query literature and Trino as technical references.

- [SIH 2023 problem listing, SIH1459](https://www.abesit.in/wp-content/uploads/2023/09/SIH2023-Notice-2.pdf#page=14)
- [Archived full problem description](https://github.com/shirsakm/sih-winner-finder/blob/master/problemStatements.csv)
- [API World & CloudX 2024 Hasura challenge](https://api-world-2024-hackathon.devpost.com/)
- [COST Action federated query hackathon, 2023](https://github.com/MaastrichtU-IDS/federatedQueryKG)

### Why this is a strong SDE project

The core engine has independently testable behavior and performance characteristics. It requires decisions about query semantics, physical operators, memory limits, statistical estimation, connection management, cancellation, isolation and API contracts. The demo makes those decisions visible. AI-DLC provides development traceability; agentic natural-language querying adds a valuable user entry point.

## Planning documents

| Document | Purpose |
|---|---|
| [PROJECT-EXPLAINED.md](PROJECT-EXPLAINED.md) | Plain-language product explanation in 20 points, with a worked query and business context |
| [00-inception-foundation.md](00-inception-foundation.md) | Validated product decision, actual Olist data, workload, first feasibility gate and free deployment constraints |
| [01-product-and-data.md](01-product-and-data.md) | User experience, requirements, data mapping, sample queries and acceptance |
| [02-technical-design.md](02-technical-design.md) | Architecture, SQL semantics, algorithms, API, execution lifecycle and safeguards |
| [03-build-and-evaluation.md](03-build-and-evaluation.md) | Development units, AI-DLC milestones, verification, benchmarks, deployment and portfolio evidence |

## Implementation learning path

| Lesson | Topics and evidence |
|---|---|
| [01 — Java core and JDBC](docs/units/01-java-core-and-jdbc.md) | Java basics, immutable rows, SQL truth, hash joins, real database connectors |
| [02 — SQL parser and planner](docs/units/02-sql-parser-and-planner.md) | Abstract syntax trees, semantic binding, catalog, validated plans and execution |
| [03 — Query optimization](docs/units/03-query-optimization.md) | Predicate and projection pushdown, correctness, actual paired benchmark and raw samples |
| [04 — Concurrent execution and resource management](docs/units/04-concurrent-execution-and-resources.md) | Threads, executors, queues, deadlines, cancellation, row byte budgets, actual JDBC and mixed-workload benchmarks |
| [05 — Large-scale historical Olist execution](docs/units/05-olist-large-scale-execution.md) | Validated ingestion, indexed range partitioning, smaller-side hash join, bounded global top-K, CSV oracle and historical benchmark |
| [06 — MongoDB and three-source federated SQL](docs/units/06-mongodb-three-source-federation.md) | BSON, document identity, typed MongoDB adapter, connected join graph, observed-cardinality join planning, three-source CSV oracle and actual benchmarks |
| [07 — Spring Boot, REST API and persistent jobs](docs/units/07-spring-boot-api-and-persistent-jobs.md) | Dependency injection, HTTP contracts, durable queue, transaction safety, pagination, cancellation, crash recovery and actual API benchmark |
| [08 — Agentic AI query planning](docs/units/08-agentic-ai-query-planning.md) | Local open-weight inference, catalog discovery, constrained proposals, validator feedback, intent and safety evaluation |
| [09 — Authentication and API security](docs/units/09-authentication-and-api-security.md) | Opaque bearer tokens, stateless Spring Security, persistent user/job isolation and measured HTTP overhead |
| [10 — Dynamic database catalog and schema discovery](docs/units/10-dynamic-catalog-and-schema-discovery.md) | Configured runtime JDBC/MongoDB metadata, type mapping, expanded real Olist and unrelated operations queries |
| [11 — SQL aggregation and grouping](docs/units/11-sql-aggregation-and-grouping.md) | GROUP BY, COUNT/SUM/AVG/MIN/MAX, HAVING, typed hash aggregation, resource limits and independent benchmarks |
| [12 — Interactive React query workbench](docs/units/12-react-query-workbench.md) | React/TypeScript API client, schema explorer, SQL/AI editor, async jobs, typed results, plan/metrics, comparison and live browser tests |
| [13 — Free cloud deployment](docs/units/13-free-cloud-deployment.md) | Docker release packaging, free-tier deployment, three actual hosted databases and measured HTTPS verification |
| [14 — Production reliability and performance](docs/units/14-production-reliability-and-performance.md) | Repeated hosted benchmarks, concurrent admission, idempotency, deadlines, source failures, cancellation and crash recovery |
| [15 — Automated integration tests and CI/CD](docs/units/15-github-actions-ci-cd.md) | GitHub Actions, isolated real database fixtures, production image and browser checks, test reports and verified release delivery |
| [16 — Professional workbench and interactive demo](docs/units/16-professional-workbench-demo.md) | Catalog-aware example cards, execution evidence, history filtering and responsive comparison |
| [17 — System design and engineering evaluation](docs/units/17-system-design-final-evaluation.md) | Sequence diagrams, actual benchmark and hosted AI evidence, failure model and scaling questions |
| [18 — Software engineering interview course](docs/units/18-software-engineering-interviews.md) | Java, data structures, database internals, API reliability, system design and ownership questions |
| [19 — Bounded spill-to-disk hash joins](docs/units/19-spill-hash-join.md) | Temporary build-index partitions and measured size/latency tradeoffs |
| [20 — Multiple execution workers](docs/units/20-multiple-execution-workers.md) | Shared PostgreSQL queue, process isolation, crash expiry and real multi-JVM benchmark |
| [21 � Fenced crash retries](docs/units/21-fenced-crash-retries.md) | One bounded retry, atomic publication and measured recovery |
| [22 � Worker monitoring and warm crash recovery](docs/units/22-worker-monitoring.md) | Owner-scoped job metrics and warm-worker crash measurements |
| [23 � Worker heartbeats and process health](docs/units/23-worker-heartbeats.md) | Per-process heartbeat status and real crash detection benchmarks |
| [Local setup and benchmark commands](infra/README.md) | Reproduce real PostgreSQL/MySQL fixtures, tests and both benchmark suites |
| [Coding guidelines](CLAUDE.md) | Project implementation and verification principles |

## Target release in one diagram

```mermaid
flowchart TD
  U[SQL editor or natural-language question] --> A[API gateway and query admission]
  A --> N{Input type}
  N -->|Natural language| L[AI planner with catalog tools]
  N -->|SQL| V[Parse and bind]
  L --> V
  V --> P[Logical and physical planning]
  P --> E[Bounded asynchronous execution]
  E --> PG[(PostgreSQL)]
  E --> MY[(MySQL)]
  E --> MO[(MongoDB)]
  E --> J[Join, filter and aggregate operators]
  J --> R[Results, plan, timing and evidence]
```

## Principal decisions proposed for design approval

| Topic | Decision |
|---|---|
| Core | Java 21 and Maven Wrapper; core operators verified in plain Java first, then Spring Boot for the HTTP application; pin compatible dependencies in the build spike |
| SQL | Apache Calcite parser and validated, explicitly supported relational subset; implement our own physical execution and optimizer rules |
| Sources | PostgreSQL, MySQL and MongoDB verified locally, with Neon, TiDB and Atlas verified on the hosted synthetic workload |
| Architecture | Single coordinator with concurrent bounded workers for initial release; separate worker processes are an optional later distributed-compute milestone |
| Demo data | Verified local Olist version 2 for noncommercial evaluation; deterministic original synthetic data for public demo; TPC-H-derived workload as an optional later benchmark |
| Storage | PostgreSQL metadata/job persistence and bounded indexed result rows; avoid adding Redis until profiling justifies it |
| Frontend | Lightweight React/TypeScript workbench; prioritize reliable API and explainability |
| Agent | Provider-independent tool-calling adapter, schema selection and bounded retries |
| Distribution | Docker Compose locally, then a free-tier public demo with a single coordinator and isolated database services. Hosting and model usage must stay within free quotas. |

Jainam has chosen this as the only active portfolio project. AI-DLC remains the development methodology for this engine. The separate software change intelligence project is deferred. Jainam wants explanations of architectural decisions, data structures, code and verification at each milestone so the finished work can be understood and discussed independently.

The initial coordinator is a federated query engine accessing multiple independent databases concurrently. We will only call its execution itself distributed in portfolio materials if separate workers and their coordination are actually implemented and tested.

## Definition of finished

A reviewer can open a deployed demo, run direct SQL and natural-language queries against connected sources, inspect validated SQL and execution plans, observe optimized versus baseline runs, reproduce the system locally with seeded data, see failures and cancellation handled, and inspect documented correctness/performance evidence. Results and performance claims must come from recorded runs. Submitted two- and three-source SQL, physical scan optimization, local bounded workload admission, concurrent JDBC cancellation, native MongoDB reads and both historical Olist queries have passed verification. The local durable job/result API, overload handling, pagination, restart recovery and natural-language planning regression have also passed verification. Two-user API authentication, persistent job authorization and authenticated historical execution have also passed local verification. Runtime source configuration, metadata discovery, a new actual Olist relation and unrelated synthetic operations queries now passed exact result verification. Bounded SQL aggregation and grouping now pass exact verification across both domains, including all 99,441 historical orders. The React workbench now passes real browser tests for authenticated direct SQL, AI proposal review, durable jobs, pagination, cancellation, plans and comparisons across both domains. The release image now passes exact three-source browser checks under a 512 MiB container limit, including a mixed run on actual Neon source and metadata databases. The free hosted demo passed its final HTTPS verification in Unit 17. Arbitrary large-data streaming and advanced scheduling remain outside the implemented scope.

