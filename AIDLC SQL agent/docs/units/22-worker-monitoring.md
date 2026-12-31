# Unit 22 — Worker monitoring and warm crash recovery

[Learning guide](../../LEARNING-GUIDE.md) | [Interview handbook](18-software-engineering-interviews.md#worker-monitoring-questions)

## What the endpoint measures

Send an authenticated GET to /v1/workers/metrics. The endpoint summarizes the caller's **100 most recently submitted retained jobs** in a single SQL read. It returns the sample size, number that reached a first claim, median and p95 initial queue time in milliseconds, jobs that reached a second claim, and terminal counts for success, failure, timeout, interruption and cancellation.

Initial queue time is database first-claim time minus admission time. The first timestamp stays unchanged when a retry updates the current attempt's start time. Jobs that never reached a first claim contribute to state counts and do not contribute to the latency distribution. Existing rows with an unambiguous first start are backfilled. Old retries with an unknown first start are excluded from the queue-time distribution. PostgreSQL percentile_disc selects an observed sample. When there are no timed samples, the two percentiles are null.

The snapshot is per owner across worker processes. It requires the same authentication as other job routes and never returns another owner's job data. Since the endpoint is a rolling snapshot, a job can drop out with new submissions or retention. The retry count tracks jobs whose second attempt actually started. It does not count a requeue that is still waiting on its next claim. This endpoint does not expose per-process heartbeats or a time-series history.

Start with [QueryController.java](../../backend/src/main/java/io/github/jainam2808/fqe/api/QueryController.java), then read [JobRepository.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/JobRepository.java) for the first-claim update and SQL aggregation. [JobRetryIT.java](../../backend/src/test/java/io/github/jainam2808/fqe/jobs/JobRetryIT.java) covers first-claim preservation across retries, state counters, and another owner's empty snapshot.

## Warm-worker benchmark

The harness runs on real local PostgreSQL, MySQL and MongoDB fixtures. For each trial, the first JVM claims a three-source query and stalls on a harness-owned Mongo proxy. The second JVM starts and completes a successful three-source query before timing begins. The harness then kills the process that owns the stalled job. It polls the same job ID from the already-running JVM and times kill request to the first observed SUCCEEDED response. It subsequently checks the exact four ordered rows, two claims, one persisted result and idempotent replay.

| Trial | Kill request to observed success |
| ---: | ---: |
| 1 | 3,049.50 ms |
| 2 | 2,894.67 ms |
| 3 | 4,105.63 ms |
| Median | 3,049.50 ms |

Each trial used two distinct JVMs, reproduced all four region rows, and committed one result record after two claims. The final owner snapshot contained 100 jobs with 100 queue samples, a 74 ms median, a 224 ms p95, three retried jobs, 99 successes and one cancellation. There were no failed, timed-out or interrupted jobs in that sample. The reviewer snapshot was empty. The separate PostgreSQL integration test exercised all five terminal counters and confirmed that the timestamp recorded on the first claim survived a retry. All 73 Java tests passed.

The warm sample excludes replacement startup. Unit 21's cold sample includes startup and result verification, so the two timings have different boundaries. With three crash samples, report the median and the individual times. These runs do not predict production tail latency.

Reproduce after starting the [local fixtures](../../infra/README.md), including the Mongo profile and synthetic operations data:

```powershell
Set-Location backend
.\mvnw.cmd -B -ntp package
Set-Location ..
python infra/cloud/benchmark_shared_workers.py
```
