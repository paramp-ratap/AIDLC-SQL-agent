-- Learning walkthrough: Metadata schema stores durable query jobs, result metadata and ordered serialized rows. Foreign keys and indexes support lifecycle integrity and retrieval.
CREATE TABLE IF NOT EXISTS query_jobs (
    id UUID PRIMARY KEY,
    sql_text TEXT NOT NULL CHECK (char_length(sql_text) BETWEEN 1 AND 8192),
    mode TEXT NOT NULL CHECK (mode IN ('BASELINE', 'OPTIMIZED')),
    timeout_seconds INTEGER NOT NULL CHECK (timeout_seconds BETWEEN 1 AND 60),
    idempotency_key VARCHAR(128) UNIQUE,
    state TEXT NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'CANCELLING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT', 'INTERRUPTED')),
    created_at TIMESTAMPTZ NOT NULL,
    deadline TIMESTAMPTZ NOT NULL,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    error_code TEXT,
    error_message TEXT,
    plan_json JSONB NOT NULL
);

CREATE INDEX IF NOT EXISTS query_jobs_queue_idx ON query_jobs (created_at, id) WHERE state = 'QUEUED';
CREATE INDEX IF NOT EXISTS query_jobs_recent_idx ON query_jobs (created_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS query_results (
    job_id UUID PRIMARY KEY REFERENCES query_jobs(id) ON DELETE CASCADE,
    columns_json JSONB NOT NULL,
    metrics_json JSONB NOT NULL,
    row_count INTEGER NOT NULL CHECK (row_count BETWEEN 0 AND 10000),
    payload_bytes BIGINT NOT NULL CHECK (payload_bytes BETWEEN 0 AND 16777216),
    sha256 CHAR(64) NOT NULL
);

CREATE TABLE IF NOT EXISTS query_result_rows (
    job_id UUID NOT NULL REFERENCES query_results(job_id) ON DELETE CASCADE,
    row_index INTEGER NOT NULL CHECK (row_index >= 0),
    row_json JSONB NOT NULL CHECK (jsonb_typeof(row_json) = 'array'),
    PRIMARY KEY (job_id, row_index)
);

-- Preserve older single-user jobs under the local primary account; all new inserts supply an owner.
ALTER TABLE query_jobs ADD COLUMN IF NOT EXISTS owner_id TEXT NOT NULL DEFAULT 'jainam';
ALTER TABLE query_jobs ALTER COLUMN owner_id DROP DEFAULT;
ALTER TABLE query_jobs DROP CONSTRAINT IF EXISTS query_jobs_idempotency_key_key;
CREATE UNIQUE INDEX IF NOT EXISTS query_jobs_owner_idempotency_idx ON query_jobs (owner_id, idempotency_key);
CREATE INDEX IF NOT EXISTS query_jobs_owner_recent_idx ON query_jobs (owner_id, created_at DESC, id DESC);

-- Shared-worker claims carry a monotonic attempt fence and a renewable lease.
ALTER TABLE query_jobs ADD COLUMN IF NOT EXISTS attempt INTEGER NOT NULL DEFAULT 0;
ALTER TABLE query_jobs ADD COLUMN IF NOT EXISTS lease_until TIMESTAMPTZ;

-- A retry replaces started_at. Preserve the first claim for queue latency.
ALTER TABLE query_jobs ADD COLUMN IF NOT EXISTS first_started_at TIMESTAMPTZ;
UPDATE query_jobs SET first_started_at=started_at
WHERE first_started_at IS NULL AND started_at IS NOT NULL AND attempt<=1;

-- Process liveness is tracked independently from job ownership and attempt leases.
CREATE TABLE IF NOT EXISTS execution_workers (
    worker_id UUID PRIMARY KEY,
    slots INTEGER NOT NULL CHECK (slots > 0),
    active_handles INTEGER NOT NULL CHECK (active_handles >= 0),
    last_heartbeat_at TIMESTAMPTZ NOT NULL,
    stopped_at TIMESTAMPTZ
);
