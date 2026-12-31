# Experience and resume notes

## Career goal

- Target backend, full-stack, AI platform and SDE II software engineering roles.
- Build an independently owned, deployed full-stack AI application with a real-world use case and substantial software engineering depth.
- First develop the resume content and choose/build the project. Revisit code-level interview preparation afterward.

## Experience

### Previous internship (2 months)

- Built a LangChain-based voice agent, a basic UI and backend to automate tasks for the company's software product.
- Impact and implementation details can be revisited later.

### Current identity security company (approximately 1 year)

- Six months as an intern and six months as a full-time engineer on the AI team.
- The existing product discovers customer AI agents and their resources across agent platforms, models their access relationships, tracks inventory changes and evaluates security policies.
- Major personal contribution was onboarding AWS Bedrock AgentCore, n8n and LangSmith, involving API research, provisioning test resources, data transformation and integration through YAML templates.
- Other development was in existing Java Spring Boot services. Made changes to database schemas using Liquibase, inventory and access graph presentation, and policy definitions as required for new platforms. Exact ownership of timeline changes should be verified.
- Supported production troubleshooting for customer inventory and ingestion issues.

## Existing system context

The customer onboarding/authentication mechanism and the core pipeline existed before joining. Customers grant restricted permissions through API keys, roles or other platform-specific credentials. Scheduled ingestion workers execute YAML templates, fetch data and transform the agent inventory. Kafka notifications initiate snapshot/CDC processing. Full snapshots run approximately every 24 hours, while CDC runs more frequently. Database records and a separate timeline generation service support historical inventory changes. Java services serve the inventory, access graph and timeline to the UI. Policies evaluate agent risk using stored inventory data.

Personal work should be described as extending and contributing to the existing architecture. The customer permission checker was developed by another team.

## Contribution 1 — Metrics, alerting and production diagnosis

- Approximately 1 to 1.5 months of work instrumenting existing services and configuring production alerts.
- Added metrics for snapshot processing and for the platform-side service that serves the UI from the database, including API failures and errors.
- Used an existing alert-management service to configure Dynatrace alerts. Configurable inputs included alert name, severity, Spring application name, Kubernetes namespace, Prometheus metric, metric type, comparison condition, threshold, sliding evaluation window, violation duration and recovery duration.
- The alert configuration involved DQL queries. An example of the kind of threshold discussed was errors exceeding a count during a time window. Exact production thresholds remain to be verified.
- Alerts enabled detection and investigation of critical production issues. One particularly important finding was a Kafka-related snapshot-processing service that skipped some snapshots.
- Exact registration mechanism, affected metrics, root cause, customer impact and fix ownership still need confirmation. Spring Boot Actuator/Micrometer is a possibility and has not been verified.

### Draft resume bullet

- Instrumented Java Spring Boot services with custom metrics and configured Dynatrace alerts, enabling detection and investigation of critical snapshot-processing failures in production.
- Candidate additional bullet, depending on root cause and ownership: Investigated a Kafka-driven snapshot-processing failure that caused snapshots to be skipped, using production metrics and alerts to identify the issue.

## Contribution 2 — Platform integration and product development

- Main body of work: AWS Bedrock AgentCore, n8n and LangSmith platform support.
- Researched available APIs, required permissions and supported resource relationships. Created resources and test scenarios on the target platforms to validate behavior.
- Wrote YAML templates to fetch, normalize and correlate agent-related data using the existing ingestion framework.
- Extended existing Java services and Liquibase migrations for new platforms, including inventory/access graph support and agent security policy definitions.
- Examples of policy categories include tools without authentication, outdated or unapproved LLM models and public environments. Verify individually implemented policies when preparing the final resume.

### Draft resume bullets

- Developed integrations for AWS Bedrock AgentCore, n8n and LangSmith by implementing API-driven ingestion and data transformation workflows to discover agent inventories and resource relationships.
- Extended Java Spring Boot services, database schemas and security policies to support newly onboarded AI agent platforms.

## Contribution 3 — Customer issue investigation

- Investigated production issues involving incomplete or missing customer agent inventory.
- Common failure points include ingestion execution, Kafka consumer lag, missing permissions, snapshot processing, CDC/timeline generation and UI data retrieval.
- Gather specific incidents, personal technical actions and verified business impact later.

## Contribution 4 — AgentCore IAM research

- Created different resource and IAM permission scenarios to assess effective inbound access to AgentCore resources.
- Research was not implemented into the product. Optional resume item, depending on space and role relevance.

## Possible project directions

- An independent AI-powered incident investigation platform, inspired by IncidentFox, to demonstrate backend architecture, AI tool calling, asynchronous processing, observability, frontend and deployment.
- An ingestion diagnostics tool that traces an integration through workers, Kafka, snapshots, CDC and inventory serving, addressing the real troubleshooting problem observed at work. A potential internal feature or inspiration for an independent project using synthetic data.
- References: https://github.com/incidentfox/incidentfox, https://github.com/elie222/inbox-zero, https://github.com/integry/propr, https://github.com/Skyvern-AI/skyvern, https://github.com/onyx-dot-app/onyx.

## Interview preparation backlog

Defer this section until the resume direction and portfolio project are established.

- Revisit the PRs that implemented metrics to identify the Java files, metric registration mechanism, update points and tags.
- Verify Spring Boot Actuator, Micrometer and Prometheus usage; understand DQL and alert evaluation windows.
- Reconstruct the skipped-snapshot incident: detection, investigation, evidence, root cause, resolution, ownership and customer impact.
- Review Spring Boot fundamentals and the request lifecycle, dependencies, configuration, database access and testing in relevant services.
- Understand Kafka consumer behavior, offsets, retries, lag, ordering, acknowledgements and failure handling in the existing pipeline.
- Review snapshot and CDC semantics, database migrations, timeline generation and the specific code changes personally implemented.
- Gather verified outcomes such as platform count, alert coverage, incident impact and other measurable improvements before finalizing resume bullets.
- Review AI-assisted implementation contributions using sanitized code and reconstruct the reasoning so every resume claim is technically defensible.
