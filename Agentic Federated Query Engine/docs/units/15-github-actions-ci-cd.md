# Unit 15 — Automated integration testing and CI/CD with GitHub Actions

**Status (21 December 2026)** — local regression, pull request and main-branch CI passed. The [first controlled delivery](https://github.com/jainam2808/agentic-federated-query-engine/actions/runs/50873855616) succeeded and verified the exact live commit on Render Free.

## 1. Why this project needs CI/CD

Our query engine consists of a Java application, compiled React workbench, independent databases and a release container. A developer could change the SQL parser, accidentally break BSON type mapping, introduce a TypeScript error, or package an image with missing frontend files. Each problem can pass a narrow manual check. Integration testing exercises the interactions that make the entire product useful.

Continuous integration (CI) automatically builds and verifies changes when a developer opens or updates a pull request or when changes reach the main branch. Continuous delivery (CD) produces a verified release candidate and provides a repeatable way to release it. Continuous deployment goes further by deploying successful changes automatically without a manual decision. We use continuous delivery with a deliberate release selection for the free, single-coordinator demo.

| Concept | Meaning in this project |
|---|---|
| Commit | A particular Git snapshot identified by its SHA |
| Pull request | A proposed set of changes for review and automated checks |
| Workflow | A version-controlled GitHub Actions YAML file defining events and jobs |
| Runner | An isolated GitHub-hosted Linux environment that executes the workflow |
| Job | A sequence of steps performed by a runner, with a final outcome |
| Action | A reusable automation component identified by a pinned commit |
| Artifact | A retained file containing test evidence from a run |
| Continuous delivery gate | A successful verification job required by the deployment job |
| Deployment hook | A service-specific secret URL that allows GitHub to request a Render deployment |

The account uses GitHub Free and the project is a private repository. Its Actions billing dashboard showed $0 used of $12 included compute usage before the workflow was started. The workflow uses standard Ubuntu runners, a finite timeout, seven-day retention for small reports, and no scheduled runs or paid add-ons. GitHub reports included usage according to its current billing model. [GitHub plan usage](https://docs.github.com/en/billing/reference/product-usage-included). [Runner billing](https://docs.github.com/en/billing/concepts/product-billing/github-actions).

## 2. Design choices and success criteria

We reuse the tests that proved Unit 13's release and Unit 14's recovery behavior. The cloud databases contain deployed demonstration data and credentials that CI does not need. Every verification job starts independently with temporary database containers and generated credentials. The checks use the deterministic original synthetic operations fixture and the earlier small JDBC fixture. The full Olist archive remains available for the local historical evaluation from Units 05 and 06, and is not needed for ordinary CI.

1. Build from a checked-out Git commit using Java 21, Node 22, Python 3.12 and the existing Maven and npm dependencies. Verify Java unit tests and the portable JDBC integration tests on real PostgreSQL and MySQL.
2. Seed original synthetic operations in PostgreSQL, MySQL and MongoDB. Build the production Docker image, start it under the 512 MiB resource cap, and verify exact results, security, resource limits and Chromium UI behavior.
3. Exercise a fault and recovery against the packaged Java application using the isolated local metadata database and test-owned proxy. Verify that source failures, cancellation and interrupted jobs behave correctly.
4. Test the Render release request protocol in Python using mocked responses. Test invalid input, a deployment already queued, an unauthorized response, and a healthy previous version followed by the exact required version.
5. Check the GitHub pull request outcome and publish a successful release through a manually dispatched main-branch workflow. Confirm that the exact expected Git SHA is live.

```mermaid
flowchart TD
    P[Push to main or pull request] --> V[Verification job]
    M[Manual dispatch on main] --> V
    V --> J[Java tests and real database fixtures]
    J --> D[Build release Docker image]
    D --> B[HTTP oracle and Chromium browser]
    B --> F[Source fault and crash recovery]
    F --> A[Publish small reports]
    A --> G{Manual deploy requested on main?}
    G -->|Yes and verification passed| R[Render deploy hook with commit SHA]
    G -->|No| S[Verification completed]
    R --> H[Check exact live release identity]
```

## 3. The workflow file and execution environment

The workflow lives in [`.github/workflows/ci.yml`](../../.github/workflows/ci.yml). GitHub recognizes workflows in this location. `on` specifies three events. Pull request runs test the proposed combination of base and branch, main pushes test the actual merged commit, and `workflow_dispatch` lets an authorized user select whether the run should also deliver the release.

`runs-on: ubuntu-24.04` schedules a standard Linux machine with its own workspace and Docker engine. The runner is separate from Jainam's Windows development machine and from Render. This is why CI can catch a hidden local dependency or platform incompatibility. The `permissions: contents: read` setting grants the job sufficient repository read access to check out the code, without providing repo write access. The checkout step does not keep its authentication credential in the Git config. The actions for Java, Node, Python, checkout and artifact upload are pinned to exact official release commit SHAs. [Workflow syntax](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax). [GitHub token permissions](https://docs.github.com/en/actions/concepts/security/github_token).

The `concurrency` group is scoped to the Git ref. When the developer updates a pull request during a lengthy check, older runs for that same PR can be cancelled instead of consuming the budget. Main runs and manually dispatched releases do not cancel an active main run. The verification job has a 20-minute ceiling. The deployment job has a 12-minute ceiling and only starts after the verification job succeeds. That dependency is expressed as `needs: verify`.

### A real database test on a fresh runner

The fixture step generates distinct hexadecimal passwords and tokens with Python's `secrets.token_hex(32)`. The values are masked in Actions logs and stored temporarily in an ignored `infra/.env`. Docker Compose uses the existing pinned database image definitions. Its `--wait` option waits for the defined container health checks. PostgreSQL's test metadata writer is initialized using the existing SQL script. `load_catalog_data.py --operations-only` seeds the synthetic operations tables and collection without opening the historical Olist zip file.

```text
Fresh runner
  infra/.env (temporary random credentials)
  Docker network fqe-local_default
    orders   PostgreSQL 17
    payments MySQL 8.4
    reviews  MongoDB 8.0
  local Java JAR and production Docker container
```

The small JDBC tests execute SQL against actual PostgreSQL and MySQL connections and include predicate correctness, limits, cancellation, deadlines and recovery. Maven Surefire runs unit tests during the `test` phase. Maven Failsafe runs `*IT` integration classes in the `integration-test` and `verify` phases. For CI, the command explicitly selects `JdbcLateDeliveryIT` and `JdbcQueryServiceIT` because the historical `MongoHistoricalIT` class depends on the original Olist row counts. The production-container and source-failure checks provide the three-database MongoDB integration coverage within the synthetic fixture. Local full Olist verification retains all 13 database integration tests from the earlier units.

### Testing the production package

`docker build` executes the same multi-stage Dockerfile used by Render. The JAR includes the compiled frontend and runs as the non-root `fqe` user. The release harness starts a disposable application container limited to 512 MiB and 0.5 CPUs. It creates a separate temporary metadata database owned by the test job writer, verifies the anonymous health endpoint and authorized routes, and checks the exact 139 evidence rows in baseline and optimized modes. It also validates the grouped four-row result, owner isolation, identical ordered result digest, idempotency and admission limits. Playwright runs Chromium against the actual application origin and compares its displayed result cells to the independent expected table.

The next step runs `verify_recovery.py`. Its loopback Mongo proxy can disconnect or stall only the test application's connection. The harness also kills its own child Java process during an in-flight query and verifies persisted results after restart. Windows terminate and POSIX terminate have different shutdown semantics, so the explicit crash path uses `process.kill()` for a genuine abrupt stop on the Linux runner. Normal harness cleanup still uses the ordinary termination path.

The final steps upload only selected XML and JSON reports with seven-day retention and stop the temporary database containers. These steps use `if: always()` so evidence and cleanup are attempted even after a failed verification step. The temporary credential file, entire build directory, and private cloud configuration are excluded from the artifact paths.

## 4. Delivery: prove the exact commit is live

Previous Render deployment verification checked application health. A deployment API can accept a request before the build finishes, and a healthy response can still come from an earlier release. Therefore, CI must compare the version of the running application with the exact selected Git commit.

`QueryController.liveness()` still returns `{"status":"UP"}` for a local application without release metadata. Render supplies its documented `RENDER_GIT_COMMIT` variable at runtime. When that value is a valid full Git SHA, the endpoint includes it as `commit`. The test container passes the GitHub runner SHA as `RENDER_GIT_COMMIT` and checks that the endpoint returns the same value. The endpoint reveals only the validated non-secret commit identifier in addition to the existing health status. [Render runtime environment variables](https://render.com/docs/environment-variables).

The deployment job has three conditions. It requires a successful verification job, a manual workflow dispatch with `deploy=true`, and `github.ref` equal to `refs/heads/main`. The existing Render auto-deploy setting remains off. The job reads `RENDER_DEPLOY_HOOK_URL` from an encrypted repository secret scoped to this project, not a broader account API credential. The verified Render service's hook was configured directly in the repository settings. The workflow never prints its value or uploads the secret to an artifact.

The [deploy_verified.py](../../infra/cloud/deploy_verified.py) helper validates the hook's HTTPS hostname and service path and appends the full selected Git commit to its `ref` parameter. A valid HTTP 200 response confirms that Render started a deployment and provides a deployment ID. The script then allows time for the build to progress and polls the public health endpoint for the exact commit. A different healthy commit cannot satisfy the confirmation. A failure or ambiguous HTTP 202 response stops with an actionable message. [Render deploy hooks](https://render.com/docs/deploy-hooks).

The first delivery test is separate from ordinary pull request verification. This ensures no pull request run can trigger a release. We use the same approved free service, with the same source data and cloud credentials, and Render builds the selected repository commit using its tracked Dockerfile.

Branch protection on a private GitHub Free repository is not available under the account's current tier. We review the pull request and require green checks by project procedure before merging. The actual deployment workflow has a hard job dependency that prevents delivery when verification fails. [GitHub protected branch availability](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches).

## 5. Verification and measurement evidence

Local full regression passed 68 Java unit tests and 13 actual database integration tests after the release identity change. Adding the release health compatibility regression raised the unit total to 69, all passing. The rebuilt production image passed 139 exact evidence rows, four exact aggregate groups and identical baseline/optimized digests with a synthetic 40-character commit value verified at the health endpoint. The real browser scenario passed. Its local Docker readiness was 27,570 ms, baseline end-to-end latency was 3,893 ms, optimized latency was 919 ms, and peak memory was 251.33 MiB under the enforced 512 MiB cap. These are local single-run release measurements.

Four mocked deployment-protocol tests exercise success after an old healthy release, rejected ambiguous requests, wrong-host validation and HTTP error sanitization.

### First actual GitHub-hosted verification

The [first CI run](https://github.com/jainam2808/agentic-federated-query-engine/actions/runs/50820885682) succeeded on a clean Ubuntu runner, including the fixture preparation, Java tests, Docker release build, API and browser checks, recovery scenario, artifact upload and cleanup. The deploy job was correctly skipped because this was a pull request. The verification job lasted 3 minutes 52 seconds.

| Measured runner step | Duration |
|---|---:|
| Fresh database fixtures | 51 s |
| Java tests (68 unit and 10 portable integration) | 28 s |
| Install frontend dependencies and Chromium | 29 s |
| Build production Docker image | 51 s |
| Production HTTP and real-browser verification | 22 s |
| Source fault and recovery | 32 s |

The downloaded `verification-reports` artifact contains JUnit XML and machine-readable release, browser and recovery reports. The exact tested PR merge commit was `3d107fdb3a3a7f4240cf812311a6e06b276ac051`, verified through the running container. On the runner the release was healthy after 14,638 ms. Baseline HTTP latency was 2,000 ms and optimized latency was 706 ms, with all 139 evidence rows and four groups correct. It used a peak of 214.71 MiB under 512 MiB and the browser test passed. The source fault returned the expected failure and the recovery check preserved completed rows while recovering two interrupted jobs. These are single-run CI observations and reflect the runner's own local database network.

Before final verification we added a platform-independent process kill for the intended abrupt crash scenario and a health compatibility regression. The local fault recheck passed with two interrupted jobs and the retained exact result. The final [PR run](https://github.com/jainam2808/agentic-federated-query-engine/actions/runs/50821890121) passed and the automated main-branch run passed. The manual [delivery run](https://github.com/jainam2808/agentic-federated-query-engine/actions/runs/50873855616) confirmed that Render served commit `45f8bb7e92da9c030079f027accc992c8473aa71` 127 seconds after accepting the deploy request.

## 6. Reproduce and operate the workflow

Open [GitHub Actions](https://github.com/jainam2808/agentic-federated-query-engine/actions) and choose **Continuous integration and delivery**. Open any run to see its steps, durations, log output, job status and available report artifact. Test-only runs can be created automatically by a PR or main push, or manually by selecting `deploy=false`.

To request delivery, select Run workflow, choose `main`, and explicitly enable the deploy input. The equivalent authorized GitHub CLI command is:

```powershell
gh workflow run ci.yml --ref main -f deploy=true
```

The job runs all checks again for the selected commit before triggering Render. A release succeeds only when the public endpoint reports the same SHA. If verification or deployment fails, inspect the job log and the Render deploy history before retrying. A rollback uses a previously verified Git commit in the existing Render dashboard and should be followed by the public acceptance test. [Render deployment documentation](https://render.com/docs/deploys).

Keep all development fixture tests reproducible using the normal Maven and Docker setup from earlier lessons. The CI-specific `--operations-only` option allows an environment without the Olist download to seed all four public demo relations. The default seeding command retains the original local Olist expansion behavior.

## 7. Interview preparation

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-15-questions).
