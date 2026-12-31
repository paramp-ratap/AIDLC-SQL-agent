// Learning walkthrough: The typed HTTP boundary between React and Spring. TypeScript types describe JSON responses, and the API client centralizes bearer authentication and HTTP error decoding. Inspect the methods in the order the workbench calls them.
export type Mode = "BASELINE" | "OPTIMIZED";
export type State =
  | "QUEUED"
  | "RUNNING"
  | "CANCELLING"
  | "SUCCEEDED"
  | "FAILED"
  | "CANCELLED"
  | "TIMED_OUT"
  | "INTERRUPTED";
export const terminal = (state: State) =>
  !["QUEUED", "RUNNING", "CANCELLING"].includes(state);
export type Column = { name: string; javaType: string; nullable: boolean };
export type Table = {
  name: string;
  backend: string;
  columns: Column[];
  partitioned: boolean;
};
export type Job = {
  queryId: string;
  sql: string;
  mode: Mode;
  timeoutSeconds: number;
  state: State;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  errorCode: string | null;
  errorMessage: string | null;
  rowCount: number | null;
};
export type Scan = {
  table: string;
  fields: string[];
  pushedPredicates: string[];
};
export type Plan = {
  columns: { name: string; type: string }[];
  joins: string[];
  filters: string[];
  orderBy: string[];
  limit: number | null;
  partitioned: boolean;
  scans: Scan[];
  groupBy: string[];
  aggregates: string[];
  having: string[];
};
export type Metrics = {
  fetchedRows: Record<string, number>;
  fetchedCells: Record<string, number>;
  intermediateRows: number;
  accountedRowBytes: number;
  engineQueueMillis: number;
  engineExecutionMillis: number;
  engineTotalMillis: number;
  partitions: Record<string, number> | null;
  aggregation: {
    groups: number;
    inputRows: number;
    peakStateAccountedBytes: number;
  } | null;
};
export type PlanView = {
  queryId: string;
  state: State;
  plan: Plan;
  metrics: Metrics | null;
};
export type Cell = string | boolean | null;
export type ResultPage = {
  queryId: string;
  columns: { name: string; type: string }[];
  rows: Cell[][];
  rowCount: number;
  offset: number;
  limit: number;
  nextOffset: number | null;
  payloadBytes: number;
  sha256: string;
};
export type Proposal = {
  status: "READY" | "CLARIFICATION_REQUIRED" | "REJECTED";
  model: string;
  sql: string | null;
  message: string;
  sources: string[];
  attempts: {
    number: number;
    outcome: string;
    detail: string;
    milliseconds: number;
    promptTokens: number;
    outputTokens: number;
  }[];
  milliseconds: number;
};
export type Health = {
  status: string;
  capacity: {
    active: number;
    queued: number;
    activeLimit: number;
    queuedLimit: number;
  };
};
export type Submission = {
  queryId: string;
  state: State;
  statusUrl: string;
  replay: boolean;
};

export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
  ) {
    super(message);
  }
}

export class Api {
  constructor(private token: string) {}
  private async request<T>(path: string, init: RequestInit = {}): Promise<T> {
    const response = await fetch(`/v1${path}`, {
      ...init,
      headers: {
        Authorization: `Bearer ${this.token}`,
        ...(init.body ? { "Content-Type": "application/json" } : {}),
        ...init.headers,
      },
      cache: "no-store",
    });
    if (!response.ok) {
      const failure = (await response.json().catch(() => ({}))) as {
        code?: string;
        message?: string;
      };
      throw new ApiError(
        response.status,
        failure.code ?? "HTTP_ERROR",
        failure.message ?? `Request failed (${response.status})`,
      );
    }
    return response.json() as Promise<T>;
  }
  me(signal?: AbortSignal) {
    return this.request<{ user: string }>("/me", { signal });
  }
  catalog(signal?: AbortSignal) {
    return this.request<Table[]>("/catalog", { signal });
  }
  health(signal?: AbortSignal) {
    return this.request<Health>("/health", { signal });
  }
  history(signal?: AbortSignal) {
    return this.request<Job[]>("/queries?limit=30", { signal });
  }
  submit(
    sql: string,
    mode: Mode,
    timeoutSeconds: number,
    key: string,
    signal?: AbortSignal,
  ) {
    return this.request<Submission>("/queries", {
      method: "POST",
      body: JSON.stringify({ sql, mode, timeoutSeconds }),
      headers: { "Idempotency-Key": key },
      signal,
    });
  }
  status(id: string, signal?: AbortSignal) {
    return this.request<Job>(`/queries/${id}`, { signal });
  }
  plan(id: string, signal?: AbortSignal) {
    return this.request<PlanView>(`/queries/${id}/plan`, { signal });
  }
  results(id: string, offset: number, signal?: AbortSignal) {
    return this.request<ResultPage>(
      `/queries/${id}/results?limit=50&offset=${offset}`,
      { signal },
    );
  }
  cancel(id: string, signal?: AbortSignal) {
    return this.request<Job>(`/queries/${id}/cancel`, {
      method: "POST",
      signal,
    });
  }
  propose(question: string, signal?: AbortSignal) {
    return this.request<Proposal>("/agent/plan", {
      method: "POST",
      body: JSON.stringify({ question }),
      signal,
    });
  }
}
export const message = (error: unknown) =>
  error instanceof ApiError
    ? `${error.code}: ${error.message}`
    : error instanceof Error
      ? error.message
      : String(error);
export const number = (n: number | null | undefined) =>
  n == null ? "—" : n.toLocaleString("en-US");
export const total = (values: Record<string, number>) =>
  Object.values(values).reduce((sum, value) => sum + value, 0);
