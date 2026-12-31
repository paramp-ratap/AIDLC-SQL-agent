/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: HistoricalExecutor. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: threeSourceJoinPreservesPaymentReviewMultiplicityAndColumnLayout, disjointRangesCoverHexKeysAndRetainDuplicatePaymentsWithLogicalColumnOrder, globalTopKIncludesLaterPartitionsAndNonProjectedSortColumn.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SqlPlanner;
import io.github.jainam2808.fqe.sql.SqlValidationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class HistoricalExecutorTest {
    @Test
    void threeSourceJoinPreservesPaymentReviewMultiplicityAndColumnLayout() throws SQLException {
        var plan = new SqlPlanner().plan("SELECT o.order_id,p.payment_seq,r.record_id,p.amount,r.rating "
                + "FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id "
                + "JOIN mongo.feedback.olist_reviews r ON p.order_id=r.order_id ORDER BY p.payment_seq,r.record_id");
        var result = new QueryExecutor().execute(plan, scan -> {
            if (!scan.range().lowerInclusive().equals("00")) {
                return List.of();
            }
            return switch (scan.table().backend()) {
                case POSTGRES -> List.of(Row.of(EARLY));
                case MYSQL -> List.of(Row.of(EARLY, 1L, new BigDecimal("2.00")),
                        Row.of(EARLY, 2L, new BigDecimal("3.00")), Row.of(EARLY, 3L, new BigDecimal("4.00")));
                case MONGODB -> List.of(Row.of(EARLY, 100L, 1L), Row.of(EARLY, 101L, 2L));
            };
        });
        assertEquals(List.of(Row.of(EARLY, 1L, 100L, new BigDecimal("2.00"), 1L),
                Row.of(EARLY, 1L, 101L, new BigDecimal("2.00"), 2L),
                Row.of(EARLY, 2L, 100L, new BigDecimal("3.00"), 1L),
                Row.of(EARLY, 2L, 101L, new BigDecimal("3.00"), 2L),
                Row.of(EARLY, 3L, 100L, new BigDecimal("4.00"), 1L),
                Row.of(EARLY, 3L, 101L, new BigDecimal("4.00"), 2L)), result.rows());
        assertEquals(2, result.partitionMetrics().firstJoinRows());
        assertEquals(1, result.partitionMetrics().joinOrders().get(
                "pg.commerce.olist_orders -> mongo.feedback.olist_reviews -> mysql.billing.olist_payments"));
    }
    private static final String EARLY = "00" + "0".repeat(30);
    private static final String LATE = "ff" + "0".repeat(30);
    private static final String JOIN = "SELECT o.order_id, p.payment_seq, p.amount FROM pg.commerce.olist_orders o "
            + "JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id";

    @Test
    void disjointRangesCoverHexKeysAndRetainDuplicatePaymentsWithLogicalColumnOrder() throws SQLException {
        var calls = new ArrayList<String>();
        var plan = new SqlPlanner().plan(JOIN + " ORDER BY o.order_id, p.payment_seq");
        var result = new QueryExecutor().execute(plan, scan -> {
            calls.add(scan.table().logicalName() + ":" + scan.range().lowerInclusive());
            return fixture(scan.table().isPostgres(), scan.range().lowerInclusive());
        });
        assertEquals(List.of(Row.of(EARLY, 1L, new BigDecimal("2.00")),
                Row.of(EARLY, 2L, new BigDecimal("3.00")), Row.of(LATE, 1L, new BigDecimal("9.00"))), result.rows());
        assertEquals(256, calls.size());
        assertEquals(256, calls.stream().distinct().count());
        assertEquals("00", HistoricalExecutor.range(0).lowerInclusive());
        assertEquals("02", HistoricalExecutor.range(0).upperExclusive());
        assertEquals("fe", HistoricalExecutor.range(254).lowerInclusive());
        assertEquals("g", HistoricalExecutor.range(254).upperExclusive());
        for (int i = 0; i < 254; i += 2) {
            assertEquals(HistoricalExecutor.range(i).upperExclusive(), HistoricalExecutor.range(i + 2).lowerInclusive());
        }
        assertEquals(128, result.partitionMetrics().batches());
        assertEquals(2, result.partitionMetrics().peakSourceRows());
        assertEquals(1, result.partitionMetrics().peakBuildRows());
        assertEquals(1, result.partitionMetrics().leftBuildBatches());
    }

    @Test
    void globalTopKIncludesLaterPartitionsAndNonProjectedSortColumn() throws SQLException {
        var plan = new SqlPlanner().plan("SELECT o.order_id FROM pg.commerce.olist_orders o "
                + "JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id ORDER BY p.amount DESC LIMIT 2");
        var result = new QueryExecutor().execute(plan, scan -> {
            List<Row> full = fixture(scan.table().isPostgres(), scan.range().lowerInclusive());
            if (scan.table().isPostgres()) {
                return full;
            }
            return full.stream().map(row -> row.project(0, 2)).toList();
        });
        assertEquals(List.of(Row.of(LATE), Row.of(EARLY)), result.rows());
        assertEquals(3, result.intermediateRows());
    }

    @Test
    void enforcesResultAndBatchCapsAndRejectsMixedHistoricalInputsBeforeReading() {
        var executor = new QueryExecutor();
        var planner = new SqlPlanner();
        var calls = new AtomicInteger();
        var unbounded = planner.plan("SELECT order_id FROM pg.commerce.olist_orders");
        assertThrows(QueryLimitExceededException.class, () -> executor.execute(unbounded, scan -> {
            calls.incrementAndGet();
            return Collections.nCopies(1000, Row.of(EARLY));
        }));
        assertEquals(11, calls.get());
        assertThrows(QueryLimitExceededException.class,
                () -> executor.execute(unbounded, scan -> Collections.nCopies(1001, Row.of(EARLY))));

        var mixed = planner.plan("SELECT o.order_id FROM pg.commerce.olist_orders o "
                + "JOIN mysql.billing.payments p ON o.order_id=p.order_id");
        assertThrows(SqlValidationException.class, () -> executor.execute(mixed, scan -> {
            fail("Mixed historical and fixture joins must fail before source access");
            return List.of();
        }, ScanPlanner.Mode.BASELINE));
    }

    private static List<Row> fixture(boolean orders, String lower) {
        if (lower.equals("00")) {
            return orders ? List.of(Row.of(EARLY)) : List.of(Row.of(EARLY, 1L, new BigDecimal("2.00")),
                    Row.of(EARLY, 2L, new BigDecimal("3.00")));
        }
        if (lower.equals("fe")) {
            return orders ? List.of(Row.of(LATE)) : List.of(Row.of(LATE, 1L, new BigDecimal("9.00")));
        }
        return List.of();
    }
}
