/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: QueryExecutor. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: rejectsWideSourceRowsEvenBelowTheRowCountLimit, joinChargesOutputBeforeAppendingExcessRows, sortsBeforeProjectionAndLimitWithNullsLast.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.SqlPlanner;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QueryExecutorTest {
    @Test
    void rejectsWideSourceRowsEvenBelowTheRowCountLimit() {
        var plan = new SqlPlanner().plan("SELECT order_id FROM mysql.billing.payments");
        Row wide = Row.of("x".repeat(10_000));
        assertThrows(QueryLimitExceededException.class,
                () -> new QueryExecutor().execute(plan, scan -> Collections.nCopies(1000, wide)));
    }

    @Test
    void joinChargesOutputBeforeAppendingExcessRows() {
        Row left = Row.of("key", "x".repeat(100));
        Row right = Row.of("key");
        var budget = new RowBudget(500);
        assertThrows(QueryLimitExceededException.class, () -> HashJoin.innerJoin(List.of(left, left), 0,
                List.of(right), 0, 100, 100, budget, null));
        assertEquals(420, budget.used());
    }

    @Test
    void sortsBeforeProjectionAndLimitWithNullsLast() throws SQLException {
        var plan = new SqlPlanner().plan("SELECT order_id FROM mysql.billing.payments ORDER BY amount LIMIT 2");
        var result = new QueryExecutor().execute(plan, table -> List.of(
                Row.of("A", 1L, null), Row.of("B", 1L, new BigDecimal("10")),
                Row.of("C", 1L, new BigDecimal("2"))), ScanPlanner.Mode.BASELINE);
        assertEquals(List.of(Row.of("C"), Row.of("B")), result.rows());
    }

    @Test
    void excludesUnknownPredicatesAndComparesDecimalByValue() throws SQLException {
        var plan = new SqlPlanner().plan("SELECT order_id FROM mysql.billing.payments WHERE amount <> 10.0");
        var result = new QueryExecutor().execute(plan, table -> List.of(
                Row.of("A", 1L, null), Row.of("B", 1L, new BigDecimal("10.00")),
                Row.of("C", 1L, new BigDecimal("2"))), ScanPlanner.Mode.BASELINE);
        assertEquals(List.of(Row.of("C")), result.rows());
    }
}
