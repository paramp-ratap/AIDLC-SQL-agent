/* Learning walkthrough
 * PostgreSQL is the durable source of truth.
 * Transactions serialize admission, claim jobs and publish result rows together with successful lifecycle transitions.
 * Conditional updates prevent competing state changes from corrupting results.
 */
package io.github.jainam2808.fqe.jobs;

import io.github.jainam2808.fqe.sql.ScanPlanner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.Map;

import static io.github.jainam2808.fqe.jobs.JobException.Code;

/** PostgreSQL is the authoritative lifecycle and result store; every state change is conditional. */
public final class JobRepository {
    private static final String SELECT_JOB = "SELECT j.*, r.row_count FROM query_jobs j LEFT JOIN query_results r ON r.job_id=j.id";
    private static final RowMapper<QueryJob> JOB_MAPPER = (rs, number) -> new QueryJob(
            rs.getObject("id", UUID.class), rs.getString("sql_text"), ScanPlanner.Mode.valueOf(rs.getString("mode")),
            rs.getInt("timeout_seconds"), JobState.valueOf(rs.getString("state")), instant(rs, "created_at"),
            instant(rs, "deadline"), instant(rs, "started_at"), instant(rs, "finished_at"),
            rs.getString("error_code"), rs.getString("error_message"), rs.getObject("row_count", Integer.class));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private final int activeLimit, queuedLimit, retentionHours, dailyLimit;

    public JobRepository(JdbcTemplate jdbc, PlatformTransactionManager manager, JsonMapper json,
                         int activeLimit, int queuedLimit, int retentionHours, int dailyLimit) {
        if (activeLimit < 1 || queuedLimit < 1 || retentionHours < 0 || dailyLimit < 0
                || (dailyLimit > 0 && retentionHours > 0 && retentionHours < 24)) {
            throw new IllegalArgumentException("Invalid query resource limits");
        }
        this.jdbc = jdbc;
        transactions = new TransactionTemplate(manager);
        this.json = json;
        this.activeLimit = activeLimit;
        this.queuedLimit = queuedLimit;
        this.retentionHours = retentionHours;
        this.dailyLimit = dailyLimit;
    }

    int activeLimit() { return activeLimit; }

    public record Admission(QueryJob job, boolean replay) {
    }

    public record Capacity(int active, int queued, int activeLimit, int queuedLimit) {
    }

    public record PlanView(UUID queryId, JobState state, JsonNode plan, JsonNode metrics) {
    }

    public record ResultPage(UUID queryId, JsonNode columns, List<JsonNode> rows, int rowCount, int offset,
                             int limit, Integer nextOffset, long payloadBytes, String sha256) {
    }

    // Transaction boundary for quota, capacity and idempotency. The advisory transaction lock serializes competing admission decisions.
    public Admission admit(String owner, String sql, ScanPlanner.Mode mode, int timeout, String key, String planJson) {
        return transactions.execute(status -> {
            // Serialize count-and-insert across simultaneous HTTP submissions within this database.
            jdbc.queryForList("SELECT pg_advisory_xact_lock(?)", 19220402L);
            if (retentionHours > 0) {
                jdbc.update("DELETE FROM query_jobs WHERE finished_at < clock_timestamp() - (? * INTERVAL '1 hour')", retentionHours);
            }
            if (key != null) {
                var existing = jdbc.query(SELECT_JOB + " WHERE j.owner_id=? AND j.idempotency_key=?", JOB_MAPPER, owner, key).stream().findFirst();
                if (existing.isPresent()) {
                    QueryJob job = existing.get();
                    if (!job.sql().equals(sql) || job.mode() != mode || job.timeoutSeconds() != timeout) {
                        throw new JobException(Code.IDEMPOTENCY_CONFLICT, "Idempotency key was used for a different request");
                    }
                    return new Admission(job, true);
                }
            }
            expireQueued();
            if (dailyLimit > 0 && jdbc.queryForObject("SELECT COUNT(*) FROM query_jobs WHERE owner_id=? AND created_at >= clock_timestamp() - INTERVAL '24 hours'", Long.class, owner) >= dailyLimit) {
                throw new JobException(Code.QUEUE_FULL, "Daily query limit reached");
            }
            Capacity capacity = capacity();
            if (capacity.queued() >= queuedLimit || capacity.active() + capacity.queued() >= activeLimit + queuedLimit) {
                throw new JobException(Code.QUEUE_FULL, "Query admission queue is full");
            }
            UUID id = UUID.randomUUID();
            jdbc.update("""
                    WITH stamp AS (SELECT clock_timestamp() AS now)
                    INSERT INTO query_jobs(id,owner_id,sql_text,mode,timeout_seconds,idempotency_key,state,created_at,deadline,plan_json)
                    SELECT ?,?,?,?,?,?,'QUEUED',now,now+(? * INTERVAL '1 second'),CAST(? AS jsonb) FROM stamp
                    """, id, owner, sql, mode.name(), timeout, key, timeout, planJson);
            return new Admission(get(id), false);
        });
    }

    QueryJob get(UUID id) {
        return jdbc.query(SELECT_JOB + " WHERE j.id=?", JOB_MAPPER, id).stream().findFirst()
                .orElseThrow(() -> new JobException(Code.NOT_FOUND, "Query job not found"));
    }

    public QueryJob getOwned(String owner, UUID id) {
        return jdbc.query(SELECT_JOB + " WHERE j.id=? AND j.owner_id=?", JOB_MAPPER, id, owner).stream().findFirst()
                .orElseThrow(() -> new JobException(Code.NOT_FOUND, "Query job not found"));
    }

    public List<QueryJob> recent(String owner, int limit) {
        return jdbc.query(SELECT_JOB + " WHERE j.owner_id=? ORDER BY j.created_at DESC,j.id DESC LIMIT ?", JOB_MAPPER, owner, limit);
    }

    public Capacity capacity() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FILTER (WHERE state IN ('RUNNING','CANCELLING')) AS active,
                       COUNT(*) FILTER (WHERE state='QUEUED') AS queued FROM query_jobs
                """, (rs, number) -> new Capacity(rs.getInt("active"), rs.getInt("queued"), activeLimit, queuedLimit));
    }

    public record WorkerStatus(UUID workerId, int slots, int activeHandles, Instant lastHeartbeatAt, String status) { }

    void heartbeat(UUID workerId, int slots, int activeHandles) {
        jdbc.update("""
                INSERT INTO execution_workers(worker_id,slots,active_handles,last_heartbeat_at)
                VALUES (?,?,?,statement_timestamp())
                ON CONFLICT (worker_id) DO UPDATE
                SET active_handles=excluded.active_handles,last_heartbeat_at=excluded.last_heartbeat_at
                WHERE execution_workers.stopped_at IS NULL
                """, workerId, slots, activeHandles);
    }

    void stopWorker(UUID workerId) {
        jdbc.update("""
                UPDATE execution_workers SET stopped_at=statement_timestamp(),active_handles=0
                WHERE worker_id=?
                """, workerId);
    }

    void pruneWorkers() {
        jdbc.update("DELETE FROM execution_workers WHERE last_heartbeat_at < statement_timestamp()-interval '1 day'");
    }

    public List<WorkerStatus> workerHealth() {
        return jdbc.query("""
                SELECT worker_id,slots,active_handles,last_heartbeat_at,
                    CASE WHEN stopped_at IS NOT NULL THEN 'STOPPED'
                         WHEN last_heartbeat_at<=statement_timestamp()-interval '3 seconds' THEN 'STALE'
                         ELSE 'HEALTHY' END AS status
                FROM execution_workers
                WHERE last_heartbeat_at>=statement_timestamp()-interval '1 day'
                ORDER BY last_heartbeat_at DESC,worker_id LIMIT 100
                """, (rs, row) -> new WorkerStatus(rs.getObject("worker_id", UUID.class), rs.getInt("slots"),
                rs.getInt("active_handles"), instant(rs, "last_heartbeat_at"), rs.getString("status")));
    }

    public record WorkerMetrics(int sampleLimit, long jobs, long queueSamples, Long queueMedianMillis,
                                Long queueP95Millis, long retriedJobs, long failed, long timedOut,
                                long interrupted, long cancelled, long succeeded) { }

    public WorkerMetrics workerMetrics(String owner) {
        // Scope the window and all counts to the same snapshot of this caller's newest jobs.
        return jdbc.queryForObject("""
                WITH recent AS (
                    SELECT state, attempt, EXTRACT(EPOCH FROM (first_started_at-created_at))*1000 AS queue_ms
                    FROM query_jobs WHERE owner_id=? ORDER BY created_at DESC,id DESC LIMIT 100
                )
                SELECT count(*) AS jobs, count(queue_ms) AS queue_samples,
                    percentile_disc(0.5) WITHIN GROUP (ORDER BY queue_ms)::bigint AS queue_median,
                    percentile_disc(0.95) WITHIN GROUP (ORDER BY queue_ms)::bigint AS queue_p95,
                    count(*) FILTER (WHERE attempt>1) AS retried,
                    count(*) FILTER (WHERE state='FAILED') AS failed,
                    count(*) FILTER (WHERE state='TIMED_OUT') AS timed_out,
                    count(*) FILTER (WHERE state='INTERRUPTED') AS interrupted,
                    count(*) FILTER (WHERE state='CANCELLED') AS cancelled,
                    count(*) FILTER (WHERE state='SUCCEEDED') AS succeeded
                FROM recent
                """, (rs, row) -> new WorkerMetrics(100, rs.getLong("jobs"), rs.getLong("queue_samples"),
                rs.getObject("queue_median", Long.class), rs.getObject("queue_p95", Long.class),
                rs.getLong("retried"), rs.getLong("failed"), rs.getLong("timed_out"),
                rs.getLong("interrupted"), rs.getLong("cancelled"), rs.getLong("succeeded")), owner);
    }

    void expireQueued() {
        jdbc.update("""
                UPDATE query_jobs SET state='TIMED_OUT', finished_at=clock_timestamp(),
                    error_code='TIMED_OUT', error_message='Deadline expired in the queue'
                WHERE state='QUEUED' AND deadline<=clock_timestamp()
                """);
    }

    // A new claim increments the attempt number, so an older process cannot mutate it.
    record Claim(QueryJob job, int attempt) { }

    void expireRunning() {
        jdbc.update("""
                UPDATE query_jobs SET
                    state=CASE WHEN state='CANCELLING' THEN 'CANCELLED'
                               WHEN deadline<=statement_timestamp() THEN 'TIMED_OUT'
                               WHEN attempt<2 THEN 'QUEUED' ELSE 'INTERRUPTED' END,
                    finished_at=CASE WHEN state='RUNNING' AND deadline>statement_timestamp() AND attempt<2
                                     THEN NULL ELSE statement_timestamp() END,
                    started_at=CASE WHEN state='RUNNING' AND deadline>statement_timestamp() AND attempt<2
                                    THEN NULL ELSE started_at END,
                    error_code=CASE WHEN state='CANCELLING' THEN 'CANCELLED'
                                    WHEN deadline<=statement_timestamp() THEN 'TIMED_OUT'
                                    WHEN attempt<2 THEN NULL ELSE 'INTERRUPTED' END,
                    error_message=CASE WHEN state='RUNNING' AND deadline>statement_timestamp() AND attempt<2
                                       THEN NULL ELSE 'Worker lease expired' END,
                    lease_until=NULL
                WHERE state IN ('RUNNING','CANCELLING')
                  AND COALESCE(lease_until,deadline+interval '5 seconds')<=statement_timestamp()
                """);
    }

    Optional<Claim> claimNext(boolean shared) {
        return transactions.execute(status -> {
            if (shared) {
                jdbc.queryForList("SELECT pg_advisory_xact_lock(?)", 19220402L);
                if (capacity().active() >= activeLimit) return Optional.empty();
            }
            return jdbc.query("""
                UPDATE query_jobs SET state='RUNNING', started_at=statement_timestamp(), attempt=attempt+1,
                    first_started_at=COALESCE(first_started_at,statement_timestamp()),
                    lease_until=CASE WHEN ? THEN clock_timestamp()+interval '3 seconds' ELSE NULL END
                WHERE id=(SELECT id FROM query_jobs WHERE state='QUEUED' AND deadline>clock_timestamp()
                    ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING id,attempt
                """, (rs, number) -> Map.entry(rs.getObject("id", UUID.class), rs.getInt("attempt")), shared)
                    .stream().findFirst().map(row -> new Claim(get(row.getKey()), row.getValue()));
        });
    }

    boolean renew(UUID id, int attempt) {
        // Keep owning CANCELLING work while its source handles finish cleanup.
        return jdbc.query("""
                UPDATE query_jobs SET lease_until=clock_timestamp()+interval '3 seconds'
                WHERE id=? AND attempt=? AND state IN ('RUNNING','CANCELLING')
                  AND lease_until>clock_timestamp() AND deadline+interval '5 seconds'>clock_timestamp()
                RETURNING state
                """, (rs, number) -> rs.getString("state"), id, attempt).contains("RUNNING");
    }

    QueryJob cancel(String owner, UUID id) {
        jdbc.update("""
                UPDATE query_jobs SET
                    state=CASE WHEN state='QUEUED' THEN 'CANCELLED' ELSE 'CANCELLING' END,
                    finished_at=CASE WHEN state='QUEUED' THEN clock_timestamp() ELSE NULL END,
                    error_code=CASE WHEN state='QUEUED' THEN 'CANCELLED' ELSE NULL END,
                    error_message=CASE WHEN state='QUEUED' THEN 'Cancelled before execution' ELSE NULL END
                WHERE id=? AND owner_id=? AND state IN ('QUEUED','RUNNING')
                """, id, owner);
        return getOwned(owner, id);
    }

    // Fence first, then publish results in the same transaction. A failed insert also rolls back the state change.
    boolean succeed(UUID id, int attempt, ResultCodec.Payload payload) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            int changed = jdbc.update("""
                    UPDATE query_jobs SET state='SUCCEEDED',finished_at=clock_timestamp(),lease_until=NULL
                    WHERE id=? AND attempt=? AND state='RUNNING' AND deadline>clock_timestamp()
                      AND (lease_until IS NULL OR lease_until>clock_timestamp())
                    """, id, attempt);
            if (changed != 1) return false;
            jdbc.update("""
                    INSERT INTO query_results(job_id,columns_json,metrics_json,row_count,payload_bytes,sha256)
                    VALUES (?,CAST(? AS jsonb),CAST(? AS jsonb),?,?,?)
                    """, id, payload.columnsJson(), payload.metricsJson(), payload.rows().size(), payload.bytes(), payload.sha256());
            var indexed = new java.util.ArrayList<Object[]>(payload.rows().size());
            for (int i = 0; i < payload.rows().size(); i++) {
                indexed.add(new Object[]{id, i, payload.rows().get(i)});
            }
            for (int start = 0; start < indexed.size(); start += 250) {
                jdbc.batchUpdate("INSERT INTO query_result_rows(job_id,row_index,row_json) VALUES (?,?,CAST(? AS jsonb))",
                        indexed.subList(start, Math.min(start + 250, indexed.size())));
            }
            return true;
        }));
    }

    void fail(UUID id, int attempt, JobState outcome, String code, String message) {
        jdbc.update("""
                UPDATE query_jobs SET
                    state=CASE WHEN state='CANCELLING' THEN 'CANCELLED'
                          WHEN deadline<=clock_timestamp() THEN 'TIMED_OUT' ELSE ? END,
                    error_code=CASE WHEN state='CANCELLING' THEN 'CANCELLED'
                               WHEN deadline<=clock_timestamp() THEN 'TIMED_OUT' ELSE ? END,
                    error_message=CASE WHEN state='CANCELLING' THEN 'Cancelled after source cleanup'
                                  WHEN deadline<=clock_timestamp() THEN 'Query deadline exceeded' ELSE ? END,
                    finished_at=clock_timestamp(), lease_until=NULL
                WHERE id=? AND attempt=? AND state IN ('RUNNING','CANCELLING')
                  AND (lease_until IS NULL OR lease_until>clock_timestamp())
                """, outcome.name(), code, message, id, attempt);
    }

    // A new coordinator marks unfinished jobs after acquiring its session lease. Completed results remain durable.
    public int recoverInterrupted() {
        return jdbc.update("""
                UPDATE query_jobs SET state='INTERRUPTED',finished_at=clock_timestamp(),
                    error_code='INTERRUPTED',error_message='Previous coordinator stopped before completion; submit a new query'
                WHERE state IN ('QUEUED','RUNNING','CANCELLING')
                """);
    }

    public PlanView plan(String owner, UUID id) {
        return jdbc.query("""
                SELECT j.state,j.plan_json::text AS plan,r.metrics_json::text AS metrics
                FROM query_jobs j LEFT JOIN query_results r ON r.job_id=j.id WHERE j.id=? AND j.owner_id=?
                """, (rs, number) -> new PlanView(id, JobState.valueOf(rs.getString("state")),
                json.readTree(rs.getString("plan")), rs.getString("metrics") == null ? null : json.readTree(rs.getString("metrics"))), id, owner)
                .stream().findFirst().orElseThrow(() -> new JobException(Code.NOT_FOUND, "Query job not found"));
    }

    // Owner-checked pagination reads only the requested slice while retaining the fingerprint for the complete ordered result.
    public ResultPage results(String owner, UUID id, int offset, int limit) {
        QueryJob job = getOwned(owner, id);
        if (job.state() != JobState.SUCCEEDED) {
            throw new JobException(Code.RESULT_NOT_READY, "Query has no completed result");
        }
        var metadata = jdbc.queryForObject("""
                SELECT columns_json::text AS columns,row_count,payload_bytes,sha256 FROM query_results WHERE job_id=?
                """, (rs, number) -> new ResultPage(id, json.readTree(rs.getString("columns")), List.of(), rs.getInt("row_count"),
                offset, limit, null, rs.getLong("payload_bytes"), rs.getString("sha256")), id);
        List<JsonNode> rows = jdbc.query("""
                SELECT row_json::text AS row FROM query_result_rows WHERE job_id=? AND row_index>=?
                ORDER BY row_index LIMIT ?
                """, (rs, number) -> json.readTree(rs.getString("row")), id, offset, limit);
        Integer next = (long) offset + rows.size() < metadata.rowCount() ? offset + rows.size() : null;
        return new ResultPage(id, metadata.columns(), rows, metadata.rowCount(), offset, limit, next,
                metadata.payloadBytes(), metadata.sha256());
    }

    private static Instant instant(ResultSet result, String column) throws SQLException {
        OffsetDateTime value = result.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
