# Unit 20 — Multiple execution workers

[Learning guide](../../LEARNING-GUIDE.md) | [Interview handbook](18-software-engineering-interviews.md#multiple-worker-questions)

## Why multiple processes?

Several Java threads inside one coordinator share the same JVM, memory, and one scan lane per backend type. Multiple application processes can run different jobs independently and share durable metadata. This extends throughput and failure isolation for concurrent requests. Each query still executes in one process.

## How it works

1. In shared mode, each process takes the shared variant of the existing PostgreSQL session lock in [CoordinatorLease.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/CoordinatorLease.java). The legacy exclusive mode cannot join a store already in use by shared workers.
2. [JobRepository.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/JobRepository.java) acquires the same transaction lock for admission and shared claiming. A worker rereads global active capacity under that lock before atomically moving a queued job to RUNNING. No process can claim a RUNNING job.
3. [PersistentQueryService.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/PersistentQueryService.java) polls its running job's persisted state every 250 ms while waiting on the engine. A cancellation submitted to another process is delivered through the database. A local cancellation can also signal the in-process handle immediately.
4. Shared workers use the [renewable lease and one-retry policy from Unit 21](21-fenced-crash-retries.md). Result publication and the conditional RUNNING-to-SUCCEEDED transition are one transaction. A cancelled, expired, stale, or already terminal attempt cannot publish rows.

The global limit bounds tracked active jobs. A worker stuck in an external driver can retain resources beyond the grace period, so source-side connection limits and timeouts still matter. The mode assumes compatible catalog and identical global limit configuration across processes. It uses one shared PostgreSQL store and does not provide availability if that store is lost.

## Run locally

Use the existing [local fixture setup](../../infra/README.md) with the MongoDB profile and synthetic operations data. Build the JAR before running the benchmark.

```powershell
Set-Location backend
.\mvnw.cmd -B -ntp package
Set-Location ..
python infra/cloud/benchmark_shared_workers.py
```

For manual setup, set FQE_SHARED_WORKERS=true on every process, select distinct HTTP ports, and point all processes to the same initialized job store. Set FQE_LOCAL_WORKERS=1 for each worker instance or 0 for an API-only instance. The default -1 inherits FQE_ACTIVE_LIMIT. Start one instance and let metadata initialization finish before starting the others. Set identical active, queued and retention limits on every participant. Do not change modes while processes still share the store. The Render demo continues to use its single-process default.

## Original Unit 20 benchmark and fault checks

Two layouts share the same global limit of two active jobs, one PostgreSQL metadata database and the same real local PostgreSQL, MySQL and MongoDB sources. Each batch submits six concurrent aggregate jobs. The harness verifies four exact ordered output rows per job and checks observed overlap from database timestamps. It uses two warm-up batches and seven measured batches per layout. Elapsed time includes admission, status polling, and result retrieval. Each JVM is configured with a 192 MiB maximum heap.

| Layout | Median six-job batch | Jobs/second at median | Peak active jobs |
| --- | ---: | ---: | ---: |
| One JVM, two workers | 245.01 ms | 24.49 | 2 |
| Two JVMs, one worker each | 332.88 ms | 18.02 | 2 |

Raw batch times (ms) were 275.52, 277.48, 245.01, 231.59, 271.39, 240.12 and 239.61 for one process and 387.78, 391.21, 317.63, 345.01, 332.88, 295.15 and 332.32 for two. All 108 jobs across both layouts, including warm-up, matched the same reference rows.

A replay through a second process returned the original job ID and exact result. An API-only process cancelled a job whose worker's MongoDB proxy was blocked. The terminal result took 10,066.43 ms after the cancellation request, which includes external I/O cleanup. When a JVM was killed mid-query, another JVM executed a new job correctly and the abandoned job expired without publishing results. The 73-test Java suite also passed.

The benchmark is one local workload and does not establish a throughput advantage in production. Multiple processes bring separate scan lanes plus separate connection pools and JVM overhead. Equal global job concurrency does not imply equal source concurrency.
