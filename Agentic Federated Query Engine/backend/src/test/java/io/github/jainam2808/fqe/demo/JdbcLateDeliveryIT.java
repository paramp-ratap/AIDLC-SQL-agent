/* Learning walkthrough
 * Integration test: exercises actual dependency boundaries; seed the documented local fixtures first.
 * Focus: JdbcLateDelivery. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: independentDatabasesMatchTheHandCalculatedInMemoryInvestigation, executesSubmittedSqlAcrossIndependentDatabases, optimizedAndBaselineMatchForDatesNullsTextAndNumericBounds.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.connector.JdbcRowReader;
import io.github.jainam2808.fqe.connector.JdbcFixtureSources;
import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.sql.SqlPlanner;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.execution.QueryLimitExceededException;
import io.github.jainam2808.fqe.execution.Row;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JdbcLateDeliveryIT {

    @Test
    void independentDatabasesMatchTheHandCalculatedInMemoryInvestigation() throws SQLException {
        List<Row> actual = JdbcLateDeliveryDemo.execute(
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"));

        assertEquals(LateDeliveryDemo.execute(), actual);
        assertEquals(3, actual.size());
    }

    @Test
    void executesSubmittedSqlAcrossIndependentDatabases() throws SQLException {
        var sources = new JdbcFixtureSources(JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"));
        var planner = new SqlPlanner();
        var executor = new QueryExecutor();
        var plan = planner.plan(SqlQueryDemo.DEFAULT_QUERY);
        var result = executor.execute(plan, sources, ScanPlanner.Mode.BASELINE);
        assertEquals(LateDeliveryDemo.execute(), result.rows());
        assertEquals(List.of("o.order_id", "p.payment_seq", "p.amount"), result.columns());
        assertEquals(5, result.fetchedRows().get("pg.commerce.orders"));
        assertEquals(6, result.fetchedRows().get("mysql.billing.payments"));

        var optimized = executor.execute(plan, sources);
        assertEquals(result.rows(), optimized.rows());
        assertEquals(result.columns(), optimized.columns());
        assertEquals(3, optimized.fetchedRows().get("pg.commerce.orders"));
        assertEquals(5, optimized.fetchedRows().get("mysql.billing.payments"));
        assertEquals(3, optimized.intermediateRows());

        var limited = executor.execute(planner.plan("SELECT order_id FROM mysql.billing.payments "
                + "WHERE amount >= 1000 ORDER BY amount DESC LIMIT 1"), sources);
        assertEquals(List.of(Row.of("C103")), limited.rows());
        assertEquals(1, limited.fetchedRows().size());
        assertEquals(2, limited.fetchedCells().get("mysql.billing.payments"));
    }

    @Test
    void optimizedAndBaselineMatchForDatesNullsTextAndNumericBounds() throws SQLException {
        var sources = new JdbcFixtureSources(JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"));
        var planner = new SqlPlanner();
        var executor = new QueryExecutor();
        for (String query : List.of(
                "SELECT order_id FROM pg.commerce.orders WHERE DATE '2026-06-12' < delivered_date ORDER BY order_id",
                "SELECT order_id FROM pg.commerce.orders WHERE delivered_date <> NULL ORDER BY order_id",
                "SELECT order_id FROM mysql.billing.payments WHERE order_id = 'a101' ORDER BY order_id",
                "SELECT order_id FROM mysql.billing.payments WHERE 100.00 <= amount AND payment_seq = 1 ORDER BY order_id",
                "SELECT order_id FROM mysql.billing.payments WHERE amount > 0.001 ORDER BY order_id")) {
            var plan = planner.plan(query);
            var baseline = executor.execute(plan, sources, ScanPlanner.Mode.BASELINE);
            var optimized = executor.execute(plan, sources);
            assertEquals(baseline.rows(), optimized.rows(), query);
            assertEquals(baseline.columns(), optimized.columns(), query);
        }
    }

    @Test
    void sourceRowLimitFailsRatherThanReturningIncompleteData() {
        assertThrows(QueryLimitExceededException.class, () -> JdbcRowReader.read(
                "jdbc:postgresql://127.0.0.1:15432/fqe_demo?connectTimeout=5&socketTimeout=5&sslmode=disable",
                "fqe_reader", JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                "SELECT order_id FROM commerce.orders ORDER BY order_id",
                row -> Row.of(row.getString("order_id")), 1));
    }
}
