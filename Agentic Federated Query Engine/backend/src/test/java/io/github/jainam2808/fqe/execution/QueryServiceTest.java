/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: QueryService. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: rejectsOverloadAndReclaimsQueuedCancelledOrExpiredJobs, closingCancelsRunningAndQueuedJobsAndRejectsNewSubmissions, runningCancellationIsPublishedOnlyAfterReaderCleanupAndCapacityRecovers.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.ScanPlanner;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class QueryServiceTest {
    private static final String PG = "SELECT order_id FROM pg.commerce.orders";
    private static final String MY = "SELECT order_id FROM mysql.billing.payments";
    private static final Duration DEADLINE = Duration.ofSeconds(5);
    private static final Duration WAIT = Duration.ofSeconds(3);

    @Test
    void rejectsOverloadAndReclaimsQueuedCancelledOrExpiredJobs() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var service = new QueryService(scan -> {
            calls.incrementAndGet();
            started.countDown();
            waitFor(release);
            return List.of(Row.of("A"));
        }, 1, 1)) {
            var active = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var queued = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertEquals(1, service.capacity().queued());
            assertThrows(RejectedExecutionException.class, () -> service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE));
            assertTrue(queued.cancel());
            assertStopped(queued, QueryStoppedException.Reason.CANCELLED);
            assertFalse(queued.cancel());
            assertEquals(Duration.ZERO, queued.timing().execution());

            var timed = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, Duration.ofMillis(150));
            assertStopped(timed, QueryStoppedException.Reason.TIMED_OUT);
            assertEquals(1, calls.get());
            var next = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            release.countDown();
            assertEquals(List.of(Row.of("A")), active.await(WAIT).rows());
            assertEquals(List.of(Row.of("A")), next.await(WAIT).rows());
            assertEquals(2, calls.get());
            assertEquals(next.timing().total(), next.timing().queueWait().plus(next.timing().execution()));
        } finally {
            release.countDown();
        }
    }

    @Test
    void closingCancelsRunningAndQueuedJobsAndRejectsNewSubmissions() throws Exception {
        var started = new CountDownLatch(1);
        var cleaned = new AtomicBoolean();
        var service = new QueryService(scan -> {
            started.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SQLException(e);
            } finally {
                cleaned.set(true);
            }
            return List.of();
        }, 1, 1);
        try (service) {
            var running = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var queued = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            service.close();
            assertStopped(running, QueryStoppedException.Reason.SHUTDOWN);
            assertStopped(queued, QueryStoppedException.Reason.SHUTDOWN);
            assertTrue(cleaned.get());
            assertThrows(RejectedExecutionException.class, () -> service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE));
        }
    }

    @Test
    void runningCancellationIsPublishedOnlyAfterReaderCleanupAndCapacityRecovers() throws Exception {
        var started = new CountDownLatch(1);
        var cleanupStarted = new CountDownLatch(1);
        var cleanupRelease = new CountDownLatch(1);
        try (var service = new QueryService(scan -> {
            if (scan.table().isPostgres()) {
                started.countDown();
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException e) {
                    cleanupStarted.countDown();
                    waitFor(cleanupRelease);
                    throw new SQLException("interrupted", e);
                }
            }
            return List.of(Row.of("A"));
        }, 1, 1)) {
            var job = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertTrue(job.cancel());
            assertTrue(cleanupStarted.await(2, TimeUnit.SECONDS));
            assertFalse(job.isDone());
            var next = service.submit(MY, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertFalse(next.isDone());
            cleanupRelease.countDown();
            assertStopped(job, QueryStoppedException.Reason.CANCELLED);
            assertEquals(List.of(Row.of("A")), next.await(WAIT).rows());
        } finally {
            cleanupRelease.countDown();
        }
    }

    @Test
    void sourceLanesProtectDatabasesAndAllowUnrelatedQuickQuery() throws Exception {
        var postgresStarted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var current = new AtomicInteger();
        var peak = new AtomicInteger();
        try (var service = new QueryService(scan -> {
            if (scan.table().isPostgres()) {
                int active = current.incrementAndGet();
                peak.accumulateAndGet(active, Math::max);
                postgresStarted.countDown();
                try {
                    waitFor(release);
                } finally {
                    current.decrementAndGet();
                }
            }
            return List.of(Row.of("A"));
        }, 3, 1)) {
            var first = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertTrue(postgresStarted.await(2, TimeUnit.SECONDS));
            var second = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            var quick = service.submit(MY, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertEquals(List.of(Row.of("A")), quick.await(WAIT).rows());
            assertFalse(first.isDone());
            assertFalse(second.isDone());
            release.countDown();
            first.await(WAIT);
            second.await(WAIT);
            assertEquals(1, peak.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void runningDeadlineStopsScanAndLaterWorkSucceeds() throws Exception {
        var slowCleaned = new AtomicBoolean();
        try (var service = new QueryService(scan -> {
            if (scan.table().isPostgres()) {
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException(e);
                } finally {
                    slowCleaned.set(true);
                }
            }
            return List.of(Row.of("A"));
        }, 1, 1)) {
            // Warm the parser on a quick job before starting the deadline case.
            service.submit(MY, ScanPlanner.Mode.OPTIMIZED, DEADLINE).await(WAIT);
            var timed = service.submit(PG, ScanPlanner.Mode.OPTIMIZED, Duration.ofMillis(250));
            assertStopped(timed, QueryStoppedException.Reason.TIMED_OUT);
            assertTrue(slowCleaned.get());
            assertEquals(List.of(Row.of("A")), service.submit(MY, ScanPlanner.Mode.OPTIMIZED, DEADLINE).await(WAIT).rows());
        }
    }

    @Test
    void sameSourceJoinDoesNotDeadlockAndInvalidSqlNeverReadsSource() throws Exception {
        var calls = new AtomicInteger();
        try (var service = new QueryService(scan -> {
            calls.incrementAndGet();
            return List.of(Row.of("A"));
        }, 1, 1)) {
            var invalid = service.submit("DELETE FROM pg.commerce.orders", ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertInstanceOf(IllegalArgumentException.class, assertThrows(ExecutionException.class, () -> invalid.await(WAIT)).getCause());
            assertEquals(0, calls.get());
            var result = service.submit("SELECT o.order_id FROM pg.commerce.orders o JOIN pg.commerce.benchmark_orders b "
                    + "ON o.order_id=b.order_id", ScanPlanner.Mode.OPTIMIZED, DEADLINE).await(WAIT);
            assertEquals(List.of(Row.of("A")), result.rows());
            assertEquals(2, calls.get());
        }
    }

    private static void assertStopped(QueryService.Handle handle, QueryStoppedException.Reason reason) {
        var failure = assertThrows(ExecutionException.class, () -> handle.await(WAIT));
        assertEquals(reason, assertInstanceOf(QueryStoppedException.class, failure.getCause()).reason());
    }

    private static void waitFor(CountDownLatch latch) throws SQLException {
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) {
                throw new SQLException("Test latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException(e);
        }
    }
}
