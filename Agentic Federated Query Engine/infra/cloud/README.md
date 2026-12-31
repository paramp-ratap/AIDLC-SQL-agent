# Free deployment runbook (Unit 13)

Status on 21 December 2026: [live HTTPS deployment](https://federate-query-engine.onrender.com) verified on Render Free with all three cloud sources, metadata and Groq. The temporary Atlas writer was removed. The public dataset consists entirely of original synthetic operations rows. The private GitHub repo remains private. The service uses free plans.

## 1. Requirements and secrets

Keep the existing ignored project root `.env.local` containing the Neon owner URL. Create the ignored `infra/cloud/.env` from `.env.example` for one-time seed-owner settings. Use distinct credentials with limited scope. The generated `infra/cloud/.env.runtime` contains deployment credentials and both API tokens, and must remain private and ignored. It contains no seed-owner credentials. Never copy secrets into chat, screenshots or tracked files.

Install the pinned Python provisioning clients from the project root into an ignored directory:

```powershell
python -m pip install --target benchmarks/runs/cloud/python-libs -r infra/cloud/requirements.txt
$env:PYTHONPATH = (Join-Path (Get-Location) 'benchmarks/runs/cloud/python-libs')
```

The user's existing Neon project and dedicated source/metadata resources have already passed verification. `python infra/cloud/seed.py --source neon` is reusable if seed verification is needed; it must be pointed at the same approved project and preserve the runtime secret file.

## 2. TiDB Starter

1. Sign in to [TiDB Cloud](https://tidbcloud.com/). Create one MySQL-compatible **Starter** instance with the monthly spending limit at $0, ideally in AWS US East (Virginia) near Neon if the free option is available. Confirm that the creation screen shows the free plan and no card is required.
2. Open the instance's Connect dialog, using the public TLS connection. Copy the host, port, full admin username (including its generated prefix), and admin password into the local ignored `infra/cloud/.env` under `FQE_TIDB_ADMIN_HOST`, `FQE_TIDB_ADMIN_PORT`, `FQE_TIDB_ADMIN_USER` and `FQE_TIDB_ADMIN_PASSWORD`.
3. Run `python infra/cloud/seed.py --source tidb`. It creates `operations.service_events`, populates 800 original records and creates a prefixed `fqe_reader` user with SELECT on the service events table and TLS required. It verifies read-only grants, writes its app reader settings into `.env.runtime` and prints only verification results.
4. Do not switch to Essential or Dedicated. [TiDB Starter free limits](https://docs.pingcap.com/tidbcloud/manage-serverless-spend-limit/), [TLS](https://docs.pingcap.com/tidbcloud/secure-connections-to-serverless-clusters/).

## 3. MongoDB Atlas Free

1. Sign into [MongoDB Atlas](https://cloud.mongodb.com/) and open the existing `federated-query-demo` cluster. Confirm its tier is M0/Free. If the project has no cluster, create only one Free cluster; disable optional sample data and paid backup features.
2. In Security > Database & Network Access, create a database user for seeding restricted to the `operations` database with `readWrite` privileges. Create a different user `fqe_public_reader` with only the built-in `read` role scoped to the `operations` database. Do not choose `readWriteAnyDatabase` for the app reader. The built-in read role provides metadata discovery using `listCollections`, which the engine needs.
3. Add the current seed workstation public IP temporarily and, after the Render service is created, its observed regional outbound CIDR ranges to Network Access. Do not use a universal IP allowlist. Atlas Free requires public TLS connections. See [database users](https://www.mongodb.com/docs/atlas/security-add-mongodb-users/) and [Render outbound IPs](https://render.com/docs/outbound-ip-addresses).
4. From Drivers > Java or Python, obtain the two separate `mongodb+srv://` URIs. Replace placeholders with each user's URL-encoded password. Set the owner connection as `FQE_ATLAS_ADMIN_URI` and read-only connection as `FQE_MONGO_URI` in ignored `infra/cloud/.env`. Use the full URI including the correct authentication source and TLS configuration from Atlas.
5. Run `python infra/cloud/seed.py --source atlas`. It creates the validator-backed `operations.asset_signals` collection, seeds 600 rows, checks schema and verifies the runtime user's `read` role. Remove the temporary local IP after seeding; allow the observed Render CIDR ranges for deployment. Do not remove unrelated existing entries.

## 4. Render Free deployment

1. Sign into [Render dashboard](https://dashboard.render.com/). Confirm the workspace has no payment method or paid subscriptions. Link GitHub account `jainam2808` and grant the GitHub integration access specifically to `agentic-federated-query-engine`.
2. Select New > Web Service, choose the repo and `main` branch, and use the tracked `render.yaml` as the configuration reference. It specifies a single Docker web service on the Free plan in Virginia, manual deployment and health path `/v1/healthz`. The screen must confirm the Free plan before applying.
3. Populate only the runtime environment fields from ignored `infra/cloud/.env.runtime`. Use the two distinct 64-character hexadecimal API tokens already generated. Do not upload `.env.local`, seed-owner passwords, raw Olist data, or the owner Mongo URI. Render env variables are available during build and runtime; Dockerfile does not use secrets in build commands.
4. Once the service exists, open the Render service's Connect > Outbound tab, record all CIDR ranges in the Atlas network allowlist and any relevant source network restrictions. If the initial build fails because Atlas has not yet allowlisted the service, fix that access and redeploy. Verify the free service health and logs.
5. Share the resulting `https://…onrender.com` URL plus only the dedicated reviewer bearer token through a private channel for a recruiter demonstration. The site login form remains reachable without authentication, data and job API routes are protected, and the reviewer history is shared among anyone given that token. Keep the primary token private. Do not put tokens in a public README or URL.
6. If a future deploy overlaps two coordinators, the metadata lease can refuse the new one. Use a single-instance controlled restart (suspend the old instance and resume/deploy the updated image as appropriate) and verify completion. Never bypass the metadata advisory lock to force a deployment. Free idle sleep is expected. Do not create ping-based keep-alive automations.

## 5. Optional real hosted AI

Get a key from [Groq](https://console.groq.com/keys) on the **Free** plan. Keep the key server-side and add `FQE_GROQ_API_KEY` to the Render environment. Set `FQE_MODEL_PROVIDER=groq` and `FQE_GROQ_MODEL=openai/gpt-oss-20b`. The default release setting is disabled, so direct SQL is ready even without a key. Keep the provider free quota and do not activate upgrades. Use the assistant in the browser with a fully specified operations question, inspect validated SQL, select Use SQL in editor and then Run. If provider requests are throttled, use direct SQL. The hosted AI is complete only after an actual provider response and expected query result are verified.

## 6. Verify release locally and hosted

With the original Docker database fixtures seeded and the current repo frontend packages installed, build the image and verify the release under a 512 MiB cap:

```powershell
docker build -t fqe-cloud:unit13 .
python infra/cloud/verify_release.py
# Real Neon source + metadata with remaining local synthetic sources:
python infra/cloud/verify_release.py --neon
# Real Neon + TiDB with local MongoDB:
python infra/cloud/verify_release.py --cloud-jdbc
# Optional live free hosted model (with FQE_GROQ_API_KEY in process environment):
python infra/cloud/verify_release.py --groq
# Only after the HTTPS endpoint is deployed:
python infra/cloud/verify_release.py --url https://federate-query-engine.onrender.com --groq
```

The hosted test loads the ignored runtime credentials, waits for health, checks public HTML and assets, verifies exact 139-row evidence and four grouped rows, checks digest equality, owner isolation, capacity and idempotent replay, then visits the real workbench with the reviewer token. Do not substitute a sandbox or a local URL for the hosted test. Local and hosted JSON results and screenshots are written to ignored `benchmarks/runs/cloud/`; use the links and measurements in the [Unit 13 lesson](../../docs/units/13-free-cloud-deployment.md).

## 7. Production reliability evaluation (Unit 14)

With the actual free HTTPS service running, use the bounded workload below. It requires enough remaining query quota for at most 13 primary and three reviewer admissions, checks four baseline/optimized pairs, launches six concurrent clients, races three duplicate requests and verifies a short deadline. The report is saved in ignored `benchmarks/runs/cloud/hosted-reliability.json`.

```powershell
python infra/cloud/verify_reliability.py --url https://federate-query-engine.onrender.com
```

After at least 16 minutes without application traffic, use the read-only idle wake observation to measure readiness and verify a prior completed result. It saves `hosted-idle-wake.json` and admits no new jobs.

```powershell
python infra/cloud/verify_reliability.py --url https://federate-query-engine.onrender.com --observe-wake
```

Run local fault injection only with the seeded local Docker fixtures and the packaged backend JAR. The harness creates an isolated temporary metadata database, controls only its own Mongo network proxy, and stops its own Java test process before cleanup.

```powershell
python infra/cloud/verify_recovery.py
```

Read the [Unit 14 lesson](../../docs/units/14-production-reliability-and-performance.md) for setup, actual measurements, trade-offs and interview questions.

## 8. GitHub Actions CI/CD (Unit 15)

The [workflow](../../.github/workflows/ci.yml) runs Java unit and portable JDBC integration tests with fresh synthetic databases, builds the production image, verifies the HTTP and Chromium workbench paths, exercises source failure and abrupt process recovery, and uploads selected reports. Production cloud credentials and downloaded Olist data are unnecessary for verification.

Use the repository's [Actions page](https://github.com/jainam2808/agentic-federated-query-engine/actions) to inspect run results. A successful manually dispatched `main` run with `deploy=true` can trigger the existing Render service through its encrypted `RENDER_DEPLOY_HOOK_URL` secret. The deployment verifies the publicly reported commit SHA before reporting success.

```powershell
gh workflow run ci.yml --ref main -f deploy=true
```

Read the [Unit 15 lesson](../../docs/units/15-github-actions-ci-cd.md) for the workflow structure, exact-commit verification, test scope, free quota controls and interview explanations.
