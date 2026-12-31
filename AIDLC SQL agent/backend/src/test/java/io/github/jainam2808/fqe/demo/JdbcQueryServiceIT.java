/* Learning walkthrough
 * Integration test: exercises actual dependency boundaries; seed the documented local fixtures first.
 * Focus: JdbcQueryService. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: concurrentRealQueriesPreserveFixtureResults, rejectsAnOversizedJdbcRowEvenWhenOnlyOneRowIsReturned, cancelsActivePostgresStatementAndReusesSourceLane.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.connector.JdbcFixtureSources;
import io.github.jainam2808.fqe.connector.JdbcRowReader;
import io.github.jainam2808.fqe.execution.QueryControl;
import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.execution.QueryLimitExceededException;
import io.github.jainam2808.fqe.execution.QueryStoppedException;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SourceScan;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class JdbcQueryServiceIT {
    private static final Duration DEADLINE = Duration.ofSeconds(15);
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final String PG = "jdbc:postgresql://127.0.0.1:15432/fqe_demo?connectTimeout=5&socketTimeout=5&sslmode=disable";
    private static final String MY = "jdbc:mysql://127.0.0.1:13306/billing?connectTimeout=5000&socketTimeout=5000&sslMode=REQUIRED";

    private static JdbcFixtureSources sources() {
        return new JdbcFixtureSources(JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"));
    }

    @Test
    void concurrentRealQueriesPreserveFixtureResults() throws Exception {
        try (var service = new QueryService(sources(), 2, 4)) {
            var first = service.submit(SqlQueryDemo.DEFAULT_QUERY, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            var second = service.submit(SqlQueryDemo.DEFAULT_QUERY, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            var result = first.await(WAIT);
            assertEquals(LateDeliveryDemo.execute(), result.rows());
            assertEquals(result, second.await(WAIT));
        }
    }

    @Test
    void rejectsAnOversizedJdbcRowEvenWhenOnlyOneRowIsReturned() throws SQLException {
        String password = JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD");
        assertThrows(QueryLimitExceededException.class, () -> JdbcRowReader.read(PG, "fqe_reader", password,
                "SELECT repeat('x', 1100000) AS value", row -> Row.of(row.getString("value")), 1));
        assertEquals(List.of(Row.of("ok")), JdbcRowReader.read(PG, "fqe_reader", password,
                "SELECT 'ok' AS value", row -> Row.of(row.getString("value")), 1));
    }

    @Test
    void cancelsActivePostgresStatementAndReusesSourceLane() throws Exception {
        verifyCancellation(PG, "FQE_POSTGRES_READER_PASSWORD", "SELECT 'A' AS order_id FROM pg_sleep(10) /* fqe_cancel_probe */",
                "SELECT COUNT(*) AS n FROM pg_stat_activity WHERE state='active' AND pid<>pg_backend_pid() AND query LIKE ?",
                "SELECT order_id FROM pg.commerce.orders", 5, false);
    }

    @Test
    void cancelsActiveMysqlStatementAndReusesSourceLane() throws Exception {
        verifyCancellation(MY, "FQE_MYSQL_READER_PASSWORD", "SELECT IF(SLEEP(10)=0,'A','B') AS order_id /* fqe_cancel_probe */",
                "SELECT COUNT(*) AS n FROM information_schema.processlist WHERE ID<>CONNECTION_ID() AND INFO LIKE ?",
                "SELECT order_id FROM mysql.billing.payments", 6, false);
    }

    @Test
    void deadlineStopsActivePostgresStatementAndReusesSourceLane() throws Exception {
        verifyCancellation(PG, "FQE_POSTGRES_READER_PASSWORD", "SELECT 'A' AS order_id FROM pg_sleep(10) /* fqe_cancel_probe */",
                "SELECT COUNT(*) AS n FROM pg_stat_activity WHERE state='active' AND pid<>pg_backend_pid() AND query LIKE ?",
                "SELECT order_id FROM pg.commerce.orders", 5, true);
    }

    @Test
    void realSourceErrorFailsCompleteQueryAndLaterQueryRecovers() throws Exception {
        var normal = sources();
        var failOnce = new AtomicBoolean(true);
        QueryExecutor.SourceReader reader = new QueryExecutor.SourceReader() {
            @Override
            public List<Row> read(SourceScan scan) throws SQLException {
                return normal.read(scan);
            }

            @Override
            public List<Row> read(SourceScan scan, QueryControl control) throws SQLException {
                if (!scan.table().isPostgres() && failOnce.getAndSet(false)) {
                    return JdbcRowReader.read(MY, "fqe_reader", JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"),
                            "SELECT order_id FROM billing.fqe_missing_fixture", List.of(),
                            row -> Row.of(row.getString("order_id")), 1000, control);
                }
                return normal.read(scan, control);
            }
        };
        try (var service = new QueryService(reader, 1, 1)) {
            var failed = service.submit(SqlQueryDemo.DEFAULT_QUERY, ScanPlanner.Mode.OPTIMIZED, DEADLINE);
            assertInstanceOf(SQLException.class, assertThrows(ExecutionException.class, () -> failed.await(WAIT)).getCause());
            var recovered = service.submit(SqlQueryDemo.DEFAULT_QUERY, ScanPlanner.Mode.OPTIMIZED, DEADLINE).await(WAIT);
            assertEquals(LateDeliveryDemo.execute(), recovered.rows());
        }
    }

    private static void verifyCancellation(String url, String passwordKey, String slowSql, String observationSql,
                                           String submittedSql, int expectedRows, boolean timeOut) throws Exception {
        String password = JdbcLateDeliveryDemo.requiredEnvironment(passwordKey);
        var normal = sources();
        var first = new AtomicBoolean(true);
        var cleaned = new AtomicBoolean();
        QueryExecutor.SourceReader reader = new QueryExecutor.SourceReader() {
            @Override
            public List<Row> read(SourceScan scan) throws SQLException {
                return normal.read(scan);
            }

            @Override
            public List<Row> read(SourceScan scan, QueryControl control) throws SQLException {
                if (!first.getAndSet(false)) {
                    return normal.read(scan, control);
                }
                try {
                    return JdbcRowReader.read(url, "fqe_reader", password, slowSql, List.of(),
                            row -> Row.of(row.getString("order_id")), 1, control);
                } finally {
                    cleaned.set(true);
                }
            }
        };
        try (var service = new QueryService(reader, 1, 1)) {
            long submittedAt = System.nanoTime();
            var handle = service.submit(submittedSql, ScanPlanner.Mode.OPTIMIZED,
                    timeOut ? Duration.ofSeconds(2) : DEADLINE);
            long limit = System.nanoTime() + Duration.ofSeconds(3).toNanos();
            long active = 0;
            while (System.nanoTime() < limit && active == 0) {
                active = activeCount(url, password, observationSql);
                if (active == 0) {
                    Thread.sleep(30);
                }
            }
            assertEquals(1, active, "The database must observe the slow statement before cancellation");
            long cancelStart = System.nanoTime();
            if (!timeOut) {
                assertTrue(handle.cancel());
            }
            var failure = assertThrows(ExecutionException.class, () -> handle.await(Duration.ofSeconds(3)));
            assertEquals(timeOut ? QueryStoppedException.Reason.TIMED_OUT : QueryStoppedException.Reason.CANCELLED,
                    assertInstanceOf(QueryStoppedException.class, failure.getCause()).reason());
            assertTrue(cleaned.get());
            assertEquals(0, activeCount(url, password, observationSql));
            System.out.printf(java.util.Locale.ROOT, "Observed JDBC %s + cleanup: %.3f ms%n",
                    timeOut ? "deadline from admission" : "cancellation", (System.nanoTime() - (timeOut ? submittedAt : cancelStart)) / 1_000_000.0);
            assertEquals(expectedRows, service.submit(submittedSql, ScanPlanner.Mode.OPTIMIZED, DEADLINE).await(WAIT).rows().size());
        }
    }

    private static long activeCount(String url, String password, String sql) throws SQLException {
        return (long) JdbcRowReader.read(url, "fqe_reader", password, sql,
                List.of("%fqe_cancel_probe%"), row -> Row.of(row.getLong("n")), 1).getFirst().valueAt(0);
    }
}
