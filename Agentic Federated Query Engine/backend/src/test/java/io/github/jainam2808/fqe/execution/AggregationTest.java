/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: Aggregation. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.SqlPlanner;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SqlValidationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AggregationTest {
    private final SqlPlanner planner = new SqlPlanner();
    private final QueryExecutor executor = new QueryExecutor();

    @Test void groupsJoinsAndAppliesHavingOrderingAndLimit() throws Exception {
        var plan = planner.plan("SELECT o.status,COUNT(*) AS n,SUM(p.amount) AS total,AVG(p.amount) AS mean,MIN(p.amount),MAX(p.amount) "
                + "FROM pg.commerce.orders o JOIN mysql.billing.payments p ON o.order_id=p.order_id GROUP BY o.status "
                + "HAVING COUNT(*)>1 ORDER BY total DESC LIMIT 1");
        var result = executor.execute(plan, scan -> scan.table().isPostgres()
                ? List.of(Row.of("a", "open", null, null), Row.of("b", "closed", null, null))
                : List.of(Row.of("a", 1L, new BigDecimal("2.00")), Row.of("a", 2L, new BigDecimal("3.00")), Row.of("b", 1L, new BigDecimal("9.00"))), ScanPlanner.Mode.BASELINE);
        assertEquals(List.of("o.status", "n", "total", "mean", "min(p.amount)", "max(p.amount)"), result.columns());
        assertEquals(List.of(Row.of("open", 2L, new BigDecimal("5.00"), new BigDecimal("2.500000"), new BigDecimal("2.00"), new BigDecimal("3.00"))), result.rows());
        assertEquals(3, result.aggregationMetrics().inputRows());
        assertEquals(2, result.aggregationMetrics().groups());
    }

    @Test void countsOnlyNonNullValuesAndGlobalEmptyInput() throws Exception {
        var plan = planner.plan("SELECT COUNT(*) AS n,COUNT(delivered_date) AS known,MIN(delivered_date),MAX(delivered_date) FROM pg.commerce.orders");
        var result = executor.execute(plan, scan -> List.of(Row.of((Object) null), Row.of(LocalDate.parse("2020-01-01"))));
        assertEquals(List.of(Row.of(2L, 1L, LocalDate.parse("2020-01-01"), LocalDate.parse("2020-01-01"))), result.rows());
        var empty = executor.execute(plan, scan -> List.of());
        assertEquals(List.of(Row.of(0L, 0L, null, null)), empty.rows());
        var numeric = planner.plan("SELECT SUM(amount),AVG(amount),MIN(amount),MAX(amount) FROM mysql.billing.payments");
        assertEquals(List.of(Row.of(null, null, null, null)), executor.execute(numeric, scan -> List.of()).rows());
    }

    @Test void mergesDecimalKeysAndNullGroupsUsingSqlEquality() throws Exception {
        var plan = planner.plan("SELECT amount,COUNT(*) AS n FROM mysql.billing.payments GROUP BY amount ORDER BY n DESC,amount");
        var result = executor.execute(plan, scan -> List.of(Row.of(new BigDecimal("2.0")), Row.of(new BigDecimal("2.00")), Row.of((Object) null)));
        assertEquals(List.of(Row.of(new BigDecimal("2"), 2L), Row.of(null, 1L)), result.rows());
    }

    @Test void aggregatesAcrossPartitionsWithoutRetainingRawEvidence() throws Exception {
        var plan = planner.plan("SELECT status,COUNT(*) AS n FROM pg.commerce.olist_orders GROUP BY status ORDER BY status");
        var result = executor.execute(plan, scan -> List.of(Row.of("delivered")));
        assertEquals(List.of(Row.of("delivered", 128L)), result.rows());
        assertEquals(128, result.partitionMetrics().batches());
        assertEquals(128, result.aggregationMetrics().inputRows());
        assertEquals(1, result.aggregationMetrics().groups());
    }

    @Test void countStarAndHiddenHavingAggregateRequireCorrectScanColumns() throws Exception {
        var plan = planner.plan("SELECT COUNT(*) FROM mysql.billing.payments HAVING SUM(amount)>1");
        assertEquals(List.of(2), ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED).getFirst().columns());
        assertEquals(List.of(Row.of(2L)), executor.execute(plan, scan -> List.of(Row.of(new BigDecimal("2.00")), Row.of(new BigDecimal("3.00")))).rows());
        assertEquals(List.of(0), ScanPlanner.plan(planner.plan("SELECT COUNT(*) FROM mysql.billing.payments"), ScanPlanner.Mode.OPTIMIZED).getFirst().columns());
    }

    @Test void groupOnlyAndEmptyGroupedInput() throws Exception {
        var plan = planner.plan("SELECT status AS label FROM pg.commerce.orders GROUP BY status ORDER BY label");
        assertEquals(List.of(Row.of("closed"), Row.of("open")), executor.execute(plan,
                scan -> List.of(Row.of("open"), Row.of("closed"), Row.of("open"))).rows());
        assertTrue(executor.execute(plan, scan -> List.of()).rows().isEmpty());
    }

    @Test void exactIntegerSumBeyondLongAndRoundedAverage() throws Exception {
        var sum = planner.plan("SELECT SUM(payment_seq) AS total FROM mysql.billing.payments");
        assertEquals(List.of(Row.of(new BigDecimal("9223372036854775808"))), executor.execute(sum,
                scan -> List.of(Row.of(Long.MAX_VALUE), Row.of(1L))).rows());
        var average = planner.plan("SELECT AVG(payment_seq) AS mean FROM mysql.billing.payments");
        assertEquals(List.of(Row.of(new BigDecimal("1.666667"))), executor.execute(average,
                scan -> List.of(Row.of(1L), Row.of(2L), Row.of(2L))).rows());
    }
    @Test void rejectsInvalidAggregateGrammar() {
        for (String sql : List.of("SELECT status,COUNT(*) FROM pg.commerce.orders", "SELECT COUNT(DISTINCT order_id) FROM pg.commerce.orders",
                "SELECT SUM(status) FROM pg.commerce.orders", "SELECT AVG(status) FROM pg.commerce.orders",
                "SELECT COUNT(*) FROM pg.commerce.orders GROUP BY ROLLUP(status)", "SELECT COUNT(*) FROM pg.commerce.orders WHERE COUNT(*)>1",
                "SELECT COUNT(*) FROM pg.commerce.orders HAVING status='open'", "SELECT SUM(payment_seq+1) FROM mysql.billing.payments")) {
            assertThrows(SqlValidationException.class, () -> planner.plan(sql), sql);
        }
    }

    @Test void boundsNumberOfGroups() {
        var plan = planner.plan("SELECT order_id,COUNT(*) FROM pg.commerce.olist_orders GROUP BY order_id");
        var accumulator = new GroupAccumulator(plan.aggregation());
        var rows = new ArrayList<Row>();
        for (int i=0; i<=GroupAccumulator.MAX_GROUPS; i++) rows.add(Row.of("key-" + i, null, null, null));
        assertThrows(QueryLimitExceededException.class, () -> accumulator.add(rows, null));
    }
}
