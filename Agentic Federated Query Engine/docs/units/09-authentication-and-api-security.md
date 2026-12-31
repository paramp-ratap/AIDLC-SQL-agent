# Unit 09 — Authentication and API security

## 1. The problem from first principles

Our engine already accepts SQL, runs expensive operations on three independent databases, and persists results. An HTTP API must answer two separate questions before it exposes those abilities. Authentication establishes which caller is presenting a valid identity. Authorization decides whether that caller may perform the requested operation on a particular resource. A query UUID is an identifier and can be exposed in a URL. Knowing an identifier does not give the caller permission to read the query or cancel it.

We implement two pre-provisioned API users, `jainam` and `reviewer`, with independent cryptographically generated opaque bearer tokens. Both can use the registered demonstration sources. Every new job has a persistent owner, and only that owner can read its status, plan, result, recent-job history or cancel it. The protected catalog and AI plan endpoints also require valid authentication. The public `GET /v1/healthz` endpoint returns a minimal liveness response; detailed capacity is protected.

## 2. Tokens, passwords, sessions and TLS

A bearer token is a secret presented on every request using the HTTP `Authorization` header. Possession of the token establishes the identity in this implementation. Opaque means the random string does not contain a readable payload, claims or identity. We use 32 cryptographically random bytes encoded as 64 hexadecimal characters, giving 256 bits of randomness. No third-party service or paid authentication provider is required for this local API.

Other authentication designs are common. HTTP Basic sends a username/password each request; a password must be verified with a slow salted password hashing design. Cookie-based login stores an authenticated session on the server or in a protected cookie. OAuth2/OIDC can delegate login and token issuance to an identity provider. A JWT is a structured signed token including claims; signature verification and lifecycle rules are necessary. Our opaque token design is appropriate for controlled API clients and allows the next workbench to authenticate with a supplied token. Self-service registration, password login, expiring sessions and public OAuth/OIDC are future features.

SHA-256 produces a fixed length 256-bit digest. The `ApiTokens` component stores digests of the configured high-entropy tokens and compares them using `MessageDigest.isEqual`; it never logs the tokens. SHA-256 alone would be unsuitable for human-chosen passwords because fast offline guessing is possible. Our tokens are random high-entropy secrets. The original configured credentials are still held in an ignored local `.env` file and the application environment. Treat the file as private, use secrets injection for hosting, and rotate credentials by updating configuration and restarting the server. HTTPS protects bearer secrets and query data in transit. The current local listener is bound to loopback and public HTTPS is part of deployment.

## 3. How Spring security works here

```mermaid
flowchart TD
  C[HTTP client with bearer token] --> F[Spring Security filter chain]
  F --> A{Valid token?}
  A -->|No| U[HTTP 401 and Bearer challenge]
  A -->|Yes| B[Check body size and create authenticated Principal]
  B --> R[REST controller]
  R --> J{Owner-scoped job operation}
  J -->|Other owner or unknown| H[HTTP 404]
  J -->|Own job| S[Existing durable query service]
  S --> D[(PostgreSQL metadata)]
  S --> E[Existing federated execution engine]
```

Spring Security creates a filter chain before the Spring MVC controller. `ApiSecurity` configures a stateless `SecurityFilterChain`. The `BearerFilter` extends `OncePerRequestFilter` and checks the token, derives a stable identity, builds an authenticated `UsernamePasswordAuthenticationToken` with the `ROLE_USER` authority, and installs it in a request-scoped security context. The context is cleared in a `finally` block. `Principal.getName()` supplies the owner to the controller. A client cannot pick an owner via the JSON body. The controller only calls owner-scoped repository methods for HTTP requests; worker-only methods still operate on internal globally unique job UUIDs.

Stateless means the server does not create a login session or issue authentication cookies. Form login, HTTP Basic and the session request cache are disabled. CSRF is primarily a browser risk when credentials are attached automatically (such as cookies). Our API requires an explicitly supplied authorization header and uses no authentication cookie, so CSRF protection is disabled for this contract. A cookie-backed login introduced later would require revisiting that choice. Spring Security supplies response security headers. The public API remains local until proper HTTPS and public client policies are established. See [Spring Security servlet architecture](https://docs.spring.io/spring-security/reference/servlet/architecture.html), [authentication architecture](https://docs.spring.io/spring-security/reference/servlet/authentication/architecture.html), [CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html), and [response headers](https://docs.spring.io/spring-security/reference/features/exploits/headers.html).

## 4. Authorization and persistent migration

Unit 07 created the `query_jobs`, `query_results`, and `query_result_rows` tables. The new schema adds an immutable `owner_id` to `query_jobs`. Older records are backfilled under the primary local identity `jainam`, preserving the existing history. After adding the column, the migration removes the default so all new inserts explicitly supply the authenticated owner. This is applied idempotently on startup. The old unique idempotency-key constraint is replaced by a unique composite index on `(owner_id, idempotency_key)`. A second new index supports owner-scoped recent-job retrieval.

An idempotency key identifies one retryable request **within a caller's identity**. With a global unique key, another user could collide with or discover the original user's submission. With the owner in the unique key and lookup predicate, the two users can reuse the same key independently. Within each user's scope, the existing SQL/mode/timeout comparison and HTTP 200 replay/409 conflict behavior continue.

Ownership is enforced both in the SQL lookup for status and plan and in cancellation's conditional `UPDATE ... WHERE id=? AND owner_id=?`. Results are read only after an ownership/state check on the immutable job. An unknown UUID and another owner's UUID both return 404, thereby avoiding an explicit existence response. A request without valid authentication returns 401 before job or agent processing. There is no admin bypass in this two-user model. The users share the demonstration source catalog and read-only source credentials; this is result/job isolation and does not establish separate tenant data or row-level source permissions.

## 5. API abuse controls and contract

| Request | Expected behavior |
|---|---|
| `GET /v1/healthz` without token | 200 minimal liveness |
| Any protected request with no/invalid bearer token | 401, `WWW-Authenticate: Bearer` |
| `GET /v1/me` with token | 200, stable account name |
| Valid token reading or cancelling another owner's job | 404 |
| Oversized JSON submission to query or agent endpoint | 413 for over 64 KiB |
| Unbounded/chunked submission without Content-Length | 411 |
| Valid own job | Existing submission, polling, result and cancellation semantics |

The body-size gate checks the HTTP content length before MVC decodes the JSON. We require a known length for SQL or agent JSON submissions and cap it at 64 KiB. The existing SQL length and natural-language question length continue to provide tighter application checks. Tomcat's maximum request header size is 16 KiB. Protected responses include no-store and MIME-sniffing protection. Resource controls from prior units still limit execution to two running queries and four queued, limit source operations, enforce deadlines, and bound result bytes, row counts, pagination and model concurrency. Public per-IP/per-user rate limiting, quota fairness, credential rotation without restart, audit retention and production identity management remain deployment extensions. The local experiment does not claim protection against all API and infrastructure threats.

## 6. Try it yourself

Use [the local instructions](../../infra/README.md). API tokens are generated by `infra/setup-api-tokens.ps1` with the OS cryptographic RNG; the script preserves already generated tokens. Start the packaged API with them in its process environment. In a second PowerShell process, load just the primary token from the ignored `.env` without printing the secret, then use:

```powershell
Get-Content -LiteralPath infra/.env | ForEach-Object {
    if ($_ -match '^FQE_API_TOKEN=(.+)$') { $env:FQE_API_TOKEN = $Matches[1] }
}
$headers = @{Authorization = "Bearer $env:FQE_API_TOKEN"}
Invoke-RestMethod http://127.0.0.1:18080/v1/me -Headers $headers
Invoke-RestMethod http://127.0.0.1:18080/v1/catalog -Headers $headers
```

The first response identifies the local account. The second shows registered schema metadata. The same header is required for SQL, agent and job routes. Switching to the reviewer token creates a different identity, with independent query history. Run `infra/verify-api.ps1` to reproduce the authenticated security and execution checks.

## 7. Verification and actual benchmarks

The Maven database-integration run passed 54 unit tests (including two new credential validation cases) and 13 database integration tests, with zero failures. A live HTTP harness then used two distinct provisioned identities, real PostgreSQL metadata and the actual source databases. It tested public liveness, unauthorized access to catalog/health/query/agent routes, invalid tokens, primary/reviewer identity, two scopes sharing an idempotency key, cross-owner status/plan/results/cancel in both directions, cross-owner recent history isolation, same-owner replay and complete fixture results. It additionally tested 64 KiB body limits, rejection of chunked upload without Content-Length, response cache/content-type protection, absence of session cookies, and active cancellation permission. After an abrupt owned-process restart it confirmed durable owner isolation and result survival.

### HTTP latency comparison (20 December 2026)

Twenty warmups and 100 sequential HTTP requests per route, same local client and JVM heap cap. The unauthenticated catalog baseline used the prior packaged application before the security changes. The post-change test used the authenticated packaged application. Each duration includes loopback HTTP and response decoding.

| Request | Median (ms) | p95 (ms) |
|---|---:|---:|
| Catalog before security | 15.266 | 25.846 |
| Authenticated catalog | 14.113 | 25.588 |
| Catalog without credentials (401) | 13.008 | 20.743 |
| Owner job status (200) | 7.789 | 30.481 |
| Other-owner status rejection (404) | 15.835 | 31.101 |

The secured catalog remained in the same latency range as the prior implementation. The measured difference of -1.153 ms at the median is smaller than the observed run-to-run timing variation. The experiment therefore does not establish that authentication improves performance or provide an isolated computation cost. It does show that the secured local endpoint remains responsive on this workload.

### Authenticated historical Olist regression

| Metric (ms) | Baseline query mode median | Optimized query mode median |
|---|---:|---:|
| Submit | 46.047 | 34.187 |
| Submit to observed terminal success | 2216.768 | 2010.683 |
| Engine execution | 2023 | 1751 |
| Read all 17 result pages | 311.599 | 366.423 |

Three measured alternating pairs following one warmup pair. Baseline completion samples were 2437.592, 2216.768 and 2207.366 ms. Optimized completion samples were 2452.718, 1946.684 and 2010.683 ms. Both paths required bearer authentication and returned 4,162 exact ordered evidence rows (3,985 distinct orders), with the same 255,768-byte result payload and SHA-256 used in Unit 07. Median completion was 9.3% lower in optimized mode. The actual workflow also passed admission overload, queued and active cancellation, queued timeout, crash recovery of 2 running + 1 queued job and persisted result recovery. Active query cancellation was observed in 34.626 ms. This compares query execution modes under authentication, separately from the before/after catalog comparison.


A direct metadata check after migration found 118 jobs belonging to the primary account, one reviewer job, and zero null owners. The owner idempotency and recent-request indexes were present, and the original global idempotency uniqueness constraint was gone. A separate authenticated 4B model smoke request returned a READY SQL proposal for five historical order identifiers and the execution returned five rows. The single model plan took 68170.268 ms and query execution plus retrieval took 3595.800 ms, illustrating local model latency variation; this is a smoke observation rather than a stable inference benchmark. The AI model evaluation remains in Unit 08.

We also observed that Spring Boot initialized an unused generated default password by default, despite Basic and form login being disabled. We explicitly excluded the optional user-details auto-configuration because our application authenticates only provisioned opaque bearer credentials. The verification checks that the startup log no longer contains a generated password message.

### Complete documented reproduction run

After the startup configuration adjustment we executed `infra/verify-api.ps1` end-to-end. It reloaded the pinned datasets, again passed 54 unit and 13 database integration tests, verified no generated default password in the startup log, passed all HTTP security checks, and completed the full historical benchmark. The repeated 100-request medians/p95 were: authenticated catalog 8.602/27.253 ms; anonymous rejection 4.819/25.596 ms; owner status 10.950/32.111 ms; other-owner status rejection 15.587/32.440 ms. The variation relative to the previous run reinforces that individual latency differences must be interpreted cautiously.

Authenticated historical completion medians were 3604.639 ms baseline and 3134.075 ms optimized (13.1% lower). Measured pairs: baseline 3710.290, 3435.546, 3604.639; optimized 4313.169, 3134.075, 2894.325 ms. Every 4,162-row result matched the same oracle and checksum as before. The overload check observed cancellation at 90.895 ms, and the abrupt restart restored prior completed results and marked two running and one waiting job INTERRUPTED. The exact documented workflow exited successfully.
## 8. Challenges and tradeoffs

- A pre-existing single-user metadata database already held durable queries. We backfilled owner identity without deleting rows; fresh jobs require an explicit owner. An idempotent schema migration permits repeated startup.
- Every job entry point had to be scoped consistently, including cancellation and idempotency. A check at only the main status endpoint would leave other paths exposed. Testing all four UUID routes with both identities matters.
- Test clients previously made anonymous requests. Their HTTP helpers and model benchmark now attach credentials from the process environment, preserving normal entry points. Manual reproduction instructions use the same headers.
- Security benchmarking needs a like-for-like HTTP endpoint. The baseline is an actual catalog call on the preceding application. The secured test repeats it and measures rejection separately. The database-backed status endpoints measure their own work, and performance noise is explicitly reported.

## 9. Interview practice

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-09-questions).
