# AI-DLC Software Change Intelligence Engine

Status: deferred portfolio project. The federated query engine is the active priority. This brief preserves the second project for a later build.

## Product and motivation

A backend platform that takes a proposed software change and determines how it affects an existing application's source code, API contracts and database schema. It produces a reviewable implementation plan, coordinates approved changes, and retains evidence linking the original requirement to the resulting code and verification.

Example: replace integer customer IDs with UUIDs in an e-commerce application. A developer needs to know which columns, foreign keys, models, HTTP contracts, serializers, clients and queries depend on the identifier. The platform ranks affected components, proposes a compatibility strategy, and generates a staged migration in an isolated workspace after approval.

Target users are backend developers maintaining an established application. The project demonstrates static analysis, graphs, API design, durable workflow state, database migration reasoning and bounded agent execution.

## Real-world inspiration and inputs

- AWS introduced AI-Driven Development Life Cycle (AI-DLC) on 31 July 2025. Its phase-based artifacts and human decisions inform this project's workflow. [AWS introduction](https://aws.amazon.com/blogs/devops/ai-driven-development-life-cycle/) and [official workflows](https://github.com/awslabs/aidlc-workflows).
- DataHub's 2026 agent hackathon included metadata-aware software development and migration-code generation. Its winners include a schema-drift repair agent, demonstrating that this is an established problem area with existing solutions. [Challenge](https://datahub.com/blog/build-with-datahub-agent-hackathon/) and [winners](https://datahub.com/blog/meet-the-winners-of-build-with-datahub-the-agent-hackathon/).
- [AWS Collaborative AI-DLC sample](https://github.com/aws-samples/sample-collaborative-ai-dlc) is a reference for traceability, resumable workflows, approval gates and parallel implementation. Study it for architecture decisions rather than reproducing an end-to-end platform.

### Data and reproducibility

| Source | Use | Acquisition and validation |
|---|---|---|
| Original small Django commerce service (to be created) | Executable demo and labeled impact cases | Commit fixtures, migrations, contracts, tests and before/after snapshots; seed from deterministic synthetic records |
| [Saleor](https://github.com/saleor/saleor) | Real codebase and historical model/migration changes | Clone a pinned commit; review its license before redistribution; select a bounded app slice; compare adjacent commits and reviewer-labeled impact |
| [APIs.guru](https://github.com/APIs-guru/openapi-directory) | Real OpenAPI revisions | Pin two revisions of selected specs; review provider attribution and usage; use released documents rather than querying live APIs |
| [oasdiff](https://github.com/oasdiff/oasdiff) | Independent contract-diff reference | Pin tool release; compare supported breaking-change categories against the project's analyzer |
| [SWE-bench](https://github.com/SWE-bench/SWE-bench) | Optional stretch evaluation of agent-assisted implementation | Choose relevant tasks with executable dependencies and reproducible fixtures; report subset selection and results |

Repository contents and revision history supply the primary inputs. No private company databases or model training are required. The initial small demo gives a known ground truth; real historical changes add external evidence. Dynamic runtime dependencies and ambiguous names are represented as unverified relationships.

## MVP scope and technology

Python 3, FastAPI and PostgreSQL; a single initially deployed backend with a separate isolated worker for repository processing. Use Python's `ast`, schema-aware migration parsing, OpenAPI parsing and Git to begin. Store typed graph edges in PostgreSQL, using recursive queries and application-side graph traversal. Consider Neo4j only if graph workload evidence warrants it. Use React for the repository import, graph, impact report and workflow views. Docker Compose provides the reproducible local environment.

MVP supports Python/Django repositories with PostgreSQL migrations and checked-in OpenAPI contracts. It imports a pinned repo revision, indexes symbols and migration operations, compares an explicitly proposed change, creates an evidence-backed impact report and supports a reviewed implementation on the controlled demo repository. Additional languages and arbitrary repository execution are later milestones.

## Architecture and contracts

```mermaid
flowchart TD
  UI[Web workspace] --> API[FastAPI]
  API --> DB[(Workflow state and graph)]
  API --> ING[Import and indexing job]
  ING --> G[Git snapshot and parsers]
  G --> DB
  API --> AN[Impact analyzer]
  DB --> AN
  AN --> AG[Planning agent]
  AG --> REV[Developer review]
  REV --> W[Isolated implementation worker]
  W --> EV[Migration and contract evidence]
  EV --> DB
  EV --> PR[Proposed patch or draft PR]
```

Core entities: `Repository`, `Revision`, `Symbol`, `GraphEdge`, `ChangeRequest`, `ImpactFinding`, `Decision`, `WorkflowRun`, `StageAttempt`, `Artifact`, `MigrationEvidence`. Each symbol uses repository, revision, qualified identity and source location. Each edge has an explicit kind, provenance, confidence and extraction method. Store immutable artifact references and revision hashes.

API outline: `POST /repositories`, `POST /repositories/{id}/index`, `POST /changes`, `GET /changes/{id}/impact`, `POST /changes/{id}/approve`, `POST /changes/{id}/run`, `GET /runs/{id}`, `GET /runs/{id}/events`, `GET /runs/{id}/artifacts`, `POST /runs/{id}/cancel`. Operations with side effects use authenticated ownership checks, idempotency identifiers and explicit transitions.

## Technical work packages

1. Snapshot ingestion: pinned revision, manifest, content hashes, bounded traversal, exclusions and incremental re-indexing by changed file.
2. Static analysis: module/import resolution, class/function symbols, call sites where resolvable, Django model fields and relationships, migration operations, OpenAPI operation identifiers. Preserve source evidence and mark guessed edges.
3. Impact analysis: traverse reverse dependencies from changed symbols; track shortest evidence paths; detect strongly connected components; topologically order independent migration tasks. Compare baseline vs proposed schema and API shape.
4. AI-DLC stages: Inception (requirement and questions); Design (affected components, alternatives, migration phases); Construction (small reviewed change units); Verification (run deterministic checks and attach results). Persist state after each stage, resume from approved checkpoint, record model/prompt versions and artifact hashes.
5. Implementation sandbox: disposable workspace from known commit, restricted execution, test database, time and memory constraints, no automatic production access. Produce a patch and migration artifacts; an explicit human action can open a draft PR after verification.

## Demo and acceptance

Use a seeded order application with customers, orders, payments, foreign keys, request validation and an API client. Request UUID migration. Demonstrate the exact dependency paths, expand-and-contract plan (add/backfill/dual-read or dual-write as appropriate/transition/remove only when safe), approved isolated execution, forward migration preserving records, old/new contract behavior, and supported rollback or forward-recovery explanation. A failure must remain visible with its completed and missing evidence.

Prepare at least 20 labeled change scenarios across field rename/type changes, nullable changes, foreign keys, removed endpoints and modified response fields. Compare static impact results to human-reviewed ground truth; report precision/recall per supported relationship, known false negatives, runtime and re-index latency. Independently verify migration row counts, constraints and data values. Record successful and failed executions; compare open-ended agent planning with grounded planning on the same cases.

## Delivery sequence

1. Requirements, fixture repo, artifact schema, acceptance and license review.
2. Ingestion, static analyzer and dependency graph with deterministic fixtures.
3. Schema and contract diff, impact traversal and evidence UI.
4. Durable AI-DLC workflow, structured outputs and review checkpoints.
5. Isolated implementation and reproducible migrations; first controlled patch.
6. Historical cases, measured results, deployment and portfolio walkthrough.

Public demo uses prepared repository snapshots and synthetic data with per-user workspaces. General execution of untrusted repositories requires stronger sandboxing and abuse controls before exposing it publicly. Use the demo public route for a reviewer-friendly experience.

## Portfolio evidence to preserve

- Reproducible before/after changes and Git commit references.
- Architecture decisions, depth and limits of static analysis, graph traversal complexity and state machine semantics.
- Performance and impact accuracy results, with dataset size and methodology.
- Screenshots of graph, review checkpoints and generated change evidence.
- README, live demo, API examples and a short recorded demonstration.

Resume bullets should be written after measurements exist. This project is intentionally deferred until the primary federated engine is delivered.
