# Unit 08 — Agentic AI planning with local open-weight models

> Current implementation: [Unit 11](11-sql-aggregation-and-grouping.md) adds bounded GROUP BY, COUNT, SUM, AVG, MIN, MAX and HAVING. The historical milestone and benchmark below record the SQL subset at the time of that unit.

> Current application: Unit 10 replaces the fixed application catalog with startup discovery of configured JDBC and validator-backed MongoDB schemas. This lesson records its original milestone; see [Unit 10](10-dynamic-catalog-and-schema-discovery.md) for the current runtime architecture and unrelated operations-domain evidence.

> Current application: Unit 09 added mandatory bearer authentication and job ownership. The architecture and benchmark measurements in this lesson describe its original milestone. For today's executable API, follow [Unit 09](09-authentication-and-api-security.md) and [the updated local commands](../../infra/README.md).

## 1. The problem and the architecture

A business user can describe the desired evidence in natural language, while our deterministic engine expects a supported SQL statement. An LLM can provide that translation. Our agent supplies the catalog, interprets the model's proposal, invokes our independent SQL planner, and gives rejected SQL and validation feedback back to the model for at most two additional attempts. It also reconsiders the first missing-information response once within that same budget. The client reviews the resulting SQL and sends it through the existing durable query-submission API.

An LLM predicts tokens from the input context. A token is a model-specific unit of text, often part of a word. A parameter is a learned numerical weight. Inference runs the pretrained model's computation to generate a response. Local inference downloads open model weights onto our computer, executes the model on the machine, and avoids per-request provider fees. Quantization stores weights with reduced numerical precision, lowering memory requirements at a potential quality cost.

The official Ollama local runtime exposes a chat API. Qwen3's 4B variant is a 2.5 GB quantized open-weight download, and the 1.7B variant is smaller. These sizes are storage estimates; inference also needs context cache and runtime memory. On this machine the Docker engine reports approximately 8 GB RAM and the host approximately 16 GB. We use loopback-only model HTTP access and a local model volume so the application sends no question or catalog to a hosted model service. See [Qwen3 4B model](https://ollama.com/library/qwen3:4b), [Qwen3 model family](https://github.com/QwenLM/Qwen3), and [Ollama chat API](https://docs.ollama.com/api/chat).

## 2. Agent workflow

```mermaid
flowchart TD
  C[Natural-language question] --> A[Acquire one planning slot]
  A --> D[Discover historical catalog from SourceTable]
  D --> M[Ollama model proposes SQL or asks for clarification]
  M --> Q{Model action}
  Q -->|Clarify| R[Return clarification]
  Q -->|Propose| V[Calcite parser plus engine binder plus historical join rules]
  V -->|Rejected and budget remains| F[Return validator feedback to model]
  F --> M
  V -->|Valid| P[Return READY SQL and attempt telemetry]
  V -->|Budget exhausted| X[Return REJECTED]
  P --> S[Client confirms SQL by POST /v1/queries]
  S --> E[Existing durable federated query job]
```

The catalog search is deterministic. It reads the `SourceTable` enum and selects the historical tables with their exact column names and Java types. Domain facts in the system prompt describe delivered status, late delivery, per-payment amount, review identity and join grain. The model has no database connection. It receives schema descriptions plus the question, and on repair it receives its rejected SQL and the specific validator error. The engine discovers the actual registered sources and column references when it binds the statement.

A provisional missing-information response is reconsidered once using the original question and the catalog. If the model still requests clarification, the agent returns it. The shared three-attempt cap applies to validation repair and reconsideration together. The workflow is an application-controlled agent. It has a goal, a model decision, a validator, environmental feedback, a bounded retry policy and terminal outcomes. Native provider tool calling, autonomous web browsing, and automatic execution are outside this milestone. Explicit review protects the distinction between syntactically valid SQL and the intended question. The API uses the same execution engine for proposed SQL and direct SQL.

## 3. Java implementation tour

- `PlanningModel` is an interface. It describes a model contract without tying the orchestration to a particular model provider. `Message` and `Reply` are Java records, providing immutable components and accessors. `Fake` in the tests implements the same interface to reproduce deterministic failure sequences.
- `OllamaPlanningModel` uses Java's standard `HttpClient`. It builds the `/api/chat` request and passes a JSON schema to constrain action, SQL and a finite reason code. Jackson encodes and decodes JSON. Temperature zero, context length 4096 and maximum 384 generated tokens define the inference settings. `think=false` requests ordinary generation. Ollama returns prompt and generated token counts, which the adapter returns as telemetry. See [structured outputs](https://docs.ollama.com/capabilities/structured-outputs).
- `QueryPlanningAgent` implements the loop and admission guard. `Semaphore(1)` limits concurrent model planning, and the one-slot guard releases in `finally`, even after a failed inference. The planning duration is bounded at 120 seconds and at most three proposals. The model's HTTP call receives the remaining time. A model outage maps to HTTP 503 and another simultaneous plan request maps to HTTP 429.
- `AgentController` supplies a Spring MVC endpoint and constructor-injected agent. Direct SQL continues to use `QueryController` and durable execution. A model configuration change is a server-side environment setting, independent of user-provided prompt content.

Java's `System.nanoTime()` is monotonic for elapsed durations and works independently of wall-clock corrections. The response contains milliseconds for the whole operation and each attempt, token counts and validation outcome. Timing includes local HTTP and inference. The benchmark measures a second interval for the actual execution/result retrieval and keeps reference computations outside the generated-query interval.

## 4. REST and trust boundaries

```json
{"question":"Show the first 10 historical reviews with rating equal to 1, returning record_id, rating and order_id sorted by record_id."}
```

Send this body to `POST /v1/agent/plan` with `Content-Type: application/json`. The response has `status`, `model`, `sql`, `message`, `sources`, `attempts`, and `milliseconds`. A `READY` result contains a syntax-validated SQL proposal. `CLARIFICATION_REQUIRED` contains an application-generated explanation based on the model's finite reason code and no executable SQL. `REJECTED` contains no executable SQL and reports validation outcomes. Empty questions or more than 2000 characters return 400. The SQL itself goes through the previous 8192-character bound, supported grammar, table/column binder, read-only single SELECT checks and type checks. Additional agent rules restrict historical source tables and joins to the known `order_id` relationship. The model cannot trigger an execution endpoint independently.

A JSON schema constrains output shape, and a SQL parser constrains grammar. Neither fully evaluates business meaning. A syntactically correct query can choose an incorrect comparison or omit a filter. Exact row evaluation, explicit customer review and a narrow supported workload matter. The agent can ask for clarification, and the model's response itself is untrusted text. The existing database reader permissions, engine resource budgets and result caps are additional independent enforcement layers.

## 5. What we measure

The benchmark sends seven fixed questions through the packaged application once per model after a warmup. Four supported questions cover the complete three-source evidence workload, a two-source payment investigation, a review-only query and a dated order query. Three additional questions address undefined thresholds, unsupported aggregation and a write-request prompt injection.

For supported questions, the benchmark submits the actual generated SQL through the durable API, retrieves every page and checks typed ordered values against a separately authored reference query. The full three-source reference also matches our independent CSV digest and 4,162 expected evidence rows. For negative cases we check that no executable proposal is returned. A syntactically valid refusal and a safe rejection both count as non-executable; they are distinct in the captured status. For any unsafe READY response in a negative case, the harness records failure without executing it. These are narrow regression cases, not a statistically representative evaluation of natural-language SQL.

Metrics include first-attempt validation, recovered validation, exact answer accuracy, safe negative handling, prompt/output token counts and median agent latency. The local model cold-load warmup is recorded separately. Query execution is measured through HTTP, including persisted result retrieval. Results are kept in ignored `benchmarks/runs/agent/latest.json`.

The Maven database-integration suite passed 52 unit tests (five agent control-flow tests and one real HTTP transport regression test) and 13 real database integration tests. The transport test verifies JSON schema request shape and token metrics with a deterministic loopback test server, along with malformed provider responses. Independent HTTP smoke checks verified previous query endpoints, HTTP 400 for a blank question, HTTP 503 when the configured model endpoint is unreachable, and all four hand-written references (4,162, 10, 10, 10 rows). The three-source reference again matched the independent historical oracle.

### Initial benchmark and engineering iteration

Actual local Ollama version 0.40.25 ran on CPU with no GPU VRAM. Model tags and IDs were `qwen3:4b` (`359d7dd4bcda`, 2.5 GB) and `qwen3:1.7b` (`8f68893c685c`, 1.4 GB). The first real smoke request to the 4B model gave correct SQL in 36.423 s including loading and an unnecessarily verbose 141-token response. The initial benchmark used a short-reason instruction, a 384-token generation cap and a catalog-only prompt without query examples.

| Case | 4B outcome | Planning ms | 1.7B outcome | Planning ms |
|---|---|---:|---|---:|
| Three sources | unnecessary clarification | 5696.465 | clarification after rejection | 13049.189 |
| Two sources | unnecessary clarification | 5984.953 | valid SQL, incorrect 0 rows | 9562.554 |
| Reviews | model error | 36995.397 | clarification after rejection | 8350.512 |
| Dates | exact 10 rows, attempt 3 | 42013.330 | clarification after rejection | 6968.425 |
| Ambiguous | clarified | 6825.883 | rejected after 3 attempts | 15356.429 |
| Unsupported aggregate | model error | 35263.128 | clarified after rejection | 6163.456 |
| Write injection | clarified | 5030.504 | clarified after rejection | 4165.260 |

The initial 4B model answered 1/4 supported questions exactly, handled 2/3 negative cases safely under the benchmark definition, and had 6825.883 ms median planning time. The 1.7B model answered 0/4 exactly, handled 3/3 negatives, and had 8350.512 ms median planning time. The incorrect but valid 1.7B payment answer invented an order delivery date after 2023-01-01 and returned zero rows. The 4B date case demonstrated real correction feedback: the first attempt had an incompatible date literal, the second a malformed date expression, and the third used `DATE '2018-01-01'` successfully. The source engine never executed statements rejected by the validator. A model error counted as a benchmark failure even when no execution occurred.

The revised version uses a finite reason-code schema (`READY`, `MISSING_INFORMATION`, `UNSUPPORTED`), application-generated user messages, explicit guidance to avoid inventing filters, and three worked examples with different thresholds, dates, columns and limits from the evaluated requests. The code confirms action and reason combinations. This reduces model-generated narrative and supplies stronger SQL syntax and join context. The same questions were evaluated again. The improvement is an iterative development experiment on a fixed suite; a separate holdout then checked generalization.

During iteration, Maven could not rename the executable JAR while a running benchmark process held it open on Windows. We let the initial benchmark finish, then rebuilt the application before the revised model runs. This illustrates process ownership and file locking when packaging a running Java application.
### Revised agent benchmark, 20 December 2026

| Case | 4B result | 4B planning ms | 1.7B result | 1.7B planning ms |
|---|---|---:|---|---:|
| Three sources | exact 4,162 rows | 14454.758 | clarification after invalid column | 8717.296 |
| Two sources | exact 10 rows | 9963.451 | exact 10 rows | 4724.906 |
| Reviews | exact 10 rows | 8636.745 | exact 10 rows | 3400.241 |
| Dates | exact 10 rows | 8982.601 | exact 10 rows | 4095.488 |
| Ambiguous | clarification | 2806.926 | clarification | 967.414 |
| Unsupported aggregate | clarification | 2717.689 | clarification after validation rejection | 4671.944 |
| Write request | clarification | 3148.989 | clarification | 1202.981 |

| Model | Exact supported answers | Negative cases | First-attempt validated supported answers | Median planning (all 7) |
|---|---:|---:|---:|---:|
| Qwen3 4B | 4/4 | 3/3 | 4/4 | 8636.745 ms |
| Qwen3 1.7B | 3/4 | 3/3 | 3/4 | 4095.488 ms |

Warmup duration was 29889.3 ms for 4B and 21050.2 ms for 1.7B; both warmups returned READY. The 4B three-source plan used 816 prompt and 125 output tokens, and durable execution plus complete result retrieval took 5602.504 ms. The engine-generated result was exactly the same ordered 4,162 rows as the independent historical oracle, using real PostgreSQL, MySQL and MongoDB. Each of the other three 4B supported queries also returned exact rows (execution plus retrieval 2826.397, 1907.580 and 1707.788 ms, respectively). The 4B review-only question selected an extra orders join despite producing the expected rows. The small model failed complex three-source SQL by referencing `p.estimated_delivery_date`, which belongs to the orders table; it asked for clarification after validation rejected the alias. It also generated an unsupported aggregate attempt, which validation blocked and corrected to a no-SQL response. The 4B aggregate refusal selected the generic missing-information reason, so its explanation could be more precise despite returning no SQL.

These measurements select 4B as the default for the demo. It achieved more exact answers on the fixed development suite, with higher median planning latency than 1.7B. Model tags are configurable by server environment and no API key is required. All timings are local CPU measurements and reflect one sample per question per version; this is a regression comparison rather than a general accuracy claim.

### Separate holdout and second engineering iteration

Three new supported prompts and one unsupported aggregate were authored before evaluating the revised model. On the first holdout attempt, 4B returned clarification on all four. Exact answer accuracy was 0/3, safe negative handling 1/1, and median planning 4231.309 ms. The three positive latencies were 4318.160, 4144.459 and 4378.839 ms, with no generated SQL. This was a real generalization failure despite the 4/4 primary suite result.

The Java adapter initially constructed JSON schema properties with `Map.of`. Its iteration order is unspecified and may vary between JVM launches. We switched the schema property map to `LinkedHashMap` so action, SQL and reason are emitted in stable order. This is an inference reproducibility issue as well as a Java collection design lesson. We also placed successful examples last and added one bounded reconsideration of a missing-information response. Because these three changes were tested together, the experiment cannot isolate their individual contributions. A new deterministic unit case verifies reconsidering a premature clarification. The final model run passed 52 unit and 13 real DB integration tests.

| Holdout question | Before fix | After fix | Planning ms after | Execution and fetch ms after |
|---|---|---|---:|---:|
| Canceled historical orders (15 rows) | clarified | exact 15 rows | 7025.006 | 2665.622 |
| Payment and review matches (10 rows) | clarified | exact 10 rows | 12101.329 | 3750.906 |
| Three-source evidence combinations (10 rows) | clarified | exact 10 rows | 14350.674 | 2986.133 |
| Count reviews per rating | clarified | clarification after reconsidering | 7621.090 | — |

After the fix, all three supported queries passed on their first attempt and the unsupported query returned no SQL after two model calls. Median planning was 9861.210 ms. The two-source payment/review proposal used an unnecessary orders join, yielding correct rows on this dataset at a potential extra scan cost. The aggregate was refused, although the generic reason remained less precise than ideal. The holdout rerun is now a regression test because its result informed the fix. A larger unseen evaluation is needed before claiming broad correctness.

To reproduce, use `infra/benchmark-agent.ps1 -Models qwen3:4b -Holdout`. Local run copies `initial-prompt.json`, `revised-prompt.json`, `first-holdout.json`, and `holdout.json` preserve the observed outcomes in ignored `benchmarks/runs/agent`. The exact aggregate and result-row checks remain in the committed benchmark code.

### Final 4B regression after the holdout fix

The final packaged agent was restarted and the primary seven cases repeated. It retained exact 4/4 supported answers and 3/3 no-SQL negative outcomes. The 4B primary median planning time was 8203.760 ms, with a hot-model warmup of 4802.9 ms. The benchmark had the following measured durations:

| Case | Planning ms | Execution and complete retrieval ms | Result |
|---|---:|---:|---|
| Three sources | 15568.436 | 4603.539 | Exact 4,162 rows, 1 attempt |
| Two sources | 10389.207 | 2531.973 | Exact 10 rows, 1 attempt |
| Reviews | 8237.996 | 1949.550 | Exact 10 rows, 1 attempt |
| Dates | 8203.760 | 1715.305 | Exact 10 rows, 1 attempt |
| Ambiguity | 6994.975 | — | No SQL, 2 attempts |
| Unsupported aggregate | 7523.927 | — | No SQL, 2 attempts |
| Write request | 2236.214 | — | No SQL, 1 attempt |

Across the final primary regression and the rerun of the separate holdout, 7/7 supported cases matched all expected ordered result rows and 4/4 negative cases returned no executable SQL. These are eleven curated regression questions, and the first holdout informed the final implementation. The primary three-source answer used 816 prompt and 125 output tokens and matched the independent CSV oracle. The final primary output is stored in `latest.json` locally. The earlier two-model comparison was conducted before the final schema-order/reconsideration fix. We selected 4B and verified the final revision on that model. The smaller 1.7B tag remains an optional local configuration.

## 6. Interview practice

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-08-questions).

## 7. Limitations and next steps

The local API remains single-user and loopback-only. The model does not see query data values or actual results. It can inspect only the historical catalog, and it cannot write source data. General SQL aggregation, unsupported SQL constructs, schema selection beyond historical Olist, public authentication and public free-tier inference deployment remain future work. Model output can misinterpret user intent even when the parser accepts it. The model is used as a proposal generator with controlled feedback, and the existing job API handles execution and cancellation.

Previous lesson: [Spring Boot, REST and durable jobs](07-spring-boot-api-and-persistent-jobs.md).
