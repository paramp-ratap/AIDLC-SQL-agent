# Unit 23 — Worker heartbeats and process health

[Learning guide](../../LEARNING-GUIDE.md) | [Interview handbook](18-software-engineering-interviews.md#worker-heartbeat-questions)

## How the check works

Each JVM that executes jobs creates a new random worker ID at startup. A dedicated scheduler writes one heartbeat approximately every second to the existing PostgreSQL metadata database. The record includes configured worker slots, the number of local engine handles observed during the heartbeat, and a database-generated timestamp. API-only instances have no worker ID and do not heartbeat.

The operator can call GET /v1/workers/health. The response includes the local worker UUID for that HTTP instance and up to 100 of the most recently seen workers in the last day. The primary token has operator access. Reviewers retain access to their own job metrics. Old registry rows are pruned at worker startup.

| Status | Meaning |
| --- | --- |
| HEALTHY | PostgreSQL has seen a heartbeat in the past three seconds. |
| STALE | No heartbeat was observed for three seconds and the process did not report a stop. |
| STOPPED | The process reported a graceful shutdown after its workers stopped. |

The heartbeat scheduler is outside the execution pool, so a blocked source query does not stop liveness reporting. Conversely, a healthy heartbeat only proves recent database contact. It does not prove a query can finish or that its database dependencies are healthy. Active handles are a last-observed count and may still be nonzero on a stale row. The three-second process threshold does not authorize reassignment. Individual job leases and attempt fences still govern retries and publication.

Read [PersistentQueryService.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/PersistentQueryService.java) for the scheduler, [JobRepository.java](../../backend/src/main/java/io/github/jainam2808/fqe/jobs/JobRepository.java) for the registry writes and classification, and [ApiSecurity.java](../../backend/src/main/java/io/github/jainam2808/fqe/api/ApiSecurity.java) for operator authorization.

## Worker death benchmark

The harness runs against real local PostgreSQL, MySQL and MongoDB. It verifies that a worker held on a blocked MongoDB read still advances its heartbeat. A second JVM completes a query before the fault. The harness kills the blocked JVM and polls both process health and job status approximately every 50 ms until the victim is stale and the retried job is successful. Every trial checks the same job ID, the exact four rows, two claims and one committed result record. It checks that the survivor remains healthy throughout.

| Local trial | Kill to stale status | Kill to successful retry |
| ---: | ---: | ---: |
| 1 | 2,904.62 ms | 2,992.36 ms |
| 2 | 2,408.10 ms | 3,028.72 ms |
| 3 | 2,895.08 ms | 3,131.12 ms |
| Median | 2,895.08 ms | 3,028.72 ms |

The surviving process stayed healthy across all samples. The ordinary job metrics reported three retries, 99 successes and one cancellation in the latest 100 jobs. The benchmark also verified that API-only instances do not register and that no token and the reviewer token received 401 and 403 respectively on the operator route. The real PostgreSQL lifecycle test verified HEALTHY, STALE, return to HEALTHY and STOPPED, including protection against a late heartbeat reviving a stopped row. All 73 Java tests passed locally.

These timings start at the kill request and end at the corresponding observed API response. A process dies between heartbeat writes, so detection can occur before or after three seconds from the kill request depending on the age of its last heartbeat and polling delays. No alerting service or hosted rollout was part of this benchmark.

Reproduce with the [local fixtures](../../infra/README.md), including the Mongo profile and synthetic operations data:

```powershell
Set-Location backend
.\mvnw.cmd -B -ntp package
Set-Location ..
python infra/cloud/benchmark_shared_workers.py
```
