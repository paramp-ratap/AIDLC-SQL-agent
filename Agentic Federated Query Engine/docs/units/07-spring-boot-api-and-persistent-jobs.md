# Unit 07 — Spring Boot, REST and durable query jobs

> Current application: Unit 09 added mandatory bearer authentication and job ownership. The architecture and benchmark measurements in this lesson describe its original milestone. For today's executable API, follow [Unit 09](09-authentication-and-api-security.md) and [the updated local commands](../../infra/README.md).

## 1. Why we need an application backend

Until Unit 06, our Java engine ran queries through a command-line program. A web client needs a stable network contract, and a historical query can take several seconds. The HTTP request should acknowledge accepted work quickly so the client can leave and return later. The service must also remember its execution state and results when the Java process exits.

Our solution uses Spring Boot 4.2.1 on Java 21, Spring MVC, JDBC, HikariCP and PostgreSQL for durable metadata. The existing Calcite parser, optimizer, source connectors, hash joins and resource limits remain the execution layer. Spring Boot provides an application framework and embedded HTTP server. See [Spring Boot](https://spring.io/projects/spring-boot/) and [Spring MVC web applications](https://docs.spring.io/spring-boot/reference/web/servlet.html).

## 2. Learn Spring from the beginning

A class defines behavior and data. An object is an instance of that class. A Spring bean is an object created and managed by the Spring application context. Dependency injection supplies the required objects to a constructor or bean factory. In this project, the controller receives a persistent job service and repository. It does not construct database connections or threads per request.

`@SpringBootApplication` enables configuration, auto-configuration and component scanning. `SpringApplication.run` initializes the context and embedded server. `@Bean` declares explicit construction of the engine and source adapters. `initMethod` starts the durable workers and `destroyMethod` closes them. `@DependsOnDatabaseInitialization` arranges for schema initialization before repository use. Constructor injection makes dependencies visible.

`@RestController` exposes Java methods as HTTP handlers. `@RequestMapping` sets the version prefix, `@PostMapping` and `@GetMapping` select HTTP verbs, `@RequestBody` converts JSON to a Java record, and `@PathVariable` binds a URL segment. `ResponseEntity` controls headers and status. Jackson serializes the returned record into JSON. `ApiErrors` maps rejected requests to stable error codes.

Maven declares dependencies and builds the program. The Boot plugin repackages it as an executable JAR containing dependency libraries. `java -jar` then runs the application process. The JVM heap cap is configured independently with `-Xmx192m` in our benchmark. The operating system and native components also consume memory.

## 3. The request walks through seven steps

```mermaid
flowchart TD
  C[HTTP client] --> R[Spring MVC controller]
  R --> S[Validate SQL and admit durable job]
  S --> M[(PostgreSQL metadata)]
  S --> A[HTTP 202 and job UUID]
  M --> W[Two durable workers]
  W --> E[Existing Java query engine]
  E --> P[(PostgreSQL orders)]
  E --> Y[(MySQL payments)]
  E --> G[(MongoDB reviews)]
  E --> T[Encode and transactionally publish rows]
  T --> M
  C --> Q[Poll status and fetch result pages]
  Q --> M
```

1. The client sends SQL and optional timeout/mode to the endpoint.
2. The service parses and validates SQL, produces a plan and admits the job in a database transaction.
3. The HTTP server returns a UUID and status URL. Execution can continue independently of the client.
4. A durable worker claims a queued job, then calls the existing bounded Java engine with the remaining deadline.
5. The engine queries three sources, joins records and computes execution metrics.
6. The result encoder creates typed JSON data and a checksum. The repository writes result metadata and indexed rows in one transaction.
7. The client polls the persisted job while it runs. After `SUCCEEDED`, it fetches the ordered result pages independently of execution.

## 4. REST contract

| Method and path | Purpose |
|---|---|
| `POST /v1/queries` | Validate and submit SQL, return 202 with Location and UUID |
| `GET /v1/queries/{id}` | Read state, timestamps, error and result count |
| `GET /v1/queries?limit=20` | Recent persistent jobs |
| `GET /v1/queries/{id}/plan` | Structured plan and successful execution metrics |
| `GET /v1/queries/{id}/results?offset=0&limit=50` | Fetch a page of completed ordered rows |
| `POST /v1/queries/{id}/cancel` | Request cancellation; terminal jobs retain their state |
| `GET /v1/catalog` | Registered schemas, columns and types |
| `GET /v1/health` | Metadata connectivity and queue capacity |

Example request JSON for `POST /v1/queries`:

```json
{"sql":"SELECT order_id FROM pg.commerce.orders","mode":"OPTIMIZED","timeoutSeconds":15}
```

`202 Accepted` means the server has durably admitted a request. Completion is observed through the job URL. HTTP 400 describes invalid SQL or input, 404 an unknown UUID, 409 a conflicting idempotency key or unavailable result, 429 a full queue and 503 a database availability failure. The timeout is limited to 1–60 seconds. A supplied `Idempotency-Key` associates a request with its existing UUID; an identical retry returns 200 and differing SQL, mode or timeout returns 409. An HTTP retry after a dropped response therefore need not create a second execution.

## 5. Persistent data and transactions

PostgreSQL has a separate `fqe_metadata` database with a dedicated `fqe_job_writer` role. Source operations still use read-only database users. The local source reader's permission to connect to metadata was checked and denied. The metadata credentials are obtained from the ignored local environment. The schema is installed idempotently before workers start.

| Table | Responsibility |
|---|---|
| `query_jobs` | UUID, SQL, mode, deadline, optional unique idempotency key, state, plan and timestamps |
| `query_results` | One record per successful job with column metadata, metrics, row count, bytes and checksum |
| `query_result_rows` | Ordered JSON arrays with primary key `(job_id, row_index)` |

A transaction groups operations so that commit makes all their effects visible together and rollback discards their uncommitted changes. `JdbcTemplate` binds parameters and manages JDBC statement/result conversion. `TransactionTemplate` gives the repository explicit transaction boundaries. In `admit`, a transaction-scoped PostgreSQL advisory lock serializes the count-and-insert operation across competing HTTP threads. The unique database key also protects idempotency. Queue admission permits at most four waiting jobs, two active jobs and six total active/waiting jobs. Excess work receives HTTP 429.

The worker claim uses `UPDATE ... WHERE id=(SELECT ... FOR UPDATE SKIP LOCKED) RETURNING id`. Row locks ensure that only one worker can claim a job, and `SKIP LOCKED` allows a second worker to pick another eligible row. The query selects the oldest unlocked job by timestamp and UUID. It is a practical bounded queue with concurrent workers. Strict global ordering during contention is not guaranteed. Read [PostgreSQL SELECT locking clauses](https://www.postgresql.org/docs/current/sql-select.html).

## 6. State machine and failures

```mermaid
stateDiagram-v2
  [*] --> QUEUED
  QUEUED --> RUNNING
  QUEUED --> CANCELLED
  QUEUED --> TIMED_OUT
  QUEUED --> INTERRUPTED
  RUNNING --> SUCCEEDED
  RUNNING --> FAILED
  RUNNING --> TIMED_OUT
  RUNNING --> CANCELLING
  RUNNING --> INTERRUPTED
  CANCELLING --> CANCELLED
  CANCELLING --> INTERRUPTED
```

The database records the absolute deadline when the request is admitted. Waiting consumes part of the timeout. A worker passes only the remaining duration to the earlier engine. A queued job can expire without opening a source connection.

Cancellation of a queued job is immediate. Cancellation while running first records `CANCELLING`, signals the associated in-memory engine handle, and waits for cleanup before finalizing `CANCELLED`. The worker also rechecks the stored state after registering its handle, which closes a race between the database claim and registration.

Result publication inserts the metadata and index-addressed rows in batches of 250, then conditionally updates the job to `SUCCEEDED` only if it is still `RUNNING` and the deadline has not expired. If that conditional update affects zero records, the transaction is rolled back. This preserves the agreement between state and complete result contents during cancellation, expiry or failure. A terminal job cannot be changed by another cancel request.

The application holds a session advisory lock using one dedicated connection from the six-connection Hikari metadata pool. A second coordinator cannot acquire the same lease. The lease protects startup recovery against overlapping coordinators in this local design. On restart, previous queued, running or cancelling jobs become `INTERRUPTED`. Completed jobs and results remain readable. Recovery does not transparently re-execute interrupted queries. This is a deliberate single-coordinator model. Database connection loss and distributed failover require further handling before high availability.

## 7. Result precision and pagination

JSON clients commonly represent numbers using IEEE-754 doubles. Large 64-bit integers may exceed JavaScript's exact integer range and decimal currency can lose exactness when converted to binary floating point. We represent `INT64` and `DECIMAL` values as JSON strings with column type metadata. Dates and instants use ISO strings, booleans and null use native JSON values. The fixture verifies `500.00` remains exactly `"500.00"`.

The result store caps the encoded row payload at 16 MiB and the earlier engine still limits row counts. SHA-256 is calculated over compact UTF-8 JSON row arrays separated by LF. Pagination uses the composite primary key and `row_index >= offset` with a limit of at most 250. The API returns `nextOffset`, row count, column types, byte count and checksum. A complete 4,162-row historical answer needs 17 requests at a page size of 250. The benchmark decodes every page, reconstructs the stored checksum and compares the ordered evidence digest to the independent CSV oracle from Unit 06.

## 8. Challenges actually encountered

- Calcite brought an older SLF4J API through transitive dependencies, while Boot requires a newer logging implementation. The Maven dependency tree exposed incompatible versions. Pinning SLF4J 2.0.20 restored Boot logging. Jackson annotations also needed alignment with Boot's Jackson 3 integration while retaining Calcite's existing Jackson 2 libraries.
- Boot repackaging puts application classes inside the executable archive. Failsafe required an explicit compiled classes directory for normal integration-test discovery.
- The first HTTP benchmark completed every historical result correctly, but the overload harness attempted running cancellation after waiting for a one-second queue timeout. A fast source execution was allowed to finish before cancellation arrived. The harness was adjusted to give running cancellation a fresh historical job and test the two behaviors independently.

## 9. Verification and performance

The Maven database-integration build passed 46 unit tests and 13 real database integration tests. HTTP verification runs an independently launched executable JAR, uses three real databases and the pinned historical dataset, and checks response status, typed rows, lifecycle and results. It uses a 192 MiB JVM heap cap, a local machine, and one warmup pair followed by three measured alternating baseline/optimized pairs. The results are specific to that workload and hardware.

### Successful recorded run, 20 December 2026

| Metric (ms) | Baseline samples | Baseline median | Optimized samples | Optimized median |
|---|---|---:|---|---:|
| HTTP admission | 32.747, 12.415, 38.672 | 32.747 | 54.440, 36.001, 24.837 | 36.001 |
| Submit to observed terminal success | 2744.271, 2518.638, 2612.743 | 2612.743 | 2409.315, 2248.235, 2228.935 | 2248.235 |
| Engine total | 2520, 2328, 2404 | 2404 | 2182, 2041, 2023 | 2041 |
| Fetch 17 pages | 389.371, 486.315, 403.200 | 403.200 | 403.377, 394.566, 365.442 | 394.566 |

The first warmup pair took 3955.807 ms baseline and 2482.443 ms optimized end-to-end. The measured median completion fell by 13.95%, from 2.613 s to 2.248 s. Median engine total fell by 15.10%. Submission remained tens of milliseconds across these individual runs. Polling happens approximately every 50 ms, so observed completion includes polling delay. The small sample count supports a local comparison; production latency distributions and throughput still need evaluation. Both modes read the same 4,162 ordered evidence rows (3,985 distinct orders) and matched the exact CSV oracle. Both emitted a 255,768-byte compact row payload with SHA-256 `07b4c23afe33a6cd01de84c0d49c1787dacdfa847c7bf8de80c0645ede372e67`. This is the API payload checksum; the CSV oracle uses a different encoding.

Physical engine metrics also matched the earlier evaluation: source-emitted rows fell from 302,551 to 124,987 (58.7%), and final intermediate joined rows fell from 103,677 to 4,162 (96.0%). The HTTP test checks those metrics alongside exact result equality.

### Resource and recovery verification

- Startup to healthy: 4424.466 ms. Restart to healthy: 4410.886 ms.
- Two active jobs plus four queued jobs filled capacity. The excess request received 429.
- A queued job was cancelled, and another with a one-second deadline expired before its first execution. The separate running cancellation was observed in 44.565 ms, including HTTP and polling time; its results endpoint returned 409.
- After cancelling the workload, a fresh small fixture completed successfully.
- The benchmark terminated its owned Java process with two running jobs and one waiting job, then started a new process. All three became INTERRUPTED and the earlier completed 4,162-row historical result was read again and matched the independent digest.
- The initial attempt and full successful repeat used the same actual pinned dataset. Numbers above come from the successful end-to-end repeat.

### Full reproduction run

The documented `infra/verify-api.ps1` subsequently completed end-to-end, including metadata setup, idempotent historical load, all 59 Maven tests, API benchmarks and process restart. A second set of three measured pairs produced median HTTP completion of 2270.099 ms baseline and 2098.026 ms optimized (7.6% lower). Median engine total was 2003 ms and 1909 ms respectively. Completion samples were baseline 2275.284, 2270.099, 2167.371 and optimized 2482.600, 2098.026, 1946.128 ms. The payload checksum and row counts remained identical, running cancellation was observed in 36.306 ms, and restart recovery passed again. The timing variation across runs illustrates why repeatability and exact result verification matter.
## 10. Interview questions to practice

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-07-questions).

## 11. Reproduction and scope

Follow [local instructions](../../infra/README.md#run-the-persistent-api-evaluation). Use `infra/verify-api.ps1` with the local databases running and the Olist archive present. The backend is loopback-only and intended for single-user development. Authentication, per-user authorization, retention/cleanup, distributed lease fencing, multi-coordinator scheduling, hosted connectivity, the agent and the UI remain future implementation work. The public demo will require a bounded synthetic dataset under the free-tier and dataset-license constraints established in the foundation.

Previous lesson: [MongoDB and three-source federation](06-mongodb-three-source-federation.md).
