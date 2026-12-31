# Development, evaluation and deployment plan

## 1. AI-DLC execution method

Use the [AWS AI-DLC methodology](https://aws.amazon.com/blogs/devops/ai-driven-development-life-cycle/) and [open-source workflow](https://github.com/awslabs/aidlc-workflows) as reference. Development follows Inception, Construction and Delivery/Operations with artifacts kept in the project repository. Choose a compatible workflow tooling revision if we adopt the upstream runner; the plan itself can be executed using normal Git and Codex. The user approves meaningful architecture, scope and product decisions. Each construction unit translates requirements into code, evidence and a reviewable commit.

Artifacts: `docs/requirements.md`, `docs/adr/`, `docs/units/`, `docs/evaluation/`, `docs/deployment.md`, and `docs/decision-log.md`. Each unit records requirement IDs, inputs/assumptions, changed modules, acceptance tests, measured results, defects and outstanding work. Preserve decisions and evidence as projects evolve. Do not manufacture an AI-DLC completion record before the implementation exists.

### Inception checkpoint

The [inception foundation](00-inception-foundation.md) records the validated problem, exact Olist version and row counts, the hand-checkable fixture, the two-source investigation query and engineering decisions. First complete its F0–F4 feasibility gate before expanding to the broader plan below. Start Java 21 and Maven Wrapper, Calcite parser with a small engine and two JDBC sources first. Introduce Spring Boot around the verified core. Local Docker and Java were verified; dependency locking, database image startup and actual engine correctness remain outstanding. Hosting provider usage and model credentials remain implementation-stage decisions; no paid service is authorized.

## 2. Milestones and units of work

The first target is the F0–F4 feasibility gate, estimated at one to two weeks with scope refinement based on actual availability. The table below preserves the broader construction roadmap and its original indicative effort estimates; it is not a committed calendar. Re-estimate after the gate before deciding on a six-to-eight-week MVP target. Complete minimal two-source operators, safe pushdown and cancellation/admission tests before U4, even though the more advanced optimization and durable lifecycle work appears in U5/U6. Optional separate workers remain later.

| Unit | Indicative time | Deliverable | Exit check |
|---|---:|---|---|
| U0 | 2–3 days | Repo, build, ADRs, compose, data fixture | Fresh checkout builds; seed manifest and reference outputs reproducible |
| U1 | 4–5 days | Catalog + two JDBC connectors | Both sources discovered, typed scans stream, permissions and null/decimal cases verified |
| U2 | 4–5 days | SQL parse/bind/logical plan and local operators | Supported grammar accepted, invalid/restricted SQL rejected; golden single-source results |
| U3 | 5–7 days | Cross-source hash joins + bounded executor | Exact 2-source results, duplicates/nulls, concurrency and memory-limit tests |
| U4 | 4–5 days | Mongo logical source + three-source queries | After F0–F4 pass, exact 3-source demo and schema/collation/null cases documented |
| U5 | 4–6 days | Planner rewrite and cost model | Equivalent baseline/optimized results; recorded selectivity/transfer comparisons |
| U6 | 4–6 days | Jobs, persistence and robust lifecycle | New API supports status, cancel, timeout, failure, paging, ownership and restart behavior |
| U7 | 3–5 days | Agent proposals and evaluation | SQL path stands alone; schema-aware tool loop, clarification and validated proposal |
| U8 | 4–6 days | Workbench, deployment and evaluation | Public demo, raw metrics, run instructions, reviewable README and demo script |
| U9 | Optional | Separate workers, spill, extended SQL or cache | Each extension has its own design, correctness and measured evidence |

Some work overlaps naturally (job and API scaffolding precedes U6, fixture/evaluation grow with U1-U5). Every milestone includes reproducible tests where correctness warrants them. Keep a thin vertical slice working rather than postponing integration until the end.

### U0 tasks

- Check available JDK, Maven, Docker, Git and memory; select compatible dependency versions and lock them in build config.
- Initialize app, unit-test conventions, CI for build/test, environment templates and Docker Compose source services.
- Implement tiny deterministic fixture and an oracle script for Q01-Q03; capture expected output and manifest.
- Spike Calcite parser/binder for source-qualified aliases, INNER JOIN, aggregates and explicit unsupported features. Select parser strategy and record ADR.
- Define owner/session and result lifecycle contracts; avoid prematurely materializing all query results.

### U1–U3 tasks

- Define canonical scalar values, schemas, row batches, source capabilities, source IDs and read-only Connector contract.
- Implement JDBC dialect quoting and literal binding, connection pools and timeout cleanup. Register catalog and snapshot version.
- Lower AST to logical nodes; test aliases, ambiguous names, unsupported nodes, data type coercion policy and SELECT-only enforcement.
- Implement filter/project, aggregate, sort, limit and hash join as composable bounded operators. Use golden null/duplicate/decimal cases. Start simple memory accounting before larger fixtures.
- Schedule scans with bounded concurrency, propagate deadline/cancellation, test same-source cases, connector failure and result size limits.

### U4–U6 tasks

- Add registered MongoDB logical schema, equivalent filter translation and driver streaming behavior. Prove selected operations against oracle.
- Design logical rule transforms, estimated row counts, width/cardinality model, join-order search and explain payload with chosen/rejected alternatives.
- Implement baseline/optimized plan modes and instrument scan input/output/bytes. Verify equivalence on fixture and scales before perf conclusions.
- Add durable jobs and bounded results, owner-scoped result retrieval, atomic state changes and idempotent cancel/submission. Ensure no partially finalized result is reported complete. Handle interrupted work on restart and expired artifacts.

### U7–U8 tasks

- Model provider SPI, structured proposal and catalog tools; SQL validation and execution through the same engine. Add bounded correction and meaningful clarification.
- Build the workbench with example SQL, natural-language proposal, source view, explain tree, status/results and benchmark comparison. UI and API show unsupported cases accurately.
- Run full acceptance matrix, benchmark baseline versus optimized, replay failure injection, capture logs and metrics, and inspect deployment under its real memory/time configuration.
- Publish demo and code with a reproducible setup and concise architecture document. Record a four-minute walkthrough using exact known queries and measured outcomes.

## 3. Correctness evaluation

The principal oracle is DuckDB containing the same exported logical rows as the source databases, with canonical column types and the same query definitions rewritten to its local qualified table names. Record the mapping and normalization. For Olist and generated data, ingest the identical immutable input into source systems and the oracle. Use independently written SQL and small hand-checked cases to detect shared modeling errors. Compare ordered result sequences only where SQL supplies complete ordering; otherwise use a canonical multiset including duplicate counts, sorted by type-aware keys or a collision-resistant per-row encoding plus counts. Compare exact decimals, explicitly normalized timestamps and nulls. No arbitrary numeric tolerance for fixed-point money; document AVG rounding if applicable.

The following matrix defines required evidence. It is a test plan, not recorded results.

| Category | Concrete cases |
|---|---|
| Parser and binding | unknown columns, ambiguous references, alias collision, injection-like strings, multiple statements, DML/DDL, unsupported functions, unsupported subqueries |
| Values | NULL semantics, duplicate join keys, empty input, decimal scale variants, signed numbers, grouping null, timestamp bounds, incompatible types, Unicode and collation |
| Operators | local filter/project, inner hash join, aggregate, sorting/ties, limit, global empty aggregate, group cardinality budget, result cap |
| Federation | 2-source and 3-source joins, disjoint keys, one-to-many plus multiple payments, high skew, canonical schema mismatch |
| Optimization | each rule individually equivalent to baseline; randomized supported query generation (fixed seed); cross-source predicate placement, retained join keys, unavailable stats fallback |
| Concurrency | concurrent jobs, same-source joins, full producer buffer, small executor, pool exhaustion, queue saturation and fair admission under mixed workloads |
| Failure | source down, timeout, failure after first batch, cancellation before and during execution, terminal race, result-store failure, restart while running |
| Security and API | unauthorized source/field, other caller's job/result/cancel, idempotency conflict, memory and SQL complexity cap, stale catalog, unsupported Mongo values |
| Agent | unknown table correction, ambiguous revenue/negative rating, unsupported grain, malicious text/instruction, provider outage, token/attempt cap, correct versus merely executable SQL |

Test infrastructure: JUnit 5 for unit tests and repeatable property-like fixtures, pinned Testcontainers or Compose integration profile for real JDBC/Mongo, test clock/fault injection for state transitions, DuckDB comparison runner for differential tests. Use deterministic fixtures and isolated test databases. Keep CI lightweight with small datasets; run larger cases separately. Tests prove externally observable behavior and numerical outputs. Track unsupported grammar explicitly to avoid false claims of full SQL compatibility.

## 4. Performance experiment design

### Workloads

- Tiny fixtures: correctness and predictable operators.
- Generated commerce: 10k, 100k, and optional 1m orders. Record all relation sizes, skew and actual source indices.
- Olist: real anonymized noncommercial showcase. Record CSV version, checksums, record counts, null and duplicate distributions.
- TPC-H-derived: chosen supported subqueries or queries at documented scale factor (0.01, 0.1, and optionally 1); record each adaptation and reference result. Avoid official TPC-H scoring language.

### Experimental comparisons

1. Baseline local predicates/fixed join ordering versus optimized safe pushdown/pruning/selected ordering, with identical source data, source indices and limits.
2. Sequential scan execution versus bounded concurrent mode on independent eligible scans; preserve equivalent results and compare latency/source utilization.
3. Increasing scale at fixed concurrency and increasing concurrency at fixed dataset; include query rejection/timeouts under overload rather than dropping failed samples.
4. Natural-language baseline given only minimal schema context versus grounded tool-enabled agent, with identical curated cases and provider/model conditions. Report AI correctness separately from deterministic query execution.
5. Controlled mixed workloads with a slow/failing source and quick independent query: compare bounded admission behavior, queue wait, rejected attempts and connection cleanup. Add alternative scheduling policies only after the FIFO and per-source permit behavior is correct, and measure their trade-offs.

### Protocol

Use a pinned app commit, JDK and database versions, dataset manifest, CPU/RAM limits, connection pools and API configuration. Predefine query IDs and expected results. Randomize balanced baseline/optimized order to reduce warm-cache bias. Separate explicitly cold/restart and warm runs when possible; document that database caches may persist. Use at least 3 warm-up runs and 10 measured repeats per query/mode for the first local experiment, increasing repetitions before drawing stable p95 conclusions. Separate AI latency from execution latency; exclude warm-ups consistently while retaining raw records. Run concurrency levels 1, 4, 8 and 16 when host supports them; report actual accepted concurrency and limits. Record dataset and result checksums on each run; stop and diagnose result mismatches before performance claims.

| Metric | Definition |
|---|---|
| correctness | fraction of supported queries matching oracle, plus full mismatch details |
| end-to-end latency | API submit to terminal confirmed result, milliseconds |
| queue delay | admission acceptance to execution start |
| planning latency | parse/bind/physical planning time |
| execution latency | physical operator start to output completed |
| scan rows / bytes | rows and canonical serialized bytes emitted by each source adapter; actual wire bytes only if measured independently |
| intermediate rows/bytes | join/aggregate input and output, estimated accounted bytes |
| throughput | successfully completed queries per time interval, with attempted/rejected/failed counts |
| peak resources | observed process RSS and measured heap or accounted budget peak, distinguished clearly |
| recovery | time from cancel/timeout until terminal and source resources returned; count leaks/failed retries |
| AI quality | valid SQL rate, answer accuracy, appropriate clarification, unsafe/unsupported handling, tokens and model calls |

Report medians and p95 only with sample count and methodology. Compare baseline vs optimized as `(baseline - optimized) / baseline` for lower-is-better metrics when baseline is nonzero. Report regression cases too. Targets for first evaluation: all supported golden cases exact; no leaked active connections after cancellation; queue rejects overload deterministically; optimized plan demonstrates measured reduction on at least one selective query. Percent improvement and latency targets remain hypotheses until baseline exists.

Save `benchmarks/runs/<run-id>/manifest.json`, `results.csv`, `plan-baseline.json`, `plan-optimized.json`, `summary.md`, and selected failure logs. Store compact result hashes rather than large data exports in Git. Record whether each metric is measured, estimated or unsupported. Make the benchmark command runnable on locally generated data without proprietary systems.

## 5. Deployment and deliverable

### Local architecture

Compose profiles: application, metadata PostgreSQL, source PostgreSQL, source MySQL, MongoDB; each persisted volume scoped to this project. Setup seed job imports deterministic demo data, reports manifest and exits. Query engine starts when sources and metadata readiness checks pass. Separate source-reader users have SELECT/required metadata visibility and no write/admin privileges. The frontend may be served as static assets by the backend or separately in local development. Direct SQL works without provider credentials. Optional profile for benchmark and Olist imports, with downloads local and ignored by Git.

Document actual reproducible commands after implementation (anticipated examples): `docker compose up -d`, `docker compose run --rm seed`, `./mvnw test`, `./mvnw -Pintegration verify`, `python benchmarks/run.py --dataset demo --mode both`. Provide PowerShell-compatible alternatives for Windows, environment template, health endpoints, reset/seed procedure explicitly scoped to disposable project data, common issues and expected first query result.

### Public deployment options

The user requires a zero-cost public demo. A proposed no-card deployment is a free [Render web service](https://render.com/docs/free) for the coordinator and UI, [Neon Free](https://neon.com/docs/introduction/plans) for PostgreSQL and app metadata, [TiDB Cloud Starter Free](https://docs.pingcap.com/tidbcloud/select-cluster-tier/) for the MySQL-compatible payment source, and [MongoDB Atlas Free](https://www.mongodb.com/docs/atlas/reference/free-shared-limitations/) for reviews. Local Docker Compose continues to use genuine MySQL; document and test TiDB's compatible subset before the hosted demo. Render's free Java service has 512 MB RAM and sleeps on idle, so use compact synthetic data and lower public resource limits; benchmark larger datasets locally. Its own free PostgreSQL expires after 30 days, hence the proposed external PostgreSQL option. Verify all plans and terms at deployment time. If the selected free architecture cannot support a usable demo, evaluate another free configuration before changing project scope. No paid compute or billing activation is authorized by the current budget.

Configure TLS, restricted API/UI access, least-privilege database users, network allowlists where available and health checks. Set app/container resource limits and restrict public model usage. Public service permits a small immutable seeded dataset and curated examples; data uploads/custom connection details are deferred. Use an available free model quota only after verifying its terms and limits; SQL demo functionality remains independent. A publicly accessible interactive deployment and local Compose must both work for the finished product. Larger experiments execute locally and are clearly labeled.

### Operational checks

Deploy pinned image; verify source connectivity, read-only roles, seed checksums, auth ownership, direct SQL Q01/Q03, NL proposal if configured, cancellation, benchmark examples, result expiry, restart behavior and clean logs. Validate active connection count returns to baseline after injected failures. Verify public interface from browser at final URL. Record host resources, actual deployed version, URL, operational costs/limits and known constraints. Do not label deployment completed until public path has been exercised.

## 6. Hackathon-style demonstration and resume

Four-minute demo:

1. Explain the fragmentation problem and show the three logical catalogs (30s).
2. Enter the late-delivery/positive-payment/low-review investigation; reveal proposed SQL and evidence-row semantics; execute and show accurate rows (60s).
3. Open the physical plan; show cross-source hash joins, source scans, predicate pushdown, actual data counts and result provenance (60s).
4. Run an identical baseline/optimized benchmark example; show measured difference and matching result hash (45s).
5. Trigger a seeded timeout or cancel a controlled query; show terminal state and cleanup; end at architecture and GitHub link (45s).

Public deliverables: source repository, build/deployment instructions, test and benchmark commands, data generation and licensing notes, architecture diagram, API documentation, supported SQL specification, dataset manifests, real benchmark report, live URL and demo recording. Include a short limitations section with single-coordinator architecture, SQL subset and independent snapshot semantics. This shows technical ownership and avoids overclaiming.

Potential resume bullet patterns after implementation and measurement:

- Implemented a Java federated SQL engine with PostgreSQL, MySQL and MongoDB connectors, physical hash joins and bounded concurrent execution over `[verified dataset scale]`.
- Designed predicate/projection pushdown and a cost-estimation-based join planner, achieving `[measured reduction]` in adapter-emitted data for `[specific workload]` against a fixed baseline.
- Built asynchronous query scheduling, cancellation, backpressure and result persistence; demonstrated `[measured concurrency/failure evidence]` using reproducible integration tests.
- Integrated a schema-aware agent for natural-language-to-SQL proposals with controlled repair and deterministic validation, reaching `[measured answer accuracy]` on `[labeled case count]` questions.

Replace placeholders only with measured facts. The project is SIH-inspired; claim hackathon participation or awards only if independently true. Use the exact terms that the delivered architecture supports.

## 7. Risk register and decision points

| Risk | Consequence | Planned response |
|---|---|---|
| SQL parser/validator integration too complex | Delayed engine work | Spike early; restrict supported syntax, use existing parser, maintain clear errors |
| Type mismatch or source collation changes results | Incorrect answers | Canonical contracts, differential tests, conservative local evaluation |
| Join fan-out / memory blow-up | Process or source overload | Bounded queues, smaller build side, memory/result limits, explicit error; spill only later |
| Database source snapshots differ | Incorrect live interpretation | Describe per-source snapshots; benchmark immutable data; no cross-source consistency claim |
| Query scheduler deadlocks | Hung jobs or leaked workers | Executor boundaries, producer backpressure and minimum-thread stress tests |
| LLM fabricates business semantics | Plausible wrong numbers | Semantic dictionary, evidence, clarification and answer-based evaluation |
| Agent/API key or hosting cost | Demo inaccessible | SQL works independently; use bounded public agent quotas; verify budget before hosting |
| Data redistribution licensing | Project cannot be shared freely | Original generated demo, Olist local noncommercial mode with attribution and license review |
| Too much infrastructure | Delayed delivery | Start single backend + Compose, explicit goals for optional components |
| Superficial performance claims | Weak interview evidence | Record baselines, result parity, raw runs, workload and honest limitations |

## 8. Design review before coding

Walk through the SQL contract and three-source fixture first. Confirm this baseline captures the desired project before moving into U0 implementation. Then work from the first vertical slice: a direct SQL query executed against two independent databases with independently checked output. Agent integration comes once that backend path is demonstrably correct.
