# Source-code reading course — Java and backend engineering

This companion to [LEARNING-GUIDE.md](../LEARNING-GUIDE.md) tells you which source file to open first and why. You already know programming basics, so learn Java syntax in context and gradually trace the complete application. Read the related Unit lesson before opening its files. The comments in the source explain the purpose of each file and selected critical implementation steps. Read actively, run small examples and explain each stage aloud.

## Before coding

- Read [Project explained in 20 points](../PROJECT-EXPLAINED.md), [project scope and query engines](../PROJECT-SCOPE-AND-QUERY-ENGINES.md), and [Java fundamentals lesson](units/01-java-core-and-jdbc.md).
- Open [backend/pom.xml](../backend/pom.xml). Maven downloads dependencies and runs build phases. Java 21 compiles source into JVM bytecode. A JAR packages compiled classes and resources. Spring Boot repackages the JAR so it can run as a service.
- Open [application.properties](../backend/src/main/resources/application.properties), [catalog.json](../backend/src/main/resources/catalog.json), and [local setup](../infra/README.md) when you reach databases. Credentials are supplied through the environment.

## Java language primer

| Concept | What it means in this project |
|---|---|
| Package and imports | A package groups related classes, while imports make types available by simple names. |
| Class and object | A class declares fields and methods. An object is an instance with its own state. |
| Constructor | Initializes an object and can validate required inputs. |
| static | Belongs to the class, such as a utility method or the main entry point. |
| final | Prevents reassignment of a variable or field, or inheritance from a final class. A final reference can still refer to a mutable object. |
| Record | A concise data carrier with generated accessors and value equality. Its members may need defensive copies for immutability. |
| Interface | A contract implemented by different classes. SourceReader and PlanningModel are examples. |
| Generics | List<Row> restricts elements to Row at compile time. Map<K,V> maps keys to values. |
| Enum and sealed interface | Limit the possible values or implementations, helping enforce SQL truth and plan shapes. |
| Exceptions | Checked exceptions like SQLException must be handled or declared. Runtime exceptions can propagate without an explicit declaration. |
| try-with-resources | Automatically closes AutoCloseable resources even if an exception occurs. JDBC and MongoDB use it. |
| Lambda and method reference | Express a small function as a value, such as mapping ResultSet rows or passing an environment lookup. |
| Thread, Future and executor | A thread executes work; a Future tracks an asynchronous result; an executor controls scheduling. |
| synchronized and volatile | Synchronization protects a critical section. Volatile ensures visibility of writes across threads. |
| BigDecimal | Exact decimal arithmetic represents monetary amounts without binary floating-point rounding. |

## Read each production Java file in this order

### 1. Java fundamentals and the first in-memory query

Read Row before operators. Practice constructing rows, inspecting values and writing a join by hand. Trace the effect of SQL NULL and duplicate join keys.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [Row.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/Row.java) | Start here. A Java record packages immutable values with generated accessors; the constructor protects the row from mutable input. Canonical scalar types make comparisons and joining consistent across JDBC and BSON. |
| 2 | [SqlTruth.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/SqlTruth.java) | SQL uses TRUE, FALSE and UNKNOWN because NULL represents missing information. An enum limits values to the three legal states; WHERE retains only TRUE. |
| 3 | [SqlComparison.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/SqlComparison.java) | Centralizes comparisons across canonical Java scalar values. SQL NULL and numeric precision must be handled consistently, especially when comparing results from different databases. |
| 4 | [RelationalOperators.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/RelationalOperators.java) | Implements coordinator-side filtering, projection, ordering and limits over rows. Each operator is a separate transformation; plan column positions connect these methods to the SQL planner. |
| 5 | [HashJoin.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/HashJoin.java) | A hash join indexes the smaller input by key and probes with the other input; duplicate matching keys must retain all matching rows. Logical output column order stays stable even when the physical build side changes. |
| 6 | [RowBudget.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/RowBudget.java) | Tracks an estimated byte budget as rows are accepted. A size estimate guards memory even when a small number of unusually large rows arrives; it is not JVM heap measurement. |

### 2. Small runnable demonstrations

First read the in-memory investigation, then replace its fixtures with JDBC. SqlQueryDemo introduces the general query path. The connector and planner details follow.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [LateDeliveryInvestigation.java](../backend/src/main/java/io/github/jainam2808/fqe/demo/LateDeliveryInvestigation.java) | Expresses fixed late-delivery investigation logic using reusable relational operators. The same condition and join behavior can be verified with in-memory and JDBC inputs. |
| 2 | [LateDeliveryDemo.java](../backend/src/main/java/io/github/jainam2808/fqe/demo/LateDeliveryDemo.java) | A minimal executable Java demonstration uses hand-checkable rows to explain cross-system joining before live connector complexity. The main method is the JVM entry point. |
| 3 | [JdbcLateDeliveryDemo.java](../backend/src/main/java/io/github/jainam2808/fqe/demo/JdbcLateDeliveryDemo.java) | Runs the fixed investigation against independent real database fixtures. Connection settings and credentials come from the environment; checked SQL exceptions make I/O failure explicit. |
| 4 | [SqlQueryDemo.java](../backend/src/main/java/io/github/jainam2808/fqe/demo/SqlQueryDemo.java) | Demonstrates the full submitted-SQL path through planning and execution. Compare its entry point with LateDeliveryDemo to see how a fixed investigation becomes reusable query processing. |

### 3. Catalog and query planning

Learn classes, constructors, final fields, collections and Optional. Draw logical and physical table names.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [SourceTable.java](../backend/src/main/java/io/github/jainam2808/fqe/catalog/SourceTable.java) | Describes a relation, backend and ordered typed columns. Metadata is immutable, and logical table names identify configured sources independently of database-specific physical identifiers. |
| 2 | [SourceCatalog.java](../backend/src/main/java/io/github/jainam2808/fqe/catalog/SourceCatalog.java) | Builds an immutable catalog snapshot with name lookup and stable iteration order. Optional represents a lookup that may have no matching table. |

### 4. SQL binding and scan optimization

Trace an example SELECT from Calcite syntax tree to validated column positions, then compare baseline and optimized scans.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [SqlValidationException.java](../backend/src/main/java/io/github/jainam2808/fqe/sql/SqlValidationException.java) | Represents rejected or unsupported SQL. Validation fails before query execution so invalid user input does not reach source connectors. |
| 2 | [QueryPlan.java](../backend/src/main/java/io/github/jainam2808/fqe/sql/QueryPlan.java) | An immutable record represents validated logical operations. Nested records and sealed interfaces describe table references, column references, literals and conditions with explicit allowed shapes. |
| 3 | [AggregationPlan.java](../backend/src/main/java/io/github/jainam2808/fqe/sql/AggregationPlan.java) | Represents grouping and aggregate expressions as positional slots. Binding once lets the executor accumulate groups and project results in the requested order. |
| 4 | [SourceScan.java](../backend/src/main/java/io/github/jainam2808/fqe/sql/SourceScan.java) | A record specifies one source-local scan and optional historical partition. It contains projected column positions and supported predicates rather than an arbitrary user-supplied SQL string. |
| 5 | [SqlPlanner.java](../backend/src/main/java/io/github/jainam2808/fqe/sql/SqlPlanner.java) | Parses SQL through Calcite, validates supported syntax and resolves names against discovered metadata. Binding transforms identifiers into typed column positions, so execution does not repeatedly resolve SQL strings. |
| 6 | [ScanPlanner.java](../backend/src/main/java/io/github/jainam2808/fqe/sql/ScanPlanner.java) | Derives the physical fields and safe source predicates from the bound logical plan. Baseline and optimized modes must retain equivalent SQL semantics; residual filters remain in the coordinator. |

### 5. Database connectors

Study try-with-resources, checked SQLException, prepared statements, JDBC metadata, Mongo cursors, BSON types and adapter interfaces.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [JdbcRowReader.java](../backend/src/main/java/io/github/jainam2808/fqe/connector/JdbcRowReader.java) | Uses JDBC statements and result sets to read canonical rows. Try-with-resources closes JDBC handles even on exceptions; bound parameters keep values separate from SQL syntax. |
| 2 | [JdbcSourceQuery.java](../backend/src/main/java/io/github/jainam2808/fqe/connector/JdbcSourceQuery.java) | Translates a validated physical scan into database-specific SQL and parameters. Identifier handling and parameter binding preserve source dialect correctness and safe predicate pushdown. |
| 3 | [JdbcFixtureSources.java](../backend/src/main/java/io/github/jainam2808/fqe/connector/JdbcFixtureSources.java) | Routes JDBC reads using the logical source alias. It adapts the common SourceReader contract to PostgreSQL and MySQL connection settings. |
| 4 | [JdbcCatalogDiscovery.java](../backend/src/main/java/io/github/jainam2808/fqe/connector/JdbcCatalogDiscovery.java) | Reads JDBC database metadata to discover configured relations and typed columns. The catalog mapping controls which fields the planner understands. |
| 5 | [MongoCatalogDiscovery.java](../backend/src/main/java/io/github/jainam2808/fqe/connector/MongoCatalogDiscovery.java) | Discovers schema from enforced collection validators. Exact-name metadata filters are compatible with Atlas Free; typed metadata avoids guessing field types from samples. |
| 6 | [MongoFixtureSources.java](../backend/src/main/java/io/github/jainam2808/fqe/connector/MongoFixtureSources.java) | Adapts MongoDB BSON documents and cursors to canonical rows. It translates supported predicates, limits and projection, checks cancellation and closes resources reliably. |
| 7 | [ConfiguredSources.java](../backend/src/main/java/io/github/jainam2808/fqe/connector/ConfiguredSources.java) | Loads an operator-provided configuration and resolves credentials separately. It constructs readers and a shared catalog snapshot at startup, so query execution operates on discovered source metadata. |

### 6. Execution, aggregation and concurrency

Follow the SourceReader contract into scan scheduling, hash joins, grouping, cancellation and actual worker exit. Draw the lifecycle of a Future and understand thread safety before running large benchmarks.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [QueryLimitExceededException.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/QueryLimitExceededException.java) | An unchecked exception communicates a resource-budget violation up the execution stack. The job layer converts the failure into a terminal outcome instead of returning incomplete results. |
| 2 | [QueryStoppedException.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/QueryStoppedException.java) | Carries the reason execution stopped, such as cancellation or timeout. The coordinator uses this typed reason to distinguish normal lifecycle outcomes from connector failures. |
| 3 | [QueryControl.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/QueryControl.java) | Shares a monotonic deadline and cancellation reason among query and source workers. Volatile state makes cancellation visible across threads; synchronized registration protects active JDBC statements. |
| 4 | [GroupAccumulator.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/GroupAccumulator.java) | A hash map stores one aggregation state per group key. Incremental accumulation across input partitions avoids retaining all input rows; SQL null and decimal semantics must remain consistent. |
| 5 | [QueryExecutor.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/QueryExecutor.java) | The coordinator executes a validated logical plan using a SourceReader interface. It collects scans, joins rows, applies residual filters and produces projected or aggregated results and metrics. The interface separates algorithm code from database I/O. |
| 6 | [HistoricalExecutor.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/HistoricalExecutor.java) | Partitions historical scans into bounded ranges, combines partial results and maintains global aggregation or ordering. Partition-local correctness alone is insufficient for a global result. |
| 7 | [ConcurrentSourceExecutor.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/ConcurrentSourceExecutor.java) | Owns bounded executor lanes for independent database backends. Futures represent scheduled tasks; the completion queue observes results while latches track actual worker exit before resources are reused. |
| 8 | [QueryService.java](../backend/src/main/java/io/github/jainam2808/fqe/execution/QueryService.java) | Owns admission and in-memory execution handles. Queued jobs and active jobs have separate limits; cancellation and deadlines propagate to scans and completion is coordinated with worker lifecycle. |

### 7. Benchmarks and independent correctness

Read warmups, repeated samples, baseline versus optimized execution and independent result oracles. Interpret metrics before claiming performance.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [OptimizationBenchmark.java](../backend/src/main/java/io/github/jainam2808/fqe/demo/OptimizationBenchmark.java) | Measures paired baseline and optimized execution against deterministic data. It checks equivalent results before interpreting data transfer and timing differences. |
| 2 | [ConcurrencyBenchmark.java](../backend/src/main/java/io/github/jainam2808/fqe/demo/ConcurrencyBenchmark.java) | Measures sequential and concurrent scheduling using the same logical workload. Warmups and repeated samples reduce noise, while result checks protect correctness. |
| 3 | [OlistBenchmark.java](../backend/src/main/java/io/github/jainam2808/fqe/demo/OlistBenchmark.java) | Verifies historical execution against an independent CSV-derived oracle. Repeated paired samples distinguish measured performance from expected correctness. |

### 8. Persistent jobs and transactions

Read metadata schema first. Follow a transaction from admission through claim and terminal publication. Understand session locks, idempotency, conditional state transitions, result expiry and recovery.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [JobState.java](../backend/src/main/java/io/github/jainam2808/fqe/jobs/JobState.java) | An enum defines the finite lifecycle states of a durable query. State transitions are enforced by repository SQL, rather than allowing arbitrary assignments. |
| 2 | [QueryJob.java](../backend/src/main/java/io/github/jainam2808/fqe/jobs/QueryJob.java) | A record represents a persisted job snapshot, including timestamps, SQL, mode, state and error information. Spring serializes this shape for status responses. |
| 3 | [JobException.java](../backend/src/main/java/io/github/jainam2808/fqe/jobs/JobException.java) | A typed runtime exception carries an application error code. The HTTP advice maps this code to a meaningful status instead of exposing database implementation details. |
| 4 | [CoordinatorLease.java](../backend/src/main/java/io/github/jainam2808/fqe/jobs/CoordinatorLease.java) | Holds a PostgreSQL session advisory lock through a dedicated connection. A second coordinator cannot acquire the same lock while the first session owns it; closing the connection releases the session resource. |
| 5 | [ResultCodec.java](../backend/src/main/java/io/github/jainam2808/fqe/jobs/ResultCodec.java) | Serializes canonical rows to API values, explains logical plans and builds stable fingerprints. Exact decimal and integer representations preserve precision across JSON and JavaScript. |
| 6 | [JobRepository.java](../backend/src/main/java/io/github/jainam2808/fqe/jobs/JobRepository.java) | PostgreSQL is the durable source of truth. Transactions serialize admission, claim jobs and publish result rows together with successful lifecycle transitions. Conditional updates prevent competing state changes from corrupting results. |
| 7 | [PersistentQueryService.java](../backend/src/main/java/io/github/jainam2808/fqe/jobs/PersistentQueryService.java) | Coordinates durable admission, worker claiming, engine execution and result publication. A dedicated lease protects startup recovery; cancellation and failure paths must eventually release the worker. |

### 9. Spring Boot and HTTP API

Study dependency injection, annotations, the embedded server, HTTP status codes, JSON DTOs, authentication and ownership. AgentController is revisited in the next phase.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [FqeApplication.java](../backend/src/main/java/io/github/jainam2808/fqe/api/FqeApplication.java) | The Spring Boot entry point assembles application dependencies as beans. Dependency injection supplies the same catalog, connectors, repositories and services to controllers; lifecycle callbacks start and close managed resources. |
| 2 | [ApiTokens.java](../backend/src/main/java/io/github/jainam2808/fqe/api/ApiTokens.java) | Represents the configured opaque credentials and maps them to application identities. Authentication and job ownership are separate concerns: a valid token does not grant access to another owner's job. |
| 3 | [ApiSecurity.java](../backend/src/main/java/io/github/jainam2808/fqe/api/ApiSecurity.java) | Configures Spring Security for bearer-token requests. Its filter establishes identity before protected controllers run, while explicit public endpoints permit the workbench to load. |
| 4 | [ApiErrors.java](../backend/src/main/java/io/github/jainam2808/fqe/api/ApiErrors.java) | Centralizes exception-to-HTTP mapping using Spring controller advice. Stable error codes let the client distinguish invalid input, missing resources, conflicts and temporary service failures. |
| 5 | [QueryController.java](../backend/src/main/java/io/github/jainam2808/fqe/api/QueryController.java) | Defines REST routes for catalog lookup, job admission, polling, cancellation, plans and results. Request records describe JSON bodies; Principal provides authenticated ownership and ResponseEntity controls HTTP status. |
| 6 | [AgentController.java](../backend/src/main/java/io/github/jainam2808/fqe/api/AgentController.java) | Exposes the natural-language planning route. The controller delegates model interaction and SQL validation to the agent; a generated proposal is a separate operation from query execution. |

### 10. Agentic AI planning

Learn interfaces, HTTP calls, JSON decoding, schema context, model errors, bounded retries and SQL validation. AI output enters the existing deterministic planner.

| Order | File | What to study |
| --- | --- | --- |
| 1 | [PlanningModel.java](../backend/src/main/java/io/github/jainam2808/fqe/agent/PlanningModel.java) | An interface defines the model-provider boundary. Different model adapters implement the same proposal contract so the agent can validate results consistently. |
| 2 | [OllamaPlanningModel.java](../backend/src/main/java/io/github/jainam2808/fqe/agent/OllamaPlanningModel.java) | Calls the local Ollama HTTP endpoint and decodes a constrained JSON response. The adapter isolates provider protocol details from the agent's validation workflow. |
| 3 | [GroqPlanningModel.java](../backend/src/main/java/io/github/jainam2808/fqe/agent/GroqPlanningModel.java) | Calls hosted inference with a bounded request and structured response. The credential belongs to the server; the returned SQL still passes deterministic validation. |
| 4 | [QueryPlanningAgent.java](../backend/src/main/java/io/github/jainam2808/fqe/agent/QueryPlanningAgent.java) | Constructs schema-aware planning context, asks the model for a structured proposal and validates it using the deterministic SQL planner. Bounded repair avoids uncontrolled retries. |

## 11. Follow a complete HTTP query

```mermaid
flowchart TD
  A[React workbench] --> B[Spring security]
  B --> C[QueryController]
  C --> D[PersistentQueryService]
  D --> E[JobRepository]
  E --> F[Durable worker]
  F --> G[SqlPlanner and ScanPlanner]
  G --> H[QueryService and source readers]
  H --> I[Hash joins and aggregation]
  I --> J[ResultCodec and durable results]
  J --> K[REST results and React output]
```

Trace one query using the operations costs-by-region example. Find the SQL text in App.tsx, the submit HTTP call in api.ts, the endpoint in QueryController, the transaction in JobRepository and the source calls in QueryExecutor. Then trace how results return through pagination. Repeat with the AI assistant: its proposal must pass SqlPlanner before the user chooses to execute the SQL.

### Frontend order

1. [index.html and browser root](../frontend/index.html) and [main.tsx](../frontend/src/main.tsx)
2. [api.ts](../frontend/src/api.ts) — typed HTTP requests and response models
3. [App.tsx](../frontend/src/App.tsx) — session, SQL editor, asynchronous effects, polling and comparison
4. [panels.tsx](../frontend/src/panels.tsx) — catalog, history, results, plan and metrics
5. [styles.css](../frontend/src/styles.css) — CSS layout and responsive rules

## 12. Read tests as executable specifications

Read each test class after its corresponding implementation. Arrange the input, act by calling a method, then inspect assertions. A unit test may use an in-memory fixture or mock. Integration tests exercise actual database boundaries. The browser test exercises the UI plus the packaged application.

- **execution** — [RowTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/RowTest.java), [SqlComparisonTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/SqlComparisonTest.java), [RelationalOperatorsTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/RelationalOperatorsTest.java), [HashJoinTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/HashJoinTest.java), [AggregationTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/AggregationTest.java), [QueryExecutorTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/QueryExecutorTest.java), [HistoricalExecutorTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/HistoricalExecutorTest.java), [ConcurrentSourceExecutorTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/ConcurrentSourceExecutorTest.java), [QueryServiceTest](../backend/src/test/java/io/github/jainam2808/fqe/execution/QueryServiceTest.java).
- **catalog** — [DynamicCatalogTest](../backend/src/test/java/io/github/jainam2808/fqe/catalog/DynamicCatalogTest.java).
- **sql** — [SqlPlannerTest](../backend/src/test/java/io/github/jainam2808/fqe/sql/SqlPlannerTest.java), [ScanPlannerTest](../backend/src/test/java/io/github/jainam2808/fqe/sql/ScanPlannerTest.java).
- **connector** — [CatalogTypesTest](../backend/src/test/java/io/github/jainam2808/fqe/connector/CatalogTypesTest.java).
- **jobs** — [ResultCodecTest](../backend/src/test/java/io/github/jainam2808/fqe/jobs/ResultCodecTest.java).
- **api** — [ApiTokensTest](../backend/src/test/java/io/github/jainam2808/fqe/api/ApiTokensTest.java), [QueryControllerTest](../backend/src/test/java/io/github/jainam2808/fqe/api/QueryControllerTest.java).
- **agent** — [QueryPlanningAgentTest](../backend/src/test/java/io/github/jainam2808/fqe/agent/QueryPlanningAgentTest.java), [OllamaPlanningModelTest](../backend/src/test/java/io/github/jainam2808/fqe/agent/OllamaPlanningModelTest.java), [GroqPlanningModelTest](../backend/src/test/java/io/github/jainam2808/fqe/agent/GroqPlanningModelTest.java).
- **demo** — [LateDeliveryDemoTest](../backend/src/test/java/io/github/jainam2808/fqe/demo/LateDeliveryDemoTest.java), [JdbcLateDeliveryIT](../backend/src/test/java/io/github/jainam2808/fqe/demo/JdbcLateDeliveryIT.java), [JdbcQueryServiceIT](../backend/src/test/java/io/github/jainam2808/fqe/demo/JdbcQueryServiceIT.java), [MongoHistoricalIT](../backend/src/test/java/io/github/jainam2808/fqe/demo/MongoHistoricalIT.java).

Run from the backend directory using the Maven wrapper:

```powershell
.\mvnw.cmd -B -ntp test
```

For real JDBC and historical tests, follow [local setup](../infra/README.md) first. The full integration profile expects the seeded Olist records. CI uses the portable fixture cases and a real three-source release test.

## 13. Infrastructure and software delivery

Read in the following order. These are actual project files, not separate theoretical examples.

1. [Docker Compose](../infra/compose.yaml) — services, health checks, network, volumes and ports.
2. [PostgreSQL seed](../infra/postgres/init/01-orders.sh), [MySQL seed](../infra/mysql/init/01-payments.sql), [MongoDB seed](../infra/mongo/init/01-reviews.js) — database schema and least-privilege credentials.
3. [Metadata initialization](../infra/metadata/setup.sql), [durable job schema](../backend/src/main/resources/schema.sql), [metadata setup wrapper](../infra/setup-metadata.ps1), [API token generation](../infra/setup-api-tokens.ps1).
4. [Olist loader](../infra/olist/load_olist.py), [synthetic catalog loader](../infra/load_catalog_data.py), [PostgreSQL benchmark seed](../infra/benchmark/postgres.sql), [MySQL benchmark seed](../infra/benchmark/mysql.sql) — data quality and independent expected results.
5. [Federation verification](../infra/verify-federation.ps1), [API verification runner](../infra/verify-api.ps1), [HTTP harness](../infra/verify_api.py), [catalog](../infra/verify_catalog.py), [aggregation](../infra/verify_aggregation.py), [security](../infra/verify_security.py).
6. [Local model startup](../infra/start-agent-models.ps1), [AI benchmark runner](../infra/benchmark-agent.ps1), [AI benchmark](../infra/benchmark_agent.py), [catalog AI](../infra/verify_catalog_agent.py), [aggregation AI](../infra/verify_aggregation_agent.py).
7. [Workbench verifier](../infra/verify_workbench.py), [PowerShell launcher](../infra/verify-workbench.ps1), [Playwright configuration](../frontend/playwright.config.ts), [workbench tests](../frontend/tests/workbench.spec.ts), [release browser configuration](../frontend/playwright.release.config.ts), [release browser test](../frontend/release-tests/release.spec.ts).
8. [Dockerfile](../Dockerfile) — multi-stage build, compiled frontend and a non-root Java runtime.
9. [Cloud catalog](../infra/cloud/catalog.json), [cloud seeder](../infra/cloud/seed.py), [Render config](../render.yaml), [deployment runbook](../infra/cloud/README.md).
10. [Release verifier](../infra/cloud/verify_release.py), [reliability verifier](../infra/cloud/verify_reliability.py), [recovery verifier](../infra/cloud/verify_recovery.py) — exact result fingerprints, load observation, cancellation and fault injection.
11. [GitHub Actions workflow](../.github/workflows/ci.yml), [deployment trigger](../infra/cloud/deploy_verified.py), [deployment protocol tests](../infra/cloud/test_deploy_verified.py) — CI checks and exact-commit delivery.

## 14. Worked Java exercise

Open Row.java and HashJoin.java from section 1. Imagine the following in-memory inputs.

```java
var orders = List.of(Row.of("A101", 1L), Row.of("A102", 2L));
var payments = List.of(Row.of("A101", new BigDecimal("500.00")),
                       Row.of("A101", new BigDecimal("25.00")));
var joined = HashJoin.innerJoin(orders, 0, payments, 0, 100, 100);
```

- `var` asks the Java compiler to infer a local variable's type. Here both inputs have type `List<Row>`.
- `1L` is a long literal. `new BigDecimal("500.00")` creates an exact decimal value. `Row.of` accepts a variable number of values.
- `0` means the first column of each input. The last two arguments bound the hash index and output row count.
- The index holds both payments for A101 under the same key. A102 has no match. The output contains `[A101, 1, A101, 500.00]` and `[A101, 1, A101, 25.00]`.
- Try `joined.get(0).project(0, 3)` to retain the order ID and amount. Explain how a SQL SELECT list produces equivalent column indexes.
- Add a row with a NULL join key on both inputs. SQL equality still produces no NULL-to-NULL match. Open HashJoinTest.java and compare your result with its examples.

Repeat the investigation at increasing levels of abstraction. In JdbcRowReader, find the prepared statement, parameter binding, result mapping, and closing of the connection. In SqlPlanner, follow an identifier from parsed syntax to a bound column. In QueryController, trace the HTTP submission into PersistentQueryService, then into the job repository and the execution worker. Finally, follow the browser API client back to the results endpoint. This exercise connects Java syntax to databases, API design and system behavior.

## 15. Interview practice and learning checkpoints

- Explain why a SQL engine needs a parsed, validated plan before querying databases.
- Hand-calculate a hash join with duplicate keys and NULL values. Explain time and space complexity relative to input and output size.
- Explain why pushing safe predicates and projecting only required fields can reduce network transfer and memory.
- Explain why an asynchronous HTTP job returns a job ID, how a queue is bounded, and why a worker cannot be released until its blocked I/O has stopped.
- Explain how a transaction protects result publication and why retrying with an idempotency key avoids duplicate work.
- Trace authentication into owner-scoped results. Explain the difference between source read permissions and metadata write permissions.
- Describe one actual challenge from the Unit lessons, how it was reproduced, and the evidence that the fix worked.
- Explain what the AI agent does, where deterministic validation happens, and why the final result must be checked independently.
- Explain the difference between unit, integration, end-to-end and fault-injection tests and identify an actual example of each.

Keep a notebook with one diagram, one code walkthrough and one interview answer per reading section. Use the [interview handbook](units/18-software-engineering-interviews.md) for additional definitions and the 16 unit lessons for measured results.

