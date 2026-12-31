# Unit 12 — Interactive React SQL query workbench

## 1. What we are building and why

The engine already understands a bounded SQL dialect, discovers database schemas, executes federated queries over PostgreSQL, MySQL and MongoDB, records plans and metrics, and persists jobs. Unit 12 gives users a professional browser interface to those capabilities. A reviewer can choose a discovered relation, write SQL, execute a durable job, see the results, inspect where the engine pushed work, and compare baseline and optimized execution. The natural-language assistant proposes SQL for review and execution.

The frontend consumes the same API that the previous benchmark scripts used. The Java coordinator stays responsible for authentication, SQL validation, database access, cancellation, query resources, result encoding and persistence. The product works with supported operator-configured sources and schemas. The Olist and IT operations examples load only when their required relations actually exist.

| User action | Actual behavior |
|---|---|
| Connect | Validate the bearer token using `/v1/me` |
| Explore a schema | Discover source aliases, types, tables, columns and nullability from `/v1/catalog` |
| Preview a relation | Compose a generic read-only SQL statement with quoted discovered identifiers and put it in the editor |
| Run a query | Submit one durable job, then poll its ID until terminal |
| View results | Fetch 50 rows per requested page, retaining exact numbers as strings |
| Inspect plan | Show physical scans, projected fields, pushed predicates, joins, grouping and ordering |
| Inspect metrics | Show elapsed engine time, queue delay, source rows/cells, intermediate and optional aggregation/partition metrics |
| Compare | Execute the same SQL and timeout sequentially in both modes, then compare metrics and exact ordered result digests |
| Cancel | Request cancellation of the selected durable query and continue observing its state |
| Open recent history | Load the selected owned job, SQL, mode, timeout, plan and result from PostgreSQL |
| Ask AI | Send the question to the model planner, inspect the proposal and attempts, transfer SQL to the editor, and explicitly run it |

## 2. Foundations — browser, frontend and API

A browser downloads HTML, CSS and JavaScript. HTML defines the shell and document semantics, CSS handles layout, and JavaScript communicates with the Java HTTP service and changes what appears when data arrives. React lets us describe this interface as components, with a view determined by its state. TypeScript statically checks the shape of values before producing ordinary JavaScript. Vite compiles the React application for the browser, provides a development server and builds optimized static assets for a release.

We chose a small React application over a larger frontend framework because the project is an engineering workbench with one main workspace and an authenticated entry screen. There is no routing requirement yet. The browser ships no database access code, no database credentials, and no model-provider secrets. We use Lucide for consistent interface icons, CSS for the layout, and native form controls and HTML tables. The SQL editor uses a monospace textarea and synchronized line-number gutter, keeping the editor dependency lightweight.

```mermaid
flowchart LR
  B[Browser React components] -->|HTTP JSON /v1| V[Vite local proxy]
  V -->|HTTP loopback| J[Spring Boot API]
  J --> P[SQL planner and scheduler]
  P --> S[(PostgreSQL / MySQL / MongoDB)]
  J --> M[(PostgreSQL job metadata)]
  J --> A[Ollama Qwen proposal]
```

The API still runs on loopback and uses the existing security filter. During development the browser calls the Vite server at a relative `/v1` path. Vite forwards the request to Spring Boot at `http://127.0.0.1:18080` by default. Since the browser sees the same origin for the UI and API path, this avoids introducing CORS permissions. The test harness sets `FQE_API_TARGET` on the Vite process to point at its own ephemeral test API. The public deployment topology is a separate milestone.

## 3. Source layout and Java mapping

| File | Responsibility |
|---|---|
| `frontend/src/main.tsx` | Mount the React application into the HTML root |
| `frontend/src/api.ts` | Type definitions matching Java DTO fields, HTTP requests, bearer headers, structured API errors and formatting |
| `frontend/src/App.tsx` | Sign-in, session and workspace state, catalog discovery, editor, AI, submission, polling, cancellation and compare orchestration |
| `frontend/src/panels.tsx` | Expandable catalog, history, result grid, pagination, plan visualization, metric cards and comparison bars |
| `frontend/src/styles.css` | Responsive grid layout, typography, token-based colors, scroll constraints and focus indicators |
| `frontend/vite.config.ts` | Loopback Vite serving and same-origin API proxy |
| `frontend/tests/workbench.spec.ts` | Chromium browser verification using the actual application |

The backend contracts live in `backend/src/main/java/io/github/jainam2808/fqe/api/QueryController.java`, `AgentController.java`, `jobs/QueryJob.java`, `jobs/JobRepository.java`, `jobs/ResultCodec.java` and `agent/QueryPlanningAgent.java`.

### Components, props and state

A React component is a function that returns JSX, which describes HTML and other components. JSX can contain JavaScript expressions. Props are component inputs. For example, `Results` receives the current page and a callback for changing the offset. The parent stores the page in React state and fetches a new one when the offset changes. A state setter triggers rendering of the new state. `useMemo` derives the available examples from the currently discovered catalog. `useRef` retains references across renders, such as an editor element, abort controller or the current idempotency key. `useEffect` owns synchronization with external state such as API requests and timers, and its cleanup can cancel those requests.

TypeScript's `Mode` union accepts only `BASELINE` or `OPTIMIZED` and its `State` union covers the eight backend job states. `Job` describes the JSON DTO. Static checking helps catch spelling mistakes and mismatches during the build. Actual server-side semantic validation remains in Java. `fetch` returns a Promise that resolves with an HTTP response. A non-2xx response is converted to an `ApiError` carrying status, code and message, instead of silently treating a 400, 401 or 429 as data.

## 4. From Run Query to visible rows

Consider the example `SELECT r.rating, COUNT(*) AS review_count FROM mongo.feedback.olist_reviews r GROUP BY r.rating ORDER BY r.rating`.

1. The user selects optimized mode and a timeout and presses Run, or Ctrl+Enter inside the SQL editor.
2. `Api.submit` sends a JSON POST to `/v1/queries` with SQL, mode, timeout and an `Idempotency-Key`. React retains the key for a retry of the same unresolved submission. Java binds the key to the owner and submitted request. A new confirmed submission receives a fresh key.
3. A successful admission returns HTTP 202 and a server-issued job ID. That acknowledges acceptance, which may precede execution. An idempotent replay returns 200 with the original ID.
4. React requests `GET /v1/queries/{id}` immediately, then approximately every 650 ms after responses while the job is non-terminal. The status badge reflects durable backend state. Failed, cancelled, timed-out or interrupted jobs display their backend error.
5. The plan is obtained independently from `GET /v1/queries/{id}/plan`. The backend builds it from the typed plan and exposes final metrics after successful execution.
6. A successful terminal job triggers `GET /v1/queries/{id}/results?limit=50&offset=0`. The returned `columns` describe name/type, and `rows` are arrays in schema order. Next and Previous use `nextOffset` or the previous page offset. Only one page is displayed at a time.
7. The completed job enters recent history, refreshed from the backend. Selecting history reopens its original SQL and execution parameters as well as durable results.

```mermaid
sequenceDiagram
  participant U as Browser
  participant A as Spring API
  participant M as Metadata database
  participant E as Query engine
  U->>A: POST /v1/queries with SQL and idempotency key
  A->>M: Persist queued job and explain plan
  A-->>U: 202 with query ID
  E->>M: Claim job and persist RUNNING
  E->>E: Read sources, join and aggregate
  loop While query is active
    U->>A: GET /v1/queries/id
    A-->>U: Durable state
  end
  E->>M: Persist result and SUCCEEDED atomically
  U->>A: GET /v1/queries/id/results offset=0
  A-->>U: Typed columns and first 50 rows
```

A Promise-based polling loop waits for each status request before sending another request. React effects abort obsolete requests on selection changes and unmount. Each result/plan is associated with a query ID. Page selection clears the old grid while the new page loads. New submissions clear previous output, so an invalid SQL submission cannot leave old data looking like its own answer. The separate coordinator health check also waits for each response before waiting five seconds and requesting health again.

## 5. Security, correctness and failure handling

Authentication happens at the API. The form verifies the token with `/v1/me`, and the `Api` instance holds it only in browser memory. Sign-out unmounts the workspace and releases its state; refreshing the page requires connecting again. We do not store tokens in cookies, localStorage, sessionStorage or query parameters. Client-side memory can still be read by a successful script injection or browser extension, so a public release will require HTTPS and review of its authentication/storage and deployment boundaries. The Java backend remains the security authority for every route. Query history and results are owner-scoped; knowing another job ID cannot grant access.

The model endpoint only produces a validated proposal. The frontend displays the proposal status, model, attempts, timing and SQL text. Choosing the proposal puts the SQL in the editable field. Only a separate explicit Run action submits it to the coordinator. This preserves a decision point for the user even if the model proposes a syntactically valid query that misinterprets intent.

Java `Long` and `BigDecimal` use JSON strings at the boundary. JavaScript's `Number` cannot exactly represent all 64-bit integers or arbitrary decimals. The result grid displays those original strings and uses a distinct `NULL` representation. `false` stays a Boolean value and is rendered as `false`. React escapes text in the normal JSX rendering path. This avoids turning query output into interpreted HTML.

Cancellation is a real `POST /v1/queries/{id}/cancel` operation, followed by polling. Closing the browser or losing a fetch connection does not imply cancellation of a durable backend job. Reconnect and use history to inspect or cancel it. If the server has finished at the same time, the authoritative final state wins. The job generation and result control remain on the server.

### Comparison semantics

The comparison action snapshots the SQL and chosen timeout at the start. It submits a baseline job and waits for success, then submits an optimized job and waits for success. Both are normal persistent jobs with separate IDs. It obtains each execution's final metrics and result metadata. The SHA-256 digest is computed by the backend over every ordered JSON result row, so we can compare complete output digests without downloading every row. Row count is also compared. Queries whose output order is unspecified can produce different digests even when their unordered results are equivalent. Source changes between executions can also affect results. Use explicit ORDER BY and reproducibly seeded data for meaningful comparisons. The visualization labels a single observation and the previous unit records repeated benchmarks.

## 6. Actual live verification

The test harness starts its own packaged Java API on a free loopback port against the actual seeded sources, builds the production React bundle, serves the output through Vite preview on another free loopback port, and runs Playwright against installed Chrome. The tests use the actual HTTP endpoints and local Ollama when enabled. No database or model responses are mocked. The harness shuts down only its own API and preview processes afterward. Credentials remain in the verifier process and browser memory. Browser screenshots and test reports go under ignored `benchmarks/runs/workbench/`.

The initial complete run passed four browser scenarios. It verified invalid token rejection, discovered catalog, schema expansion, editable preview, three-source Olist summary, plans, metrics, equality of two execution modes, persisted owner isolation, reload sign-in, exact evidence pagination, invalid SQL handling, history restoration, actual cancellation, mobile-width layout, and a local AI proposal that executed only after review. The first test attempt failed because a partial accessible-name selector matched the same table name inside older history SQL. Changing the selector to an exact relation name solved the ambiguity. The browser's real history was the reason the issue appeared. A visual check exposed an editor focus scroll issue, so example loading now resets cursor position and scroll to the start, including synchronized line numbers.

### Measured results

| Initial live observation | Result |
|---|---:|
| Browser Run to visible Olist summary | 4,113 ms |
| Olist result rows | 2 |
| Joined evidence represented | 4,162 |
| Exact summary rating 1 | 3,577 rows, 635234.56 total |
| Exact summary rating 2 | 585 rows, 88484.04 total |
| Baseline engine total in visual comparison | 2,584 ms |
| Optimized engine total in visual comparison | 2,206 ms |
| Baseline / optimized source rows | 302,551 / 124,987 |
| Baseline / optimized source cells | 1,106,318 / 263,044 |
| Result digest equality | Passed |
| Paginated evidence | 4,162 rows, 50 per page |
| Local Qwen3 4B proposal visible | 72,449 ms |
| AI-generated count results | 11,424; 3,151; 8,179; 19,142; 57,328 |
| Narrow viewport | 390 CSS pixels, no horizontal document overflow |

The browser measurement includes HTTP admission, engine execution, polling delay, retrieval and React rendering. The engine measurements come from persisted server metrics. These timings capture a single local observation, not a repeatable throughput estimate. Full paired server benchmarks remain available in the earlier lessons. The slow local model is a genuine latency trade-off for CPU-based zero-cost inference. Direct SQL remains immediately accessible.

The full AI-enabled rerun passed five browser scenarios in 31.8 seconds, including the independent operations oracle (east 31 / 18079.89, north 35 / 19025.19, south 35 / 19336.18, west 38 / 20303.40). Visible Olist summary latency was 4,080 ms and the later local AI proposal latency was 4,674 ms, showing substantial variance between successive inference runs. A subsequent non-AI regression verified the generic quoted-identifier preview returned 25 rows, repeated the four non-AI scenarios successfully in 28.9 seconds, and measured 3,593 ms from Run to visible summary. The optional AI case was explicitly skipped on that regression, and its successful prior report was preserved locally. The final production build emitted approximately 253.57 kB of JavaScript (79.44 kB gzip) and 19.38 kB CSS (5.28 kB gzip). Vite's reported gzip sizes are build estimates rather than measured network transfer. The workbench is a lightweight interaction layer, and its database workload stays the same as the earlier engine.

### Reproduce locally

From the project root with Java 21, Docker, Node.js 22 and Python available and databases already seeded using the earlier verification workflow:

```powershell
npm --prefix frontend ci
.\infra\verify-workbench.ps1
# Optional real local-model test with Ollama and qwen3:4b already running:
.\infra\verify-workbench.ps1 -WithAI
```

If Chrome is absent, install Playwright's test Chromium with `cd frontend` followed by `npx playwright install chromium`. The optional real AI test will be skipped unless `-WithAI` is given. See [local setup instructions](../../infra/README.md) for manually serving the workbench, connecting with your local token and accessing the Java API.

## 7. Interview questions and answers

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-12-questions).

## 8. Next milestone

Deploy the workbench and Spring Boot backend on free infrastructure, provision reproducible read-only public-demo data in the configured databases, configure secure same-origin routing, and verify the deployed query lifecycle and model availability. Continue to evaluate the real free-tier constraints and keep a direct SQL workflow working independently of model availability.
