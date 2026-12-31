/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: ConcurrentSourceExecutor. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: threeIndependentSourceLanesCanStartTogether, independentScansOverlapAndKeepLogicalInputOrder, fastFailureCancelsAndWaitsForSlowSiblingCleanup.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SqlPlanner;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrentSourceExecutorTest {
    @Test
    void threeIndependentSourceLanesCanStartTogether() throws SQLException {
        var plan = new SqlPlanner().plan("SELECT o.order_id FROM pg.commerce.olist_orders o "
                + "JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id "
                + "JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id");
        var scans = ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED);
        var allStarted = new CountDownLatch(3);
        try (var executor = new ConcurrentSourceExecutor(1)) {
            var control = new QueryControl(Duration.ofSeconds(5), ignored -> {});
            var rows = executor.load(scans, scan -> {
                allStarted.countDown();
                try {
                    if (!allStarted.await(3, TimeUnit.SECONDS)) {
                        throw new SQLException("Three source scans did not overlap");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException(e);
                }
                return List.of(Row.of(scan.table().backend().name()));
            }, control);
            assertEquals(List.of(List.of(Row.of("POSTGRES")), List.of(Row.of("MYSQL")), List.of(Row.of("MONGODB"))), rows);
        }
    }
    private static final String JOIN = "SELECT o.order_id FROM pg.commerce.orders o "
            + "JOIN mysql.billing.payments p ON o.order_id=p.order_id ORDER BY o.order_id";

    @Test
    void independentScansOverlapAndKeepLogicalInputOrder() throws SQLException {
        var plan = new SqlPlanner().plan(JOIN);
        var scans = ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED);
        var bothStarted = new CountDownLatch(2);
        try (var executor = new ConcurrentSourceExecutor(2)) {
            var control = new QueryControl(Duration.ofSeconds(3), ignored -> {});
            List<List<Row>> rows = executor.load(scans, scan -> {
                bothStarted.countDown();
                try {
                    if (!bothStarted.await(2, TimeUnit.SECONDS)) {
                        throw new SQLException("Independent source did not start");
                    }
                    if (scan.table().isPostgres()) {
                        Thread.sleep(50);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException(e);
                }
                return List.of(Row.of(scan.table().isPostgres() ? "postgres" : "mysql"));
            }, control);
            assertEquals(List.of(List.of(Row.of("postgres")), List.of(Row.of("mysql"))), rows);
        }
    }

    @Test
    void fastFailureCancelsAndWaitsForSlowSiblingCleanup() {
        var scans = ScanPlanner.plan(new SqlPlanner().plan(JOIN), ScanPlanner.Mode.OPTIMIZED);
        var slowStarted = new CountDownLatch(1);
        var cleaned = new AtomicBoolean();
        try (var executor = new ConcurrentSourceExecutor(1)) {
            var control = new QueryControl(Duration.ofSeconds(3), ignored -> {});
            SQLException failure = assertThrows(SQLException.class, () -> executor.load(scans, scan -> {
                if (scan.table().isPostgres()) {
                    slowStarted.countDown();
                    try {
                        Thread.sleep(10_000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new SQLException(e);
                    } finally {
                        cleaned.set(true);
                    }
                    return List.of();
                }
                try {
                    assertTrue(slowStarted.await(1, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new SQLException(e);
                }
                throw new SQLException("MySQL failed");
            }, control));
            assertEquals("MySQL failed", failure.getMessage());
            assertTrue(cleaned.get());
        }
    }
}
