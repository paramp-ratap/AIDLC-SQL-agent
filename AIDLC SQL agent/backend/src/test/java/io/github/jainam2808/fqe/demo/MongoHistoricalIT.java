/* Learning walkthrough
 * Integration test: exercises actual dependency boundaries; seed the documented local fixtures first.
 * Focus: MongoHistorical. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: bsonPredicateProjectionAndReversedComparisonMatchBaseline, cursorCapRejectsUnboundedScanAndLaterRangeReadSucceeds, submittedSqlExecutesAcrossThreeActualDatabases.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.catalog.SourceTable;
import io.github.jainam2808.fqe.connector.JdbcFixtureSources;
import io.github.jainam2808.fqe.connector.MongoFixtureSources;
import io.github.jainam2808.fqe.execution.QueryLimitExceededException;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SourceScan;
import io.github.jainam2808.fqe.sql.SqlPlanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "FQE_MONGO_READER_PASSWORD", matches = ".+")
class MongoHistoricalIT {
    private static final SourceScan.OrderIdRange FIRST_RANGE = new SourceScan.OrderIdRange("00", "02");
    private static final String QUERY = "SELECT o.order_id,p.payment_seq,r.record_id,p.amount,r.rating "
            + "FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id "
            + "JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id "
            + "WHERE o.status='delivered' AND o.delivered_date>o.estimated_delivery_date AND p.amount>0 AND r.rating<=2 "
            + "ORDER BY p.amount DESC,o.order_id,p.payment_seq,r.record_id LIMIT 10";

    private static MongoFixtureSources sources() {
        return new MongoFixtureSources(new JdbcFixtureSources(
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD")),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MONGO_READER_PASSWORD"));
    }

    @Test
    void bsonPredicateProjectionAndReversedComparisonMatchBaseline() throws Exception {
        var planner = new SqlPlanner();
        var plan = planner.plan("SELECT order_id,record_id,rating FROM mongo.feedback.olist_reviews WHERE rating<=2");
        try (var reader = sources()) {
            var baseline = reader.read(range(ScanPlanner.plan(plan, ScanPlanner.Mode.BASELINE).getFirst()));
            var optimized = reader.read(range(ScanPlanner.plan(plan, ScanPlanner.Mode.OPTIMIZED).getFirst()));
            assertFalse(optimized.isEmpty());
            assertTrue(optimized.size() < baseline.size());
            List<Row> expected = baseline.stream().filter(row -> (Long) row.valueAt(3) <= 2)
                    .map(row -> row.project(0, 1, 3)).toList();
            assertEquals(expected, optimized);
            assertInstanceOf(Long.class, optimized.getFirst().valueAt(1));
            assertInstanceOf(Long.class, optimized.getFirst().valueAt(2));

            var reversed = planner.plan("SELECT order_id,record_id,rating FROM mongo.feedback.olist_reviews WHERE 2>=rating");
            assertEquals(optimized, reader.read(range(ScanPlanner.plan(reversed, ScanPlanner.Mode.OPTIMIZED).getFirst())));
        }
    }

    @Test
    void cursorCapRejectsUnboundedScanAndLaterRangeReadSucceeds() throws Exception {
        try (var reader = sources()) {
            assertThrows(QueryLimitExceededException.class,
                    () -> reader.read(new SourceScan(SourceTable.OLIST_REVIEWS, List.of(0), List.of())));
            var records = reader.read(new SourceScan(SourceTable.OLIST_REVIEWS, List.of(0), List.of(), FIRST_RANGE));
            assertFalse(records.isEmpty());
            assertTrue(records.size() <= 1000);
        }
    }

    @Test
    void submittedSqlExecutesAcrossThreeActualDatabases() throws Exception {
        try (var reader = sources(); var service = new QueryService(reader, 1, 4)) {
            var result = service.submit(QUERY, ScanPlanner.Mode.OPTIMIZED, Duration.ofSeconds(60)).await();
            assertEquals(10, result.rows().size());
            assertEquals(List.of("o.order_id", "p.payment_seq", "r.record_id", "p.amount", "r.rating"), result.columns());
            assertEquals(6535, result.fetchedRows().get("pg.commerce.olist_orders"));
            assertEquals(103877, result.fetchedRows().get("mysql.billing.olist_payments"));
            assertEquals(14575, result.fetchedRows().get("mongo.feedback.olist_reviews"));
            assertEquals(4162, result.intermediateRows());
        }
    }

    private static SourceScan range(SourceScan scan) {
        return new SourceScan(scan.table(), scan.columns(), scan.predicates(), FIRST_RANGE);
    }
}
