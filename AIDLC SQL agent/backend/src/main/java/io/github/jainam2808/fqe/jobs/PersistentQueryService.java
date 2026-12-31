/* Learning walkthrough
 * Coordinates durable admission, worker claiming, engine execution and result publication.
 * A dedicated lease protects startup recovery; cancellation and failure paths must eventually release the worker.
 */
package io.github.jainam2808.fqe.jobs;

import io.github.jainam2808.fqe.catalog.SourceCatalog;
import io.github.jainam2808.fqe.execution.QueryLimitExceededException;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.execution.QueryStoppedException;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SqlPlanner;
import io.github.jainam2808.fqe.sql.SqlValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Durable admission and lifecycle orchestration layered over the existing bounded engine. */
public final class PersistentQueryService implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(PersistentQueryService.class);
    private final JobRepository repository;
    private final QueryService engine;
    private final DataSource dataSource;
    private final ResultCodec codec;
    private final SqlPlanner planner;
    private final ConcurrentHashMap<JobRepository.Claim, QueryService.Handle> running = new ConcurrentHashMap<>();
    private final ExecutorService workers;
    private final ScheduledExecutorService heartbeat;
    private final UUID workerId;
    private final int idlePollMillis;
    private final boolean shared;
    private final int workerCount;
    private final Object wakeup = new Object();
    private volatile boolean closing;
    private CoordinatorLease lease;

    public PersistentQueryService(JobRepository repository, QueryService engine, DataSource dataSource, JsonMapper json, SourceCatalog catalog, int idlePollMillis, boolean shared, int localWorkers) {
        if (idlePollMillis < 100 || idlePollMillis > 10000) throw new IllegalArgumentException("Invalid metadata polling interval");
        this.idlePollMillis = idlePollMillis;
        this.shared = shared;
        this.workerCount = localWorkers == -1 ? repository.activeLimit() : localWorkers;
        if (workerCount < 0 || workerCount > repository.activeLimit() || (!shared && workerCount == 0)) {
            throw new IllegalArgumentException("Local workers must be within the active query limit; zero requires shared mode");
        }
        this.workerId = workerCount == 0 ? null : UUID.randomUUID();
        this.heartbeat = workerId == null ? null : Executors.newSingleThreadScheduledExecutor(
                task -> new Thread(task, "fqe-worker-heartbeat"));
        this.repository = repository;
        this.engine = engine;
        this.dataSource = dataSource;
        this.codec = new ResultCodec(json);
        this.planner = new SqlPlanner(catalog);
        AtomicInteger ids = new AtomicInteger();
        workers = Executors.newFixedThreadPool(Math.max(1, workerCount),
                task -> new Thread(task, "fqe-durable-worker-" + ids.incrementAndGet()));
    }

    // Exclusive mode can recover every unfinished job. Shared participants leave other processes' jobs alone.
    public void start() throws SQLException {
        lease = CoordinatorLease.acquire(dataSource, shared);
        try {
            if (!shared) {
                int interrupted = repository.recoverInterrupted();
                LOG.info("Recovered {} interrupted query jobs", interrupted);
            }
            if (heartbeat != null) {
                repository.pruneWorkers();
                sendHeartbeat();
                heartbeat.scheduleWithFixedDelay(this::sendHeartbeat, 1, 1, TimeUnit.SECONDS);
            }
            for (int i = 0; i < workerCount; i++) {
                workers.execute(this::work);
            }
        } catch (RuntimeException failure) {
            workers.shutdownNow();
            if (heartbeat != null) heartbeat.shutdownNow();
            lease.close();
            throw failure;
        }
    }

    public UUID workerId() {
        return workerId;
    }

    // A distinct scheduler can report while source threads are blocked.
    private void sendHeartbeat() {
        try {
            repository.heartbeat(workerId, workerCount, running.size());
        } catch (DataAccessException unavailable) {
            LOG.debug("Worker heartbeat write failed", unavailable);
        }
    }

    public JobRepository.Admission submit(String owner, String sql, ScanPlanner.Mode mode, int timeoutSeconds, String idempotencyKey) {
        if (closing) {
            throw new JobException(JobException.Code.SERVICE_UNAVAILABLE, "Query coordinator is stopping");
        }
        if (timeoutSeconds < 1 || timeoutSeconds > 60) {
            throw new IllegalArgumentException("timeoutSeconds must be between 1 and 60");
        }
        if (idempotencyKey != null && !idempotencyKey.matches("[A-Za-z0-9_.:-]{1,128}")) {
            throw new IllegalArgumentException("Invalid Idempotency-Key (1–128 identifier characters)");
        }
        var plan = planner.plan(sql);
        var accepted = repository.admit(owner, sql, mode, timeoutSeconds, idempotencyKey, codec.explain(plan, mode));
        signal();
        return accepted;
    }

    public QueryJob cancel(String owner, UUID id) {
        QueryJob job = repository.cancel(owner, id);
        if (job.state() == JobState.CANCELLING) {
            running.forEach((claim, handle) -> {
                if (claim.job().queryId().equals(id)) handle.cancel();
            });
        }
        signal();
        return job;
    }

    // Each durable worker repeatedly claims eligible work and backs off when the metadata queue is empty or temporarily unavailable.
    private void work() {
        while (!closing) {
            try {
                repository.expireQueued();
                if (shared) repository.expireRunning();
                var job = repository.claimNext(shared);
                if (job.isPresent()) {
                    execute(job.get());
                } else {
                    pause(idlePollMillis);
                }
            } catch (DataAccessException failure) {
                LOG.warn("Metadata queue temporarily unavailable");
                pause(500);
            }
        }
    }

    // Translate the persisted deadline to remaining execution time, wait for the engine handle, and publish the terminal outcome.
    private void execute(JobRepository.Claim claim) {
        QueryJob job = claim.job();
        int attempt = claim.attempt();
        UUID id = job.queryId();
        QueryService.Handle handle = null;
        try {
            if (closing || job.state() == JobState.CANCELLING) {
                fail(id, attempt, JobState.INTERRUPTED, "INTERRUPTED", "Coordinator stopped before execution");
                return;
            }
            var plan = planner.plan(job.sql());
            Duration remaining = Duration.between(Instant.now(), job.deadline());
            if (remaining.isZero() || remaining.isNegative()) {
                fail(id, attempt, JobState.TIMED_OUT, "TIMED_OUT", "Query deadline exceeded");
                return;
            }
            if (remaining.compareTo(Duration.ofSeconds(60)) > 0) {
                remaining = Duration.ofSeconds(60);
            }
            handle = engine.submit(plan, job.mode(), remaining);
            running.put(claim, handle);
            // Cancellation can win after the claim but before the in-memory handle is registered.
            if (closing || (shared ? !repository.renew(id, attempt) : repository.get(id).state() == JobState.CANCELLING)) {
                handle.cancel();
            }
            var result = awaitResult(id, attempt, handle);
            if (closing || !repository.succeed(id, attempt, codec.encode(plan, result, handle.timing()))) {
                fail(id, attempt, JobState.INTERRUPTED, "INTERRUPTED", "Result publication did not win the lifecycle transition");
            }
        } catch (ExecutionException failure) {
            classify(id, attempt, failure.getCause());
        } catch (InterruptedException failure) {
            if (handle != null) {
                cancelAndWait(handle);
            }
            fail(id, attempt, JobState.INTERRUPTED, "INTERRUPTED", "Query worker was interrupted");
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            if (handle != null && !handle.isDone()) {
                cancelAndWait(handle);
            }
            classify(id, attempt, failure);
        } finally {
            running.remove(claim);
        }
    }

    private io.github.jainam2808.fqe.execution.QueryExecutor.Result awaitResult(UUID id, int attempt, QueryService.Handle handle)
            throws InterruptedException, ExecutionException {
        if (!shared) return handle.await();
        // The cancellation request can arrive at a different process.
        while (true) {
            try {
                return handle.await(Duration.ofMillis(250));
            } catch (TimeoutException waiting) {
                if (!repository.renew(id, attempt)) handle.cancel();
            }
        }
    }

    private static void cancelAndWait(QueryService.Handle handle) {
        handle.cancel();
        boolean interrupted = false;
        while (true) {
            try {
                handle.await();
                break;
            } catch (ExecutionException done) {
                break;
            } catch (InterruptedException retry) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private void classify(UUID id, int attempt, Throwable failure) {
        if (failure instanceof QueryStoppedException stopped) {
            if (stopped.reason() == QueryStoppedException.Reason.TIMED_OUT) {
                fail(id, attempt, JobState.TIMED_OUT, "TIMED_OUT", "Query deadline exceeded");
            } else if (closing || stopped.reason() == QueryStoppedException.Reason.SHUTDOWN) {
                fail(id, attempt, JobState.INTERRUPTED, "INTERRUPTED", "Coordinator stopped during execution");
            } else if (stopped.reason() == QueryStoppedException.Reason.CANCELLED) {
                fail(id, attempt, JobState.CANCELLED, "CANCELLED", "Query was cancelled");
            } else {
                fail(id, attempt, JobState.FAILED, "SOURCE_FAILURE", "A sibling source operation failed");
            }
        } else if (failure instanceof QueryLimitExceededException) {
            fail(id, attempt, JobState.FAILED, "RESOURCE_LIMIT", "Query exceeded its configured resource limit");
        } else if (failure instanceof SqlValidationException) {
            fail(id, attempt, JobState.FAILED, "INVALID_SQL", "Query is outside the supported execution subset");
        } else if (failure instanceof SQLException) {
            fail(id, attempt, JobState.FAILED, "SOURCE_FAILURE", "A source database operation failed");
        } else if (failure instanceof DataAccessException) {
            fail(id, attempt, JobState.FAILED, "METADATA_FAILURE", "Result persistence failed");
        } else {
            LOG.warn("Query {} failed with {}", id, failure.getClass().getSimpleName());
            fail(id, attempt, JobState.FAILED, "EXECUTION_FAILURE", "Query execution failed");
        }
    }

    // Keep the worker occupied while metadata is unavailable so a transient persistence failure does not silently free an unresolved job slot.
    private void fail(UUID id, int attempt, JobState state, String code, String message) {
        // Keep this worker occupied until a transient metadata outage recovers; never rerun source scans.
        while (true) {
            try {
                repository.fail(id, attempt, state, code, message);
                return;
            } catch (DataAccessException unavailable) {
                if (closing) return;
                pause(500);
            }
        }
    }

    private void signal() {
        synchronized (wakeup) {
            wakeup.notifyAll();
        }
    }

    private void pause(long milliseconds) {
        synchronized (wakeup) {
            if (closing) return;
            try {
                wakeup.wait(milliseconds);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void close() throws Exception {
        closing = true;
        if (heartbeat != null) heartbeat.shutdownNow();
        signal();
        running.values().forEach(QueryService.Handle::cancel);
        workers.shutdown();
        if (!workers.awaitTermination(15, TimeUnit.SECONDS)) {
            workers.shutdownNow();
            engine.close();
        }
        if (!workers.awaitTermination(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Durable workers did not stop; coordinator lease remains held until process shutdown");
        }
        try {
            if (workerId != null && lease != null) {
                try {
                    repository.stopWorker(workerId);
                } catch (DataAccessException unavailable) {
                    LOG.debug("Worker stop could not be recorded; heartbeat will expire", unavailable);
                }
            }
            if (!shared && lease != null) repository.recoverInterrupted();
        } finally {
            if (lease != null) lease.close();
        }
    }
}
