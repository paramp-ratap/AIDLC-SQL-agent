# Inception decision and verified engineering foundation

Status: decision-ready planning baseline, 19 December 2026. The user has software experience and is new to Java. Application implementation begins only after this foundation is understood. The project has completed environment setup and data inspection; no query engine, scheduler, AI agent, performance result or public deployment exists yet.

## 1. Project verdict and product hypothesis

Continue with a **workload-aware federated query engine in Java, with a schema-grounded natural-language interface**. The engineering problem is to execute useful read-only queries over independently owned data sources while preserving result correctness, limiting unnecessary source transfers, and handling resource contention and failures predictably. A support or data-platform engineer can investigate an issue without manually writing and combining several data-source-specific scripts. Operators can inspect what was queried, rows transferred, cost estimates, queue behavior and failures.

The target is a portfolio-quality, limited-SQL, single-coordinator engine with reproducible measurements. It is a learning implementation grounded in production designs, independent from the commercial offerings. The proposed combination is not a novel research result. Its differentiator for SDE interviews is ownership of the core implementation, a transparent baseline, realistic failure handling, and defensible evidence.

### Evidence and competitors

| Reference | Relevance to our decision |
|---|---|
| [Shopify's Trino engineering case](https://shopify.engineering/faster-trino-query-execution-infrastructure) | Interactive query performance and scaling are real engineering problems. |
| [Airbnb workload management presentation](https://www.youtube.com/watch?v=qZejzyxT2fo) | Large queries and mixed workloads can degrade service; scheduling matters. |
| [Google BigQuery federation limitations](https://docs.cloud.google.com/bigquery/docs/federated-queries-intro) | Remote database performance, source contention and type compatibility constrain federation. |
| [Trino pushdown](https://trino.io/docs/current/optimizer/pushdown.html) and [resource groups](https://trino.io/docs/current/admin/resource-groups.html) | Existing systems already implement filtering, projection and query admission. These are engineering references and existing alternatives. |
| [Apache Calcite](https://calcite.apache.org/docs/adapter) | Existing SQL parser, adapter and planning framework; we use the parser/binding capability and own a deliberately constrained physical implementation. |
| [Trino client ecosystem](https://trino.io/ecosystem/client-application) and [Otterstax](https://otterstax.com/ai-agents) | Agent-to-federation connectivity already exists; a generic LLM-to-SQL interface would be a weak differentiator alone. |
| [Stripe reconciliation example](https://support.stripe.com/questions/payout-reporting-options?locale=en-GB) | Alternative project considered. Business objective is clear, but actual payout reconciliation requires settlement/bank and refund/fee records that the Olist dataset does not provide. A reconciliation engine remains a possible separate future project. |

Federation is appropriate for investigations and exploratory questions across data sources whose records need to remain independently accessible. Repeated heavy analytical workloads may be better served by an existing warehouse; a simple application sharing one PostgreSQL database could use ordinary SQL. We will explicitly test the cost of federation and source protection, including situations where an optimization has little benefit. A small portfolio engine is not intended to outperform Trino, BigQuery or a centralized database generally.

## 2. Concrete demonstration workload and actual data

### Operational investigation

Use historical marketplace orders to investigate delivered orders that arrived after their estimated delivery date, have an associated positive recorded payment, and received at least one review rated 1 or 2. The result includes specific payment and review evidence rows. A human user can inspect the orders and associated evidence.

The public Olist files are a single published historical corpus (2016–2018). We deliberately partition its related tables into independent database services to reproduce a heterogeneous enterprise topology. Olist's actual database topology is unknown. The data provides historical examples of delivery delays, payment records and customer reviews; it does not prove a current support ticket, settlement, refund or fraud. This is a reproducible simulation of an operational investigation, not a claim of live business use.

### Dataset verified locally

The official Kaggle MCP endpoint was called with the token stored in Windows to inspect metadata and fetch the version-pinned Olist archive. The metadata returned `CC-BY-NC-SA-4.0`. The archive was downloaded and inspected using Python's standard CSV and ZIP libraries. [Provider data card](https://www.kaggle.com/datasets/olistbr/brazilian-ecommerce). The local download is for personal noncommercial evaluation and is ignored by Git; a generated synthetic demo will be used on public hosting.

| Property | Observed value |
|---|---|
| Dataset | `olistbr/brazilian-ecommerce`, version 2 |
| Archive | `datasets/raw/olist-v2.zip` (local only) |
| Bytes | 44,717,580 |
| SHA-256 | `967e41e04fc306fe604e2a693f488995a8b41e5047418f8a5c8e4abd6deca784` |
| Orders | 99,441 |
| Order payments | 103,886 |
| Order reviews | 99,224 |
| Order items | 112,650 |
| Customers | 99,441 |
| Products | 32,951 |
| Sellers | 3,095 |
| Geolocation | 1,000,163 |
| Category translations | 71 |

### Data quality findings relevant to implementation

| Check against the exact downloaded archive | Result |
|---|---:|
| Distinct order identifiers | 99,441 |
| Orders with multiple payment rows | 2,961 |
| Duplicate payment keys `(order_id, payment_sequential)` | 0 |
| Review identifiers occurring multiple times | 789 |
| Orders with multiple review rows | 547 |
| Orders with multiple item rows | 9,803 |
| Orphan payment order identifiers | 0 |
| Orphan review order identifiers | 0 |
| Orders without a customer delivery timestamp | 2,965 |
| Delivered orders (status field) | 96,478 |

These observations drive concrete requirements. A payment record's composite key is preserved. Multiple payment/review records can legitimately multiply joined results; our hash join preserves SQL bag semantics. `review_id` is not unique in this snapshot, so each source review row gets a deterministic unique `record_id` derived from its 1-based CSV record ordinal when loading this version, and the source `review_id` is retained as a separate field. Missing delivery times become NULL. We compare calendar dates using the date part of the original local timestamps, documented without claiming an unprovided timezone. Money is decoded as BigDecimal with fixed-point precision. Monetary data is BRL.

## 3. First query and expected outputs

Only a small set of data fields is needed to demonstrate the domain. The importer maps timestamps' date parts into `delivered_date` and `estimated_delivery_date` (DATE). The query deliberately asks for *positive recorded payment rows*; an amount above zero does not prove a transaction was fully settled.

### First two-source query (MVP feasibility)

```sql
SELECT o.order_id, p.payment_seq, p.amount
FROM pg.commerce.orders AS o
JOIN mysql.billing.payments AS p ON o.order_id = p.order_id
WHERE o.status = 'delivered'
  AND o.delivered_date > o.estimated_delivery_date
  AND p.amount > 0
ORDER BY o.order_id, p.payment_seq
```

Expected from independent inspection of the exact CSVs: **6,786 evidence pairs**. Total before sorting and presentation limits. If the initial query subset supports only literal comparisons, the first operator test executes an explicit typed comparison expression or locally filters dates; eventual v1 SQL must represent the same meaning. The source/dialect pushdown for date-column comparisons is enabled only after validating semantics.

### Three-source showcase after the core milestone

```sql
SELECT o.order_id, p.payment_seq, r.record_id, p.amount, r.rating
FROM pg.commerce.orders AS o
JOIN mysql.billing.payments AS p ON o.order_id = p.order_id
JOIN mongo.feedback.reviews AS r ON o.order_id = r.order_id
WHERE o.status = 'delivered'
  AND o.delivered_date > o.estimated_delivery_date
  AND p.amount > 0
  AND r.rating <= 2
ORDER BY o.order_id, p.payment_seq, r.record_id
```

Observed expected population for the exact CSV snapshot (independent Python inspection):

| Metric | Expected value |
|---|---:|
| Orders satisfying delivered-and-late predicate | 6,534 |
| Positive payment rows | 103,877 |
| Reviews rated 1 or 2 | 14,575 |
| Returned payment/review evidence pairs | 4,162 |
| Distinct order IDs within the result | 3,985 |
| Candidate orders with more than one returned evidence pair | 131 |
| Unfiltered sum of three relation row counts | 302,551 |
| Sum of relation rows after the individual source predicates | 124,986 |

The two scan populations imply a possible filtering-only reduction of 177,565 adapter-emitted rows (about 58.7%) if every predicate is eligible and all scan operations are fully consumed. This is a **data-derived hypothesis**, not a measured engine performance result or physical database read reduction. We must measure actual connector rows and preserve equal result rows with optimization on and off. The data shows why duplicate handling matters: 4,162 evidence rows and 3,985 distinct orders represent different facts. A user asking for an order count must receive a correctly deduplicated result or an explicit limitation while DISTINCT/appropriate grouping is outside the supported grammar.

### Data sources and public demo

| Environment | Sources | Data |
|---|---|---|
| Tiny automated fixture | PostgreSQL + MySQL (later MongoDB) | Original hand-checkable records and deliberate null/duplicate cases |
| Local historical investigation | PostgreSQL + MySQL + MongoDB | Selected Olist version 2 CSVs, read-only data readers |
| Controlled stress tests | Same, local Docker | Seeded fictional commerce records, selected cardinalities and skew |
| Independent query oracle | One local DuckDB reference snapshot | Exactly the same imported logical rows, all centralized for verification |
| Public portfolio | Neon + TiDB-compatible or PostgreSQL alternative + optional Atlas | Small deterministic original generator, no Olist archive or review text distribution |

TPC-H-derived datasets are an optional second workload for later benchmarking using [DuckDB's documented generator and expected outputs](https://duckdb.org/docs/stable/core_extensions/tpch). The engine's own correctness will be measured on supported SQL with the same data and semantics, not on claimed full TPC-H compliance. No enterprise data or model training is necessary.

## 4. Foundation architecture and ownership

```mermaid
flowchart TD
    Q[SQL or validated AI proposal] --> B[Parse and bind supported SQL]
    B --> L[Typed logical operators]
    L --> P[Baseline or optimized physical plan]
    P --> S[Bounded job coordinator]
    S --> F[Source scans with per-source permits]
    F --> PG[(PostgreSQL orders)]
    F --> MY[(MySQL payments)]
    F --> OP[Streaming filter and local hash join]
    OP --> R[Results and explain evidence]
```

Start with in-memory operator tests, then use independent JDBC databases through a small connector interface, then add SQL parser and public API. First use one coordinator and synchronous query execution; introduce structured cancellation, deadlines and async job scheduling as soon as they have a testable purpose. Avoid distributing computation over multiple processes until the local engine is demonstrably correct. Avoid additional queues, caches, message brokers and AI services until they solve an observed requirement.

| Layer | Technology and responsibility |
|---|---|
| Core language | Java 21 LTS. Use records for immutable small values, collections for algorithms, interfaces for genuinely different connectors, try-with-resources for driver cleanup |
| Build/test | Maven Wrapper, JUnit; version-lock build dependencies. Start pure Java with testable modules |
| HTTP application | Spring Boot compatible with Java 21. Add REST controllers and persistence around core after early operator verification |
| SQL input | Apache Calcite parser; explicit supported AST lowering and binding. Calcite's own general query execution is a reference, not the project's execution backend |
| Source access | PostgreSQL and MySQL official JDBC drivers, bounded connection pools and parameterized filters; Mongo official Java driver later |
| Execution | Our own canonical rows, filter/projection, hash inner equi-join, local aggregation/sort/limit as needed |
| Optimization | Backward field selection and eligible predicate pushdown first; cost estimate and connected join-order selection after three-source correctness |
| Workload controls | Bounded queue, active jobs limit, per-source scan concurrency, resource accounting, cancellation and deadline. Compare under reproducible mixed workloads |
| AI | One schema-grounded agent with catalog and validation tools; bounded re-planning, clarify ambiguity, direct SQL path available independently |
| UI | React/TypeScript workbench after engine works; show query plan, execution counts, results and failure state |
| Infrastructure | Local containers; compact free hosted deployment; Git history, tests and benchmarks |

Java 21 is installed and supported by Spring Boot's documented requirements. [JDK 21 JDBC](https://docs.oracle.com/en/java/javase/21/docs/api/java.sql/java/sql/package-summary.html), [JDK 21 concurrency](https://docs.oracle.com/en/java/javase/21/core/concurrency.html), [Spring Boot compatibility](https://docs.spring.io/spring-boot/system-requirements.html), [Calcite release information](https://calcite.apache.org/downloads/). Pin a compatible stable dependency set during the Maven build spike and record actual resolution results before locking the stack.

## 5. Core algorithm learning and correctness plan

### The first hand-checkable fixture

Orders: A delivered late, B delivered on time, C delivered late, D delivered with missing date, E delivered late without payments. Payments: A has two positive payments; B has one; C has one zero-value and one positive payment; D has one; E has none. Reviews (later): A has two low ratings, C has one high rating, E has one low rating. IDs on a separate injected null-key input exercise SQL null behavior; source PKs remain valid. The small fixture deliberately has known output.

Two-source query returns three payment evidence rows (A twice and C once). Three-source query returns four rows (two payments × two low reviews for A). It excludes B (on time), C (high review), D (NULL date) and E (no payment). Expected rows are enumerated manually before implementing algorithms, then compared automatically against oracle results.

### Implementation concept

For a local hash join, build `Map<OrderKey,List<Row>>` from the smaller eligible relation. Probe with each row from the other relation. If key matches, emit every matching pair; NULL key doesn't match under SQL equality. A map of `key -> one row` would lose repeat payments. Expected time complexity is O(B+P+O) where B is build input, P probe input and O emitted matches. Memory is O(B) plus bounded overhead. The first implementation rejects when its explicit input/memory cap is exceeded. Later it uses batch streaming and measured accounting. A nested-loop fixture baseline with O(B×P) work gives a pedagogical correctness comparison for small inputs; production-style baselines compare full scans versus safe pushdown and reuse the same join implementation.

### Workload-aware design

Separate *query correctness* from *resource admission*. Start with FIFO scheduling, a small bounded waiting queue and global limit, plus per-connector permits. A waiting query can expire by its overall deadline. A running query must stop predictably when a source is unavailable or cancellation is requested. The plan must release pool capacity and never expose partial results as complete. Initial policy is fixed and explainable; compare with a simple source-aware admission rule only when evidence shows contention. Avoid speculative ML cost forecasting. Establish workload protection using a slow-source fault-injection case and a simultaneous quick-source workload in a bounded test environment, and instrument queue delay, active connections, accepted/rejected/cancelled counts, result parity and terminal states.

## 6. First feasibility gate before full construction

This is the main go/no-go checkpoint; it is not completed yet. Target roughly 1–2 weeks for a new Java learner with software experience, adjusted to actual availability and progress. Begin with focused concepts and tests rather than committing to the whole six-to-eight-week plan.

| Unit | We implement | Verify before moving on |
|---|---|---|
| F0 Build and data | Minimal Java/Maven build, JUnit, exact fixture, PostgreSQL and MySQL Compose sources | Java version; fresh build; reproducible seed; expected hand-checked rows; source credentials read-only |
| F1 Operators | Typed values, filter, projection and in-memory inner hash join | Nulls, duplicate multiplicity, decimal behavior, empty inputs, complexity explanation; exact hand-checked results |
| F2 Real federation | Two JDBC scans and cross-source hash join for a fixed typed logical plan | SQL oracle parity on fixture and Olist schema; 6,786 observed historical evidence rows on exact input when unbounded output is permitted; no application-side data loss |
| F3 Minimal SQL and optimization | Calcite AST lowering for selected SELECT/INNER JOIN/WHERE, predicate/projection pushdown, explain metrics | Same query correct in baseline and optimized modes; at least one selective workload shows measured fewer connector-emitted rows; include case where benefit is modest |
| F4 Reliability and admission | Overall deadline, cancellation, bounded queue/active scans and explicit connection cleanup | Source error, slow source, query cancel, overload and concurrent quick query complete or fail according to policy; no leaked connections or false success |

If any test is incorrect or the implementation cannot be understood, narrow or repair that unit before advancing. If a hard limit makes the design impractical, record evidence and reconsider tool choice and scope. Add MongoDB, broader grammar, durable job persistence, cost-based join ordering, hosted UI and agent proposals after this gate. At the gate, write actual resume-ready evidence only for completed units.

## 7. Deployment, constraints and preflight

Observed local readiness: Java/Javac 21.0.13.1; Docker Engine 29.10.2; Compose 5.8.1; Docker reports 16 logical CPUs and 8,149,725,184 bytes of VM memory (about 7.59 GiB). Windows C drive showed approximately 191.7 GiB available. Verified the project Git remote and its project-specific GitHub noreply attribution. Kaggle token is present and authenticated requests to its official MCP endpoint succeeded, including archive download. Current chat does not expose those tools directly, so the preflight used official remote MCP HTTP calls. Neon is linked and `.env.local` is present and ignored; hosted services remain deferred until the engine can exercise them.

Local source preflight: pulled the official `postgres:17` and `mysql:8.4` images, started separate disposable containers with generated temporary passwords, executed `SELECT 1` successfully in each, and stopped both. Cleanup was verified; images remain available. These resolve to PostgreSQL 17.12 (digest `sha256:1b1eb5b6a5814539681da4115da7c68dba070af277f94e0a771b05d3b2ff4b3a`) and MySQL 8.4.13 (digest `sha256:2eefa37102820b382a2655dd5f0d3c237dc9e7101881cf8606f0552b134676ac`). Pin the verified images in the first Compose unit. MongoDB 8.x is deferred until the gate. Full fixture initialization, read-only roles and JDBC driver behavior must still be verified during F0/F2. No paid services are needed for F0–F4.

Free deployment target: one [Render free web service](https://render.com/hosting/java) (512 MB RAM, idle cold starts), [Neon PostgreSQL free plan](https://neon.com/docs/introduction/plans), [TiDB Cloud Starter free quota](https://docs.pingcap.com/tidbcloud/select-cluster-tier/) for MySQL-compatible deployment if connector verification passes, and [MongoDB Atlas Free](https://www.mongodb.com/docs/atlas/reference/free-shared-limitations/) if needed for the three-source demo. Local MySQL remains the verified canonical target; hosted compatibility is a separate check. Validate current quotas and resource provisioning before any deployment. Keep the public dataset small and use one active query, one scan per source, queue length four, page size 50, result cap 1,000, explicit 15-second bound (subject to actual remote latencies) and an initial 16 MiB accounted operator target. Test JVM heap and container memory limits under a 512-MB Docker profile; an initial `-Xmx192m` is a hypothesis, not a guaranteed configuration. Local evaluation can use larger budgets documented separately. Record max observed RSS and heap after actual testing.

The AI provider is intentionally unselected in Inception. User requires zero-cost deployment. When F4 succeeds, inspect available free provider tiers and terms, or a local model for development. Use a swappable adapter only when real integration begins. The public SQL experience remains usable without an AI key and public agent calls are enabled only within a verified free account quota. Never put model or database credentials in a frontend or public repository.

## 8. Evaluation and proof of value

Three separate reports: deterministic correctness, optimization and workload protection, plus later natural-language quality. Compare results using exact decimals, explicit nulls and record-level multiplicity. Use complete sort tie breakers when ordered outputs are checked. Verify each imported source's normalized counts and separately compare to DuckDB. Keep named experiment inputs and data checksum; build a trace that records plan IDs, source rows returned, transferred canonical bytes where measured, queue and execution times, outcome and resource use. Distinguish CSV-derived population counts (available now), planner estimates (future), and measured execution metrics (future). Do not equate emitted row counts with physical storage reads or assert a network-byte reduction if only serialized-row sizes are measured.

Core acceptance: all supported golden cases compare equal; selected Olist query returns the independent expected multiplicity; pushdown demonstrations preserve exact outputs and reduce observed adapter-emitted data for at least one selective query; failure tests terminate correctly and release resources. Advanced stretch: cost-based connected join order, global memory quotas and source-aware admission policies compared to a FIFO baseline under a mixed workload. Demonstrate the engine's constraints and cases that favor central ingestion rather than hiding them.

## 9. Teaching plan for experienced software learner new to Java

Do not repeat programming basics that Jainam already knows. Introduce Java-specific idioms by implementing small, testable tasks: JVM compilation; static types and records; collection APIs; generics; exceptions; resource ownership and try-with-resources; JDBC; JUnit; then standard concurrency constructs. At each unit explain what the design does, its alternative, the code path, actual failures observed and how the tests prove behavior. Ask focused comprehension questions about the implemented component and keep real interview notes. Spring Boot dependency injection and REST lifecycle enter when exposing the engine. AI-DLC provides the artifact/review structure throughout. The [interview handbook](docs/units/18-software-engineering-interviews.md) stores explanations and real outcomes.

## 10. Decision and outstanding facts

The scoped hypothesis is sufficiently grounded to enter the first construction feasibility unit, with known real-world use cases, verified local data and responsive database images. Its commercial differentiation remains unproven, and its deployability/performance cannot be asserted until measured. Before U0, review the hand fixture and lock the supported first features. Outstanding implementation prerequisites are Maven Wrapper and dependency resolution, repeatable Compose source initialization, seed, JDBC read-only role validation, and the independent oracle. Additional cloud provisioning, model provider choice and final UI design are later decisions. No external paid resources are authorized. The existing [technical design](02-technical-design.md) describes the full target architecture; this foundation gate and the measured dataset are the revised entry point.

## Historical setup

- Prepared planning documents, saved user-provided coding guidelines and established a zero-cost public demo target.
- Installed Java 21 and verified `java` and `javac`; installed Docker Desktop and Compose; started its engine and ran a successful `hello-world` container.
- Docker initially failed to pull a test image because the running terminal lacked the newly installed Docker credential helper on PATH. Prepending the installed Docker bin directory in that process allowed the test to pass. Lesson: PATH is inherited when a process starts; installation can change the system setting without refreshing an existing terminal. Retest from a new terminal when environment settings change.
- Configured the official Kaggle MCP endpoint, with authentication pending the user's private token setup. Installed GitHub CLI, initialized a separate project-local repository, and verified the GitHub owner as `jainam2808`. Created its private remote and pushed the initial documentation commit, then checked that GitHub attributed that commit to the intended account.
- Linked the existing Neon project `odd-frog-30378104` in `org-winter-math-96090524` using its official CLI and Codex agent option. The linked branch is `production`. Verified local environment variable names, Git ignore behavior, MCP registration, and the official Neon/Postgres skills. The generated `neon.ts` and npm dependency manifests provide Neon tooling configuration; Java remains the application backend. The secret-bearing `.env.local` and local link file stay outside Git. No application tables or data have been created.
