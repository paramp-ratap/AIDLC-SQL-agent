# Unit 21 — Crash retries and fenced result publication

[Learning guide](../../LEARNING-GUIDE.md) | [Interview handbook](18-software-engineering-interviews.md#crash-retry-questions)

## What happens on a crash?

1. In shared mode, the claim transaction increments the job's attempt number and gives the attempt a three-second PostgreSQL lease. The process renews the lease approximately every 250 ms while waiting on active execution. An already expired lease cannot be renewed.
2. A surviving worker can put the same job back into QUEUED while the original deadline remains and the job has used only one attempt. A retry keeps its ID, owner, idempotency key, and original deadline. A second lease expiry terminates the job. Cancelled and deadline-expired jobs are never retried.
3. A worker must present its attempt number to renew, fail, or publish. The result transaction first checks the attempt, state, lease and deadline. It then inserts the unique result record and its rows. An insert failure rolls back the state transition. The state transition and unique job ID prevent two committed result sets even when a caller retries the commit path.
4. Cross-process cancellation remains cooperative. A cancelling worker renews during cleanup, within the existing deadline-plus-five-second cleanup window, and stops the source handle. A crashed cancelling attempt expires into CANCELLED.

Read [JobRepository.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/JobRepository.java) for the conditional SQL transitions, [PersistentQueryService.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/PersistentQueryService.java) for attempt-local handles and renewal, and [JobRetryIT.java](../../backend/src/test/java/io/github/jainam2808/fqe/jobs/JobRetryIT.java) for the PostgreSQL fencing regression.

## Scope and operational tradeoffs

Source execution can happen twice after a crash or loss of lease. Queries are read-only, and only one result set becomes visible. Re-execution may therefore see a newer source snapshot. Shared PostgreSQL is the lease authority, and one heartbeat write per wait interval per long-running job is a cost. A pause or database outage longer than three seconds can cause a live attempt to lose the lease. A retried job consumes an existing cluster admission slot, though briefly moving it back to the queue can exceed the new-submission queue threshold. A surviving idle worker is needed to notice expiry. The hosted single-process default keeps its existing restart behavior and does not retry crashed jobs.

Upgrade shared workers together. Stop old application versions before starting this version against the same store, let one instance finish schema initialization, then start additional instances.

## Actual benchmark and verification

| Local measurement | Result |
| --- | ---: |
| Crash to verified result, three trials | 6,356.97 ms, 6,282.61 ms, 8,447.41 ms |
| Median crash to verified result | 6,356.97 ms |
| Replacement JVM startup per trial | 5,977.22 ms, 5,961.77 ms, 7,817.03 ms |
| Steady state, one JVM with two workers | 236.33 ms median per batch, 25.39 jobs/s |
| Steady state, two JVMs with one worker each | 268.96 ms median per batch, 22.31 jobs/s |

Each crash trial produced one result record after two claims. Both steady-state layouts reached the two-job cap and returned exact results for all 108 jobs including warmups. JVM startup dominated the crash samples, so they do not estimate warmed-standby recovery time. The cross-process cancellation test also passed.

The harness runs against real local PostgreSQL, MySQL and MongoDB fixtures and a separate PostgreSQL metadata database. Each crash trial kills the worker after the job reaches RUNNING, starts a replacement JVM, and checks exact ordered rows, idempotent replay, two attempts and exactly one result record in PostgreSQL. Startup is included in recovery wall time. It also runs two steady-state layouts with a global active limit of two. There are two warm-up and seven measured batches of six concurrent jobs per layout.

Reproduce after starting and seeding the [local database fixtures](../../infra/README.md):

```powershell
Set-Location backend
.\mvnw.cmd -B -ntp package
Set-Location ..
python infra/cloud/benchmark_shared_workers.py
```

All 73 Java tests passed locally. The PostgreSQL integration test forces lease expiry without sleeping. It checks that the old attempt cannot renew, publish, or fail the replacement. It also races two simultaneous publishers for the winning attempt and checks duplicate publication and the terminal outcomes for retry exhaustion, cancellation, and deadline expiry.
