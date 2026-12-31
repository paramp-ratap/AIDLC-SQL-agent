# Local database fixture

The first federation exercise uses two independent databases and a small, hand-checkable synthetic dataset. PostgreSQL owns order records, and MySQL owns payment records. The container images are pinned to the versions verified during Inception.

## Start the databases

Run these commands from the project root. On a fresh checkout, copy `infra/.env.example` to `infra/.env` and replace the seven database password placeholders with distinct local passwords, then run `.\infra\setup-api-tokens.ps1` to generate the two API bearer tokens. The real `.env` is ignored by Git. This machine already has generated local passwords.

```powershell
docker compose --env-file infra/.env -f infra/compose.yaml up -d --wait
docker compose --env-file infra/.env -f infra/compose.yaml ps
```

| Source | Local address | Database/schema | Reader user |
|---|---|---|---|
| PostgreSQL | 127.0.0.1:15432 | fqe_demo / commerce | fqe_reader |
| MySQL | 127.0.0.1:13306 | billing | fqe_reader |
| MongoDB (optional `mongo` profile) | 127.0.0.1:17017 | feedback | fqe_reader |

The source reader accounts can read from their registered tables or collection. Initialization accounts are separate and are used only for database setup. All source ports bind to the Windows loopback interface; they are intended for local development.

The initialization files run when the respective Docker volume is first created. The PostgreSQL fixture contains five orders; the MySQL fixture contains six payment rows. The late-delivery and positive-payment investigation should return three evidence rows. The contents match the hand-checkable Java demo and are unrelated to any real customer or hosted database.

With both services healthy, run the Java unit and integration tests followed by the actual cross-database demonstration:

```powershell
.\infra\verify-federation.ps1
```

The script loads only the two local reader passwords into its process, verifies the Maven build and runs the fixed and SQL demos in separate Java processes. It restores prior process environment settings afterward. The expected result is A101 (payment 1, 500.00), A101 (payment 2, 250.00) and C103 (payment 2, 1500.00). The SQL demo defaults to optimized scans.

## Run the optimization benchmark

```powershell
.\infra\verify-federation.ps1 -Benchmark
```

The optional benchmark creates and seeds separate `commerce.benchmark_orders` and `billing.benchmark_payments` tables (800 synthetic rows each), then runs the paired baseline/optimized evaluation. Re-running the seed leaves existing rows in place. The Java harness checks exact result equality and expected source counts before recording elapsed durations. See [the optimization lesson](../docs/units/03-query-optimization.md) for the actual measurements and method.

## Run the concurrency benchmark

```powershell
.\infra\verify-federation.ps1 -ConcurrencyBenchmark
```

This uses the same benchmark tables and compares sequential versus bounded concurrent scans while keeping predicate/projection optimization enabled in both modes. It measures repeated real JDBC queries, repeats them with a controlled 100 ms connector delay, and submits a deliberately saturated six-job mixed workload. See [the concurrency lesson](../docs/units/04-concurrent-execution-and-resources.md) for the methodology, measured results, source cancellation checks and limits. Both `-Benchmark` and `-ConcurrencyBenchmark` can be passed together to run both suites after one seed operation.

## Run the historical Olist evaluation

Place the pinned Olist version 2 ZIP at `datasets/raw/olist-v2.zip`. With Python and Docker on PATH and the local databases running, use:

```powershell
python .\infra\olist\load_olist.py --prepare-only
.\infra\verify-federation.ps1 -OlistBenchmark
```

The optional preparation command validates the archive and constructs local ignored load files and the independent CSV oracle. The Olist script option performs the same validation, upserts 99,441 orders and 103,886 payments into separate `commerce.olist_orders` and `billing.olist_payments` tables, refreshes index statistics and runs the paired benchmark under a 192 MiB JVM heap. It verifies the full 6,786-row evidence result and global top ten using the oracle. See [the historical execution lesson](../docs/units/05-olist-large-scale-execution.md) for the schema, index plans, execution strategy, benchmarks and tradeoffs. All raw and generated dataset files stay outside Git.

## Run the three-source Olist evaluation

The MongoDB service uses the optional `mongo` Compose profile, its own volume, authenticated admin and collection-scoped reader credentials, and an indexed, validated `feedback.olist_reviews` collection. Start all three sources and run the evaluator:

```powershell
docker compose --env-file infra/.env -f infra/compose.yaml --profile mongo up -d --wait
.\infra\verify-federation.ps1 -ThreeSourceBenchmark
```

The script reloads all three pinned historical inputs idempotently, enables the MongoDB integration tests using the local reader environment and runs the full three-source benchmark in a separate Java JVM. It verifies 4,162 evidence rows and 3,985 distinct matching order IDs, the physical join-stage counts and global top ten using the independent CSV oracle. To run the previous two-source historical benchmark as well after one seed operation, pass `-OlistBenchmark -ThreeSourceBenchmark`.

See [the MongoDB and three-source lesson](../docs/units/06-mongodb-three-source-federation.md) for the actual implementation, execution plans, join-order reasoning and measurements. To stop all local database containers while retaining their data volumes, include the `mongo` profile with the existing `down` command.

To stop the containers while retaining the seeded volumes:

```powershell
docker compose --env-file infra/.env -f infra/compose.yaml down
```

The fixture is separate from Neon, TiDB and the downloaded Olist archive. Use documented migration or seed changes for later fixtures rather than deleting existing volumes implicitly.

## Run the persistent API evaluation

Start all three sources, provision the separate PostgreSQL metadata database, load the pinned Olist archive and build/test the executable API using:

```powershell
docker compose --env-file infra/.env -f infra/compose.yaml --profile mongo up -d --wait
.\infra\verify-api.ps1
```

The script generates local API credentials if missing, invokes `setup-metadata.ps1`, loads the three original historical datasets and expanded catalog data, runs Maven unit/integration tests, then launches its own API process on an ephemeral loopback port. It checks runtime discovery and both expanded workloads, including a newly created temporary relation and custom source alias, then checks two-user authentication, owner isolation, payload bounds and security headers, HTTP lifecycle, idempotency, queue capacity, cancellation, deadlines, full historical row equality, pagination and abrupt process recovery. It records timing samples and keeps process logs inside ignored `benchmarks/runs/api`. Existing durable metadata survives re-runs. The benchmark uses a single coordinator and interrupts only its own process.

For manual serving after verification, run from the project root in PowerShell:

```powershell
Get-Content -LiteralPath infra/.env | ForEach-Object {
    if ($_ -match '^(FQE_(?:POSTGRES|MYSQL|MONGO)_READER_PASSWORD|FQE_METADATA_PASSWORD|FQE_API_TOKEN|FQE_REVIEWER_TOKEN)=(.+)$') {
        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
    }
}
java -Xmx192m -jar backend/target/federated-query-engine-0.1.0-SNAPSHOT.jar
```

With the server running, open a second PowerShell window in the project root, load the API token into that process without printing it, and try:

```powershell
Get-Content -LiteralPath infra/.env | ForEach-Object {
    if ($_ -match '^FQE_API_TOKEN=(.+)$') { $env:FQE_API_TOKEN = $Matches[1] }
}
$body = @{sql='SELECT order_id FROM pg.commerce.orders'; mode='OPTIMIZED'; timeoutSeconds=15} | ConvertTo-Json
$headers = @{Authorization = "Bearer $env:FQE_API_TOKEN"}
$job = Invoke-RestMethod -Method Post -Uri http://127.0.0.1:18080/v1/queries -Headers $headers -ContentType application/json -Body $body
Invoke-RestMethod "http://127.0.0.1:18080/v1/queries/$($job.queryId)" -Headers $headers
# Once the status is SUCCEEDED:
Invoke-RestMethod "http://127.0.0.1:18080/v1/queries/$($job.queryId)/results" -Headers $headers
```

Stop the manual server before running the verification script. The local metadata writer owns `fqe_metadata` and the source reader accounts retain their separate read-only access. API credentials remain in the ignored environment file. The current HTTP server listens on 127.0.0.1 for local development only. See [Unit 07](../docs/units/07-spring-boot-api-and-persistent-jobs.md) for architecture, the actual benchmark, lessons and interview questions.

## Run the local AI planning evaluation

Prepare the three source databases and metadata using the persistent API instructions above, and make sure the executable JAR includes Unit 08. Download and start the official Ollama runtime and the two free model variants (several GB of downloads and local disk use):

```powershell
.\infra\start-agent-models.ps1
.\infra\benchmark-agent.ps1
```

The runtime listens on `127.0.0.1:11434` and stores weights in the `fqe-ollama-models` Docker volume. The setup pins the verified image digest. Model tags can change; use `docker exec fqe-ollama ollama list` to record actual identifiers. The benchmark starts and stops its own API process per model, uses the existing historical dataset and PostgreSQL metadata, and records all case outcomes in ignored `benchmarks/runs/agent/latest.json`. Stop any manual API server first. To compare one model only, pass `-Models qwen3:4b`. For the separate evaluation cases use `.\infra\benchmark-agent.ps1 -Models qwen3:4b -Holdout`, which writes `holdout.json`. Use `docker stop fqe-ollama` when finished to release compute resources while retaining models.

For manual testing with the API started as above, optionally set `$env:FQE_AGENT_MODEL='qwen3:4b'` before launch. The model is configured on the server. Use a request like:

```powershell
$question = @{question='Show the first 10 historical reviews with rating 1, returning record_id, rating, order_id, sorted by record_id ascending.'} | ConvertTo-Json
$headers = @{Authorization = "Bearer $env:FQE_API_TOKEN"}
$proposal = Invoke-RestMethod -Method Post -Uri http://127.0.0.1:18080/v1/agent/plan -Headers $headers -ContentType application/json -Body $question -TimeoutSec 135
$proposal
# After reviewing a READY proposal, use the existing SQL submission contract:
$body = @{sql=$proposal.sql;mode='OPTIMIZED';timeoutSeconds=60} | ConvertTo-Json
$headers = @{Authorization = "Bearer $env:FQE_API_TOKEN"}
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:18080/v1/queries -Headers $headers -ContentType application/json -Body $body
```

See [Unit 08](../docs/units/08-agentic-ai-query-planning.md) for the agent workflow, underlying Java/AI concepts, verification method and interview explanations.

## Configure and verify the dynamic source catalog

The API default configuration lives in `backend/src/main/resources/catalog.json`. It defines the six logical source aliases for PostgreSQL, MySQL and MongoDB backed by the existing three local server instances. JDBC metadata discovers supported readable columns in configured schemas. MongoDB metadata discovers supported fields from enforced validators for explicitly named collections. The runtime never accepts a connection URL from an HTTP request. The configured reader accounts and allowed schemas/collections define the source access boundary.

The full `verify-api.ps1` workflow now reloads the actual 112,650 Olist order items and the unrelated synthetic operations tables via `python infra/load_catalog_data.py`. It then runs the dynamic benchmark and previous API/security regressions. Generated datasets, independent result oracles, benchmark samples and logs remain ignored locally.

To use an alternative operator-owned catalog, copy the bundled JSON to a local configuration file, modify aliases, driver-compatible connection URLs, schema/collection allowlists and secret environment variable names, and set `$env:FQE_CATALOG_FILE` to the file's absolute path before starting the executable server. Keep credentials in the ignored environment or another secrets-injection mechanism. Stop and restart the API to rediscover schema changes. The verification creates a temporary table in the synthetic operations schema, starts the same JAR with a different catalog alias and a JDBC-only source list, joins the new relation and deletes the test-owned table after verification. This proves new source names and discovered relations work without compiling Java again.

The optional agent smoke evaluation, with Ollama running, can be executed after the database and API verification. Load the same reader, metadata and API tokens into a local PowerShell process as described above, then run `python infra/verify_catalog_agent.py`. It compares proposed SQL results against two unrelated-domain oracles and stores the actual outcomes in ignored `benchmarks/runs/catalog/agent-smoke.json`.

See [Unit 10](../docs/units/10-dynamic-catalog-and-schema-discovery.md) for the design, measurements, supported types, tradeoffs, and interview questions.

## SQL aggregation verification (Unit 11)

The full `infra/verify-api.ps1` workflow also runs `infra/verify_aggregation.py` against the seeded real databases. It checks the original pinned Olist archive, exact typed group results in both execution modes, the unrelated operations domain, global null-aware counts and group-limit rejection. Reports are written to `benchmarks/runs/aggregation/latest.json`. See [Unit 11](../docs/units/11-sql-aggregation-and-grouping.md) for interpretation and reproducibility.

With the local Ollama model running and the reader, metadata and API environment variables loaded, run `python infra/verify_aggregation_agent.py` for an optional natural-language grouping smoke test against an independent review CSV count. The result is stored under `benchmarks/runs/aggregation/agent-smoke.json`.

## Run the interactive workbench (Unit 12)

First run the documented full API verification (`.\infra\verify-api.ps1`) to seed the local databases, prepare metadata and build the current Java JAR. Then open two PowerShell terminals in the project root.

In the first terminal, start the existing API with its private local configuration. This loads environment variables into the terminal process without printing their values.

```powershell
Get-Content -LiteralPath infra/.env | ForEach-Object {
    if ($_ -match '^(FQE_(?:POSTGRES|MYSQL|MONGO)_READER_PASSWORD|FQE_METADATA_PASSWORD|FQE_API_TOKEN|FQE_REVIEWER_TOKEN)=(.+)$') {
        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
    }
}
java -Xmx192m -jar backend/target/federated-query-engine-0.1.0-SNAPSHOT.jar
```

The API defaults to loopback port 18080. In the second terminal, compile and serve the React app:

```powershell
npm --prefix frontend ci
npm --prefix frontend run build
npm --prefix frontend run preview
```

Open [http://127.0.0.1:4173](http://127.0.0.1:4173) in your browser. For development with hot reload, run `npm --prefix frontend run dev` and open port 5173 instead. The relative `/v1` calls are proxied to the loopback API. Vite preview is intended for local evaluation.

To connect as Jainam, copy the value of `FQE_API_TOKEN` from your ignored local `infra/.env` file into the token field. To test the reviewer, use `FQE_REVIEWER_TOKEN`. Keep these strings private. The browser keeps the token in memory until sign-out or reload. Do not paste database passwords or the token into code, screenshots or GitHub. Use the local Ollama setup from Unit 08 for the AI tab.

### Verify the workbench with a real browser

With the seeded database services running, stop any manually started coordinator so the verification process can exclusively use the metadata lease. From the project root:

```powershell
npm --prefix frontend ci
.\infra\verify-workbench.ps1
# Include the actual local-model proposal check when Ollama is running:
.\infra\verify-workbench.ps1 -WithAI
```

The harness uses the already built Spring Boot JAR, allocates its own API/preview ports, builds the workbench, and verifies against Chrome if installed. Other environments can install Playwright Chromium using `cd frontend; npx playwright install chromium`. The harness restores the previous process secrets and stops only its own processes. Local screenshots and JSON reports are under `benchmarks/runs/workbench`, which is ignored by Git. Read [Unit 12](../docs/units/12-react-query-workbench.md) for the implementation, actual results, security and interview notes.

## Cloud deployment (Unit 13)

See the [free deployment runbook](cloud/README.md) and [Unit 13 learning lesson](../docs/units/13-free-cloud-deployment.md) for the container release, actual Neon verification and remaining hosted steps.
