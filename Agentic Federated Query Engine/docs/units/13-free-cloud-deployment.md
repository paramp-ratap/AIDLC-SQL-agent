# Unit 13 — Free cloud deployment

**Status (21 December 2026)** — complete. The [live workbench](https://federate-query-engine.onrender.com) runs on Render Free in Virginia, connects to Neon Free, TiDB Starter and Atlas Free, and uses Groq Free for validated AI proposals. The HTTPS acceptance suite and browser test passed with all three real cloud sources. The public synthetic data remains read-only to the query engine, and the temporary Atlas writer was deleted.

## 1. What deployment means

Every earlier unit ran processes on the development PC. Deployment gives users a reachable HTTPS endpoint powered by a hosted Java process, a static React bundle, and stable cloud database endpoints. It also means managing a finite CPU and memory budget, controlling database access, keeping credentials out of the source repository, handling restarts and proving the service works from a separate browser. The project remains a Java federated query engine with the same parser, optimizer, joins, aggregation, job API and React workbench.

Our public sample is a deterministic original IT operations dataset. This avoids distributing the noncommercial Olist archive and demonstrates a general-purpose engine on three independent source technologies. The local full Olist benchmark remains part of the portfolio evidence and can be reproduced using the earlier instructions.

## 2. Free-tier architecture and choice

```mermaid
flowchart TB
  U[Recruiter browser] -->|HTTPS| R[Render Free web service]
  subgraph R[One Docker container]
    W[Built React UI] -->|same-origin /v1| J[Java Spring Boot coordinator]
  end
  J -->|TLS PostgreSQL JDBC| P[(Neon public source)]
  J -->|TLS PostgreSQL JDBC| M[(Neon job metadata)]
  J -->|TLS MySQL JDBC| T[(TiDB Starter)]
  J -->|TLS MongoDB driver| A[(Atlas Free)]
  J -. optional HTTPS .-> G[Groq Free inference]
```

A multi-stage Docker build puts the compiled React assets inside the Spring Boot JAR. The final image runs one JRE process. The public URL serves the workbench HTML and its hashed assets, and API requests use the same origin. This avoids maintaining a second hosted frontend, CORS configuration and another deployment pipeline. Direct SQL works without hosted AI. The existing local development Vite proxy is still available. The Java backend has no use for a paid GPU instance. A remote model API is optional in the cloud, and its proposals go through the same `QueryPlanningAgent` validation and bounded repair as the local model.

Our region choice is Render Virginia, because the linked Neon project `odd-frog-30378104` is in `aws-us-east-1`. Using a nearby region reduces database network round trips, particularly for metadata query lifecycle traffic. Prefer TiDB's closest available free region and retain the user's existing Atlas Free cluster to avoid creating an extra one. Actual provider locations and performance will be recorded after verification.

| Component | Selected tier and published constraints on 20 Dec 2026 |
|---|---|
| Compute | Render Free Docker web service, 512 MB RAM and 750 workspace instance hours per month, with sleep after 15 minutes without inbound traffic. [Free services](https://render.com/docs/free), [pricing](https://render.com/pricing) |
| PostgreSQL source + metadata | Neon Free, confirmed via authenticated CLI. The docs list 1 GB per project, 100 CU-hours and 5 GB egress per month, with scale-to-zero and suspension when free resource quotas are reached. [Neon plans](https://neon.com/docs/introduction/plans) |
| MySQL-compatible source | TiDB Cloud Starter at $0 spending limit. Its published first-five-instance allowance includes 5 GiB row storage, 5 GiB column storage and 50 million request units per month. [Spending limit](https://docs.pingcap.com/tidbcloud/manage-serverless-spend-limit/) |
| Document source | Atlas Free (M0), 0.5 GB storage and a rolling 7-day transfer allowance of 10 GB inbound/outbound each. Free cluster idle pause is possible. [Atlas limits](https://www.mongodb.com/docs/atlas/reference/free-shared-limitations/) |
| Optional inference | Groq Free plan with `openai/gpt-oss-20b`. The published initial table lists 10 requests/minute and 100/day, 8K tokens/minute and 200K/day for this model; the actual account limits govern. [Model limits](https://console.groq.com/docs/rate-limits), [structured outputs](https://console.groq.com/docs/structured-outputs) |

Use accounts without payment methods, paid addons or automatic quota upgrades. Render's free compute still counts toward the workspace's included bandwidth and build minutes. With no payment method it suspends services or blocks builds once those limits are exhausted. Use the published free plan and do not use artificial keep-alives. Hosted quotas and terms can change; verify plan and usage in the dashboards before increasing resources.

## 3. The release design

### Build versus runtime

`Dockerfile` defines three stages. A Node build stage uses the frontend lockfile with `npm ci` and creates optimized HTML, CSS and JavaScript. A Maven/Java 21 stage packages compiled backend code and copies the frontend output into `src/main/resources/static`. The final JRE stage contains only that JAR and the public catalog descriptor, runs as a non-root system user, and exposes port 10000. Render supplies `PORT` and sets the public address boundary via its proxy and managed TLS.

`.dockerignore` uses a tight allowlist of build inputs. Real credentials, raw Olist data, local npm packages, Maven build artifacts, ignored output and benchmark results are not part of the container build context. No secrets are injected into the frontend bundle. `render.yaml` defines a single `plan: free` Docker service, `region: virginia`, `/v1/healthz` health check and explicitly disabled automatic deployments. Operator credentials are prompted as environment values rather than committed. Render's free services use an ephemeral filesystem, so job status, plans and results remain stored in Neon PostgreSQL.

### Backend cloud configuration

`ConfiguredSources` resolves JDBC connection URLs and usernames using configured environment variable names and accepts an optional MongoDB URI provided by a secret variable. Local host/port configuration continues to work. `MongoFixtureSources` uses `ConnectionString` for the Atlas SRV endpoint and applies the same bounded connection pool, timeouts and retry policy. SRV DNS records discover the Atlas replica-set hosts. The cloud catalog has only four permitted synthetic relations across three logical source aliases. The URI and connection passwords are never included in API metadata or committed config.

`FqeApplication` and `application.properties` support external metadata JDBC settings, a provider selection for the model, cloud resource limits and the public listening address. `ApiSecurity` permits anonymous GET/HEAD for `/`, `/index.html`, `/assets/**` and `/v1/healthz`; every other API route still requires a valid bearer token. Both Java and React run on one origin. Spring Security still enforces the owner boundary over persisted jobs. The public site is intended for invited reviewers with a separately issued reviewer token. Since reviewer history shares that dedicated identity, use the token only on synthetic public data and keep the primary token private. The app is not a general anonymous multi-tenant hosting platform.

### Resource control for free compute

| Setting | Public container |
|---|---:|
| JVM heap maximum | 192 MiB |
| Metaspace / code cache / direct memory caps | 128 / 48 / 48 MiB |
| Active durable jobs | 1 |
| Queued durable jobs | 4 |
| Active source scans per backend | 1 |
| Mongo connection pool maximum | 1 per configured alias |
| Metadata Hikari maximum pool size | 4 |
| Idle worker polling | 1,500 ms, with wake-up on submission |
| Accepted queries per owner | 25 in a rolling 24 hours |
| Terminal job retention | 24 hours, cleaned on subsequent admission |
| SQL and result limits | Existing bounded read-only dialect, source scan and result limits |

`JobRepository` applies configurable capacity, retention and daily admission limits within the existing advisory transaction lock. Repeated idempotency keys replay the same job while its record is retained. New submissions share an owner limit, and old completed results cascade out through metadata foreign keys. Active jobs are never deleted by retention. The default local configuration preserves the previous two-worker/four-queue setup and unlimited history. `PersistentQueryService` sizes its workers using the repository limit and slows background database polling on the free profile. The query execution pool uses the same active limit.

The direct Neon endpoint matters for the existing `CoordinatorLease`: PostgreSQL's session advisory lock is held by one actual JDBC connection while the coordinator is running. Transaction-pooled endpoints can switch backing sessions and are unsuitable for session locks. The metadata and source URLs use `sslmode=verify-full` and the Java TLS trust store. TiDB JDBC uses `VERIFY_IDENTITY`, which validates the server certificate and hostname. Atlas SRV clients use TLS. Seed scripts use certificate verification as well. Dedicated source users get read access only; the separate job role can create and write tables only in its dedicated metadata database. Render outbound region IP ranges are allowlisted on Atlas, alongside a temporary local seed IP. Render shares outbound ranges with other regional services, so credentials remain an independent boundary. [Render outbound IPs](https://render.com/docs/outbound-ip-addresses), [TiDB TLS](https://docs.pingcap.com/tidbcloud/secure-connections-to-serverless-clusters/), [Atlas database users](https://www.mongodb.com/docs/atlas/security-add-mongodb-users/).

## 4. Seed the public data safely

The deterministic synthetic generator in `infra/load_catalog_data.py` now exposes `operations_fixture()` independently of the local Docker and Olist import steps. It creates 600 assets, 800 service records, 600 signals and reference evidence in memory; two maintenance windows are seeded separately. No Kaggle files are read by the public seed process. `infra/cloud/seed.py` uses that generator and the following dataset distribution.

| Source | Allowlisted relations | Current state |
|---|---|---|
| Neon | `ops_pg.operations.assets`, `ops_pg.operations.maintenance_windows` | Real Free project seeded and read-only privileges verified |
| TiDB | `ops_mysql.operations.service_events` | Active Starter, AWS Virginia, 800 rows and dedicated TLS SELECT-only role verified |
| Atlas | `ops_mongo.operations.asset_signals` | Existing Free cluster active; operations-scoped read user created; seeding pending |
| Neon metadata | Private `fqe_public_metadata`, internal job tables | Real metadata writer and Java job persistence verified |

TiDB's generated Starter account prefix makes the full username longer than a simple local user. The initial long reader name did not create successfully; using the shorter suffix `fqe_reader` allowed the seed and read-only grants to pass. The packaged Java application also exposed a TiDB compatibility difference: Connector/J normally propagates `Connection.setReadOnly(true)` as a server transaction setting, which TiDB rejects. We configured `readOnlyPropagatesToServer=false` on the TiDB JDBC URL, as recommended by [PingCAP](https://docs.pingcap.com/developer/java-app-best-practices/). The Java driver retains its read-only check and the SELECT-only database account remains the server-enforced boundary. The subsequent real Neon + TiDB + local MongoDB release verification passed all 139 evidence rows, all four grouped rows, matching digests, and browser verification. It measured 49,281 ms startup, 13,408 ms baseline and 10,306 ms optimized HTTP admission-to-retrieval, with 207.48 MiB cgroup peak. These are cross-region measurements from the local container. The seed uses distinct local seed-owner settings at `infra/cloud/.env` and writes only app runtime settings to ignored `infra/cloud/.env.runtime`. The already-linked unpooled Neon URL lives in the existing ignored root `.env.local`; it is used for the dedicated public DBs and roles. `seed.py --source neon` has succeeded with verified TLS. It created `fqe_public_source`, `fqe_public_metadata`, `fqe_public_reader`, and `fqe_public_jobs` with distinct secrets. The reader verified 600 assets and no INSERT privilege. The metadata role verified schema CREATE privilege. The mixed release test exercised real metadata migrations, owner-scoped jobs and persisted results. No existing Neon database was overwritten. The Python seeder accepts one source per run so later hosted steps can be retried independently. Runtime secrets are generated once, stored before provisioning and reused on retry. The owner and reader connection details remain separate.

### Optional hosted model

`PlanningModel` defines the three-field proposal schema shared by Ollama and the new `GroqPlanningModel`. The Groq adapter makes a bounded HTTPS request with JSON Schema structured outputs, low reasoning effort, 1,024 completion tokens and at most 30 seconds per call. It keeps provider messages generic on failure and returns HTTP 429 for provider quota exhaustion. The existing deterministic SQL planner and review-then-Run UI remain unchanged. The default release provider is `disabled` until a real free key is available. A missing provider returns HTTP 503 on the AI route, leaving direct SQL, job history and other functions available. A live Groq test on 21 December passed in the packaged Java runtime. `openai/gpt-oss-20b` planned the supplied fully specified three-source aggregate in 2,056 ms, and the coordinator returned all four expected group rows. The 512 MiB container peaked at 218.59 MiB; the same-origin browser check passed. The unit test uses a controlled local HTTP endpoint to check the outgoing strict schema and auth header, valid response decoding, quota and error mapping. This is protocol-level verification, rather than a live inference result.

## 5. Reproducible release verification and measured results

`infra/cloud/verify_release.py` builds on the original synthetic oracle. Its default mode starts the release image under 512 MiB RAM with no swap above that limit and 0.5 CPU, uses the existing three local source containers and creates an isolated temporary metadata database which it removes afterward. It verifies anonymous HTML/JS static delivery, unauthorized API rejection, dynamic catalog, 1+4 capacity, SQL results/digests in both execution modes, aggregates, pagination, owner isolation, idempotent replay, daily cap and disabled AI behavior. It also runs a Chrome/Playwright test using the same-origin workbench and compares the four exact region rows. The `--neon` mode verifies the actual cloud PostgreSQL source and metadata role with local MySQL and MongoDB, preserving the dedicated cloud job history subject to retention. The `--url` mode verifies the full deployed HTTPS URL and records the hosted measurements when it is available.

| Measured metric | Local production image | Mixed with real Neon |
|---|---:|---:|
| Container startup to healthy | 26,474 ms | 41,330 ms |
| Exact evidence result | 139 rows | 139 rows |
| Exact aggregate result | 4 groups | 4 groups |
| Baseline HTTP admission-to-retrieval | 3,477 ms | 12,696 ms |
| Optimized HTTP admission-to-retrieval | 724 ms | 10,044 ms |
| Baseline engine time | 1,073 ms | 2,825 ms |
| Optimized engine time | 211 ms | 2,348 ms |
| Aggregate HTTP admission-to-retrieval | 890 ms | 8,860 ms |
| Maximum cgroup memory | 208.25 MiB | 211.55 MiB |
| Complete ordered result digest equality | Passed | Passed |
| Same-origin browser check | Passed | Passed |

The two local measurement configurations are single-run measurements with real data and sources. HTTP time includes coordinator scheduling, metadata persistence, network latency, polling and page retrieval. Neon in Virginia adds cross-region database round trips from the development PC. The hosted Render Virginia measurements below show the measured improvement in end-to-end latency. Cgroup memory peaks include the container's tracked allocations and are distinct from heap utilization or reserved JVM limits. Source data is deliberately small for free hosting. The release tests do not claim the free cloud can sustain the historical Olist workload. The initial container startup failed due to JSON deserialization of the absent primitive Mongo port field when using an SRV URI. Making the port nullable when URI configuration is chosen and explicitly validating the local connection format fixed the issue. The health probe also now tolerates connection resets during startup and exits promptly when the temporary container fails. All actual result rows matched the independent oracle. The full existing local regression workflow also passed 68 Java unit tests and 13 real database integration tests, followed by dynamic catalog, original Olist aggregation, owner-scoped API security, pagination, overload, cancellation and abrupt restart checks. `benchmarks/runs/cloud/local-release.json` and `neon-mixed-release.json` preserve the local run measurements and release browser output in ignored files.

## 6. Hosted deployment troubleshooting and acceptance

The first Render build completed but Spring Boot exited during MongoDB schema discovery. The exact `$in` predicate was reproduced against the real Atlas Free cluster and returned AtlasError 8000 (`can't get regex from filter doc not a regex`). Equality filters for individual configured collection names work on Atlas. The coordinator now requests one exact name per configured collection while keeping validator-based schema checking and the same catalog scope. All 68 Java unit tests passed after the change. Both approved Virginia outbound CIDR ranges are active in Atlas. The corrected deployment became live and passed the HTTPS verification. Spring Boot logged 20.601 s to discover four relations and 66.897 s for its startup.

The [deployment runbook](../../infra/cloud/README.md) reproduces the setup. The corrected public HTTPS release passed health, asset delivery, unauthorized catalog rejection, four-table authenticated catalog discovery, capacity limits, the independent result oracle, digest equality, four-group aggregate, owner isolation, idempotent replay, live AI and Chrome browser verification. If a provider requires a paid plan or card, stop that provisioning step and keep the verified package. A free service can go idle, throttle or suspend, so demonstrate with a real visit before sending the URL to a reviewer. Avoid keeping the workspace alive continuously.

### Actual hosted benchmark

| Metric | Baseline | Optimized |
|---|---:|---:|
| End-to-end HTTP query and retrieval | 10,381 ms | 4,073 ms |
| Engine execution | 2,600 ms | 1,001 ms |
| Source rows retrieved | 2,000 | 1,303 |
| Source cells retrieved | 14,000 | 4,501 |
| Joined rows before coordinator filtering | 800 | 205 |
| Accounted row bytes | 2,319,682 | 956,413 |
| Exact result rows | 139 | 139 |

Both modes returned the same ordered result digest. In this single paired run, the optimization reduced HTTP latency by 60.8%, source rows by 34.9% and source cells by 67.9%. Predicate pushdown filters rows at each database before transferring them, and projection pushdown requests only required columns. Fewer rows and cells also reduce the work done by the coordinator's hash joins. The measured wall time includes HTTP and persistent job handling, while engine execution time measures work inside the engine.

The direct SQL aggregate returned four regions in 3,056 ms. Groq `openai/gpt-oss-20b` generated a validated proposal in 2,952 ms on the first attempt; executing its SQL returned the same four groups in 2,374 ms. The browser scenario passed in 4.2 seconds. The verification observed the health endpoint after 88,457 ms while the new release was starting. These are single-run measurements, with no repeat-load or percentile claims. The hosted verifier output is in the ignored `benchmarks/runs/cloud/hosted-release.json`.

The [public workbench](https://federate-query-engine.onrender.com) requires the dedicated reviewer bearer token for database and AI routes. Find it locally in the ignored `infra/cloud/.env.runtime` as `FQE_REVIEWER_TOKEN`. Share the reviewer credential privately. A sleeping free instance can take time to wake up. The demonstration scans up to 2,000 synthetic rows across three queried sources and discovers four relations, while the earlier Olist benchmark remains reproducible locally.

## 7. Interview preparation

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-13-questions).
