# Unit 16 — Professional workbench and interactive demonstration

## Goal and design

The workbench already executes SQL, exposes schemas, displays jobs and provides an AI assistant. The demo must help a first-time reviewer discover these capabilities and demonstrate actual backend behavior with minimal navigation.

We use the existing React components, catalog, examples and authenticated API. A guided example picker loads a query into the existing editor. The reviewer chooses when to execute it. This preserves the opportunity to inspect SQL and avoids consuming the free query allowance merely by opening the workbench.

## How it works

`Workbench` derives available examples from the discovered catalog using `useMemo`. Each example declares its required relations. The demo presents only examples whose relations are present, so the hosted operations deployment and the local Olist setup can expose different examples without a frontend rebuild.

When a reviewer chooses a card, the existing `chooseSql` function updates the controlled textarea and focuses it. React state holds the editor text, current job, results and comparison. A controlled input displays the value in state and updates it through an event handler. The Run button submits asynchronously through the existing API. Compare executes baseline and optimized jobs sequentially and checks their ordered result digests before showing the comparison.

The comparison panel derives the percentage change from each pair of actual measured values. For a positive baseline, the formula is `(baseline - optimized) / baseline * 100`. The UI labels the direction of change and avoids dividing by zero. A digest mismatch gets an explicit warning color. The comparison can show a slower optimized run because timing varies by workload and system conditions. The backend remains the authority for data, metrics and result correctness.

The plan cards display the actual rows and cells transferred for each relation once execution metrics are available. The history search filters the already retrieved owner-scoped jobs by SQL, state or mode using React state. No additional database query is needed on every keystroke.

The cards use a responsive CSS grid, clear keyboard-focus behavior and the existing workbench visual system. The login wording describes the secure workbench for both local and hosted use. No extra frontend library is required.

## Reviewer walkthrough

1. Connect using the reviewer token.
2. Choose **Operations · costs by region** in the interactive demo.
3. Inspect the SQL join across PostgreSQL, MySQL-compatible TiDB and MongoDB.
4. Run the query and inspect the four region totals.
5. Select Execution plan to inspect source scans, projections and pushed predicates.
6. Select Compare to execute both modes and inspect result equality and measured reductions.
7. Open AI assistant and review generated SQL before executing it.

## Verification

The TypeScript production build passed. The release browser test exercises the new card, verifies the SQL loaded into the editor, checks the exact four result rows, verifies three source-transfer entries and history filtering, and confirms matching digests and all three comparison percentage labels. The verification uses the real synthetic databases and packaged Docker image.

The local release test passed with 139 exact evidence rows, four aggregate groups, a matching digest, and 212.78 MiB peak container memory under 512 MiB. The browser scenario took 4.6 seconds. The single-run baseline and optimized end-to-end evidence query times were 4,085 ms and 820 ms. These timings measure the release on the local database fixtures. The independent [GitHub Actions pull-request check](https://github.com/jainam2808/agentic-federated-query-engine/actions/runs/50874637924) passed and [PR #20](https://github.com/jainam2808/agentic-federated-query-engine/pull/20) was merged.

The first delivery attempt encountered a real deployment constraint. The old coordinator still held its PostgreSQL session lock, and the new process correctly refused to start. The previous version remained healthy. We stopped the failed workflow's polling, allowed Render's natural idle shutdown, and dispatched the same verified application code with the updated documentation. The [retry workflow](https://github.com/jainam2808/agentic-federated-query-engine/actions/runs/50880596890) passed and confirmed that commit `987fc7082706b4db4c85447f3581e52e0e67782f` was healthy after 120 seconds. The [polished workbench](https://federate-query-engine.onrender.com) is live. This preserves the single-coordinator recovery invariant described in Unit 14.

## Interview questions

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-16-questions).
