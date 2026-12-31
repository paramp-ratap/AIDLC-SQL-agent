/* Learning walkthrough
 * Owns admission and in-memory execution handles.
 * Queued jobs and active jobs have separate limits; cancellation and deadlines propagate to scans and completion is coordinated with worker lifecycle.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SqlPlanner;

import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static io.github.jainam2808.fqe.execution.QueryStoppedException.Reason;

/** Owns bounded query admission, source workers and the complete in-memory job lifecycle. */
public final class QueryService implements AutoCloseable {
    private final QueryExecutor.SourceReader reader;
    private final QueryExecutor executor = new QueryExecutor();
    private final ThreadPoolExecutor workers;
    private final ConcurrentSourceExecutor sources;
    private final ScheduledThreadPoolExecutor deadlines;
    private final ThreadPoolExecutor cancellations;
    private final Set<Job> jobs = ConcurrentHashMap.newKeySet();
    private boolean closed;

    public QueryService(QueryExecutor.SourceReader reader, int activeQueries, int queuedQueries) {
        this.reader = Objects.requireNonNull(reader);
        if (activeQueries < 1 || queuedQueries < 1) {
            throw new IllegalArgumentException("Query worker and queue limits must be positive");
        }
        AtomicInteger workerId = new AtomicInteger();
        workers = new ThreadPoolExecutor(activeQueries, activeQueries, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queuedQueries), task -> new Thread(task, "fqe-query-" + workerId.incrementAndGet()),
                new ThreadPoolExecutor.AbortPolicy());
        sources = new ConcurrentSourceExecutor(activeQueries);
        deadlines = new ScheduledThreadPoolExecutor(1, task -> new Thread(task, "fqe-deadline"));
        deadlines.setRemoveOnCancelPolicy(true);
        cancellations = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(4),
                task -> new Thread(task, "fqe-jdbc-cancel"), new ThreadPoolExecutor.AbortPolicy());
    }

    public Handle submit(String sql, ScanPlanner.Mode mode, Duration timeout) {
        return submit(() -> new SqlPlanner().plan(sql), mode, timeout);
    }

    /** Accepts an already bound plan for controlled comparisons and trusted internal callers. */
    public Handle submit(QueryPlan plan, ScanPlanner.Mode mode, Duration timeout) {
        Objects.requireNonNull(plan);
        return submit(() -> plan, mode, timeout);
    }

    // The synchronized admission section prevents simultaneous requests from racing the capacity check and job registration.
    private synchronized Handle submit(Supplier<QueryPlan> plan, ScanPlanner.Mode mode, Duration timeout) {
        if (closed) {
            throw new RejectedExecutionException("Query service is closed");
        }
        Job job = new Job(plan, Objects.requireNonNull(mode), Objects.requireNonNull(timeout));
        jobs.add(job);
        try {
            workers.execute(job);
        } catch (RejectedExecutionException e) {
            jobs.remove(job);
            throw new RejectedExecutionException("Query admission capacity exhausted", e);
        }
        job.attachAlarm(deadlines.schedule(() -> job.stop(Reason.TIMED_OUT),
                Math.max(0, job.control.remainingNanos()), TimeUnit.NANOSECONDS));
        return new Handle(job);
    }

    public record Capacity(int active, int queued) {
    }

    public record Timing(Duration queueWait, Duration execution, Duration total) {
    }

    public Capacity capacity() {
        return new Capacity(workers.getActiveCount(), workers.getQueue().size());
    }

    public final class Handle {
        private final Job job;

        private Handle(Job job) {
            this.job = job;
        }

        public boolean cancel() {
            return job.stop(Reason.CANCELLED);
        }

        public boolean isDone() {
            return job.result.isDone();
        }

        public Timing timing() {
            return job.timing();
        }

        public QueryExecutor.Result await() throws InterruptedException, ExecutionException {
            return job.result.get();
        }

        public QueryExecutor.Result await(Duration wait) throws InterruptedException, ExecutionException, TimeoutException {
            return job.result.get(wait.toNanos(), TimeUnit.NANOSECONDS);
        }
    }

    private final class Job implements Runnable {
        private final Supplier<QueryPlan> plan;
        private final ScanPlanner.Mode mode;
        private final QueryControl control;
        private final CompletableFuture<QueryExecutor.Result> result = new CompletableFuture<>();
        private final long submittedAt = System.nanoTime();
        private Long startedAt;
        private Long finishedAt;
        private ScheduledFuture<?> alarm;
        private Thread worker;

        private Job(Supplier<QueryPlan> plan, ScanPlanner.Mode mode, Duration timeout) {
            this.plan = plan;
            this.mode = mode;
            this.control = new QueryControl(timeout, QueryService.this::cancelStatement);
        }

        @Override
        public void run() {
            synchronized (this) {
                worker = Thread.currentThread();
                startedAt = System.nanoTime();
            }
            try {
                control.check();
                QueryPlan bound = plan.get();
                QueryExecutor.Result completed = executor.execute(bound, mode,
                        scans -> sources.load(scans, reader, control), control);
                control.check();
                finish(completed, null);
            } catch (Throwable failure) {
                finish(null, failure);
                if (failure instanceof Error error) {
                    throw error;
                }
            }
        }

        private synchronized void attachAlarm(ScheduledFuture<?> scheduled) {
            if (result.isDone()) {
                scheduled.cancel(false);
            } else {
                alarm = scheduled;
            }
        }

        private synchronized boolean stop(Reason reason) {
            if (result.isDone() || !control.stop(reason)) {
                return false;
            }
            if (workers.remove(this)) {
                finish(null, new QueryStoppedException(reason));
            } else if (worker != null) {
                worker.interrupt();
            }
            return true;
        }

        private synchronized void finish(QueryExecutor.Result completed, Throwable failure) {
            if (result.isDone()) {
                return;
            }
            worker = null;
            finishedAt = System.nanoTime();
            Reason stopped = control.reason();
            if (stopped != null && stopped != Reason.SIBLING_FAILED) {
                failure = new QueryStoppedException(stopped);
            } else if (stopped == null && control.remainingNanos() <= 0) {
                failure = new QueryStoppedException(Reason.TIMED_OUT);
            }
            if (alarm != null) {
                alarm.cancel(false);
            }
            jobs.remove(this);
            if (failure == null) {
                result.complete(completed);
            } else {
                result.completeExceptionally(failure);
            }
        }

        private synchronized Timing timing() {
            if (finishedAt == null) {
                throw new IllegalStateException("Query timing is available after completion");
            }
            long start = startedAt == null ? finishedAt : startedAt;
            return new Timing(Duration.ofNanos(start - submittedAt), Duration.ofNanos(finishedAt - start),
                    Duration.ofNanos(finishedAt - submittedAt));
        }
    }

    private void cancelStatement(Statement statement) {
        try {
            cancellations.execute(() -> {
                try {
                    statement.cancel();
                } catch (SQLException ignored) {
                    // The statement may already be closed; driver/socket timeouts remain in force.
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Keep cancellation dispatch bounded even if a driver is slow to cancel.
        }
    }

    @Override
    // Shutdown must stop accepting work, cancel outstanding jobs and release executor resources.
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
        }
        jobs.forEach(job -> job.stop(Reason.SHUTDOWN));
        workers.shutdown();
        deadlines.shutdownNow();
        try {
            if (!workers.awaitTermination(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Query workers did not finish cleaning up within 15 seconds");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while closing query workers", e);
        } finally {
            try {
                sources.close();
            } finally {
                cancellations.shutdown();
            }
        }
        try {
            if (!deadlines.awaitTermination(5, TimeUnit.SECONDS) || !cancellations.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Query control workers did not terminate after cleanup");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while closing query control workers", e);
        }
    }
}
