# Unit 04 — Concurrent query execution and resource management

This lesson records the two-source concurrency unit. [Unit 06](06-mongodb-three-source-federation.md) extends the source scheduler to a third independent MongoDB lane and adjusts pending scan capacity for the supported three-input plans.

## 1. What problem does concurrency solve?

In Unit 03, the query optimizer reduced data transfer by pushing selected fields and predicates into PostgreSQL and MySQL. The source reads were still performed one after the other. A JDBC call blocks while the Java client opens a socket, authenticates, waits for the database to execute the SQL, and reads its result. During that wait, the coordinator can make progress on an independent source scan. For an inner join with no cross-source scan dependency, both inputs may be requested at once.

Consider a query whose PostgreSQL read takes 120 ms, MySQL read takes 80 ms, and local join, filtering and sorting take 10 ms. A sequential strategy takes approximately 210 ms. Concurrent scans ideally take approximately max(120,80) + 10 = 130 ms, plus scheduling overhead. The actual benchmark later in this lesson measures both strategies.

This is also a multi-user application. Suppose 100 users submit queries at once. Opening 200 database connections could overwhelm the database servers and coordinator. We need admission control, per-source concurrency limits, deadlines, cancellation and row/byte budgets.

## 2. Java concurrency from first principles

A **process** is a running program with its own address space. The Java Virtual Machine runs as a process. A **thread** is an independent execution path inside that process. Threads share the heap, so objects created by one thread may be read by another. Each thread has its own stack containing its current method calls and local variables.

Concurrency means multiple tasks can be in progress during overlapping time intervals. Parallelism means multiple tasks are executing at the same instant, potentially on different CPU cores. We use separate platform threads for source I/O. They can overlap blocking network operations even on a processor with limited cores, while Java continues to coordinate the query.

An I/O-bound operation spends much of its time waiting on an external service. A CPU-bound operation spends much of its time executing computation. JDBC source reads are I/O-bound in our fixture. A hash join or sort is CPU and memory work. The coordinator should wait for required inputs, then perform the join. The data dependencies determine which operations may safely overlap.

### Java types and APIs we use

| Java concept | Meaning and role in our engine |
|---|---|
| `Runnable` | A unit of work with no return value; `QueryService.Job` implements it. |
| `Callable<T>` | A unit of work that returns a typed value and can throw an exception; source tasks return `List<Row>`. |
| `ThreadPoolExecutor` | Owns and reuses platform threads, an explicit work queue, and a rejection policy. |
| `ArrayBlockingQueue` | A thread-safe queue of fixed capacity; admission and source work queues use it. |
| `FutureTask<T>` | A runnable future holding a result or failure, allowing a coordinator to wait or request interruption. |
| `CompletableFuture<T>` | The query job's private result channel. It is completed once after cleanup. |
| `CountDownLatch` | A one-way coordination signal. Scan tasks signal real exit and tests prove tasks overlap or wait for cleanup. |
| `ScheduledThreadPoolExecutor` | Runs a task at a requested time; the service schedules a deadline alarm at admission. |
| `synchronized` | Protects compound state changes such as checking whether a query finished and then requesting cancellation. |
| `volatile` | Makes the latest cancellation reason visible to workers without locking on every read. |
| `AtomicInteger` | Updates counters atomically; the benchmark measures peak concurrent visits to each source. |
| `System.nanoTime()` | A monotonic elapsed-time clock used to compute deadlines and measure latency independent of wall-clock adjustments. |
| `Thread.interrupt()` | A cooperative interruption signal that wakes interruptible blocking operations. JDBC statement cancellation is a separate mechanism. |
| `AutoCloseable` | Lets try-with-resources shut down the query service and its worker pools automatically. |

The Java Memory Model determines when one thread can observe another thread's writes. Completing a future or releasing a latch safely publishes preceding work to a successful waiter. We use immutable rows, immutable bound plans and immutable result lists, and keep query-local counters and intermediate lists on the coordinator thread. Source workers produce isolated lists. The coordinator merges them only after the futures complete. This avoids concurrent mutation of the join or query metrics. A volatile flag provides visibility but a compound state transition such as checking and setting a terminal reason still needs a synchronized critical section.

## 3. Architecture and flow

```mermaid
flowchart TD
    U[SQL submission] --> A{Admission}
    A -->|Maximum 4 waiting| Q[Bounded FIFO query queue]
    A -->|No capacity| R[Reject overload]
    Q --> C[2 query coordinator workers]
    C --> B[Parse bind and plan]
    B --> P[PostgreSQL lane: 1 worker]
    B --> M[MySQL lane: 1 worker]
    P --> PG[(PostgreSQL)]
    M --> MY[(MySQL)]
    PG --> J[Coordinator hash join]
    MY --> J
    J --> F[Filter sort limit project]
    F --> O[Immutable result]
    T[Deadline / client cancel] --> C
    T --> K[Separate JDBC cancellation workers]
    K --> PG
    K --> MY
```

In the default local SQL demo, `QueryService` has two coordinator workers and four waiting queue slots. `ConcurrentSourceExecutor` owns two separate scan pools, each with exactly one active worker and a bounded queue of up to four pending scans under the two-coordinator configuration. Two SQL inputs from the same database use the same source lane and run serially. Two inputs from different databases can run concurrently. Query coordination is separate from source I/O. If the coordinator and child scans shared the same two-worker pool, two query coordinators could occupy both threads and block waiting for their queued scan work. That is a thread starvation deadlock. Independent worker pools eliminate this dependency cycle in the current scan graph.

We deliberately use ordinary platform threads and bounded executor pools. Virtual threads would make it cheaper to block many Java tasks, but database connections, source work, intermediate data and accepted jobs still need limits. A virtual-thread design with source semaphores is a valid future alternative. It is not required to demonstrate this workload and would add a second concurrency design prematurely.

## 4. Walk through the real classes

1. **Submission** — `QueryService.submit(String, mode, timeout)` creates an in-memory job and a `QueryControl`. The query's deadline starts immediately and covers waiting for a coordinator, parsing, planning and running the query. A trusted caller can submit an already-bound `QueryPlan`, which the benchmark uses to hold parser work constant. The SQL CLI binds once so it can print the explain information and submits that plan through the bounded service.
2. **Admission** — `workers.execute(job)` either starts or queues work or throws `RejectedExecutionException` when the worker pool and FIFO queue are full. The service removes failed admissions from its live job set. This is the basis for an eventual HTTP 429 response.
3. **Planning** — The query worker invokes `SqlPlanner` if it received text, then `ScanPlanner` selects optimized source columns and eligible predicates. The original two-source and single-source query shapes are preserved.
4. **Dispatch** — `ConcurrentSourceExecutor.load` submits a `ScanTask` for each `SourceScan` to the corresponding database's worker queue. Each task carries its logical input index and returns a bounded list of rows.
5. **Completion** — Tasks place themselves into a completion queue when they finish. The coordinator consumes whichever task completes first, so a fast failure from the right input can be observed while the left is still blocked. Results are stored by logical input index, preserving bound offsets and output field order.
6. **Coordinator work** — `QueryExecutor` maps compact source rows to catalog positions, performs our hash join, rechecks predicates, sorts, limits and projects. The coordinator checks the deadline/cancellation signal around the bounded operator stages, and JDBC checks it during row retrieval. The materialized row and byte limits constrain operator work.
7. **Publication** — A `QueryService.Handle` has `await`, `cancel`, `isDone`, and `timing`. The service completes its private future once and publishes either the immutable successful result or an exception. `Timing` records queue wait, worker execution and total elapsed duration. The job leaves the live set and its deadline alarm is removed.

In the service, the query worker's execution duration includes time waiting for its source scans. A job may therefore be active while its source lane is busy with another query. Separating admission wait and execution time helps diagnose where delays accumulate.

## 5. Backpressure and resource limits

Backpressure means slowing or rejecting producers when the consumer cannot keep up. We enforce admission before opening more database connections or allocating query results. This keeps overloaded work bounded. The scheduler uses FIFO queue order for admitted query coordinators. It does not yet perform priorities or source-aware selection among queued queries.

| Resource | Enforced limit in the local service |
|---|---|
| Active coordinator jobs | 2 |
| Waiting query jobs | 4 |
| Active ordinary scans per source | 1 PostgreSQL and 1 MySQL, across the service |
| Waiting scans per source | 4 at the default two-coordinator configuration |
| Source result rows | 1,000 per SQL fixture scan |
| Hash join build and output rows | 1,000 each |
| Accounted row data per JDBC materialization | 2 MiB |
| Cumulative accounted row data per query coordinator | 16 MiB |
| Default SQL demo deadline | 15 seconds from admission |
| Accepted deadline range | Positive duration up to 1 minute |
| JDBC statement timeout | Up to 5 seconds, also bounded by remaining deadline rounded up to seconds |
| JDBC connection/socket limits | 5 seconds in the pinned local connector URLs |

The source concurrency limit applies to scan workers in a service instance. Driver cancellation and diagnostic connections are separate from ordinary data scans. Deploying multiple service instances would need coordination to impose an aggregate limit across those instances.

### Why row counts are insufficient

A 1,000-row result could contain tiny order identifiers or megabytes of text. `RowBudget` estimates canonical row storage from its fixed row/field overhead, string length and decimal precision. It charges a row before appending it to the JDBC scan's result list, and separately charges source rows, newly expanded rows, joined rows and final projected rows in the coordinator. A row that would exceed the remaining quota causes `QueryLimitExceededException`; a partial result is not published.

For example, an input with just 1,000 rows containing 10,000-character strings breaches the 16 MiB coordinator budget. Our unit test proves this with a low-allocation repeated-row fixture. A PostgreSQL integration test retrieves a single 1.1-million-character value and verifies that the 2 MiB scan accounting limit rejects it despite a one-row result. A subsequent JDBC query succeeds.

The query counter is cumulative. It intentionally counts values again when we materialize a new row, even when a Java object may be shared. This avoids complicated accounting and uncharging across the first generation of operators. At most two active coordinator jobs each have a 16 MiB cumulative accounted budget, plus separately bounded scan materialization. This is an estimate of engine-managed canonical row data, not a measured JVM heap ceiling. Hash map metadata, list capacity, JDBC driver buffering, thread stacks and already returned results held by callers require additional memory. A driver may allocate or buffer a large value before our row mapper sees it. Streaming, heap profiling, result retention and a container memory limit remain necessary for a deployed service.

## 6. Deadline, cancellation and failure handling

These events have different meanings:

- A **queued cancellation** removes a waiting job from the admission queue under the job lock. It finishes immediately with reason `CANCELLED` and never calls a database.
- A **queued timeout** occurs when its deadline alarm fires before a worker is available. It frees admission capacity and finishes with `TIMED_OUT`.
- A **running cancellation** sets the shared reason, interrupts the coordinator's blocking wait and asks registered JDBC statements to cancel on separate bounded cancellation workers.
- A **source failure** aborts the query. The completion queue exposes the first completed exception, the sibling scan is signalled and interrupted, queued sibling work is removed, and the original source failure is preserved.
- **Shutdown** closes admission, requests cancellation of accepted jobs and waits for worker cleanup, then shuts down the source, deadline and cancellation executors.

The most important subtlety is that a successful `FutureTask.cancel(true)` call marks the future cancelled immediately. The underlying task may still be executing finally blocks, closing a connection, or waiting for driver cancellation. In our engine each scan has a distinct exit latch. Its `run()` method releases the latch in `finally`, and a cancelled scan removed from its source queue also releases that latch because it never runs. The coordinator waits for real exit before publishing a cancelled or failed terminal result. This ensures the query stops owning source resources before completion is visible to callers. Source workers remain occupied until their task actually exits.

The driver-level call `Statement.cancel()` may itself do network I/O. Running it on the same blocked source thread would be ineffective. We dispatch it through two bounded cancellation workers, register/unregister open statements around execution, and check the control before opening a connection, before executing SQL and while reading records. If cancellation dispatch is saturated or a driver fails cancellation, its statement and socket timeouts still apply. Deadline enforcement is cooperative. Cleanup can extend beyond the deadline and a non-cooperative reader can hold its worker until it returns. We never publish a successful partial result after accepting cancellation.

`Job.stop` and `Job.finish` synchronize on one job instance. Once terminal, cancellation fails and its result remains immutable. If cancellation wins before final result publication, the result reports the stop reason instead of a successful result. This prevents the race where a user receives both a cancelled status and a successful query result.

## 7. What we tested on actual databases

The integration suite checks simultaneous submitted queries against PostgreSQL and MySQL, comparing complete results with the known fixed fixture. It also runs controlled, intentionally slow SQL statements (`pg_sleep(10)` and `SLEEP(10)`) through the real JDBC reader. The test queries the respective database's activity view as the reader user, observes the slow statement active, requests cancellation, checks that the job finishes with the cancellation reason and that its reader cleanup completed, observes zero matching active diagnostic statements, and runs a new query successfully through the same source lane.

Measured cancellation-to-observed-cleanup in the full benchmark verification run on 19 December 2026:

| Database | Time after cancel request | Verified afterward |
|---|---:|---|
| PostgreSQL | 21.457 ms | Slow statement absent; subsequent query returned 5 rows |
| MySQL | 42.152 ms | Slow statement absent; subsequent query returned 6 rows |

These durations include the subsequent database activity observation round trip, and are single-run observations. They do not establish a general cancellation latency guarantee. The tests use genuine slow SQL and verify activity before cancellation, so they exercise actual database behavior rather than only simulated interruption.

A follow-up verification also exercised a real PostgreSQL deadline of two seconds. The test observed a running ten-second sleep statement, let the deadline expire, and verified `TIMED_OUT`, cleanup, no remaining matching active statement and successful reuse of the same source lane. Submission through the final activity observation took 2,053.833 ms, including the cleanup and diagnostic query after the two-second deadline. An intentionally missing MySQL relation additionally produced the original JDBC `SQLException` for the complete federated query; the next query in the same service returned the expected three rows.

The final verification passed 36 unit tests and 10 integration tests. New test coverage includes latches proving concurrent overlap, original input order independent of completion order, early sibling failure and cleanup, queue overflow, queued cancellation and expiry, running deadline, cancellation terminal state after cleanup, source-lane isolation, same-source join without deadlock, invalid SQL with no source reads, shutdown, row and byte limits, actual JDBC cancellation, a real source deadline, and recovery from an actual SQL error.

## 8. Performance benchmark design

The concurrency harness reuses the separate 800-order and 800-payment synthetic benchmark tables from Unit 03. It uses the exact same optimized logical query in both modes: the selective late-delivery and high-value-payment query. Both strategies fetch 80 rows from PostgreSQL, 80 from MySQL, and return 80 evidence rows. The entire result (including columns, source row/cell counts, intermediate count and accounted row bytes) must match for every pair. In this run both strategies accounted 103,840 row bytes for the selective query.

We timed from just before sequential `QueryExecutor.execute` or concurrent `QueryService.submit` through receipt of a complete result, including real JDBC connections, scan planning and scheduling overhead in their respective modes. Each query is bound before timing. The benchmark uses three warm-up pairs and eleven measured pairs, alternating sequential-first and concurrent-first to reduce systematic cache bias. Each pair checks result equality. The service and source pool threads are reused across concurrent runs. There is no database connection pooling yet, so each JDBC scan opens a fresh connection.

Two paired workloads isolate different conditions:

1. Real local Docker PostgreSQL and MySQL with no injected delay.
2. The same real JDBC queries plus 100 ms of deliberate Java-side delay before each source call, modelling independent slow connector waits. This is a controlled latency experiment, not a measurement of a remote cloud deployment.

## 9. Actual performance results, 19 December 2026

| Workload | Strategy | Median ms | Min–max ms | Returned rows |
|---|---|---:|---:|---:|
| Real local JDBC | Sequential | 31.962 | 27.537–35.999 | 80 |
| Real local JDBC | Concurrent | 20.742 | 17.295–30.473 | 80 |
| Controlled +100 ms per connector | Sequential | 272.665 | 239.466–294.946 | 80 |
| Controlled +100 ms per connector | Concurrent | 133.576 | 125.245–149.960 | 80 |

The local query median decreased by 35.10% (about 1.54× speedup). The controlled delay median decreased by 51.01% (about 2.04× observed speedup). With multiple independent equal-duration waits, the idealized overlapping I/O computation gives a speedup near 2 before other overhead. Small variations in measured connection times, scheduling, JVM and database work explain why a particular sample comparison can sit slightly above or below that model. Results are local observations with the existing pinned Docker databases and Java 21; they do not imply the same remote or production speedup.

All 28 pairs, including warmups, returned identical results. The underlying optimization strategy and transfer counts were held constant so concurrency is the experimental variable.

Individual measured durations in milliseconds, in execution order:

| Workload | Strategy | Samples |
|---|---|---|
| Real local JDBC | Sequential | 35.999, 33.090, 32.702, 32.898, 31.962, 29.143, 31.706, 30.422, 33.456, 28.107, 27.537 |
| Real local JDBC | Concurrent | 22.294, 20.742, 21.315, 30.473, 22.533, 21.565, 19.404, 18.312, 18.993, 18.516, 17.295 |
| Controlled delay | Sequential | 267.871, 272.491, 259.871, 253.057, 294.946, 274.714, 239.466, 277.368, 276.038, 272.665, 274.885 |
| Controlled delay | Concurrent | 133.576, 130.305, 129.777, 149.960, 133.533, 127.089, 147.428, 137.211, 125.245, 146.363, 136.166 |

## 10. Mixed workload and admission benchmark

The third benchmark simulates six requests competing for the same two database services. Three queries read 800 PostgreSQL benchmark rows with a controlled 200 ms Java-side connector delay. Three queries read six MySQL fixture payments without injected delay. We first execute these six requests sequentially as a reference and verify all results with the concurrent workload. In the concurrent run, a latch holds the first two source calls until the other four requests are queued. This makes the saturation scenario deterministic and assures that the seventh submission encounters a full queue. After the rejection, the gate opens and all accepted queries execute against real databases.

| Capacity observation | Actual result |
|---|---:|
| Active coordinators at admission saturation | 2 |
| Waiting queries at saturation | 4 |
| Accepted queries | 6 |
| Rejected excess queries | 1 |
| Peak active PostgreSQL scans | 1 |
| Peak active MySQL scans | 1 |
| Sequential batch duration | 805.634 ms |
| Scheduled batch duration | 696.499 ms |

The scheduled run completed the same six accepted queries in 13.55% less wall-clock time in this single controlled batch. Observed batch throughput was about 7.45 versus 8.61 completed queries/second. These values include the artificial delay and, for the scheduled run, admission/gate overhead. They demonstrate the bounded behavior and provide an observed latency comparison for this workload; the repeated paired benchmark provides the stronger latency evidence.

| Job | Source | Queue wait ms | Coordinator execution ms | Total ms |
|---|---|---:|---:|---:|
| 1 | PostgreSQL slow | 1.071 | 240.453 | 241.524 |
| 2 | MySQL quick | 0.910 | 44.931 | 45.841 |
| 3 | PostgreSQL slow | 40.557 | 423.470 | 464.026 |
| 4 | MySQL quick | 235.268 | 33.867 | 269.135 |
| 5 | PostgreSQL slow | 269.166 | 420.229 | 689.395 |
| 6 | MySQL quick | 464.022 | 30.788 | 494.810 |

The first quick MySQL job completes while the slow PostgreSQL job is still active. However, the later MySQL jobs spend substantial time in the query admission queue even though MySQL is often idle. The FIFO coordinator scheduler admitted a second PostgreSQL query before some later MySQL queries. That coordinator had to wait for the PostgreSQL source lane, occupying one of the two active query slots. This is an actual head-of-line blocking example. It motivates source-aware admission or priority scheduling after the current reliable baseline. A higher thread count alone would not remove the database's capacity constraint.

The final regression also reran the entire Unit 03 optimization benchmark after the concurrency and resource accounting changes. Each of its 36 execution pairs again matched the deterministic result and transfer-count oracle. The selective baseline/optimized source rows remained 1,600/160 and cells remained 5,600/480; measured medians in that later sequential optimization run were 36.376/32.881 ms. Projection-only and low-benefit cases retained their expected data-transfer counts. The prior optimization result remains reproducible as a count-based comparison.

## 11. Reproduce the work

After starting the local Docker databases as documented in `infra/README.md`, run from the project root in PowerShell:

```powershell
.\infra\verify-federation.ps1 -ConcurrencyBenchmark
```

The script verifies the Java unit and real JDBC integration tests, runs the two demo entry points, idempotently seeds the isolated synthetic benchmark tables, and executes the concurrency harness in a separate Java 21 process. The benchmark emits all measured samples, source counts, accounted byte estimates, rejected admission count, per-source peak concurrency and the mixed-job timings.

To verify both optimization and concurrency suites after one table seed operation:

```powershell
.\infra\verify-federation.ps1 -Benchmark -ConcurrencyBenchmark
```

You can also run the normal SQL demo using `FQE_SQL` and `FQE_SCAN_MODE` exactly as earlier lessons describe. Its execution now uses the concurrent query service. The sequential executor is retained as a reference path in tests and benchmarks.

## 12. Interview questions and answers

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-04-questions).

## 13. Where the project stands

We have a functioning two-source SQL engine with rule-based predicate/projection optimization, bounded workers, deadline/cancellation handling and repeatable correctness and performance tests. It runs in one Java coordinator process with independent PostgreSQL and MySQL database processes. The concurrency and resource work is local and in-memory. The Olist historical workload, source-aware scheduling improvements, large-data streaming, connection pooling, durable HTTP query/result storage, MongoDB, AI query proposal and hosted deployment remain future units. The next phase should verify practical larger data access within controlled resource limits before claiming production or cloud scalability.

## Cooperative cancellation inside hash joins

Both ordinary and historical queries now pass the shared QueryControl to the hash join. The build, probe and match loops each check the deadline and cancellation signal. The match-loop check matters because one key can produce many results before the next probe. Cancellation unwinds the operator before it returns a result to the job service. A deterministic regression requests cancellation on the first build item and checks that the next item is never consumed. All 70 Java tests passed locally.
