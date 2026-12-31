/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: ScanPlanner. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: mongoPushesScalarIntegerComparisonAndRetainsOtherPredicates, pushesSourceLocalDateAndDecimalButKeepsTextLocal, preservesUnselectedJoinFilterAndSortColumns.
 */
package io.github.jainam2808.fqe.sql;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScanPlannerTest {
    @Test
    void mongoPushesScalarIntegerComparisonAndRetainsOtherPredicates() {
        var plan = new SqlPlanner().plan("SELECT record_id FROM mongo.feedback.olist_reviews "
                + "WHERE 2>=rating AND rating<>1 AND record_id=rating AND review_id='abc' AND rating=NULL");
        var scan = ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED).getFirst();
        assertEquals(1, scan.predicates().size());
        assertEquals(List.of(1, 2, 3), scan.columns());
    }
    @Test
    void pushesSourceLocalDateAndDecimalButKeepsTextLocal() {
        var plan = new SqlPlanner().plan(SqlPlannerTest.INVESTIGATION);
        var optimized = ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED);
        assertEquals(1, optimized.get(0).predicates().size());
        assertEquals(1, optimized.get(1).predicates().size());
        assertEquals(List.of(0, 1, 2, 3), optimized.get(0).columns());
        assertEquals(List.of(0, 1, 2), optimized.get(1).columns());
        assertTrue(ScanPlanner.plan(plan, ScanPlanner.Mode.BASELINE).stream().allMatch(scan -> scan.predicates().isEmpty()));
    }

    @Test
    void preservesUnselectedJoinFilterAndSortColumns() {
        var plan = new SqlPlanner().plan("SELECT o.order_id FROM pg.commerce.orders o "
                + "JOIN mysql.billing.payments p ON o.order_id=p.order_id WHERE p.amount > 10 ORDER BY p.amount");
        var scans = ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED);
        assertEquals(List.of(0), scans.get(0).columns());
        assertEquals(List.of(0, 2), scans.get(1).columns());
        assertEquals(1, scans.get(1).predicates().size());
    }

    @Test
    void retainsCrossSourceAndUnsafeLiteralComparisonsLocally() {
        var plan = new SqlPlanner().plan("SELECT o.order_id FROM pg.commerce.orders o "
                + "JOIN mysql.billing.payments p ON o.order_id=p.order_id "
                + "WHERE o.order_id=p.order_id AND p.amount > 0.001 AND p.amount <> NULL");
        assertTrue(ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED).stream().allMatch(scan -> scan.predicates().isEmpty()));
    }
}
