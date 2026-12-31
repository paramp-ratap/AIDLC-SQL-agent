/* Learning walkthrough
 * Demonstrates the full submitted-SQL path through planning and execution.
 * Compare its entry point with LateDeliveryDemo to see how a fixed investigation becomes reusable query processing.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.connector.JdbcFixtureSources;
import io.github.jainam2808.fqe.connector.MongoFixtureSources;
import io.github.jainam2808.fqe.catalog.SourceTable;
import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.SqlPlanner;
import io.github.jainam2808.fqe.sql.ScanPlanner;

import java.time.Duration;

public final class SqlQueryDemo {
    public static final String DEFAULT_QUERY = """
            SELECT o.order_id, p.payment_seq, p.amount
            FROM pg.commerce.orders o JOIN mysql.billing.payments p ON o.order_id = p.order_id
            WHERE o.status = 'delivered' AND o.delivered_date > o.estimated_delivery_date AND p.amount > 0
            ORDER BY o.order_id, p.payment_seq
            """;

    private SqlQueryDemo() {
    }

    public static void main(String[] args) throws Exception {
        String sql = System.getenv().getOrDefault("FQE_SQL", DEFAULT_QUERY);
        var plan = new SqlPlanner().plan(sql);
        var sources = new JdbcFixtureSources(JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"));
        var mode = ScanPlanner.Mode.valueOf(System.getenv().getOrDefault("FQE_SCAN_MODE", "OPTIMIZED"));
        if (plan.tables().stream().anyMatch(table -> table.table().backend() == SourceTable.Backend.MONGODB)) {
            try (var mongo = new MongoFixtureSources(sources, JdbcLateDeliveryDemo.requiredEnvironment("FQE_MONGO_READER_PASSWORD"))) {
                run(plan, mongo, mode);
            }
        } else {
            run(plan, sources, mode);
        }
    }

    private static void run(QueryPlan plan, QueryExecutor.SourceReader sources, ScanPlanner.Mode mode) throws Exception {
        try (var service = new QueryService(sources, 2, 4)) {
            var result = service.submit(plan, mode, Duration.ofSeconds(15)).await();
            System.out.println("Scan mode: " + mode + ", execution: bounded concurrent source scans");
            ScanPlanner.plan(plan, mode).forEach(scan -> System.out.println("Scan " + scan));
            System.out.println(String.join("|", result.columns()));
            result.rows().forEach(row -> System.out.println(row.values()));
            System.out.println("Fetched source rows: " + result.fetchedRows());
            System.out.println("Fetched source cells: " + result.fetchedCells());
            System.out.println("Rows before coordinator filter: " + result.intermediateRows());
            System.out.println("Accounted row bytes: " + result.accountedRowBytes());
            if (result.partitionMetrics() != null) {
                System.out.println("Historical partitions: " + result.partitionMetrics());
            }
        }
    }
}
