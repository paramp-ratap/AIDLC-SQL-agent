# Start here — the project reading guide

This is the maintained index for Jainam's learning path. Start with the product, then follow the implementation units in order. Each unit explains concepts, Java code, design choices, actual verification, performance measurements and interview questions. New units must be added here and to the README when they are completed.

**[Source-code reading course — Java and backend engineering](docs/SOURCE-CODE-READING-GUIDE.md)** gives the exact file-by-file reading order for the 53 production Java classes, their tests, frontend, data setup, cloud deployment and CI. Read it alongside the unit lessons. The project source includes explanatory learning comments.

## Phase 1 — Understand the project

| Order | Read | What you will understand |
|---|---|---|
| 1 | [Project explained in 20 points](PROJECT-EXPLAINED.md) | The problem, users, business use case, and what a federated engine does |
| 2 | [Project scope and Trino/BigQuery comparison](PROJECT-SCOPE-AND-QUERY-ENGINES.md) | What our data actually contains, current limits, real query examples and how mature engines compare |
| 3 | [Project foundation](00-inception-foundation.md) | Why we selected the project and its engineering value |
| 4 | [Product and data](01-product-and-data.md) | Olist, source databases and business questions |
| 5 | [Technical design](02-technical-design.md) | Architecture and components |

## Phase 2 — Learn the implementation in order

| Unit | Read | Concepts |
|---|---|---|
| 01 | [Java fundamentals and JDBC](docs/units/01-java-core-and-jdbc.md) | Java, classes, database connections and hash joins |
| 02 | [SQL parser and query planner](docs/units/02-sql-parser-and-planner.md) | How a SQL query becomes executable work |
| 03 | [Query optimization](docs/units/03-query-optimization.md) | Predicate/projection pushdown and measured performance |
| 04 | [Concurrent execution and resource management](docs/units/04-concurrent-execution-and-resources.md) | Threads, executors, queues, cancellation and deadlines |
| 05 | [Large-scale Olist execution](docs/units/05-olist-large-scale-execution.md) | Partitioning, indexing and bounded memory |
| 06 | [MongoDB and three-source federation](docs/units/06-mongodb-three-source-federation.md) | BSON, NoSQL, adapters and multi-source joins |
| 07 | [Spring Boot and persistent query jobs](docs/units/07-spring-boot-api-and-persistent-jobs.md) | REST, dependency injection, transactions and restart recovery |
| 08 | [Agentic AI query planning](docs/units/08-agentic-ai-query-planning.md) | LLMs, local models, generation, validation and correction |
| 09 | [Authentication and API security](docs/units/09-authentication-and-api-security.md) | Bearer tokens, Spring Security, identity, job ownership, API protection and measured overhead |
| 10 | [Dynamic database catalog and schema discovery](docs/units/10-dynamic-catalog-and-schema-discovery.md) | Runtime metadata, source routing, schema mapping, Olist expansion and unrelated business domain |
| 11 | [SQL aggregation and grouping](docs/units/11-sql-aggregation-and-grouping.md) | Hash aggregation, SQL null semantics, exact decimal totals, bounded state and actual benchmarks |
| 12 | [Interactive React query workbench](docs/units/12-react-query-workbench.md) | React, TypeScript, asynchronous durable jobs, API security, UI state, real browser verification and comparison |
| 13 | [Free cloud deployment](docs/units/13-free-cloud-deployment.md) (complete, live and verified) | Docker packaging, free-tier architecture, source credentials, memory constraints, cloud database provisioning and real release verification |
| 14 | [Production reliability and performance evaluation](docs/units/14-production-reliability-and-performance.md) | Repeated hosted latency, concurrent admission, idempotency, deadlines, fault injection and durable restart recovery |
| 15 | [GitHub Actions CI/CD](docs/units/15-github-actions-ci-cd.md) | Clean CI runners, automated Java and database tests, production Docker verification, artifact reports and exact-commit delivery |
| 16 | [Professional workbench and interactive demo](docs/units/16-professional-workbench-demo.md) | Catalog-aware examples, controlled React state, responsive UI and evidence-based comparisons |
| 17 | [System design and final engineering evaluation](docs/units/17-system-design-final-evaluation.md) | Architecture, request lifecycle, benchmark interpretation, hosted acceptance and AI evaluation |
| 18 | [Software engineering interview course](docs/units/18-software-engineering-interviews.md) | 40 core questions with follow-ups, a unit-by-unit Q&A bank, coding exercises and mock rounds |
| 19 | [Bounded spill-to-disk hash joins](docs/units/19-spill-hash-join.md) | Partition layout, resource bounds, spill benchmark and interview follow-ups |
| 20 | [Multiple execution workers](docs/units/20-multiple-execution-workers.md) | Shared PostgreSQL admission, cross-process cancellation, crash expiry and measured throughput |
| 21 | [Fenced crash retries](docs/units/21-fenced-crash-retries.md) | Renewable leases, attempt fencing, crash recovery benchmarks and interview follow-ups |
| 22 | [Worker monitoring and warm crash recovery](docs/units/22-worker-monitoring.md) | Queue latency, retry and failure counters, and recovery with an already-running worker |
| 23 | [Worker heartbeats and process health](docs/units/23-worker-heartbeats.md) | Operator registry, heartbeat expiry and measured worker-death detection |

## Phase 3 — Run the project

- [Live free cloud workbench](https://federate-query-engine.onrender.com) (requires reviewer token)
- [Free cloud deployment and verification runbook](infra/cloud/README.md)
- [Local setup and execution instructions](infra/README.md)
- [Build and evaluation strategy](03-build-and-evaluation.md)
- [Project README and implementation progress](README.md)

## Phase 4 — Interview preparation

1. [Unit 17 system design and verification](docs/units/17-system-design-final-evaluation.md) — draw the request path and practice explaining the verified claims.
2. [Unit 18 interview course](docs/units/18-software-engineering-interviews.md) — work through seven interviewer perspectives, then do the timed exercises and mock loop.
3. [Portfolio walkthrough and resume wording](docs/units/17-system-design-final-evaluation.md#five-minute-demo-script) — rehearse the live demo and choose claims you can defend.

- [GitHub repository and commit history](https://github.com/jainam2808/agentic-federated-query-engine)

## Where to start today

Read [Project explained in 20 points](PROJECT-EXPLAINED.md) first, then [Project scope and query engines](PROJECT-SCOPE-AND-QUERY-ENGINES.md). Explain the following in your own words before attempting the Java code.

1. What problem does our project solve?
2. Who needs it?
3. Why can a person express a cross-system question in one SQL query?
4. How does the query travel through the engine?
5. Where does AI fit, and what does the SQL engine itself do?

After these, proceed from Unit 01 through the completed units. When studying an individual unit, run its verification command, inspect the source files it references, and practice its interview questions. The project's learning index is the single entry point for future milestones.

## Implementation follow-up

- [Cancellation inside hash joins](docs/units/04-concurrent-execution-and-resources.md#cooperative-cancellation-inside-hash-joins) explains how ordinary and historical joins observe cancellation and deadlines during CPU work.
