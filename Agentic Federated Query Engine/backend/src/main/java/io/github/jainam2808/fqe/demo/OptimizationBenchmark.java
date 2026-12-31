/* Learning walkthrough
 * Measures paired baseline and optimized execution against deterministic data.
 * It checks equivalent results before interpreting data transfer and timing differences.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.connector.JdbcFixtureSources;
import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.ScanPlanner.Mode;
import io.github.jainam2808.fqe.sql.SqlPlanner;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Paired baseline/optimized measurements on deterministic local benchmark data. */
public final class OptimizationBenchmark {
    private static final int WARMUPS = 3;
    private static final int RUNS = 9;
    private static final String FROM = " FROM pg.commerce.benchmark_orders o "
            + "JOIN mysql.billing.benchmark_payments p ON o.order_id = p.order_id ";
    private static final String ORDER = " ORDER BY o.order_id, p.payment_seq";

    private record Workload(String name, String sql, int results, int optimizedRows, int optimizedCells) {
    }

    private record Sample(QueryExecutor.Result result, long nanos) {
    }

    public static void main(String[] args) throws SQLException {
        var sources = new JdbcFixtureSources(JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"));
        List<Workload> workloads = List.of(
                new Workload("selective", "SELECT o.order_id, p.amount" + FROM
                        + "WHERE o.delivered_date > o.estimated_delivery_date AND p.amount >= 1000" + ORDER,
                        80, 160, 480),
                new Workload("projection-only", "SELECT o.order_id" + FROM + ORDER, 800, 1600, 2400),
                new Workload("low-benefit", "SELECT o.order_id, o.status, o.delivered_date, o.estimated_delivery_date, "
                        + "p.order_id, p.payment_seq, p.amount" + FROM + "WHERE p.amount >= 0" + ORDER,
                        800, 1600, 5600));

        System.out.println("Benchmark: 800 orders + 800 payments; " + WARMUPS + " warmups and " + RUNS + " measured pairs per query");
        for (Workload workload : workloads) {
            benchmark(workload, sources);
        }
    }

    private static void benchmark(Workload workload, JdbcFixtureSources sources) throws SQLException {
        QueryPlan plan = new SqlPlanner().plan(workload.sql());
        QueryExecutor executor = new QueryExecutor();
        List<Long> baselineTimes = new ArrayList<>();
        List<Long> optimizedTimes = new ArrayList<>();
        QueryExecutor.Result baseline = null;
        QueryExecutor.Result optimized = null;
        for (int i = 0; i < WARMUPS + RUNS; i++) {
            // Alternate order to reduce systematic warm-cache advantage for either mode.
            Mode first = i % 2 == 0 ? Mode.BASELINE : Mode.OPTIMIZED;
            Mode second = first == Mode.BASELINE ? Mode.OPTIMIZED : Mode.BASELINE;
            Sample firstSample = measure(executor, plan, sources, first);
            Sample secondSample = measure(executor, plan, sources, second);
            Sample baselineSample = first == Mode.BASELINE ? firstSample : secondSample;
            Sample optimizedSample = first == Mode.OPTIMIZED ? firstSample : secondSample;
            baseline = baselineSample.result();
            optimized = optimizedSample.result();
            if (!baseline.rows().equals(optimized.rows()) || !baseline.columns().equals(optimized.columns())
                    || baseline.rows().size() != workload.results() || total(baseline.fetchedRows()) != 1600
                    || total(baseline.fetchedCells()) != 5600 || total(optimized.fetchedRows()) != workload.optimizedRows()
                    || total(optimized.fetchedCells()) != workload.optimizedCells()) {
                throw new IllegalStateException("Benchmark result or source count differs from oracle: " + workload.name());
            }
            if (i >= WARMUPS) {
                baselineTimes.add(baselineSample.nanos());
                optimizedTimes.add(optimizedSample.nanos());
            }
        }

        System.out.println(workload.name() + " | result rows=" + workload.results());
        print("BASELINE", baseline, baselineTimes);
        print("OPTIMIZED", optimized, optimizedTimes);
    }

    private static Sample measure(QueryExecutor executor, QueryPlan plan, JdbcFixtureSources sources, Mode mode)
            throws SQLException {
        long start = System.nanoTime();
        QueryExecutor.Result result = executor.execute(plan, sources, mode);
        return new Sample(result, System.nanoTime() - start);
    }

    private static int total(java.util.Map<String, Integer> counts) {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    private static void print(String mode, QueryExecutor.Result result, List<Long> times) {
        List<Long> ordered = times.stream().sorted().toList();
        System.out.printf(Locale.ROOT, "%s | source rows=%d, cells=%d, intermediate=%d, median=%.3f ms, min=%.3f ms, max=%.3f ms%n",
                mode, total(result.fetchedRows()), total(result.fetchedCells()), result.intermediateRows(),
                ordered.get(RUNS / 2) / 1_000_000.0, ordered.getFirst() / 1_000_000.0, ordered.getLast() / 1_000_000.0);
        System.out.println("Samples ms: " + times.stream().map(time -> String.format(Locale.ROOT, "%.3f", time / 1_000_000.0)).toList());
    }
}
