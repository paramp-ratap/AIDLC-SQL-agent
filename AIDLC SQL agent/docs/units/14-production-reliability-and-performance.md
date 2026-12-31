# Unit 14 — Production reliability and performance evaluation

**Status (21 December 2026)** — the hosted repeated workload, concurrent admission, idempotency, deadline checks and natural idle wake passed. A separate local fault-injection experiment verified real MongoDB failure handling, cancellation, abrupt Java process termination and durable result recovery. The full regression build passed 68 Java unit tests and 13 real database integration tests. The [workbench](https://federate-query-engine.onrender.com) continues to use the free deployment from Unit 13.

## 1. Understand reliability from the beginning

Imagine six analysts click Run at approximately the same time. Each asks the engine to join asset inventory from PostgreSQL, service records from MySQL and signals from MongoDB. The server has finite memory, CPU and connections. If it accepts limitless concurrent work, queries can compete until every user receives a slow response or a server error. We must decide how much work to accept, how to report busy capacity, and what to do when a database goes offline or the server restarts.

Performance measures how much time and work a particular operation consumes. Reliability describes how predictably the operation behaves across ordinary requests, contention, invalid or repeated requests, and failures. A query that correctly finishes with a documented error during an unavailable source demonstrates controlled failure handling. A query that returns partial or incorrect results silently would break its contract.

The engine already has the mechanisms from Units 04, 07 and 09. This unit adds reproducible experiments that run against the normal REST endpoints. We evaluate the hosted single-coordinator architecture, measure the observed limitations and exercise faults against an independent local metadata database.

| Term | Meaning in our project |
|---|---|
| Latency | Milliseconds from client submission until status, results and execution metrics are retrieved |
| Throughput | Number of completed queries per time interval. A six-request burst gives a small contention observation |
| Saturation | All configured running and waiting slots are occupied |
| Backpressure | HTTP 429 tells a caller the engine cannot currently admit more work |
| Deadline | The absolute time by which a job must complete, including queue time |
| Idempotency | Repeating the same request and key returns the same durable job |
| Fault injection | Deliberately interrupting a dependency under controlled conditions to observe behavior |
| Recovery | Returning to an operational state after the dependency or process comes back |

## 2. Design and verification plan

1. Run four alternating baseline/optimized pairs against the real HTTPS service. Treat pair one as warm-up and compare the three subsequent samples. Verify all 139 rows against the independent synthetic fixture and recompute the ordered SHA-256 digest each time.
2. Send six concurrent requests under two distinct authenticated identities. Allow the configured one active plus four queued jobs, observe admission and rejection, and verify all admitted results and owner isolation.
3. Submit one request from three concurrent clients using the same owner and idempotency key. Verify HTTP 202 for first admission, HTTP 200 for both replays, one query ID, and HTTP 409 when a different query reuses that key. Measure a short deadline and check result availability.
4. Rebuild the Java application and run a local, isolated recovery experiment. Disconnect its MongoDB connection, restore it, stall a connection during cancellation, and abruptly terminate a test JVM with one running and one queued job. Restart and verify both interrupted jobs, the preserved completed result and a new exact result.
5. Allow the existing free service to idle naturally, observe its next readiness response, and verify a result from before the idle shutdown. Record observed measurements and limitations. Keep the workload within the existing daily limit and use no additional cloud resources.

The public fixture has known answers derived independently from the generated source data. We use direct SQL because that isolates backend behavior from variation in AI model output. Unit 13 already verified the real hosted Groq proposal. The hosted experiment creates at most 13 new jobs for the primary identity and three for the reviewer identity. It checks the preceding 24 hours of history before submitting work so it can stop if insufficient quota remains. It sends no retry storm or keep-alive traffic.

## 3. How the backend implements controlled concurrency

```mermaid
flowchart TD
    C[Clients] --> API[Spring QueryController]
    API --> A[Transactional admission in PostgreSQL]
    A -->|Accepted| Q[Durable queued job]
    A -->|Capacity reached| R[HTTP 429]
    Q --> W[PersistentQueryService worker]
    W --> E[QueryService and query execution engine]
    E --> PG[PostgreSQL scan lane]
    E --> MY[MySQL scan lane]
    E --> MG[MongoDB scan lane]
    PG --> J[Hash joins and aggregation]
    MY --> J
    MG --> J
    J --> P[Atomic result publication]
    P --> C
```

A Java thread is an independent execution path. Spring can receive more HTTP requests than the number of jobs our query engine can safely run. `QueryController.submit` passes each valid request to `PersistentQueryService.submit`, which plans it and calls `JobRepository.admit`. The repository is authoritative for job state and limits.

### Why an ordinary count followed by an insert could fail

Suppose two requests observe four accepted jobs at the same time. Both might independently conclude that one slot is available and insert a sixth job. This is a race condition. The actual repository serializes admission using a PostgreSQL transaction-scoped advisory lock (`pg_advisory_xact_lock`). Inside that transaction it checks an existing idempotency key, expires old queued jobs, enforces the daily limit and counts active and queued jobs before inserting. The lock releases automatically at the transaction boundary.

A durable worker claims a queued job atomically with a conditional SQL update and `FOR UPDATE SKIP LOCKED`. `PersistentQueryService` uses a Java `ExecutorService` sized to the configured worker count. The public profile has one worker, four waiting slots, a four-connection metadata pool, and one scan lane per backend. The worker runs the three independent source operations through `ConcurrentSourceExecutor`, so a single active query can still scan PostgreSQL, MySQL and MongoDB concurrently. When a source operation fails, sibling work is cancelled and the coordinator waits for the actual source tasks to exit before releasing resources.

The server must persist a result and its successful terminal state together. `JobRepository.succeed` writes result metadata and its ordered rows and performs a conditional `RUNNING` to `SUCCEEDED` transition inside a transaction. If the transition loses to cancellation or the deadline, that transaction rolls back. This prevents a cancelled or failed job from exposing partial results as successful.

### Idempotency and cancellation

The client might lose a network response after the server commits a job. If it retries with a new key, it may create another job. A repeated key scoped to the same authenticated owner lets the transaction return the original identifier with `replay=true`. The same key with different SQL, execution mode or timeout returns a conflict. The repository still enforces ownership when the client retrieves status, results or plans.

Cancellation is cooperative. `QueryControl` stores a monotonic deadline from `System.nanoTime()` and cancellation reason. JDBC statements are registered for cancellation and Mongo reads check the control signal around cursor operations. A Java `Future.cancel(true)` can signal interruption immediately, while the underlying socket may still be waiting. `ConcurrentSourceExecutor` uses a `CountDownLatch` to wait for actual task exit. This keeps the source lane occupied until cleanup finishes and prevents two scans from overlapping because of a prematurely released slot.

## 4. Hosted performance benchmark

The executable [verify_reliability.py](../../infra/cloud/verify_reliability.py) reuses the Unit 13 query, fixture and HTTP client. It uses Python's monotonic `perf_counter()` and recomputes the result checksum before recording duration. The result contains 139 evidence rows in every run. The read path requests one result page of up to 250 rows, so its timing is comparable only to this experiment's same retrieval protocol. The engine timing is obtained from the plan. The HTTP timing additionally includes admission, scheduling, metadata writes, polling, result retrieval and plan retrieval.

| Pair | Baseline HTTP ms | Optimized HTTP ms | Baseline engine ms | Optimized engine ms |
|---|---:|---:|---:|---:|
| 1 — warm-up | 3,402 | 2,221 | 1,303 | 684 |
| 2 | 3,012 | 2,024 | 1,137 | 616 |
| 3 | 2,927 | 1,944 | 1,200 | 601 |
| 4 | 2,637 | 2,167 | 1,122 | 602 |
| Median of pairs 2–4 | **2,927** | **2,024** | **1,137** | **602** |

The optimized median end-to-end latency was 30.9% lower, and its median engine execution time was 47.1% lower. The engine produces identical results while filtering rows and projecting needed columns at the sources. The warmed observed health response was 373 ms. The earlier Unit 13 deployment-start check observed readiness in 88.457 seconds while the newly deployed application started. The natural idle-resume test below measures a separate process startup without a deployment.

Why use a median? A single response might be affected by cloud scheduling, CPU contention, database caching or a temporary network delay. The median is the middle value of a sorted sample and is relatively resistant to one unusually slow result. Alternating execution order reduces the likelihood that one mode always benefits from warming the caches of the other. Three measured samples provide a small repeatability check. Meaningful tail-percentile and sustained throughput estimates require many more samples and a controlled resource budget.

## 5. Concurrent clients and admission results

The harness starts six Python `ThreadPoolExecutor` clients at a `Barrier`. The barrier makes all six reach the admission step before any proceed. Three requests use the primary identity and three use the reviewer identity. They share the same backend capacity but have separate ownership. The requests carry independently generated idempotency keys. Previously submitted work and each caller's daily quota are checked before the test.

| Outcome | Observed value |
|---|---:|
| Simultaneous requests | 6 |
| HTTP 202 accepted and completed | 5 |
| HTTP 429 rejected without creating a job | 1 |
| Accepted results matching the independent 139-row oracle | 5/5 |
| Admission response for rejected request | 1,477 ms |
| Accepted client end-to-end range | 4,437–8,975 ms |
| Median accepted client end-to-end | 7,240 ms |
| Cross-owner reads of accepted job IDs | All HTTP 404 |

The five accepted client wall times were 4,437, 5,741, 7,240, 8,290 and 8,975 ms. The client timings overlap, so adding them would count some time more than once. Queue and HTTP overhead increase end-to-end latency while the measured execution times for those jobs ranged from 980 to 1,702 ms. The `engineQueueMillis` field describes the internal engine queue after a durable job is claimed and was zero in this burst. Reading the five matching benchmark jobs' persisted `startedAt - createdAt` timestamps after the wake test revealed actual durable queue waits of 380, 1,504, 3,309, 4,886 and 5,900 ms. The median durable wait was **3,309 ms**. The benchmark now records this timing directly for subsequent runs, along with the job identifier. This separates time waiting for the database-backed worker from the engine's own executor timing.

All admitted requests eventually produced their correct results and the engine returned to zero active work. The precise count of accepted requests can vary between runs because a worker might finish while new HTTP requests arrive. Controlled rejection is intended under saturation. An unbounded queue would make memory usage, waiting time and quota consumption less predictable.

The concurrent duplicate-request test returned HTTP statuses `[200, 202, 200]` in worker enumeration order. The three responses referred to one job and the aggregate returned the exact four rows. The observed end-to-end duration was 2,069 ms. Reusing that key with different SQL returned HTTP 409. Cancelling the already completed job left it `SUCCEEDED`.

The one-second deadline test returned `TIMED_OUT` for a job that had begun execution. The harness observed its terminal state and verified unavailable results in 1,913 ms. Client observation includes polling, the cleanup of source work and the HTTP result check. A deadline limits whether success can be published. Resource release can take longer because the connector must return before its lane is reusable.

### Natural idle wake and persistent results

After the hosted benchmark ended at 13:47 UTC, we waited at least 16 minutes without issuing application requests. Render logs confirmed graceful shutdown at 14:02:01 UTC and a fresh JVM starting at 14:03:31 UTC when the readiness probe arrived. The probe began at 14:03:08 UTC and observed health after **84,434 ms**. It then read a completed 139-row query result from before shutdown, recomputed its SHA-256 fingerprint and verified the metadata health endpoint. The result exactly matched the earlier independent oracle. No new query was submitted during this observation.

| Hosted condition | Observed health readiness |
|---|---:|
| Warm instance | 373 ms |
| After natural idle and logged JVM restart | 84,434 ms |

This is one real cold wake observation. The external client waits for the hosted platform to start the process, the JVM to load classes, Spring to assemble its application context, the source catalog and metadata connections to initialize, and the readiness endpoint to respond. The free service's ephemeral compute process can restart while the external metadata database continues preserving completed results. A recruiter visiting after an idle period may therefore experience a noticeable first wait. Subsequent warmed requests in this experiment completed in seconds.

## 6. Local fault injection and restart recovery

The [verify_recovery.py](../../infra/cloud/verify_recovery.py) experiment creates a uniquely named `fqe_recovery_...` metadata database, uses isolated random API tokens, starts the packaged Java process on an unused loopback port and points only its Mongo connector at a small TCP proxy. PostgreSQL, MySQL and the existing MongoDB fixture remain available. The experiment controls only the test proxy. The proxy forwards bytes in both directions using `select` so it can close connections or deliberately stop forwarding responses. The script removes only its own metadata database and stops only its own test process and proxy in `finally`.

The first attempt successfully demonstrated disconnection and restoration, but the simulated disconnection failed the Mongo job too quickly for the crash test to catch it running. We changed the fault mode for cancellation and process termination to a stalled connection. This keeps the source operation in flight long enough to verify the intended state transition without adding artificial delays to the Java engine.

| Local measurement | Result |
|---|---:|
| Initial packaged Java startup | 6,682 ms |
| Correct query before failure | 886 ms, 139 rows |
| Disconnected Mongo source | 152 ms to `FAILED / SOURCE_FAILURE` |
| Correct aggregate after restoration | 541 ms, 4 rows |
| Running cancellation with stalled Mongo socket | 10,006 ms to `CANCELLED` |
| Correct aggregate after cancellation | 164 ms, 4 rows |
| Abrupt process restart startup | 7,077 ms |
| Interrupted running and queued jobs | 2/2 recovered as `INTERRUPTED` |
| Previously completed 139-row result | Preserved with identical SHA-256 digest |
| Correct aggregate after restart | 551 ms, 4 rows |

The 10-second duration is a meaningful trade-off exposed by the experiment. The cloud Mongo client has a 10-second socket read and server-selection timeout. A network stall prevents the cursor from returning immediately even after the application records cancellation. The existing execution code keeps the worker occupied until that source read exits. An attempt to shorten the timeout also reduces the time available to a healthy but slow cloud connection. A future change could evaluate per-operation client deadlines or an explicit abort mechanism with an independent connector benchmark. The current behavior is bounded and preserves correctness.

### Why restart recovery works

The Java process keeps its in-memory execution handles and threads, while PostgreSQL maintains durable job state, plans and successful result rows. Abruptly terminating the JVM loses the former. `CoordinatorLease.acquire` obtains a PostgreSQL session advisory lock on startup. `JobRepository.recoverInterrupted` marks outstanding nonterminal jobs interrupted before starting new workers. In this experiment one query was `RUNNING` and one was `QUEUED` at termination. Both returned `INTERRUPTED` after startup, and attempting to fetch either result returned HTTP 409. The already completed job remained retrievable with its original checksum. A fresh aggregate succeeded after restart.

The recovery policy deliberately asks the client to submit a new operation when appropriate. Automatically rerunning in-flight queries could duplicate expensive work, and the original source state might already have changed. For this read-only engine, deterministic fixture correctness and durable result publication are priorities. Running several live coordinators during a metadata network partition would require a separately evaluated fencing and failover design. This unit evaluates one coordinator and process restart. Multi-node availability and a production SLA remain outside the evaluated scope.

## 7. Reproduce the experiments

Run the hosted test once per available daily quota from the project root. The ignored `infra/cloud/.env.runtime` must already contain the authorized app and reviewer credentials.

```powershell
python infra/cloud/verify_reliability.py --url https://federate-query-engine.onrender.com
```

After at least 16 minutes of natural inactivity and before the retained result expires, make the single wake observation. The benchmark does not create another query job.

```powershell
python infra/cloud/verify_reliability.py --url https://federate-query-engine.onrender.com --observe-wake
```

For local experiments, start the original seeded fixtures as documented in [local setup](../../infra/README.md). Build the Java release with the existing tests, then run the recovery harness. It reads local fixture settings from the ignored `infra/.env` rather than from the cloud runtime file.

```powershell
docker compose --env-file infra/.env -f infra/compose.yaml --profile mongo up -d --wait
Push-Location backend
.\mvnw.cmd -B -ntp package
Pop-Location
python infra/cloud/verify_recovery.py
```

Raw measured reports are written to ignored `benchmarks/runs/cloud/hosted-reliability.json`, `hosted-idle-wake.json` and `local-recovery.json`. The supplemental queue timestamp extraction for the original burst is saved in `hosted-durable-queue.json`. The Java process logs are in ignored `benchmarks/runs/api/`. The benchmark checks rows and fingerprints before reporting success and stores no credentials in its report. The raw evidence, documented metrics and linked source can be reproduced from the same public synthetic fixture.

## 8. Interview questions and answers

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-14-questions).
