// Learning walkthrough: React composition and state: App owns the authenticated session; Workbench owns editor, selected job, results and asynchronous polling. Follow submit, compare, and generate to see the three paths into the REST client. Effects use AbortController to stop stale responses.
import { useEffect, useMemo, useRef, useState } from "react";
import type { FormEvent } from "react";
import {
  Activity,
  ArrowLeftRight,
  ArrowRight,
  CheckCircle2,
  Code2,
  Database,
  GitBranch,
  KeyRound,
  LogOut,
  Play,
  RefreshCw,
  Sparkles,
  Square,
  Terminal,
  X,
} from "lucide-react";
import {
  Api,
  type Health,
  type Job,
  type Mode,
  type PlanView,
  type Proposal,
  type ResultPage,
  type Table,
  message,
  terminal,
} from "./api";
import {
  Catalog,
  ComparisonPanel,
  type Comparison,
  EmptyOutput,
  History,
  MetricsPanel,
  PlanPanel,
  Results,
  Status,
} from "./panels";

const EXAMPLES = [
  {
    name: "Olist · review counts",
    tables: ["mongo.feedback.olist_reviews"],
    sql: "SELECT r.rating, COUNT(*) AS review_count\nFROM mongo.feedback.olist_reviews r\nGROUP BY r.rating\nORDER BY r.rating",
  },
  {
    name: "Olist · late delivery summary",
    tables: [
      "pg.commerce.olist_orders",
      "mysql.billing.olist_payments",
      "mongo.feedback.olist_reviews",
    ],
    sql: "SELECT r.rating, COUNT(*) AS evidence_count,\n       SUM(p.amount) AS total_amount\nFROM pg.commerce.olist_orders o\nJOIN mysql.billing.olist_payments p ON o.order_id = p.order_id\nJOIN mongo.feedback.olist_reviews r ON o.order_id = r.order_id\nWHERE o.status = 'delivered' AND o.delivered_date > o.estimated_delivery_date\n  AND p.amount > 0 AND r.rating <= 2\nGROUP BY r.rating\nORDER BY r.rating",
  },
  {
    name: "Operations · costs by region",
    tables: [
      "ops_pg.operations.assets",
      "ops_mysql.operations.service_events",
      "ops_mongo.operations.asset_signals",
    ],
    sql: "SELECT a.region, COUNT(*) AS evidence_count, SUM(e.cost) AS total_cost\nFROM ops_pg.operations.assets a\nJOIN ops_mysql.operations.service_events e ON a.asset_id = e.asset_id\nJOIN ops_mongo.operations.asset_signals s ON a.asset_id = s.asset_id\nWHERE a.criticality >= 3 AND e.duration_minutes > 60\n  AND s.temperature_c >= 75 AND s.active = TRUE\nGROUP BY a.region\nORDER BY a.region",
  },
];
const identifier = (value: string) => `"${value.replaceAll('"', '""')}"`;
const preview = (table: Table) =>
  `SELECT ${table.columns
    .slice(0, 5)
    .map((c) => identifier(c.name))
    .join(", ")}\nFROM ${table.name.split(".").map(identifier).join(".")}\nLIMIT 25`;
const sleep = (ms: number, signal: AbortSignal) =>
  new Promise<void>((resolve, reject) => {
    const abort = () => {
      clearTimeout(timer);
      reject(signal.reason);
    };
    const timer = setTimeout(() => {
      signal.removeEventListener("abort", abort);
      resolve();
    }, ms);
    if (signal.aborted) abort();
    else signal.addEventListener("abort", abort, { once: true });
  });

function Brand() {
  return (
    <div className="brand">
      <div className="brand-icon">
        <GitBranch size={24} />
      </div>
      <div>
        <strong>
          Federate<span>.</span>
        </strong>
        <small>QUERY WORKBENCH</small>
      </div>
    </div>
  );
}
function Login({ onConnect }: { onConnect: (api: Api, user: string) => void }) {
  const [token, setToken] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function connect(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError("");
    try {
      const api = new Api(token.trim());
      const identity = await api.me();
      setToken("");
      onConnect(api, identity.user);
    } catch (failure) {
      setError(message(failure));
    } finally {
      setBusy(false);
    }
  }
  return (
    <main className="login-screen">
      <div className="login-intro">
        <Brand />
        <div className="login-copy">
          <div className="login-visual">
            <Database size={26} />
            <span />
            <Database size={26} />
            <span />
            <Database size={26} />
          </div>
          <h1>
            One query.
            <br />
            Multiple databases.
          </h1>
          <p>
            Explore available schemas, run federated SQL and inspect how your
            queries execute across connected systems.
          </p>
          <div className="login-features">
            <span>
              <CheckCircle2 size={16} /> Read-only execution
            </span>
            <span>
              <CheckCircle2 size={16} /> Query plans and metrics
            </span>
            <span>
              <CheckCircle2 size={16} /> AI-assisted SQL
            </span>
          </div>
        </div>
        <small className="login-footer">
          Agentic Federated Query Engine · Secure workbench
        </small>
      </div>
      <div className="login-form-wrap">
        <form className="login-form" onSubmit={connect}>
          <div className="login-key">
            <KeyRound size={23} />
          </div>
          <h2>Connect to workbench</h2>
          <p>
            Enter your API bearer token to access your catalog and query
            history.
          </p>
          <label htmlFor="token">API token</label>
          <input
            id="token"
            type="password"
            value={token}
            autoComplete="off"
            onChange={(e) => setToken(e.target.value)}
            required
            placeholder="Paste your bearer token"
          />
          <button className="primary connect" disabled={busy || !token.trim()}>
            {busy ? "Connecting…" : "Connect"}
            <ArrowRight size={17} />
          </button>
          {error && (
            <div className="error" role="alert">
              {error}
            </div>
          )}
          <small>Your token is kept in memory for this browser session.</small>
        </form>
      </div>
    </main>
  );
}

export function App() {
  const [session, setSession] = useState<{ api: Api; user: string } | null>(
    null,
  );
  return session ? (
    <Workbench
      api={session.api}
      user={session.user}
      onSignOut={() => setSession(null)}
    />
  ) : (
    <Login onConnect={(api, user) => setSession({ api, user })} />
  );
}

function Workbench({
  api,
  user,
  onSignOut,
}: {
  api: Api;
  user: string;
  onSignOut: () => void;
}) {
  const [tables, setTables] = useState<Table[]>([]);
  const [catalogLoading, setCatalogLoading] = useState(true);
  const [health, setHealth] = useState<Health | null>(null);
  const [history, setHistory] = useState<Job[]>([]);
  const [historyRevision, setHistoryRevision] = useState(0);
  const [sql, setSql] = useState("");
  const [mode, setMode] = useState<Mode>("OPTIMIZED");
  const [timeout, setQueryTimeout] = useState(15);
  const [editorTab, setEditorTab] = useState<"sql" | "ai">("sql");
  const [question, setQuestion] = useState("");
  const [proposal, setProposal] = useState<Proposal | null>(null);
  const [planning, setPlanning] = useState(false);
  const [selected, setSelected] = useState<string | null>(null);
  const [job, setJob] = useState<Job | null>(null);
  const [plan, setPlan] = useState<PlanView | null>(null);
  const [page, setPage] = useState<ResultPage | null>(null);
  const [offset, setOffset] = useState(0);
  const [outputTab, setOutputTab] = useState<
    "results" | "plan" | "metrics" | "compare"
  >("results");
  const [comparison, setComparison] = useState<Comparison | null>(null);
  const [busy, setBusy] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [error, setError] = useState("");
  const [statusRevision, setStatusRevision] = useState(0);
  const lifetime = useRef<AbortController | null>(null);
  const admission = useRef<{ signature: string; key: string } | null>(null);
  const editor = useRef<HTMLTextAreaElement>(null);
  const gutter = useRef<HTMLDivElement>(null);
  const availableExamples = useMemo(
    () =>
      EXAMPLES.filter((example) =>
        example.tables.every((name) => tables.some((t) => t.name === name)),
      ),
    [tables],
  );
  const refreshHistory = () => setHistoryRevision((n) => n + 1);
  useEffect(() => {
    const control = new AbortController();
    lifetime.current = control;
    return () => control.abort();
  }, []);
  useEffect(() => {
    const control = new AbortController();
    api
      .catalog(control.signal)
      .then((data) => {
        setTables(data);
        setSql(
          (current) =>
            current ||
            EXAMPLES.find((e) =>
              e.tables.every((name) => data.some((t) => t.name === name)),
            )?.sql ||
            (data[0] ? preview(data[0]) : ""),
        );
      })
      .catch((e) => {
        if (!control.signal.aborted) setError(message(e));
      })
      .finally(() => {
        if (!control.signal.aborted) setCatalogLoading(false);
      });
    async function pollHealth() {
      while (!control.signal.aborted) {
        try {
          const data = await api.health(control.signal);
          if (!control.signal.aborted) setHealth(data);
        } catch {
          if (!control.signal.aborted) setHealth(null);
        }
        if (control.signal.aborted) return;
        try {
          await sleep(5000, control.signal);
        } catch {
          return;
        }
      }
    }
    void pollHealth();
    return () => control.abort();
  }, [api]);
  useEffect(() => {
    const control = new AbortController();
    api
      .history(control.signal)
      .then((data) => {
        if (!control.signal.aborted) setHistory(data);
      })
      .catch((e) => {
        if (!control.signal.aborted) setError(message(e));
      });
    return () => control.abort();
  }, [api, historyRevision]);
  useEffect(() => {
    if (!selected) return;
    const control = new AbortController();
    async function poll() {
      try {
        while (!control.signal.aborted) {
          const current = await api.status(selected!, control.signal);
          if (control.signal.aborted) return;
          setJob(current);
          if (terminal(current.state)) {
            setHistoryRevision((n) => n + 1);
            break;
          }
          await sleep(650, control.signal);
        }
      } catch (e) {
        if (!control.signal.aborted) setError(message(e));
      }
    }
    void poll();
    return () => control.abort();
  }, [api, selected, statusRevision]);
  const jobState = job?.state;
  useEffect(() => {
    if (!selected || !jobState) return;
    const control = new AbortController();
    api
      .plan(selected, control.signal)
      .then((data) => {
        if (!control.signal.aborted) setPlan(data);
      })
      .catch((e) => {
        if (!control.signal.aborted) setError(message(e));
      });
    return () => control.abort();
  }, [api, selected, jobState, statusRevision]);
  useEffect(() => {
    if (!selected || jobState !== "SUCCEEDED") return;
    const control = new AbortController();
    api
      .results(selected, offset, control.signal)
      .then((data) => {
        if (!control.signal.aborted) setPage(data);
      })
      .catch((e) => {
        if (!control.signal.aborted) setError(message(e));
      });
    return () => control.abort();
  }, [api, selected, jobState, offset, statusRevision]);

  function select(id: string | null) {
    setSelected(id);
    setJob(null);
    setPlan(null);
    setPage(null);
    setOffset(0);
    setStatusRevision((n) => n + 1);
    setOutputTab("results");
  }
  function chooseSql(value: string) {
    setSql(value);
    setEditorTab("sql");
    requestAnimationFrame(() => {
      const field = editor.current;
      if (!field) return;
      field.focus();
      field.setSelectionRange(0, 0);
      field.scrollTop = 0;
      field.scrollLeft = 0;
      if (gutter.current) gutter.current.scrollTop = 0;
    });
  }
  function selectHistory(item: Job) {
    if (busy) return;
    setComparison(null);
    setMode(item.mode);
    setQueryTimeout(item.timeoutSeconds);
    chooseSql(item.sql);
    select(item.queryId);
  }
  async function submit() {
    if (busy || !sql.trim()) return;
    setBusy(true);
    setError("");
    setComparison(null);
    select(null);
    const signal = lifetime.current!.signal;
    const signature = JSON.stringify([sql, mode, timeout]);
    const key =
      admission.current?.signature === signature
        ? admission.current.key
        : crypto.randomUUID();
    admission.current = { signature, key };
    try {
      const result = await api.submit(sql, mode, timeout, key, signal);
      admission.current = null;
      select(result.queryId);
      refreshHistory();
    } catch (e) {
      if (!signal.aborted) setError(message(e));
    } finally {
      if (!signal.aborted) setBusy(false);
    }
  }
  async function compare() {
    if (busy || !sql.trim()) return;
    setBusy(true);
    setError("");
    setComparison(null);
    select(null);
    const signal = lifetime.current!.signal;
    try {
      async function run(runMode: Mode) {
        const accepted = await api.submit(
          sql,
          runMode,
          timeout,
          crypto.randomUUID(),
          signal,
        );
        select(accepted.queryId);
        let current = await api.status(accepted.queryId, signal);
        while (!terminal(current.state)) {
          await sleep(650, signal);
          current = await api.status(accepted.queryId, signal);
        }
        if (current.state !== "SUCCEEDED")
          throw new Error(`${runMode} comparison ended as ${current.state}`);
        const [view, result] = await Promise.all([
          api.plan(accepted.queryId, signal),
          api.results(accepted.queryId, 0, signal),
        ]);
        if (!view.metrics) throw new Error("Completed job has no metrics");
        return {
          id: accepted.queryId,
          metrics: view.metrics,
          digest: result.sha256,
          count: result.rowCount,
        };
      }
      const baseline = await run("BASELINE"),
        optimized = await run("OPTIMIZED");
      setComparison({
        baseline: baseline.metrics,
        optimized: optimized.metrics,
        equal:
          baseline.digest === optimized.digest &&
          baseline.count === optimized.count,
        baselineId: baseline.id,
        optimizedId: optimized.id,
      });
      setOutputTab("compare");
    } catch (e) {
      if (!signal.aborted) setError(message(e));
    } finally {
      if (!signal.aborted) {
        setBusy(false);
        refreshHistory();
      }
    }
  }
  async function cancel() {
    if (!selected || cancelling) return;
    setCancelling(true);
    try {
      await api.cancel(selected, lifetime.current!.signal);
      setStatusRevision((n) => n + 1);
      refreshHistory();
    } catch (e) {
      setError(message(e));
    } finally {
      setCancelling(false);
    }
  }
  async function generate() {
    if (planning || !question.trim()) return;
    setPlanning(true);
    setProposal(null);
    setError("");
    const signal = lifetime.current!.signal;
    try {
      setProposal(await api.propose(question, signal));
    } catch (e) {
      if (!signal.aborted) setError(message(e));
    } finally {
      if (!signal.aborted) setPlanning(false);
    }
  }
  const active = job && !terminal(job.state);
  return (
    <div className="app-shell">
      <header className="topbar">
        <Brand />
        <div className="topbar-title">
          <Terminal size={17} />
          <span>Workspace</span>
          <span className="breadcrumb">/</span>
          <strong>Query editor</strong>
        </div>
        <div className="topbar-right">
          <span className={`connection ${health ? "online" : ""}`}>
            <span />
            {health ? "API connected" : "API unavailable"}
          </span>
          <div className="account">
            <span className="avatar">{user.slice(0, 1).toUpperCase()}</span>
            <span>{user}</span>
          </div>
          <button
            className="logout"
            title="Sign out"
            aria-label="Sign out"
            onClick={onSignOut}
          >
            <LogOut size={17} />
          </button>
        </div>
      </header>
      <aside className="sidebar">
        <Catalog
          tables={tables}
          loading={catalogLoading}
          onPreview={(table) => chooseSql(preview(table))}
        />
        <div className="sidebar-footer">
          <Activity size={16} />
          <div>
            <strong>Coordinator</strong>
            <small>
              {health
                ? `${health.capacity.active}/${health.capacity.activeLimit} running · ${health.capacity.queued}/${health.capacity.queuedLimit} queued`
                : "Capacity unavailable"}
            </small>
          </div>
        </div>
      </aside>
      <main className="workspace">
        <div className="workspace-intro">
          <div>
            <p className="eyebrow">FEDERATED SQL</p>
            <h1>Query workspace</h1>
            <p>Explore connected data, run queries and inspect execution.</p>
          </div>
          <span className="read-only">
            <span />
            Read-only
          </span>
        </div>
        {availableExamples.length > 0 && (
          <section className="demo-panel" aria-label="Interactive demo">
            <div className="demo-heading">
              <div className="demo-icon"><GitBranch size={21} /></div>
              <div><h2>Explore a federated query</h2><p>Select an example, inspect its SQL, then compare execution modes.</p></div>
            </div>
            <div className="demo-examples">
              {availableExamples.map(example => (
                <button className="demo-example" key={example.name} onClick={() => chooseSql(example.sql)} disabled={busy}>
                  <span><strong>{example.name}</strong><small>{example.tables.length} {example.tables.length === 1 ? "relation" : "relations"}</small></span>
                  <ArrowRight size={18} />
                </button>
              ))}
            </div>
          </section>
        )}
        {error && (
          <div className="error banner" role="alert">
            <span>{error}</span>
            <button
              className="icon-button"
              aria-label="Dismiss error"
              onClick={() => setError("")}
            >
              <X size={16} />
            </button>
          </div>
        )}
        <section className="editor-card">
          <div className="editor-top">
            <div className="tabs">
              <button
                className={editorTab === "sql" ? "active" : ""}
                onClick={() => setEditorTab("sql")}
              >
                <Code2 size={16} /> SQL editor
              </button>
              <button
                className={editorTab === "ai" ? "active" : ""}
                onClick={() => setEditorTab("ai")}
              >
                <Sparkles size={16} /> AI assistant
              </button>
            </div>
            <label className="example-select">
              <span>Examples</span>
              <select
                aria-label="Load example query"
                value=""
                onChange={(e) => {
                  const example = availableExamples.find(
                    (x) => x.name === e.target.value,
                  );
                  if (example) chooseSql(example.sql);
                }}
              >
                <option value="" disabled>
                  Choose a query
                </option>
                {availableExamples.map((example) => (
                  <option key={example.name}>{example.name}</option>
                ))}
              </select>
            </label>
          </div>
          {editorTab === "sql" ? (
            <div className="editor-body">
              <div className="code-gutter" ref={gutter} aria-hidden="true">
                {sql.split("\n").map((_, i) => (
                  <div key={i}>{i + 1}</div>
                ))}
              </div>
              <textarea
                ref={editor}
                className="sql-editor"
                aria-label="SQL query"
                value={sql}
                onChange={(e) => setSql(e.target.value)}
                spellCheck={false}
                onScroll={(e) => {
                  if (gutter.current)
                    gutter.current.scrollTop = e.currentTarget.scrollTop;
                }}
                onKeyDown={(e) => {
                  if ((e.ctrlKey || e.metaKey) && e.key === "Enter") {
                    e.preventDefault();
                    void submit();
                  }
                }}
                placeholder="SELECT column FROM source.schema.table"
              />
            </div>
          ) : (
            <div className="ai-editor">
              <label htmlFor="question">Describe the data you need</label>
              <textarea
                id="question"
                maxLength={2000}
                value={question}
                onChange={(e) => setQuestion(e.target.value)}
                placeholder="Count review records per rating, sorted by rating."
              />
              <div className="ai-actions">
                <button
                  className="secondary"
                  disabled={planning || !question.trim()}
                  onClick={() => void generate()}
                >
                  <Sparkles size={16} />
                  {planning ? "Generating SQL…" : "Generate SQL"}
                </button>
                <small>{question.length}/2000</small>
              </div>
              {proposal && (
                <div className="proposal">
                  <div>
                    <Status state={proposal.status} />
                    <span>
                      {proposal.model} ·{" "}
                      {Math.round(proposal.milliseconds / 1000)} sec
                    </span>
                  </div>
                  <p>{proposal.message}</p>
                  {proposal.sql && <pre>{proposal.sql}</pre>}
                  {proposal.attempts.map((attempt) => (
                    <small key={attempt.number}>
                      Attempt {attempt.number}: {attempt.outcome} ·{" "}
                      {attempt.milliseconds} ms
                    </small>
                  ))}
                  {proposal.status === "READY" && proposal.sql && (
                    <button
                      className="primary"
                      onClick={() => chooseSql(proposal.sql!)}
                    >
                      Use SQL in editor <ArrowRight size={16} />
                    </button>
                  )}
                </div>
              )}
            </div>
          )}
          <div className="editor-toolbar">
            <div className="toolbar-actions">
              <button
                className="primary"
                disabled={busy || !sql.trim() || editorTab !== "sql"}
                onClick={() => void submit()}
              >
                <Play size={15} fill="currentColor" />
                {busy ? "Working…" : "Run query"}
              </button>
              <button
                className="secondary"
                disabled={busy || !sql.trim() || editorTab !== "sql"}
                onClick={() => void compare()}
              >
                <ArrowLeftRight size={16} /> Compare
              </button>
              {active && (
                <button
                  className="secondary cancel"
                  disabled={cancelling}
                  onClick={() => void cancel()}
                >
                  <Square size={14} />
                  {cancelling ? "Cancelling…" : "Cancel query"}
                </button>
              )}
            </div>
            <div className="toolbar-settings">
              <label>
                Mode
                <select
                  aria-label="Execution mode"
                  value={mode}
                  onChange={(e) => setMode(e.target.value as Mode)}
                >
                  <option value="OPTIMIZED">Optimized</option>
                  <option value="BASELINE">Baseline</option>
                </select>
              </label>
              <label>
                Timeout
                <select
                  aria-label="Query timeout"
                  value={timeout}
                  onChange={(e) => setQueryTimeout(Number(e.target.value))}
                >
                  {[5, 15, 30, 60].map((x) => (
                    <option key={x} value={x}>
                      {x}s
                    </option>
                  ))}
                  {![5, 15, 30, 60].includes(timeout) && (
                    <option value={timeout}>{timeout}s</option>
                  )}
                </select>
              </label>
            </div>
          </div>
        </section>
        <section className="output-card">
          <div className="output-heading">
            <div>
              <h2>Query output</h2>
              {job && <Status state={job.state} />}
            </div>
            <div>
              {job && (
                <span className="job-id" title={job.queryId}>
                  {job.queryId.slice(0, 8)} · {job.mode.toLowerCase()}
                </span>
              )}
              {selected && (
                <button
                  className="icon-button"
                  title="Refresh query"
                  aria-label="Refresh query"
                  onClick={() => setStatusRevision((n) => n + 1)}
                >
                  <RefreshCw size={15} />
                </button>
              )}
            </div>
          </div>
          <div className="tabs output-tabs">
            {(["results", "plan", "metrics", "compare"] as const).map((tab) => (
              <button
                key={tab}
                className={outputTab === tab ? "active" : ""}
                onClick={() => setOutputTab(tab)}
              >
                {
                  {
                    results: "Results",
                    plan: "Execution plan",
                    metrics: "Metrics",
                    compare: "Comparison",
                  }[tab]
                }
              </button>
            ))}
          </div>
          {job?.errorMessage && (
            <div className="error output-error" role="alert">
              {job.errorCode}: {job.errorMessage}
            </div>
          )}
          {outputTab === "results" &&
            (page && page.queryId === selected ? (
              <Results
                page={page}
                onOffset={(value) => {
                  setPage(null);
                  setOffset(value);
                }}
              />
            ) : (
              <EmptyOutput
                text={
                  active
                    ? "Query is running…"
                    : job?.state === "SUCCEEDED"
                      ? "Loading result page…"
                      : selected
                        ? "No result available"
                        : "Run a query to view results"
                }
              />
            ))}
          {outputTab === "plan" &&
            (plan && plan.queryId === selected ? (
              <PlanPanel view={plan} />
            ) : (
              <EmptyOutput text="Run a query to inspect its execution plan" />
            ))}
          {outputTab === "metrics" &&
            (plan?.metrics && plan.queryId === selected ? (
              <MetricsPanel metrics={plan.metrics} />
            ) : (
              <EmptyOutput text="Metrics appear after a successful execution" />
            ))}
          {outputTab === "compare" &&
            (comparison ? (
              <ComparisonPanel comparison={comparison} />
            ) : (
              <EmptyOutput text="Run Compare to measure both execution modes" />
            ))}
        </section>
        <History
          jobs={history}
          selected={selected}
          onSelect={selectHistory}
          onRefresh={refreshHistory}
        />
      </main>
      <footer className="statusbar">
        <span>
          <span className={`status-indicator ${health ? "live" : ""}`} />
          {health ? "Connected to coordinator" : "Coordinator unavailable"}
        </span>
        <span>
          {tables.length} relations ·{" "}
          {new Set(tables.map((t) => t.name.split(".")[0])).size} sources
        </span>
        <span className="shortcut">Ctrl + Enter to run</span>
        <span>Federate v0.1</span>
      </footer>
    </div>
  );
}
