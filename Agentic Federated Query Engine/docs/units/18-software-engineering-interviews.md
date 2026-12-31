# Unit 18 — Software engineering interview handbook

[Learning guide](../../LEARNING-GUIDE.md) | [Source reading order](../SOURCE-CODE-READING-GUIDE.md) | [System design and evidence](17-system-design-final-evaluation.md)

Practice aloud. Start with a two-sentence answer, then explain the mechanism, an edge case and an observed result. For design extensions, state what ships today, the constraint driving the change and how you would verify the change. Cover each round in order. The follow-up answers are prompts for reasoning, so draw or code them from memory during practice.

Use the [unit-by-unit question bank](#unit-by-unit-question-bank) for additional implementation questions after the seven rounds.

## Round 1 — Project walkthrough and ownership

**1 · Basic · What did you build and who uses it?**

Answer — I built a Java federated query engine and workbench for investigating related data held in independent databases. An analyst can query PostgreSQL, a MySQL-compatible system and MongoDB together. The service validates supported read-only SQL, plans remote scans, joins data in Java and publishes durable results. A schema-aware AI can propose SQL for review.

Follow-up — Why would a customer prefer this to copying data? For occasional investigations, federation avoids setting up a replication pipeline and can read current data. A warehouse can be preferable for repeated heavy analyses, stable snapshots and isolation from operational databases.

**2 · Basic · Give a 60-second project walkthrough.**

Answer — Start with one example. Assets, service events and signals are separate systems. A coordinator binds qualified names to configured sources, pushes eligible filters into each scan and joins canonical Java rows by asset ID. The REST API accepts a job and returns an ID immediately. PostgreSQL persists the lifecycle and rows. I verified the same 139 ordered rows in the two modes and investigated larger Olist workloads separately.

Follow-up — What is independent of the model? Input SQL validation, scan planning, all relational operators, durable jobs and correctness verification. Direct SQL works when the model is unavailable.

**3 · Intermediate · What did Calcite do, and what did you implement?**

Answer — Calcite parses SQL syntax into nodes. Our `SqlPlanner` walks the supported shapes, resolves table and column names/types and constructs a bound plan. We implement scan pushdown, source adapters, execution and durable orchestration. Do a source walkthrough rather than conflating parsing with optimization.

Follow-up — How would you support another database? Add metadata/type mapping and a source reader, define capability-specific predicate rules, then run connector integration and cross-source equivalence tests. A new schema in an existing configured connector often needs configuration and compatible types.

**4 · Advanced · Tell me about a real engineering challenge.**

Answer — The original bounded scan could not read the full historical dataset in one operation. Raising the cap would allow a single large input to consume memory. On Olist, aligned hexadecimal `order_id` ranges provided suitable batches. Joining inside each range preserved equality matches, and a global comparator preserved results across batches. I checked full ordered results against a separate CSV oracle and ran under the 192 MiB JVM heap cap.

Follow-up — What breaks with skew? One hot key can exceed a batch or produce a huge output even when the other ranges are balanced. Measure maximum per-key cardinality, preserve the guardrail, then evaluate spill, skew-aware joins or changed query scope.

**5 · Advanced · How much of the work did you personally do?**

Answer — Describe the actual contribution honestly. Separate your problem selection, decisions, evaluation and verification from code produced with AI assistance. Choose one change you can explain line by line and show a commit or unit lesson. If you have yet to make a change independently, complete one of the exercises below before claiming that experience.

Follow-up — What would you change if given another week? Explain one measured bottleneck or gap, such as source-lane contention or ability to handle larger join state. State a specific experiment and the tradeoff you would accept.

## Round 2 — Java language and JVM

Read [Java fundamentals](01-java-core-and-jdbc.md) and [Row.java](../../backend/src/main/java/io/github/jainam2808/fqe/execution/Row.java).

**6 · Basic · What happens when the Java service starts?**

Answer — Maven builds Java 21 bytecode and packages dependencies and resources. The JVM loads classes and runs `main`. Spring Boot starts the application context and web server, creates configured beans, initializes metadata persistence and starts the coordinator lifecycle. The JVM can compile hot code to machine code at runtime.

Follow-up — Why can a benchmark warm up? JVM compilation and class loading, connection setup, DNS/TLS and database caches can all change the first run. Keep warm and cold observations separate.

**7 · Basic · Why is `Row` a record? Does `final` make it immutable?**

Answer — A record supplies generated accessors and value equality for a data carrier. The generated field is final, but the caller could mutate its list unless the constructor copies it. `Row` wraps a copied list and restricts elements to canonical scalar types. It uses a copy strategy that allows SQL NULL values.

Follow-up — Why does `List.copyOf` fail here? It rejects null elements. A null value in the list is a meaningful SQL value rather than evidence that no row exists.

**8 · Basic · Explain an interface, generics and a lambda from the project.**

Answer — `QueryExecutor.SourceReader` is the contract for fetching rows from a scan. A test passes a lambda implementing the single abstract method. A real connector returns `List<Row>`, whose generic argument makes the expected element type explicit and checked at compile time.

Follow-up — How does that help testing? Feed known rows through the real execution path with no remote I/O. Separate tests still check drivers, source dialects, data types and cancellation against real systems.

**9 · Intermediate · Explain `==`, `equals` and `hashCode` in a hash join.**

Answer — Reference `==` checks object identity. Map keys use `hashCode` and `equals`. Equal objects must have equal hash codes. `BigDecimal.equals` considers scale, so `2.0` and `2.00` need canonicalization before hashing to implement the desired numeric equality.

Follow-up — Is a hash collision a join match? No. The map resolves collisions using equality. Distinct logical keys can share a hash and remain separate entries.

**10 · Intermediate · Why use try-with-resources and checked exceptions?**

Answer — A JDBC connection, prepared statement and result set own resources. Try-with-resources closes them even when mapping fails. `SQLException` is checked, so callers handle it or declare it. The service translates internal failures to stable API error codes.

Follow-up — Who wins if executing and closing both throw? The primary exception propagates and the close failure is attached as a suppressed exception. Inspect both in internal logs without leaking database details to clients.

**11 · Advanced · What uses memory during a join?**

Answer — Materialized input rows, index buckets and references, output rows, projected copies and transient allocations. Heap limits, operator accounting and container memory are separate boundaries. Thread stacks, direct buffers and JVM metadata also consume process memory.

Follow-up — What would you profile? Track join cardinality and allocated bytes first, then use JFR or heap analysis to see which objects are retained. Compare the same data and JVM settings before and after the change.

## Round 3 — Data structures, SQL and databases

Read [SQL planner](02-sql-parser-and-planner.md), [optimization](03-query-optimization.md), [MongoDB federation](06-mongodb-three-source-federation.md) and [aggregation](11-sql-aggregation-and-grouping.md).

**12 · Basic · Walk through a hash join by hand.**

Answer — Index the build table in a map from key to list of rows. Probe it once per row on the other side. For left keys `[A, A, B]` and right keys `[A, A, C]`, output four pairs for A. Preserve the logical left-then-right column order regardless of build side. NULL keys are skipped under SQL equality.

Follow-up — Complexity? Expected time `O(B + P + K)` for build rows, probe rows and output matches, assuming well-behaved hashing and constant row width. Auxiliary index space `O(B)` plus materialized output `O(K)`. A single repeated key can make `K` proportional to `B × P`.

**13 · Basic · What does SQL NULL do in WHERE and GROUP BY?**

Answer — Comparisons involving NULL yield UNKNOWN under the supported comparison rules. WHERE keeps TRUE only. GROUP BY can put null group values together. `COUNT(*)` counts rows, while `COUNT(column)` skips NULL. An empty-input global count can produce zero even though a grouped query has no groups.

Follow-up — What does SUM return on all-null input? SQL SUM returns NULL without non-null values. Returning zero changes meaning for the caller.

**14 · Intermediate · Parser, binder, logical plan and physical plan?**

Answer — The parser recognizes syntax, the binder resolves `a.asset_id` to a catalog column and checks type and supported operations. A logical plan specifies relational operators. Physical planning decides which fields and predicates go to each connector and whether to use normal or historical execution.

Follow-up — What happens with ambiguous `asset_id`? If multiple inputs expose it and an unqualified reference can match more than one, require an explicit qualifier rather than choosing silently.

**15 · Intermediate · Why do predicate and projection pushdown help?**

Answer — Move a safe single-source filter into its scan and request only columns used by output or later operators. Less data is decoded, transferred and joined. Retain join, filter, grouping and sort dependencies even if the final SELECT omits them.

Follow-up — Show an unsafe case. `a.created_at < e.completed_at` needs both inputs. Changing a string comparison to a source with different collation can also change which rows qualify. A residual filter can remove false positives but cannot recover a row that was filtered out incorrectly.

**16 · Intermediate · Indexing and prepared statements?**

Answer — An index on a selective filter or range key may reduce source work. A prepared statement binds values separately from SQL syntax. Table and column identifiers come from validated metadata and connector SQL generation because value parameters do not stand in for identifiers.

Follow-up — Why can the source choose a full scan despite an index? A broad predicate can make many random lookups more expensive than a sequential read. Inspect the source's actual plan and distinguish rows scanned by the database from rows emitted to the coordinator.

**17 · Advanced · Why can a global LIMIT not be pushed to each input?**

Answer — Early input truncation can drop joinable rows. The global order may depend on another input or aggregation. In the historical strategy, exact top-K can be built by comparing final candidate rows across partitions with a bounded heap when the query shape permits it.

Follow-up — Complexity and ties? A heap of size `k` takes `O(k)` space and `O(n log k)` time over candidates. A total order with stable tie-breakers is needed for deterministic output. Aggregates must reflect all contributing rows before the limit.

**18 · Advanced · How would you optimize a three-table join?**

Answer — Start with a connected join graph and estimate the intermediate output for each legal first join using selectivity, key overlap and skew. The historical optimized path uses observed input cardinalities after scans for a bounded heuristic. A cost-based optimizer would require richer statistics and a cost model.

Follow-up — Why can the two smallest tables be a bad first pair? They might have duplicate keys with high overlap and explode output. Another pair may have larger inputs and a selective relationship.

**19 · Advanced · What do MongoDB and JDBC return differently?**

Answer — JDBC exposes rows and column metadata with driver-specific details. MongoDB returns BSON documents, whose fields may be absent and numeric representations may differ. Configured discovery and connector conversion expose compatible scalar types to the executor. Schema discovery uses configured sources and supported metadata rather than inferring arbitrary joins.

Follow-up — How would you add nested arrays? Define SQL semantics for traversal and cardinality, decide where supported expressions execute, and cover missing fields, nulls, repeated elements and scalar mismatches in connector tests.

**20 · Advanced · Explain join fanout in the demo.**

Answer — The grouped `COUNT(*)` is a count of qualifying joined combinations. One asset with multiple qualifying events contributes multiple rows. If multiple signals match, the multiplicity increases again. Summing event cost across combinations can double-count a business event when more than one signal qualifies.

Follow-up — How do you report distinct event cost? First specify the grain. Deduplicate by event ID or aggregate the events before the many-side join, depending on business meaning. The current SQL subset does not implement `DISTINCT` or subqueries, so an extension or a pre-aggregated readable source is needed.

## Round 4 — Spring Boot, APIs and durable state

Read [Spring Boot and jobs](07-spring-boot-api-and-persistent-jobs.md) and [API security](09-authentication-and-api-security.md).

**21 · Basic · What are dependency injection and separation of layers?**

Answer — Spring supplies controller dependencies through constructors. The controller maps HTTP inputs, the service governs orchestration, the repository handles transactional SQL and the engine handles relational work. The dependencies make each layer testable with focused inputs.

Follow-up — Are singleton beans thread-safe automatically? No. Mutable shared state needs synchronization or concurrent structures. Request-specific values should live in parameters or request-scoped storage.

**22 · Basic · Why return HTTP 202 and a job ID?**

Answer — Query latency depends on external systems. Return 202 after durable admission and let the browser poll status. There are owner-scoped endpoints for plan, result pages and cancellation. Idempotent replay returns the existing job ID with 200.

Follow-up — Why polling over WebSockets? Polling is simple for short-lived jobs and reconnects across application restarts. Use backoff to reduce load. SSE could lower request count for many long-running clients, with additional operational complexity.

**23 · Intermediate · A client times out after submission. What happens if it retries?**

Answer — If it reuses the same owner and idempotency key with the same query parameters, the repository replays the original job. A conflicting payload with that key yields a conflict. The admission transaction protects quota, capacity and deduplication from concurrent races.

Follow-up — Why should uniqueness be enforced in persistent storage? In-memory maps do not survive restart or coordinate multiple processes. Database uniqueness and guarded operations preserve the invariant at the shared write boundary.

**24 · Advanced · Explain atomic result publication.**

Answer — A metadata transaction writes result metadata and rows, then conditionally changes the state to `SUCCEEDED` while the job is running and within its deadline. A lost transition rolls back those writes. A failed transaction makes neither side visible. This preserves the invariant that successful jobs have their complete result pages.

Follow-up — Does this give a transaction across all source databases? No. The transaction is in the job store. The external databases are read independently and can observe different moments.

**25 · Advanced · Is job execution exactly once?**

Answer — The application prevents duplicate admission for the same key and guards terminal publication. It does not promise exactly-once work across process crashes. In shared mode an expired attempt may be retried once before the original deadline. The default exclusive mode still makes interrupted jobs terminal.

Follow-up — How could you introduce retrying workers? Add leases, fencing tokens and attempt IDs. Assume repeated reads, reject stale attempt writes, store an atomic final result and measure failure and duplicate execution rates.

**26 · Advanced · What happens if two workers claim a job or two coordinators start?**

Answer — Claiming uses a transaction and `FOR UPDATE SKIP LOCKED` on the selected queued row. A coordinator session advisory lock protects the current single-coordinator recovery model. Admission uses a different transaction-scoped lock to serialize capacity decisions.

Follow-up — Can you add replicas by increasing a deployment setting? HTTP and worker concerns must be separated, and recovery must change to use per-job ownership. Under the existing start-up policy a second coordinator cannot simply claim shared jobs.

## Round 5 — Concurrency, reliability and system design

Read [bounded execution](04-concurrent-execution-and-resources.md), [reliability experiments](14-production-reliability-and-performance.md) and [Unit 17](17-system-design-final-evaluation.md).

**27 · Basic · What runs concurrently?**

Answer — A single coordinator JVM overlaps blocking scans across independent backend lanes. Each lane has one physical worker and a bounded task queue. Combining the materialized rows runs in the coordinator. A durable job is a separate lifecycle from an individual source task.

Follow-up — What happens to three scans against the same backend type? They use its shared lane and can serialize. Distinct database backends can make progress independently.

**28 · Intermediate · What are a race condition and a happens-before relationship?**

Answer — A race can change results when operations interleave, such as cancellation before a handle is inserted into the running map. The service rechecks state after registration. Happens-before determines when one thread's writes are visible to another, using mechanisms such as synchronized blocks, volatile fields and concurrency primitives.

Follow-up — Does `volatile` make `count++` atomic? No. The increment reads, updates and writes. Use an atomic operation or lock the compound action.

**29 · Advanced · Why is `Future.cancel(true)` insufficient?**

Answer — Marking the future cancelled and interrupting a thread cannot prove a driver call stopped. The engine tracks physical exit and cleans up source tasks, triggers best-effort JDBC cancellation and applies timeouts. Holding capacity until work has exited prevents false backpressure accounting.

Follow-up — One source fails early while another is stuck. Cancel siblings, close or time out the affected I/O, publish a terminal failure and emit no partial result. A driver that ignores cancellation can delay cleanup, so configure timeouts and test that path.

**30 · Advanced · Design for 100 simultaneous submissions.**

Answer — Clarify workload, latency and concurrency targets. The current bounded design rejects overload. Improve observability first, then separate API nodes from leased execution workers, add fair per-owner admission and source-level quotas, and measure queue wait and connection saturation. Add capacity only where the measured bottleneck allows it.

Follow-up — What if the remote database is already saturated? More coordinator threads amplify load. Bound concurrent reads, reduce work through pushdown, prioritize interactive workloads, or use a replica when freshness requirements permit it.

**31 · Advanced · What consistency guarantee does a federated query have?**

Answer — Publication is atomic in the metadata database. External reads are independent and may not share a cross-system snapshot. A live result can mix different versions of related business records.

Follow-up — How would you offer reproducible results? Use consistent source versions or timestamps if available, replicate data into a versioned warehouse, or make the freshness and snapshot limits explicit in the result. The right choice depends on the source systems' capabilities.

**32 · Advanced · Debug an increase in p95 latency.**

Answer — Separate queue wait, scan time per source, join/group time, result publication, HTTP polling and provider time. Inspect correlated logs, saturation and recent changes. Reproduce with the same query and dataset, then experiment on one changed factor while checking result correctness.

Follow-up — p95 improved but errors rose. A system that fails slow work can appear faster. Report admission, error and timeout rates together with latency distributions and completed throughput.

## Round 6 — Defensive engineering, testing and delivery

**33 · Basic · Authentication vs. authorization?**

Answer — Bearer-token authentication maps a provided credential to an identity. Authorization checks that identity owns the requested job. The reviewer credential can access the shared synthetic catalog and that identity's jobs. Missing credentials yield 401. Another owner's job is treated as unavailable to the requester.

Follow-up — Why 404 for another owner's job? It avoids distinguishing a foreign existing job from a missing job through these endpoints. Ownership is checked in the repository using the authenticated principal.

**34 · Intermediate · How do you protect the data sources?**

Answer — Validate a supported SELECT grammar, construct connector statements from bound identifiers and parameters, use source read-only roles, and separately authorize metadata writes. Keep API and database credentials out of Git. Request budgets limit costly operations.

Follow-up — Is read-only SQL automatically safe? A large supported join can still overwhelm a resource or reveal data a user should not see. A production tenant model would need source-level entitlements, audits and stronger workload isolation.

**35 · Intermediate · What should a test suite cover?**

Answer — Unit tests isolate NULL semantics, duplicate keys, aggregation and cancellation. Integration tests run real drivers and databases. HTTP tests verify lifecycle, authorization and idempotency. Browser tests use the packaged application. Restart and network-failure drills verify failure conditions that mocks can miss.

Follow-up — How can a correctness oracle be independent? Generate expected rows outside the engine with a separate implementation or fixed fixture arithmetic. Comparing two engine modes alone can miss a shared bug.

**36 · Advanced · How does CI differ from CD here?**

Answer — A clean CI runner verifies Java, fresh fixtures, the production image, API and browser flow, and recovery. The workflow can manually deploy a verified main commit and compare the live reported SHA. The application has one coordinator, so overlapping instances can contend for its lease.

Follow-up — What does a passing health check prove? Liveness and, when reported, the running commit. It cannot establish exact joins or working credentials. The separate hosted acceptance harness exercises meaningful reads and result checks.

## Round 7 — Agentic AI and evaluation

Read [the agent lesson](08-agentic-ai-query-planning.md) and [Unit 17 hosted evidence](17-system-design-final-evaluation.md#hosted-evaluation-evidence).

**37 · Basic · In what sense is this agentic?**

Answer — Application code manages bounded propose, validate, repair or clarify steps. It gives the provider a catalog and structured response contract. The validator checks proposed SQL. An explicit user action submits reviewed SQL to the ordinary execution API.

Follow-up — Does the model see query result data? The current planning prompt contains schema context and the question. The provider does not execute queries or receive result rows as a step in the planning workflow.

**38 · Intermediate · Why is validated SQL still potentially wrong?**

Answer — The query can be legal and bind to real columns but use a wrong business join, threshold, ordering or grouping. Validation covers technical constraints. Evaluate intent by executing against fixture data and comparing to an independent oracle, and ask for clarification when the business meaning is missing.

Follow-up — Why evaluate rows instead of exact SQL text? Multiple SQL forms can be equivalent. Check ordered rows only when ordering is required, and also check unmatched features, refusals and execution cost.

**39 · Advanced · Design a credible model evaluation.**

Answer — Split cases into development and held-out suites by question family or schema. Cover simple lookup, joins, dates, grouping, empty results, ambiguous requests, and unsupported operations. Use independent reference results. Record exact execution match, correct clarification or refusal, invalid proposals, attempts, latency and provider errors. Repeat stochastic cases at a fixed model/configuration and report the number of cases.

Follow-up — What can you claim from our hosted probes? Three exact supported results and two correct no-SQL outcomes in a small curated run. The local historical suite used a different model and data. Neither builds a general model accuracy estimate.

**40 · Advanced · Why bound repair and what happens if the provider is unavailable?**

Answer — Repair may recover malformed SQL, but repeated calls increase cost, latency and quota pressure. The current agent has one concurrent slot, at most three attempts and an overall time budget. Direct SQL remains available because planning and execution have separate endpoints.

Follow-up — What would you monitor? Provider latency and errors, READY versus clarification or rejection, repair success, exact-match regression, and whether users abandon proposals. Avoid putting raw prompts or credentials into broad-access logs.

## Practical interview exercises

1. **Code a hash join, 20 minutes.** Use a map from key to list of matching rows. Write cases for duplicate keys, NULL, no match and output limit. Explain `O(B + P + K)` and reproduce one existing test from memory.
2. **Review a planner change, 15 minutes.** Someone projects only the SELECT list to each remote source. Find the missing join, WHERE, GROUP BY and ORDER BY columns and describe a regression test with an independent result.
3. **Draw the job race, 15 minutes.** Schedule submission, claim, cancellation, worker completion and commit in two orders. Point out which state transition guards publication and how a retry observes the existing job.
4. **Design a scaling change, 25 minutes.** Start with a defined latency target, then draw API, durable queue, worker leases and source limits. Explain why fencing is needed and demonstrate a worker crash and stale write.
5. **Interpret benchmark evidence, 10 minutes.** Describe the single final hosted pair and the repeated Unit 14 samples separately. Explain wall time, engine time, cell counts and oracle equality. Identify one claim the data cannot support.
6. **Prepare a manager story, 10 minutes.** Describe one actual challenge, the options you considered, your role, the verified result and what you would change. Rehearse a 90-second and a three-minute version.

## Mock loop and scoring

| Interview | Time | Practice prompts |
|---|---:|---|
| Java and coding | 45 min | 6–12, exercise 1, then implement without notes |
| Backend deep dive | 45 min | 21–29, exercise 3, then describe an actual failure path |
| Database and performance | 45 min | 12–20, exercise 5, then reason about skew and false pushdown |
| System design | 45 min | 24–32, exercise 4, with an explicit capacity assumption |
| Applied AI and quality | 30 min | 34–40, design a held-out oracle and explain a wrong but valid SQL result |
| Manager and ownership | 30 min | 1–5, five-minute demo and one real challenge story |

Score each answer from 0 to 3. **0** means you cannot explain it, **1** names the concept, **2** traces the actual code and a normal case, and **3** also handles a failure, tradeoff or follow-up with evidence. Aim for at least 2 on each core backend question and 3 on your strongest stories. When stuck, return to the linked unit, then repeat the answer from memory.

## Unit-by-unit question bank

The original milestone questions retain their historical context. Use the main rounds for answers about the current release.

### Unit 01 questions

[Read the implementation lesson](01-java-core-and-jdbc.md)

**Why did we begin with in-memory data?** It let us isolate the algorithm and prove behavior with hand-calculated rows before depending on networks and drivers. The real-database version then reused the same plan and operators. Comparing outputs tests both paths against a known result.

**Why use a hash-map value list?** Join keys can repeat. The list preserves every build row attached to a key so the result contains each legitimate pair. A single value per key would silently discard rows.

**Why implement SQL three-valued logic?** Java boolean has true and false. SQL comparisons involving NULL commonly produce unknown. WHERE excludes both false and unknown, so collapsing unknown into true would produce incorrect records. We model it explicitly.

**How does `try-with-resources` help here?** JDBC resources consume database/server resources. This language construct closes them even when reading fails or the application throws a limit exception. The behavior matters before adding pools or retries.

**What problem does the row cap solve?** It establishes an explicit failure policy for this bounded prototype. The application detects excess source or join rows and fails rather than silently claiming that a truncated result is complete. A general workload-aware system must additionally control driver buffering, memory and concurrency.

**Is this already a general-purpose federated SQL engine?** It is the first working federation of two independent databases through a fixed Java investigation plan. The next units implement SQL parsing, compile user queries into typed plans, add pushdown, and verify per-source deadlines and scheduling.

### Unit 02 questions

[Read the implementation lesson](02-sql-parser-and-planner.md)

- **Why use a parser library?** SQL grammar is complex. We reuse a mature parser and own the behavior that maps SQL onto our source catalog and physical execution.
- **How are ambiguous columns detected?** Binding searches every visible table for an unqualified name and requires exactly one match. Qualified aliases identify a single source.
- **Why does LIMIT come after sorting?** A top-N result must reflect the requested global ordering. Limiting unsorted source rows early could remove the true highest or lowest rows.
- **What would you optimize next?** Move eligible source-local predicates into source SELECT statements, compare results with the baseline, and measure how many rows move across the database boundaries. String collation and NULL semantics need explicit correctness checks.
- **What is the current scalability limit?** The baseline materializes each source and the join in memory under hard row caps. A streaming or partitioned strategy requires additional work, and benchmark results are still pending.

### Unit 03 questions

[Read the implementation lesson](03-query-optimization.md)

**What challenge did you face when implementing projection pushdown?** The binder gives each column a position in the full catalog row. Fetching fewer columns changes the physical row positions. I collected every dependency, including fields that were only used by joins, filters and sorting, and reconstructed the original positions before calling existing operators. That kept the original query plan valid. The current implementation trades some Java row-slot storage for a simpler and correct first optimizer.

**How would you handle source dialect differences?** I treat native comparison semantics as part of pushdown eligibility. I keep text comparisons in Java because the MySQL collation may differ from the SQL engine's canonical comparison. I push only verified date and exact numeric comparisons for the current schemas, use typed JDBC parameters, and run parity cases across real databases.

**What is the algorithmic impact?** For an inner hash join with build input B, probe input P and output matches O, expected time is O(B + P + O) and hash-index memory is O(B). If a predicate retains a fraction of each source, filtering before joining reduces the actual values of B and P. The selective benchmark reduced each source from 800 to 80 and the join's intermediate output from 800 to 80.

**Is predicate pushdown always faster?** No. In the benchmark, the low-benefit case kept all rows and columns, and projection-only reduced transferred field count while the local median was slightly slower. The rule-based optimizer delegates work whenever the predicate is compatible. A cost-based optimizer could estimate selectivity, source work, transfer cost, and coordinator work before choosing a plan.

**How do you know the results are right?** The benchmark checks exact ordered value equality between strategies on every pair, plus deterministic expected counts. The targeted integration tests also exercise null handling, date/numeric binding, collation-sensitive comparisons and unselected sort keys. The original fixed fixture matches a previously hand-calculated result. More diverse historical-data and SQL-oracle validation are planned.

**What performance result can you claim on a résumé today?** Implemented and benchmarked rule-based predicate/projection pushdown in a Java federated SQL engine across PostgreSQL and MySQL, reducing source row transfer by 90% and projected cell transfer by 91% on a 1,600-source-row selective synthetic workload while preserving exact results. This statement describes the measured workload and metric precisely.

### Unit 04 questions

[Read the implementation lesson](04-concurrent-execution-and-resources.md)

**Why use different pools for coordinators and source scans?** Coordinators wait for source futures. If all threads in a shared fixed pool are occupied by coordinators waiting for tasks queued to that same pool, none can progress. I used a bounded coordinator pool and independent source lanes. A same-source join queues both scans to the same lane and completes each without requiring another scan or holding multiple source permits.

**How do you handle 100 simultaneous incoming tasks?** Admission capacity is two active jobs plus four waiting jobs in the local service. Once the capacity is full, further submissions receive an explicit overload error. Queued jobs also have a deadline and can be removed on cancellation. Each database has a single ordinary scan worker globally within the service. These limits are verified by the mixed benchmark and deterministic admission tests.

**What is the difference between a future being cancelled and an operation having stopped?** A Java future can become cancelled while its callable is still executing cleanup. I use a separate exit latch per scan task and await real task exit after cancelling siblings. The JDBC reader closes its result set, statement and connection through try-with-resources. The query publishes its stop outcome after cleanup, and the source worker stays occupied until the task exits. This is why the tests can safely run another job against the same lane immediately afterward.

**How did you actually test database cancellation?** I started real ten-second SQL sleep statements on PostgreSQL and MySQL. A separate diagnostic read observed each active statement in the respective server activity view. I requested cancellation, checked its terminal reason, observed that the statement was absent after cleanup, and executed a new real query through the same lane. The measured cancellation-plus-observation durations were about 21 ms and 42 ms in the full local run.

**How do you preserve result ordering under concurrency?** Each scan task carries its bound logical input index. Results can arrive in any order, but the coordinator stores them by that index. The original hash join and ORDER BY still execute over the logical schema, so scheduling does not change the result fields or row ordering. Every paired benchmark compares the complete result object.

**What is your memory protection strategy?** The engine limits materialized rows and independently accounts approximate row bytes. A wide row can fail before the 1,000-row cap. It charges newly materialized source, expanded, joined and projected rows against a conservative per-query accounting budget. It also bounds the number of active queries. These are engineering guardrails for engine-managed data. Production heap and buffering limits need additional profiling, streaming and process-level memory enforcement.

**Why do you still see quick requests waiting even when a different database is idle?** The current admission queue is FIFO and an admitted query occupies a coordinator while waiting for its source. In the measured mixed workload, requests for a busy PostgreSQL lane temporarily occupied both coordinator slots while later MySQL requests remained queued. A source-aware scheduler could prefer work that has an available source permit, while managing starvation and fairness. That is a concrete improvement motivated by measurements.

**What would you change with virtual threads?** They would allow lightweight blocking coordination at a larger task count. I would still cap admission, per-source connections and memory, reuse the same query lifecycle and test driver behavior. At this stage two coordinators and one worker per source are easy to reason about and sufficient to verify the limits.

**What can you claim on your résumé?** Implemented bounded concurrent JDBC scans, query admission, deadlines and cancellation for a Java federated SQL engine, preserving exact results and reducing observed median latency by 35% from 31.962 ms to 20.742 ms on a 1,600-source-row selective local PostgreSQL/MySQL workload. The mixed workload also verified two active and four queued queries, overload rejection, and one ordinary scan per database.

### Unit 05 questions

[Read the implementation lesson](05-olist-large-scale-execution.md)

**What was your scaling bottleneck when moving from fixture data to real data?** The original engine materialized entire source scans and enforced a 1,000-row cap. The historical dataset has 99,441 orders and 103,886 payments. Instead of increasing the admitted scan size, I partitioned the order IDs into 128 disjoint indexed ranges and joined corresponding ranges under the existing caps. I measured the largest source batch at 900 rows, and validated all 6,786 evidence rows against an independent CSV oracle.

**Why partition both sources by the join key?** For an equality join, matching keys must be equal. If both sources use the same disjoint partition function on that key, every matching pair belongs to the same corresponding partition. This lets us process local range pairs without losing or duplicating matches across ranges. It would be incorrect to partition by an unrelated column without shuffling or another join strategy.

**Is this the same as a distributed hash join?** Our Java coordinator performs a range-partitioned hash join. The source databases are independent, but the join operators execute in one JVM. A distributed execution engine would assign partitions to separate execution processes and coordinate network exchanges, retries and worker lifecycle. That is a separate technical extension.

**Why is your physical build side important?** A hash join stores an index over the build rows. Our executor chooses the smaller actual range input after pushed predicates. The optimized workload indexed 6,535 order rows across its batches, instead of the 103,877 payment rows that the original fixed-right strategy would have indexed. It preserves the logical output field positions regardless of the physical build side.

**What happens if the partition sizes are badly skewed?** Our pinned archive has a measured maximum of 900 source rows per range. An unexpected range that exceeds the scan or intermediate cap produces an explicit resource failure and no partial successful output. An adaptive implementation could repartition a large range, stream the probe side or spill partition data to disk, with checks for progress, skew and resource limits.

**How do you know the optimized results are correct?** I use Python to independently parse the archive, determine eligible orders and payments, sort all expected evidence rows and hash their canonical form. The Java engine must match that digest, exact result count, input/output metrics and the baseline's complete ordered values. The top-ten query has its own independently computed digest. This catches shared bugs that comparing two Java strategies alone could miss.

**Why wasn't the historical optimized median faster?** The optimized strategy reduced actual transferred rows by 45.7% and intermediate rows by 93.5%, but both modes execute 256 fresh JDBC connections and the latency measurements overlap. The final median was slightly worse (4.276 vs 4.154 seconds). This identifies connection/round-trip overhead and repeat-run variation as areas to measure. I would profile phases or introduce connection reuse and benchmark again before claiming improved latency.

**What can you honestly claim in your résumé?** Built a bounded range-partitioned Java federated query engine across PostgreSQL and MySQL, evaluated on 203,327 historical Olist source rows, returning 6,786 exact oracle-verified evidence rows; reduced emitted source rows by 45.7% and intermediate join rows by 93.5% through predicate pushdown, while completing under a configured 192 MiB JVM heap. This statement is scoped to the actual workload and measured metrics.

### Unit 06 questions

[Read the implementation lesson](06-mongodb-three-source-federation.md)

**Why include MongoDB in a SQL federated engine?** The business question combines independently stored relational and document data. MongoDB supplies review records through a native BSON query. Our Java coordinator projects them to a typed row representation, joins on order ID and provides one SQL interface for investigation. This introduces real heterogeneous connector design and type compatibility decisions.

**Why did you not use `review_id` as MongoDB's primary key?** In the pinned archive, 789 distinct review identifiers repeat and there are 814 surplus occurrences. A MongoDB unique `_id` indexed by the original review ID would collapse records or cause load failures. We assigned the stable one-based CSV data record ordinal to `_id`, retaining original `review_id` as an independently stored field. This preserves original record multiplicity and produces an idempotent import of the pinned archive.

**How do you translate SQL to MongoDB safely?** The catalog binds SQL fields and types first. The scan planner enables only supported integer field-to-literal comparisons in MongoDB. The adapter constructs BSON filters from registered field names and typed values, along with an explicit projection and partition range. It keeps null, inequality and other potentially incompatible patterns local, converts BSON integer representations to canonical Java Long and rechecks the original filter in the coordinator. It uses bounded cursors and a read-only collection-specific role.

**How do you choose the order for a three-way join?** For this historical equality graph, all three sources join on the same valid order ID. I obtain actual row counts of the three bounded source inputs after filtering, choose the two smallest, join them and join the remaining input. In the optimized workload this chose Orders → Reviews → Payments for all 128 ranges, producing 4,000 first-stage rows, compared with 6,787 predicted in the written Orders → Payments order. More general cost-based planning would account for cardinality estimates, key distributions, data widths and join selectivity; our rule uses observed range sizes.

**How are SQL column positions kept correct after reordering?** Each bound `TableRef` has its logical offset and catalog width. The physically concatenated row follows the chosen input order. I construct a permutation from those physical offsets back into the original SQL layout before residual filtering, sorting and projection. This avoids rebinding references or mixing monetary values with review fields. The multi-payment/multi-review test checks all resulting row combinations under a physically reordered join.

**How do three-way joins affect multiplicity?** For an order with P qualifying payments and R qualifying reviews, the connected inner equality join produces P×R evidence combinations. Our chosen key-to-list hash indexes preserve every match, and `_id` provides an independent identity for each review. A result of 4,162 rows involving 3,985 distinct orders demonstrates why an evidence count and an order count are different business measures.

**What actual performance improvement did you observe?** On the pinned 302,551-source-record Olist workload, optimized scans emitted 124,987 rows/documents instead of 302,551, a 58.7% reduction. Final intermediate joins fell from 103,677 to 4,162 and observed median latency from 4.132 to 3.415 seconds in the local repeated run. Every paired execution matched the full independent ordered CSV digest. Those claims are measured for the specific query and local environment.

**How do MongoDB and JDBC cancellation differ?** JDBC supports explicit statement cancellation, which was verified in Unit 04. Our MongoDB adapter uses a bounded cursor, driver/server timeout settings, checks the shared cancellation/deadline signal during iteration and closes the cursor. The query service still cancels sibling workers and waits for actual cleanup before publication. We verified cap failure and subsequent source reuse, but a hard server-side MongoDB cancellation latency benchmark remains a separate test.

### Unit 07 questions

[Read the implementation lesson](07-spring-boot-api-and-persistent-jobs.md)

**Why choose asynchronous execution?** Historical queries can exceed an ordinary client request budget. Durable acknowledgement decouples execution from the client connection and supports polling, cancellation and later retrieval.

**How do concurrent workers avoid duplicate execution?** The PostgreSQL row selection and state update form one atomic claim, with row locks and `SKIP LOCKED`. The process-level advisory lease manages the supported coordinator ownership model.

**How do you prevent over-admission under concurrent submissions?** A transaction advisory lock serializes the count-and-insert decision. Without it, two clients might read the same available capacity and both insert.

**How do retries differ from crash recovery?** An HTTP retry with the same idempotency key retrieves the existing job. A process crash interrupts nonterminal work and preserves completed results. A new execution requires another submission.

**How do you prevent partially written results?** Metadata, indexed rows and the conditional success state update share one transaction. A cancellation or deadline that wins before success causes rollback.

**Why is there a separate writer role?** It can persist job/result metadata independently while read-only source accounts remain constrained to registered data. This limits the permissions of the engine's source connections.

**What does the performance experiment demonstrate?** The measured HTTP path includes admission, execution, persistent result publication and polling. The engine metric is measured inside execution. Page retrieval is measured independently. Exact oracle comparison proves both modes answer the same query.

### Unit 08 questions

[Read the implementation lesson](08-agentic-ai-query-planning.md)

**How is this agentic?** The model receives contextual catalog facts, chooses a proposal or clarification, and may try again after real validator feedback. An application-controlled state machine bounds the model's authority and work.

**Why not execute the LLM answer directly?** It is probabilistic and can hallucinate non-existent tables or generate unsafe grammar. Independent binding and read-only connectors enforce deterministic constraints. Explicit execution after review addresses uncertainty in intent.

**What is a hallucination here?** A fabricated schema, column, unsupported SQL operation or incorrect relationship. SQL validation catches many structural errors, while exact row comparisons evaluate query semantics on known cases.

**What is structured output?** A constrained response contract. Here the provider is asked to emit JSON with a defined action, SQL and reason, which Java interprets. The SQL still requires validation.

**Why use a small open-weight model?** It runs locally within our hardware and has no provider token fees. Its latency and answer accuracy must be measured on the specific workload, and public deployment will need separate free inference capacity or a compatible local setup.

**What happens under overload or incorrect syntax?** A semaphore rejects a second model planning operation. The deterministic validator can trigger up to two repairs. Failure after the fixed budget returns a rejected plan and never creates a job.

**How do we evaluate correctness?** We compare typed ordered result rows from the generated SQL against authored reference queries and the independent CSV oracle for the full historical workload. Valid SQL alone is insufficient.

### Unit 09 questions

[Read the implementation lesson](09-authentication-and-api-security.md)

**What is authentication versus authorization?** Authentication proves the caller's identity. Authorization checks if that identity can access a specific resource. In our API, token verification supplies a principal, and owner-scoped SQL handles the second question.

**Why does a UUID alone provide insufficient authorization?** A UUID is an object identifier, even if difficult to guess. It can be exposed through logs, links or another channel. We enforce ownership for every access, including cancellation, rather than relying on secrecy of the identifier.

**Why 404 for cross-account access?** An identical response for unknown and other-owner IDs avoids an explicit existence disclosure through that API. Authorization remains necessary regardless of ID randomization.

**Why hash tokens and use constant-time equality?** The verifier can compare a digest of the presented token to stored digests without keeping plaintext in its own token map. Constant-time comparison reduces timing information about matching bytes. Random 256-bit tokens have high entropy; user passwords require a dedicated slow hashing approach.

**How do retries preserve isolation?** The unique composite index and lookup predicate include the owner, so retries within an identity return its own durable job and identical keys across identities are independent.

**What did we measure?** A pre/post catalog endpoint comparison with 100 samples, authenticated success and rejection timings, and the full historical pipeline with credentials. The exact result oracle and restart checks verify that security did not break engine correctness. The small catalog latency difference is within noise.

**What remains before public deployment?** HTTPS, controlled credential distribution or managed identity, public rate limits and source-level permission policies appropriate to the intended deployment. The current users share the same demonstration sources and differ in their job ownership.

Previous lesson: [Agentic AI query planning](08-agentic-ai-query-planning.md). Return to the [maintained reading guide](../../LEARNING-GUIDE.md).

### Unit 10 questions

[Read the implementation lesson](10-dynamic-catalog-and-schema-discovery.md)

**What is the primary difference between a connector and a catalog?** A connector provides a protocol for discovering and reading source data. The catalog maps user-facing source/schema/table names to typed relation metadata. The same PostgreSQL connector implementation can serve different configured source aliases.

**Why discover JDBC metadata rather than hard-code columns?** An operator can point the same executable at a new authorized schema. The planner builds the same typed bound plan from runtime metadata, and the general scan renderer uses that metadata to translate queries into source-specific SQL.

**Why are BSON schema validators required?** A flexible collection lacks a guaranteed schema merely because some existing documents contain a field. The validator specifies supported field types without guessing from observations. A strict required field additionally lets the reader detect missing/incompatible values.

**Why do we restrict catalog aliases and identifiers?** SQL bind parameters represent values, not table/column identifiers. We validate metadata names, quote internal identifiers according to the source dialect, and avoid executing arbitrary SQL passed by an end user to a source.

**What about a table that exists but the reader cannot select?** Some metadata APIs list inaccessible names. The zero-row SELECT permission check prevents that relation from appearing in our usable catalog. The source accounts still have database-enforced read permissions.

**Why restart for changes?** An immutable catalog prevents pending queries from binding against two inconsistent schema snapshots in a single process. A new process rebuilds metadata from the configured sources, preserving stored results and interrupting unfinished jobs under the existing recovery rule.

**Can the application query any arbitrary database at arbitrarily large scale?** It handles configured supported source systems, compatible schemas and a bounded SQL subset. Ordinary inputs are capped and the existing large partition optimization requires the verified hexadecimal order-key contract. More general range/exchange execution, aggregation and distributed workers require new engineering and correctness verification.

**What proves it has moved beyond Olist?** Reusable runtime source discovery, the same SQL and execution operators accepting independent numeric-key operations records, and a separately created table/alias evaluated with the same executable. Exact result comparison confirms correctness on those cases.

Previous lesson: [Authentication and API security](09-authentication-and-api-security.md). Return to the [maintained reading guide](../../LEARNING-GUIDE.md).

### Unit 11 questions

[Read the implementation lesson](11-sql-aggregation-and-grouping.md)

- **What is hash aggregation?** Maintain a hash map keyed by grouping columns, update a compact state for each input row, then emit the completed state.
- **Why use one accumulator across partitions?** It merges the contribution of each matching input row to the same global group, including the numerator and denominator of AVG. Partition-local final answers alone can lose information.
- **How did you protect resources?** Bound scan and join batches, cap group count, account retained group state and final rows, and enforce cancellation and deadlines. High cardinality remains a known workload constraint.
- **Why use BigDecimal?** Decimal arithmetic gives exact sums for the payment inputs and allows explicit, reproducible average rounding.
- **How did you establish correctness?** Independent Python oracles calculate the exact data results using pinned CSVs and synthetic operation reference rows. Java tests cover nulls, invalid SQL, rounding, large numeric sums, empty input and cross-partition aggregation. The authenticated API checks both optimization modes.
- **Can an optimizer push aggregation to a source?** Often, when it can prove semantic equivalence. Our coordinator currently aggregates after the cross-source join to preserve multiplicity. Source-local partial aggregation is a possible future optimization with separate correctness requirements.
- **What was the engineering challenge?** Keep a typed and bounded group state across historical partitions while preserving existing row-query execution, explain metrics and the persistent job interface. Correct grouping of null and decimal values, exact counting and post-aggregate ordering required dedicated verification.

### Unit 12 questions

[Read the implementation lesson](12-react-query-workbench.md)

- **Why React with TypeScript?** React makes the UI state-driven, and TypeScript gives us compile-time checks for the backend's typed JSON contracts. The small Vite-built app avoids framework overhead for a single workspace.
- **Why does the UI poll rather than wait synchronously after submission?** Jobs may queue or run for several seconds. HTTP 202 acknowledges admission. Polling exposes state and supports reconciliation, history and cancellation even if a browser disconnects. An SSE or WebSocket approach would require a new backend transport and reconnect rules.
- **How do you prevent stale responses?** The frontend uses abortable requests and effects keyed by selected job, state and offset. It checks abort signals before committing results and matches result/plan IDs with the selected job. New submissions clear old output.
- **What does the comparison measure?** Observed coordinator metrics for two separate jobs, including engine total and source transfers. It compares complete ordered result digests and row counts. Stable performance claims require repeated samples.
- **Why do Java numeric values appear as strings?** Exact 64-bit integers and decimal sums can exceed JavaScript Number precision. The server's exact JSON string representation remains intact in the browser.
- **Where do security rules live?** Java Spring Security and owner-scoped persistence enforce access. The browser simply passes its token and presents available actions. The signed-out view alone cannot secure an API.
- **What was the hard part?** Coordinating UI state around durable, potentially concurrent asynchronous jobs, preventing stale results from appearing during navigation, preserving data types, surfacing real errors, and keeping the AI proposal separate from query admission. Real seeded history also made the browser tests reveal ambiguous selectors.
- **What are current limits?** The editor supports the actual engine's bounded SQL subset and validated configured sources. The workbench shows 30 recent jobs and displays result pages of 50 rows using the bounded backend paging API. Comparison performs two jobs and can be affected by source changes or unordered results. The local Vite proxy is a development and preview mechanism; public HTTPS deployment is a separate milestone.

### Unit 13 questions

[Read the implementation lesson](13-free-cloud-deployment.md)

- **What is a multi-stage Docker build?** An intermediate image can compile the React and Java source with developer toolchains. The runtime image contains only compiled assets, the executable JAR, a JRE and runtime configuration, reducing the final image and dependency exposure.
- **Why is the frontend served by Spring Boot?** It makes the UI/API same-origin at one public URL and needs only one free hosted compute instance. The browser uses the same REST paths and bearer authentication as development.
- **Why do you need a separate metadata database?** The source databases remain read-only and independent. The coordinator writes durable job state, plans and results to a separate database with a different role. A restart or free-tier sleep does not lose stored query results prior to the retention policy.
- **Why is an unpooled Neon endpoint required?** A session-level advisory lock prevents another coordinator from recovering or claiming our jobs while this one is active. A transaction pool can change the server connection between statements and jeopardize this lock.
- **How do you use free inference?** The service sends only proposed SQL context and user questions to a provider's free endpoint when configured. Structured responses are independently validated by our SQL planner, with bounded retries. Quota exhaustion returns an actionable error and direct SQL remains usable.
- **How did you manage the 512 MiB budget?** One active job, bounded source reads, one scan slot per backend, a smaller connection pool, configured JVM caps, a slow idle metadata poll and limited history. The recorded cgroup peak with real Neon and local sources was about 212 MiB under a real Docker memory cap.
- **How do you prevent a free user from generating uncontrolled costs?** The deployment uses only free plans with no payment method or spending upgrade. Admission is limited per owner, results expire, there is a bounded queue, and the model endpoint has provider-enforced limits. A real public service will still require monitoring its actual free usage.
- **What challenge did you face moving local code to the cloud?** Local connection settings assumed loopback and Mongo host/port credentials. Cloud connectors use TLS endpoints and an SRV URI, requiring explicit configuration and a direct metadata endpoint. A real container startup exposed and helped fix a Jackson primitive deserialization issue. The cross-region Neon measurement revealed how metadata round trips affect user latency even with the same query plan.

**Next step after deployment is verified:** end-to-end reliability and repeated hosted workload evaluation, followed by resume and interview preparation. Return to the [learning guide](../../LEARNING-GUIDE.md) for all previous units.

### Unit 14 questions

[Read the implementation lesson](14-production-reliability-and-performance.md)

- **Why is concurrency limited when Java can create many threads?** Threads compete for CPU, heap, database connections and remote service quotas. Admission limits and bounded scan executors protect shared resources and let the engine provide a predictable busy response.
- **How did you prove the queue is safe when users submit simultaneously?** Six synchronized clients competed for one active and four queued slots. Five completed correctly, one was rejected with HTTP 429, and cross-owner reads returned HTTP 404. PostgreSQL performs count and insert under the same advisory transaction lock.
- **Why use HTTP 202?** Accepting a durable job and finishing a query are separate events. The client receives a query ID and polls job state. A replay uses HTTP 200 because the same job already exists.
- **How do you stop duplicated work when clients retry?** An owner-scoped idempotency key is checked inside the admission transaction. Three concurrent identical requests produced one job, while a different payload with the same key produced HTTP 409.
- **Why can cancellation take ten seconds?** Java interruption is a cooperative signal. A blocked network read must finish or time out before the scan thread actually exits. The engine waits for actual exit before releasing its lane. The tested stalled Mongo socket took 10.006 seconds before the job became cancelled.
- **How do you prevent a partial result after a source fails?** The coordinator cancels the sibling scans, and the metadata store only commits rows if the job successfully transitions from `RUNNING` to `SUCCEEDED`. The disconnected source produced a `SOURCE_FAILURE`, and its result endpoint returned HTTP 409.
- **What persists if the app crashes?** PostgreSQL stores the job and published rows. Startup acquires the coordinator lease and marks previous nonterminal jobs interrupted. Our actual restart preserved the completed checksum and recovered two interrupted jobs.
- **What happens when the free hosting service sleeps?** The compute process stops and starts again on a later visit. The actual idle wake took 84.434 seconds until health was ready. The same 139-row result was still retrievable because PostgreSQL retained it independently of the JVM.
- **What did you learn from a repeated benchmark?** Unit 13's single pair was useful as acceptance evidence. Unit 14's repeated alternate-order pairs showed lower warm median latencies. The same oracle and retrieval protocol were used to compare the two modes within Unit 14.
- **What would you improve at larger scale?** Increase sample counts under a controlled workload, evaluate connector cancellation latency and design fencing before introducing multi-node coordinators. This requires a larger evaluation budget and separate acceptance criteria.

Return to the [learning guide](../../LEARNING-GUIDE.md) for the complete sequence.

### Unit 15 questions

[Read the implementation lesson](15-github-actions-ci-cd.md)

- **What is CI/CD and why use it for this engine?** CI ensures each proposed change builds and passes unit, real-database, HTTP and browser tests. CD releases a selected verified commit through a repeatable procedure and checks the live version.
- **Why do we use an isolated runner and fresh databases?** The runner validates the repository from scratch, without relying on cached local database data, laptop-specific paths or the cloud project's secrets. That makes missing dependencies and deterministic fixture assumptions easier to detect.
- **What is the difference between a unit and integration test here?** A unit test checks an isolated Java behavior. The portable JDBC integration classes run actual SQL against real PostgreSQL and MySQL services. The release check covers the complete Java, React and database combination.
- **How are CI credentials managed?** Test database credentials and API tokens are randomly generated during the job. The separate Render deployment hook is an encrypted repository secret only used by the controlled delivery job. No production database password is required by CI.
- **Why is HTTP 200 from the deployment hook insufficient?** The platform accepts a deployment before it completes. A previous healthy release may still respond. We check the Git SHA exposed by the live health endpoint against the checked-out SHA.
- **How do we ensure a failing test blocks delivery?** `needs: verify` establishes a GitHub job dependency, and the deployment job is restricted to a manually requested main-branch run. A verification failure prevents the dependent deploy job from running.
- **Why pin action SHAs and external database images?** Exact identifiers make the third-party code and test environment more reproducible. Mutable references can change between runs, which makes a failure harder to explain.
- **Can this pipeline enforce branch protection?** The project's private GitHub Free repository supports Actions but cannot enforce the paid-tier protection feature. We inspect successful pull request checks before merging, and the delivery job independently verifies its own commit.
- **How did we account for operating-system differences?** The fault harness now distinguishes a normal termination from an explicit kill. The Ubuntu runner exercises the Java process, Docker services and headless browser on Linux independently of the Windows local setup.

Return to the [learning guide](../../LEARNING-GUIDE.md) for the complete sequence.

### Unit 16 questions

[Read the implementation lesson](16-professional-workbench-demo.md)

- Why filter example queries by schema discovery? A fixed list of unrelated queries can fail against another deployment. Catalog-derived availability enables a general-purpose interface.
- Why avoid executing an example automatically? The user should inspect the query first and choose when to consume execution resources.
- How do you know optimization did not change results? The paired jobs return ordered SHA-256 fingerprints and row counts that the UI compares.
- What does React state provide? A declarative representation of the current SQL, job and visible output, with re-rendering as asynchronous API responses arrive.

Return to the [learning guide](../../LEARNING-GUIDE.md).

### Setup and tooling questions

**What makes the query engine federated?** A user can express a cross-system question in one SQL statement. Our engine identifies the sources, issues the required source-specific requests behind the scenes, and combines the related rows. The databases remain independent. The benefit is a reusable query interface for different investigations without implementing a separate application workflow for every supported question. A single Java coordinator can execute source requests concurrently; separate execution workers are a later extension. See points 5–8 and 12–13 in the [project explanation](../../PROJECT-EXPLAINED.md).

**Why not use a single database?** The target scenario assumes independently owned systems with distinct schemas and storage technology. A unified query interface can answer cross-system questions while preserving source ownership. It comes with trade-offs in network transfer, partial failures and the absence of a shared source snapshot.

**Why Java and Spring Boot?** Java provides typed data models, standard database interfaces, collections and mature concurrency primitives for implementing the engine. Spring Boot gives a structured HTTP and configuration layer around it. The core algorithms run and are tested as Java logic.

**Why does SQL correctness matter when AI produces the query?** AI may invent columns, choose incorrect joins or calculate a business metric at the wrong grain. Validation can reject unsupported or unsafe syntax, and independently checked result sets evaluate whether accepted queries are actually correct.

**What is Docker Compose for?** It defines how the application and multiple database containers are configured and networked together on a single machine. It gives a repeatable environment so a reviewer can run the same fixture and query.

## Spill join questions

**Basic · What does spilling mean here?**

Answer — When the ordinary right input exceeds 1,000 rows, store partition membership as row ordinals in a temporary file. Build and discard one partition's hash index at a time. The source row lists remain in memory.

Follow-up — Why store ordinals? Connectors already return bounded lists. Four bytes identify the existing row without another serializer for SQL values. Streaming connectors would require a different representation.

**Intermediate · How are duplicates, NULL and decimals handled?**

Answer — NULL cannot match an equality join. Decimal keys are canonicalized before hashing, and each key maps to all of its matching right rows. Results are reassembled by the original left position, retaining right-side order within each key.

Follow-up — Does a partition collision imply an equality match? No. A partition is only a coarse bucket. The in-memory map still checks canonical key equality.

**Advanced · What happens with a hot key or a failed disk operation?**

Answer — A partition with over 1,000 build rows fails the query. Disk errors propagate through the execution failure path, and a scoped file handle closes and removes the file on exit. No partial success is published.

Follow-up — Can rehashing solve one heavily duplicated key? No. All duplicates have to remain colocated to preserve correct pairing. Consider processing that key in chunks or using a dedicated skew strategy, and retain an output guardrail.

**Advanced · How would you defend the benchmark?**

Answer — At 10,000 build rows the largest index fell to 313 entries with identical ordered results. Median join time increased from 0.374 ms to 57.761 ms. This is an operator benchmark on materialized inputs, and measures indexed rows rather than process heap.

Follow-up — What would you measure next? Compare peak retained heap with profiling and benchmark end-to-end JDBC/Mongo scans under concurrency, including temp I/O, cleanup time and skew.

## Multiple worker questions

**Basic · What scales across processes?**

Answer — Independent jobs can execute on different JVMs. Each job's scans and operators still run inside its claiming process. PostgreSQL is the shared job store.

Follow-up — What does an API-only process do? It admits, cancels and reads jobs using the same store. A separate process claims and executes them.

**Intermediate · How do you prevent duplicate claims and cluster overload?**

Answer — Each shared claimant takes the admission transaction lock, reads active capacity, and atomically changes a queued row to RUNNING under a row lock. Claims and admission share a database coordination point.

Follow-up — Can two nodes use different global limits? They could make inconsistent admission decisions. Deployments must supply identical values. A larger system could store canonical limits in the metadata database.

**Advanced · What happens if a worker dies or a stale result arrives?**

Answer — In shared mode, an abandoned attempt becomes eligible for one retry when its lease expires. The final result transaction also requires the current attempt number, valid lease, RUNNING state and original deadline.

Follow-up — What happens when the retry also crashes? Its lease expires, the retry cap makes the job terminal, and no result is published.

**Advanced · Does doubling the number of processes double capacity?**

Answer — Both measured layouts had the same two-job global cap. Separate processes can overlap more independent source work, but they also duplicate connection pools and JVM overhead. Compare verified goodput, latency distributions and source saturation under a controlled workload before raising either limit.

## Crash retry questions

**Basic · Why can a job run twice?**

Answer — A worker can die during a source read, so no result may ever reach PostgreSQL. A surviving worker can execute the same read-only job once more while its original deadline remains.

Follow-up — Will the data necessarily match the first attempt? Independent sources may change between attempts. The job ID and SQL stay the same, while the observations may differ.

**Intermediate · How is a stale attempt fenced?**

Answer — Every claim increments a monotonic attempt number stored on the job. Renewal, failure and success validate the attempt, and publication also checks state, deadline and lease. Even a resumed process cannot mutate a newer claim.

Follow-up — Why is a timestamp alone insufficient? A new worker renews the same job, so a stale process could see a valid expiry unless it also proves which claim owns the lease.

**Advanced · Where is the exactly-once guarantee?**

Answer — At the committed result boundary. A guarded state transition and the result inserts run in one PostgreSQL transaction. A second publish cannot win the transition and the result table has one primary key per job. Source reads can repeat.

Follow-up — What if the database commits but the client loses the response? The client can replay its idempotency key and read the original job. The service will find that attempt already terminal.

**Advanced · How do you choose a lease duration?**

Answer — Balance crash detection against metadata traffic, temporary outages and JVM pauses. A three-second lease renewed during 250 ms waits is sufficient for the verified local workload. Use measured pause and database latency distributions before tuning it for another environment.

Follow-up — Why keep the original deadline and a retry cap? Otherwise a failing job could hold capacity indefinitely or turn a brief database incident into a replay storm.

## Worker monitoring questions

**Basic · What does queue time measure?**

Answer — Time from admission in PostgreSQL to the first claim. The metric excludes queries that never started. Recording the first start separately keeps later retries from making the initial wait appear longer.

Follow-up — Why use a database clock? Admissions and claims can happen in different JVMs. One clock avoids discrepancies between application hosts.

**Intermediate · Why track retry, timeout and failure counts separately?**

Answer — A retry can still succeed, a timeout may indicate resource pressure, and a source failure suggests a different investigation. The snapshot counts retried jobs independently of the final state. It scopes the rows to the authenticated owner.

Follow-up — Can you use this endpoint as a cumulative error-rate counter? No. Its newest-100 window changes as jobs arrive and retention deletes older rows. For rates over time, collect periodic observations or add durable counters.

**Advanced · How do you design a warm recovery benchmark?**

Answer — Prove the second process can execute a query before starting the timer. Kill the JVM that owns the blocked job, then poll the same job in the surviving JVM. Verify exact output and one result record. Report the timer boundaries and all samples.

Follow-up — Why can the latency vary even with a fixed lease duration? The worker may have renewed just before the fault, and the next job claim depends on polling, scheduling, source I/O and status observation.

## Worker heartbeat questions

**Basic · What does a worker heartbeat prove?**

Answer — That the JVM's independent heartbeat scheduler recently wrote to PostgreSQL. A stalled source scan can coexist with a healthy heartbeat.

Follow-up — What does the active-handle count mean once a worker is stale? It is the last reported count. It is useful for diagnosing what the worker was doing when it stopped reporting.

**Intermediate · Why keep worker heartbeats separate from job leases?**

Answer — A process heartbeat reports liveness, while an attempt lease determines authority to run and publish one job. Worker death and job recovery can be observed at different times. A stale registration does not allow a worker to bypass the attempt fence.

Follow-up — What happens during a metadata outage? The heartbeat may age into STALE even for a live process. A worker can return to HEALTHY after reporting again. Attempts still follow the existing lease and retry rules.

**Advanced · How do you measure detection time?**

Answer — Confirm that the victim keeps heartbeating while its execution is blocked and that a separate JVM is healthy. Kill only the victim and poll both endpoints. Measure time to first stale observation separately from time to first successful job state and check the result record for duplicates.

Follow-up — Why is the measured delay different from the configured threshold? The last heartbeat may precede the kill, and scheduler delays, database round trips, and the observer's polling interval affect the result.
