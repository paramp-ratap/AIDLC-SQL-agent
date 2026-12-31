/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: SqlPlanner. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: bindsConnectedThreeTableJoinToOriginalLogicalOffsets, rejectsDisconnectedOrInvalidJoinChains, bindsQualifiedColumnsAcrossBothSources.
 */
package io.github.jainam2808.fqe.sql;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SqlPlannerTest {
    @Test
    void bindsConnectedThreeTableJoinToOriginalLogicalOffsets() {
        var plan = new SqlPlanner().plan("SELECT o.order_id, p.payment_seq, r.record_id, p.amount, r.rating "
                + "FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id "
                + "JOIN mongo.feedback.olist_reviews r ON r.order_id=p.order_id");
        assertEquals(3, plan.tables().size());
        assertEquals(2, plan.joins().size());
        assertEquals(4, plan.joins().getLast().left().rowIndex());
        assertEquals(7, plan.joins().getLast().right().rowIndex());
        assertEquals(List.of(0, 5, 8, 6, 10), plan.projections().stream().map(QueryPlan.ColumnRef::rowIndex).toList());
        assertEquals(List.of(0, 1, 3), ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED).getLast().columns());
    }

    @Test
    void rejectsDisconnectedOrInvalidJoinChains() {
        String prefix = "SELECT o.order_id FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id ";
        for (String sql : List.of(prefix + "JOIN mongo.feedback.olist_reviews r ON o.order_id=p.order_id",
                prefix + "LEFT JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id",
                prefix + "JOIN mongo.feedback.olist_reviews p ON o.order_id=p.order_id",
                prefix + "JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id JOIN pg.commerce.orders t ON o.order_id=t.order_id")) {
            assertThrows(SqlValidationException.class, () -> new SqlPlanner().plan(sql), sql);
        }
    }
    static final String INVESTIGATION = """
            SELECT o.order_id, p.payment_seq, p.amount
            FROM pg.commerce.orders o JOIN mysql.billing.payments p ON o.order_id = p.order_id
            WHERE o.status = 'delivered' AND o.delivered_date > o.estimated_delivery_date AND p.amount > 0
            ORDER BY o.order_id, p.payment_seq
            """;

    @Test
    void bindsQualifiedColumnsAcrossBothSources() {
        QueryPlan plan = new SqlPlanner().plan(INVESTIGATION);
        assertEquals(2, plan.tables().size());
        assertEquals(0, plan.joins().getFirst().left().sourceIndex());
        assertEquals(0, plan.joins().getFirst().right().sourceIndex());
        assertEquals(List.of(0, 5, 6), plan.projections().stream().map(QueryPlan.ColumnRef::rowIndex).toList());
        assertEquals(3, plan.filters().size());
        assertEquals("delivered", ((QueryPlan.Literal) plan.filters().getFirst().right()).value());
        assertEquals(BigDecimal.ZERO, ((QueryPlan.Literal) plan.filters().getLast().right()).value());
        assertEquals(2, plan.orderBy().size());
    }

    @Test
    void bindsDateAndLimit() {
        QueryPlan plan = new SqlPlanner().plan("SELECT order_id FROM pg.commerce.orders "
                + "WHERE delivered_date > DATE '2026-06-10' ORDER BY order_id DESC LIMIT 2");
        assertTrue(plan.joins().isEmpty());
        assertEquals(LocalDate.of(2026, 6, 10), ((QueryPlan.Literal) plan.filters().getFirst().right()).value());
        assertEquals(2, plan.limit());
        assertTrue(plan.orderBy().getFirst().descending());
    }

    @Test
    void rejectsUnsupportedOrInvalidQueries() {
        for (String sql : List.of(
                "DELETE FROM pg.commerce.orders", "SELECT * FROM pg.commerce.orders",
                "SELECT DISTINCT order_id FROM pg.commerce.orders", "SELECT order_id FROM unknown.schema.orders",
                "SELECT missing FROM pg.commerce.orders", "SELECT order_id FROM pg.commerce.orders o JOIN mysql.billing.payments p ON o.order_id=p.order_id",
                "SELECT o.order_id FROM pg.commerce.orders o LEFT JOIN mysql.billing.payments p ON o.order_id=p.order_id",
                "SELECT o.order_id FROM pg.commerce.orders o JOIN mysql.billing.payments p ON o.order_id=p.amount",
                "SELECT order_id FROM pg.commerce.orders WHERE status='a' OR status='b'",
                "SELECT order_id FROM pg.commerce.orders WHERE delivered_date > 1",
                "SELECT payment_seq FROM mysql.billing.payments WHERE payment_seq = 1.5",
                "SELECT order_id FROM pg.commerce.orders LIMIT 1001",
                "SELECT order_id FROM pg.commerce.orders; SELECT order_id FROM pg.commerce.orders")) {
            assertThrows(SqlValidationException.class, () -> new SqlPlanner().plan(sql), sql);
        }
    }
}
