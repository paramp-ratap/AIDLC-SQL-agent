// Learning walkthrough: Presentation components receive data and callbacks as props. Catalog and History keep local filter state, while Results, PlanPanel and ComparisonPanel render actual server data. The parent controls selected jobs and fetching.
import { useState } from "react";
import {
  ArrowDownToLine,
  ArrowLeftRight,
  ArrowRight,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  ChevronUp,
  Clock,
  Database,
  FileCode,
  GitBranch,
  Layers,
  Search,
  Table2,
} from "lucide-react";
import {
  type Job,
  type Metrics,
  type PlanView,
  type ResultPage,
  type Table,
  number,
  total,
} from "./api";

export function Status({ state }: { state: string }) {
  return (
    <span className={`status ${state.toLowerCase()}`}>
      <span className="status-dot" />
      {state.toLowerCase().replaceAll("_", " ")}
    </span>
  );
}

export function Catalog({
  tables,
  loading,
  onPreview,
}: {
  tables: Table[];
  loading: boolean;
  onPreview: (table: Table) => void;
}) {
  const [search, setSearch] = useState("");
  const [expanded, setExpanded] = useState<string[]>([]);
  const visible = tables.filter((t) =>
    `${t.name} ${t.backend} ${t.columns.map((c) => c.name).join(" ")}`
      .toLowerCase()
      .includes(search.toLowerCase()),
  );
  const groups = Array.from(new Set(visible.map((t) => t.name.split(".")[0])));
  return (
    <>
      <div className="sidebar-heading">
        <Database size={17} />
        <h2>Sources</h2>
        <span className="sidebar-count">{tables.length}</span>
      </div>
      <label className="search">
        <Search size={15} />
        <input
          placeholder="Find a table or column"
          aria-label="Search catalog"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
        />
      </label>
      <div className="catalog" aria-label="Database catalog">
        {loading && <p className="sidebar-empty">Discovering schemas…</p>}
        {!loading && !visible.length && (
          <p className="sidebar-empty">No matching tables.</p>
        )}
        {groups.map((source) => (
          <div className="source-group" key={source}>
            <div className="source-name">
              <span
                className={`source-symbol ${visible.find((t) => t.name.startsWith(source + "."))?.backend.toLowerCase()}`}
              >
                <Database size={14} />
              </span>
              <span>{source}</span>
              <span className="source-kind">
                {visible.find((t) => t.name.startsWith(source + "."))?.backend}
              </span>
            </div>
            {visible
              .filter((t) => t.name.startsWith(source + "."))
              .map((table) => {
                const open = expanded.includes(table.name);
                return (
                  <div className="catalog-table" key={table.name}>
                    <button
                      className="tree-table"
                      onClick={() =>
                        setExpanded((list) =>
                          open
                            ? list.filter((n) => n !== table.name)
                            : [...list, table.name],
                        )
                      }
                      aria-expanded={open}
                      title={table.name}
                    >
                      {open ? (
                        <ChevronDown size={13} />
                      ) : (
                        <ChevronRight size={13} />
                      )}
                      <Table2 size={14} />
                      <span>{table.name.split(".").slice(1).join(".")}</span>
                    </button>
                    {open && (
                      <div className="tree-columns">
                        {table.columns.map((column) => (
                          <div className="column" key={column.name}>
                            <span>
                              {column.name}
                              {column.nullable && <sup>?</sup>}
                            </span>
                            <small>{column.javaType}</small>
                          </div>
                        ))}
                        <button
                          className="preview-table"
                          onClick={() => onPreview(table)}
                        >
                          Preview query <ArrowRight size={13} />
                        </button>
                      </div>
                    )}
                  </div>
                );
              })}
          </div>
        ))}
      </div>
    </>
  );
}

export function History({
  jobs,
  selected,
  onSelect,
  onRefresh,
}: {
  jobs: Job[];
  selected: string | null;
  onSelect: (job: Job) => void;
  onRefresh: () => void;
}) {
  const [filter, setFilter] = useState("");
  const visible = jobs.filter(job => `${job.sql} ${job.state} ${job.mode}`.toLowerCase().includes(filter.toLowerCase()));
  return (
    <section className="history">
      <div className="section-heading">
        <div>
          <Clock size={16} />
          <h2>Recent queries</h2>
        </div>
        <button className="text-button" onClick={onRefresh}>
          Refresh
        </button>
      </div>
      {jobs.length > 0 && <label className="history-search"><Search size={15} /><input aria-label="Filter query history" placeholder="Filter SQL, status or mode" value={filter} onChange={e => setFilter(e.target.value)} /></label>}
      {jobs.length === 0 ? (
        <p className="empty-small">Your submitted queries will appear here.</p>
      ) : visible.length === 0 ? (
        <p className="empty-small">No matching queries.</p>
      ) : (
        <div className="history-list">
          {visible.map((job) => (
            <button
              key={job.queryId}
              className={`history-row ${selected === job.queryId ? "selected" : ""}`}
              onClick={() => onSelect(job)}
            >
              <span className="history-sql">
                <FileCode size={14} />
                <span>{job.sql.replace(/\s+/g, " ")}</span>
              </span>
              <span className="history-mode">{job.mode.toLowerCase()}</span>
              <Status state={job.state} />
              <time>
                {new Date(job.createdAt).toLocaleString(undefined, {
                  month: "short",
                  day: "numeric",
                  hour: "2-digit",
                  minute: "2-digit",
                })}
              </time>
            </button>
          ))}
        </div>
      )}
    </section>
  );
}

export function Results({
  page,
  onOffset,
}: {
  page: ResultPage;
  onOffset: (offset: number) => void;
}) {
  return (
    <>
      <div className="result-meta">
        <span>
          <strong>{number(page.rowCount)}</strong> rows · {page.columns.length}{" "}
          columns
        </span>
        <span>{number(page.payloadBytes)} bytes stored</span>
      </div>
      <div className="grid-scroll">
        <table className="data-grid">
          <thead>
            <tr>
              <th className="row-index">#</th>
              {page.columns.map((column, i) => (
                <th key={i}>
                  <span>{column.name}</span>
                  <small>{column.type}</small>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {page.rows.map((row, i) => (
              <tr key={i}>
                <td className="row-index">{page.offset + i + 1}</td>
                {row.map((cell, j) => (
                  <td
                    key={j}
                    className={
                      cell == null
                        ? "null-cell"
                        : ["INT64", "DECIMAL"].includes(page.columns[j]?.type)
                          ? "numeric-cell"
                          : ""
                    }
                  >
                    {cell == null ? "NULL" : String(cell)}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
        {!page.rows.length && (
          <p className="empty-small">The query returned no matching rows.</p>
        )}
      </div>
      <div className="pagination">
        <span>
          {page.rowCount
            ? `${number(page.offset + 1)}–${number(page.offset + page.rows.length)} of ${number(page.rowCount)}`
            : "0 rows"}
        </span>
        <div>
          <button
            className="icon-button"
            aria-label="Previous page"
            disabled={page.offset === 0}
            onClick={() => onOffset(Math.max(0, page.offset - page.limit))}
          >
            <ChevronLeft size={17} />
          </button>
          <button
            className="icon-button"
            aria-label="Next page"
            disabled={page.nextOffset == null}
            onClick={() => page.nextOffset != null && onOffset(page.nextOffset)}
          >
            <ChevronRight size={17} />
          </button>
        </div>
      </div>
    </>
  );
}

export function PlanPanel({ view }: { view: PlanView }) {
  const plan = view.plan;
  return (
    <div className="plan-content">
      <div className="plan-flow">
        <div>
          <Database size={18} />
          <strong>Source scans</strong>
          <small>{plan.scans.length} relations</small>
        </div>
        <ArrowRight size={17} />
        <div>
          <GitBranch size={18} />
          <strong>Coordinator</strong>
          <small>
            {plan.joins.length} joins · {plan.filters.length} filters
          </small>
        </div>
        <ArrowRight size={17} />
        <div>
          <Layers size={18} />
          <strong>
            {plan.aggregates.length ? "Aggregation" : "Projection"}
          </strong>
          <small>
            {plan.aggregates.length || plan.columns.length}{" "}
            {plan.aggregates.length ? "functions" : "columns"}
          </small>
        </div>
      </div>
      <div className="scan-list">
        {plan.scans.map((scan) => (
          <article className="scan" key={scan.table}>
            <h3>
              <Database size={15} />
              {scan.table}
            </h3>
            {view.metrics && <p className="scan-transfer">{number(view.metrics.fetchedRows[scan.table] ?? 0)} rows · {number(view.metrics.fetchedCells[scan.table] ?? 0)} cells transferred</p>}
            <p className="label">Projected columns</p>
            <div className="tags">
              {scan.fields.map((field) => (
                <code key={field}>{field}</code>
              ))}
            </div>
            <p className="label">Pushed predicates</p>
            {scan.pushedPredicates.length ? (
              <ul>
                {scan.pushedPredicates.map((p, i) => (
                  <li key={i}>
                    <code>{p}</code>
                  </li>
                ))}
              </ul>
            ) : (
              <p className="muted">None</p>
            )}
          </article>
        ))}
      </div>
      <dl className="plan-details">
        {[
          ["Joins", plan.joins],
          ["Filters", plan.filters],
          ["Group by", plan.groupBy],
          ["Aggregates", plan.aggregates],
          ["Having", plan.having],
          ["Order by", plan.orderBy],
        ]
          .filter(([, values]) => (values as string[]).length > 0)
          .map(([label, values]) => (
            <div key={String(label)}>
              <dt>{label}</dt>
              <dd>{(values as string[]).join(" · ")}</dd>
            </div>
          ))}
        <div>
          <dt>Partitioned execution</dt>
          <dd>{plan.partitioned ? "Enabled" : "No"}</dd>
        </div>
        <div>
          <dt>Limit</dt>
          <dd>{plan.limit ?? "None"}</dd>
        </div>
      </dl>
    </div>
  );
}

function MetricCard({
  label,
  value,
  unit,
}: {
  label: string;
  value: number;
  unit?: string;
}) {
  return (
    <div className="metric-card">
      <span>{label}</span>
      <strong>
        {number(value)} <small>{unit}</small>
      </strong>
    </div>
  );
}
export function MetricsPanel({ metrics }: { metrics: Metrics }) {
  const [details, setDetails] = useState(false);
  return (
    <div className="metrics-content">
      <div className="metrics-grid">
        <MetricCard
          label="Engine total"
          value={metrics.engineTotalMillis}
          unit="ms"
        />
        <MetricCard label="Source rows" value={total(metrics.fetchedRows)} />
        <MetricCard label="Source cells" value={total(metrics.fetchedCells)} />
        <MetricCard
          label="Queue wait"
          value={metrics.engineQueueMillis}
          unit="ms"
        />
      </div>
      <h3>Source transfer</h3>
      <table className="detail-table">
        <thead>
          <tr>
            <th>Relation</th>
            <th>Rows</th>
            <th>Cells</th>
          </tr>
        </thead>
        <tbody>
          {Object.entries(metrics.fetchedRows).map(([table, rows]) => (
            <tr key={table}>
              <td>{table}</td>
              <td>{number(rows)}</td>
              <td>{number(metrics.fetchedCells[table])}</td>
            </tr>
          ))}
        </tbody>
      </table>
      {metrics.aggregation && (
        <div className="metric-note">
          Aggregation: {number(metrics.aggregation.inputRows)} input rows →{" "}
          {number(metrics.aggregation.groups)} groups ·{" "}
          {number(metrics.aggregation.peakStateAccountedBytes)} bytes peak
          accounted state
        </div>
      )}
      <button
        className="text-button metric-toggle"
        onClick={() => setDetails(!details)}
      >
        {details ? <ChevronUp size={15} /> : <ChevronDown size={15} />} Detailed
        engine metrics
      </button>
      {details && (
        <pre className="raw-metrics">{JSON.stringify(metrics, null, 2)}</pre>
      )}
    </div>
  );
}

export type Comparison = {
  baseline: Metrics;
  optimized: Metrics;
  equal: boolean;
  baselineId: string;
  optimizedId: string;
};
export function ComparisonPanel({ comparison }: { comparison: Comparison }) {
  const { baseline, optimized, equal } = comparison;
  const rows = [
    {
      label: "Engine total (ms)",
      baseline: baseline.engineTotalMillis,
      optimized: optimized.engineTotalMillis,
    },
    {
      label: "Source rows",
      baseline: total(baseline.fetchedRows),
      optimized: total(optimized.fetchedRows),
    },
    {
      label: "Source cells",
      baseline: total(baseline.fetchedCells),
      optimized: total(optimized.fetchedCells),
    },
  ];
  return (
    <div className="compare-content">
      <div className={`compare-message ${equal ? "" : "compare-mismatch"}`}>
        <ArrowLeftRight size={18} />
        <strong>
          {equal
            ? "Exact ordered result digests match"
            : "Result digests differ"}
        </strong>
        <span>Two separate executions of the same SQL and timeout.</span>
      </div>
      {rows.map((row) => (
        <div className="compare-row" key={row.label}>
          <span>{row.label}{row.baseline > 0 && (
            <small className="compare-change">{Math.abs(Math.round((row.baseline - row.optimized) / row.baseline * 100))}% {row.optimized <= row.baseline ? "lower" : "higher"}</small>
          )}</span>
          <div className="bars">
            <div>
              <span>Baseline</span>
              <i
                style={{
                  width: `${(row.baseline / Math.max(row.baseline, row.optimized, 1)) * 100}%`,
                }}
              />
              <b>{number(row.baseline)}</b>
            </div>
            <div>
              <span>Optimized</span>
              <i
                className="optimized-bar"
                style={{
                  width: `${(row.optimized / Math.max(row.baseline, row.optimized, 1)) * 100}%`,
                }}
              />
              <b>{number(row.optimized)}</b>
            </div>
          </div>
        </div>
      ))}
      <p className="muted">
        Baseline job {comparison.baselineId.slice(0, 8)} · optimized job{" "}
        {comparison.optimizedId.slice(0, 8)}. Single paired observation. Use
        repeated benchmark runs for stable latency conclusions.
      </p>
    </div>
  );
}

export function EmptyOutput({ text }: { text: string }) {
  return (
    <div className="empty-output">
      <span className="empty-icon">
        <ArrowDownToLine size={25} />
      </span>
      <strong>{text}</strong>
    </div>
  );
}
