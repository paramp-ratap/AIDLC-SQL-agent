/* Learning walkthrough
 * Verifies historical execution against an independent CSV-derived oracle.
 * Repeated paired samples distinguish measured performance from expected correctness.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.connector.JdbcFixtureSources;
import io.github.jainam2808.fqe.connector.MongoFixtureSources;
import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.ScanPlanner.Mode;
import io.github.jainam2808.fqe.sql.SqlPlanner;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Independent CSV oracle verification and paired historical-data benchmarks. */
public final class OlistBenchmark {
    private static final int WARMUPS = 1;
    private static final int RUNS = 3;
    private static final Duration DEADLINE = Duration.ofSeconds(60);
    private static final String ORDERS = "pg.commerce.olist_orders";
    private static final String PAYMENTS = "mysql.billing.olist_payments";
    private static final String REVIEWS = "mongo.feedback.olist_reviews";
    private static final String QUERY = """
            SELECT o.order_id, p.payment_seq, p.amount
            FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id
            WHERE o.status='delivered' AND o.delivered_date>o.estimated_delivery_date AND p.amount>0
            """;
    private static final String THREE_QUERY = """
            SELECT o.order_id, p.payment_seq, r.record_id, p.amount, r.rating
            FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id
            JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id
            WHERE o.status='delivered' AND o.delivered_date>o.estimated_delivery_date AND p.amount>0 AND r.rating<=2
            """;

    private record Sample(QueryExecutor.Result result, long nanos, long sampledHeapPeak) {
    }

    private record Measurement(long nanos, long sampledHeapPeak) {
    }

    public static void main(String[] args) throws Exception {
        boolean three = args.length == 1 && args[0].equals("three");
        if (args.length != 0 && !three) {
            throw new IllegalArgumentException("Expected no argument or 'three' for the MongoDB workload");
        }
        Properties oracle = new Properties();
        try (var input = Files.newBufferedReader(Path.of("../datasets/generated/olist/oracle.properties"))) {
            oracle.load(input);
        }
        var reader = new JdbcFixtureSources(JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"));
        if (three) {
            try (var mongo = new MongoFixtureSources(reader, JdbcLateDeliveryDemo.requiredEnvironment("FQE_MONGO_READER_PASSWORD"))) {
                run(oracle, mongo, true);
            }
        } else {
            run(oracle, reader, false);
        }
    }

    private static void run(Properties oracle, QueryExecutor.SourceReader reader, boolean three) throws Exception {
        var planner = new SqlPlanner();
        String query = three ? THREE_QUERY : QUERY;
        String tieKeys = "o.order_id, p.payment_seq" + (three ? ", r.record_id" : "");
        String prefix = three ? "three_" : "";
        QueryPlan evidence = planner.plan(query + " ORDER BY " + tieKeys);
        QueryPlan topTen = planner.plan(query + " ORDER BY p.amount DESC, " + tieKeys + " LIMIT 10");
        System.out.println("Olist " + (three ? "three-source" : "two-source") + " benchmark: " + WARMUPS
                + " warmup and " + RUNS + " measured pairs; concurrent source lanes in both modes");
        System.out.printf(Locale.ROOT, "JVM max heap: %.1f MiB%n", mib(Runtime.getRuntime().maxMemory()));
        try (var service = new QueryService(reader, 1, 4)) {
            List<Measurement> baseline = new ArrayList<>();
            List<Measurement> optimized = new ArrayList<>();
            for (int i = 0; i < WARMUPS + RUNS; i++) {
                Sample a;
                Sample b;
                if (i % 2 == 0) {
                    a = measure(service, evidence, Mode.BASELINE);
                    b = measure(service, evidence, Mode.OPTIMIZED);
                } else {
                    b = measure(service, evidence, Mode.OPTIMIZED);
                    a = measure(service, evidence, Mode.BASELINE);
                }
                verify(a.result(), Mode.BASELINE, oracle, prefix + "evidence_sha256", number(oracle, prefix + "evidence_count"), three);
                verify(b.result(), Mode.OPTIMIZED, oracle, prefix + "evidence_sha256", number(oracle, prefix + "evidence_count"), three);
                require(a.result().rows().equals(b.result().rows()) && a.result().columns().equals(b.result().columns()),
                        "ordered evidence parity");
                System.out.printf(Locale.ROOT, "Pair %d (%s): baseline=%.3f s optimized=%.3f s, digest verified%n",
                        i + 1, i < WARMUPS ? "warmup" : "measured", seconds(a.nanos()), seconds(b.nanos()));
                if (i >= WARMUPS) {
                    if (i == WARMUPS) {
                        printMetrics(Mode.BASELINE, a.result(), three);
                        printMetrics(Mode.OPTIMIZED, b.result(), three);
                    }
                    baseline.add(new Measurement(a.nanos(), a.sampledHeapPeak()));
                    optimized.add(new Measurement(b.nanos(), b.sampledHeapPeak()));
                }
            }
            printMeasurements(Mode.BASELINE, baseline);
            printMeasurements(Mode.OPTIMIZED, optimized);

            Sample topBase = measure(service, topTen, Mode.BASELINE);
            Sample topOpt = measure(service, topTen, Mode.OPTIMIZED);
            verify(topBase.result(), Mode.BASELINE, oracle, prefix + "top10_sha256", 10, three);
            verify(topOpt.result(), Mode.OPTIMIZED, oracle, prefix + "top10_sha256", 10, three);
            require(topBase.result().rows().equals(topOpt.result().rows()), "global top ten parity");
            System.out.printf(Locale.ROOT, "Global top 10 verified: baseline %.3f s, optimized %.3f s, SHA-256=%s%n",
                    seconds(topBase.nanos()), seconds(topOpt.nanos()), digest(topOpt.result().rows(), three));
            System.out.println("Top 10 optimized partition metrics: " + topOpt.result().partitionMetrics());
        }
    }

    private static Sample measure(QueryService service, QueryPlan plan, Mode mode) throws Exception {
        var memory = ManagementFactory.getMemoryMXBean();
        var peak = new AtomicLong(memory.getHeapMemoryUsage().getUsed());
        try (var sampler = Executors.newSingleThreadScheduledExecutor()) {
            sampler.scheduleAtFixedRate(() -> peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max),
                    0, 25, TimeUnit.MILLISECONDS);
            long start = System.nanoTime();
            try {
                var result = service.submit(plan, mode, DEADLINE).await();
                long elapsed = System.nanoTime() - start;
                peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
                return new Sample(result, elapsed, peak.get());
            } finally {
                sampler.shutdownNow();
            }
        }
    }

    private static void verify(QueryExecutor.Result result, Mode mode, Properties oracle, String hashKey, int expectedRows, boolean three) {
        boolean baseline = mode == Mode.BASELINE;
        int orders = number(oracle, baseline ? "orders" : "late_orders");
        int payments = number(oracle, baseline ? "payments" : "positive_payments");
        var columns = three ? List.of("o.order_id", "p.payment_seq", "r.record_id", "p.amount", "r.rating")
                : List.of("o.order_id", "p.payment_seq", "p.amount");
        require(result.columns().equals(columns), "output columns");
        require(result.rows().size() == expectedRows, "output cardinality");
        require(digest(result.rows(), three).equals(oracle.getProperty(hashKey)), "ordered CSV oracle digest");
        require(result.fetchedRows().get(ORDERS) == orders && result.fetchedRows().get(PAYMENTS) == payments, "source rows");
        require(result.fetchedCells().get(ORDERS) == orders * 4 && result.fetchedCells().get(PAYMENTS) == payments * 3, "source cells");
        String joinKey = (three ? "three_" : "") + (baseline ? "baseline_join_rows" : "optimized_join_rows");
        require(result.intermediateRows() == number(oracle, joinKey), "intermediate rows");
        var partitions = result.partitionMetrics();
        require(partitions.batches() == 128 && partitions.peakSourceRows() <= 1000 && partitions.peakBuildRows() <= 1000,
                "partition count and row caps");
        if (baseline) {
            int expectedPeak = Math.max(number(oracle, "max_order_range_rows"), number(oracle, "max_payment_range_rows"));
            if (three) {
                expectedPeak = Math.max(expectedPeak, number(oracle, "max_review_range_rows"));
            }
            require(partitions.peakSourceRows() == expectedPeak, "baseline peak source rows");
        }
        if (three) {
            int reviews = number(oracle, baseline ? "reviews" : "low_reviews");
            require(result.fetchedRows().get(REVIEWS) == reviews, "MongoDB source rows");
            require(result.fetchedCells().get(REVIEWS) == reviews * (baseline ? 4 : 3), "MongoDB projected cells");
            require(partitions.firstJoinRows() == number(oracle, baseline ? "three_baseline_first_join_rows" : "three_optimized_first_join_rows"),
                    "first join cardinality");
            require(partitions.joinOrders().values().stream().mapToInt(Integer::intValue).sum() == 128, "recorded join orders");
            if (hashKey.equals("three_evidence_sha256")) {
                require(result.rows().stream().map(row -> row.valueAt(0)).distinct().count() == number(oracle, "three_distinct_orders"),
                        "distinct evidence orders");
            }
        } else {
            require(partitions.totalBuildRows() <= payments && partitions.totalBuildRows() <= orders, "smaller hash input");
        }
    }

    private static int number(Properties oracle, String key) {
        return Integer.parseInt(oracle.getProperty(key));
    }

    private static void require(boolean condition, String invariant) {
        if (!condition) {
            throw new IllegalStateException("Olist benchmark verification failed: " + invariant);
        }
    }

    private static String digest(List<Row> rows, boolean three) {
        try {
            var hasher = MessageDigest.getInstance("SHA-256");
            for (Row row : rows) {
                BigDecimal amount = ((BigDecimal) row.valueAt(three ? 3 : 2)).setScale(2, RoundingMode.UNNECESSARY);
                String line = row.valueAt(0) + "|" + row.valueAt(1) + "|" + (three ? row.valueAt(2) + "|" : "")
                        + amount.toPlainString() + (three ? "|" + row.valueAt(4) : "") + "\n";
                hasher.update(line.getBytes(StandardCharsets.US_ASCII));
            }
            return HexFormat.of().formatHex(hasher.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void printMetrics(Mode mode, QueryExecutor.Result result, boolean three) {
        System.out.println(mode + " | source rows=" + result.fetchedRows() + ", cells=" + result.fetchedCells()
                + ", joined=" + result.intermediateRows() + ", output=" + result.rows().size() + ", digest=" + digest(result.rows(), three));
        System.out.println("Partition metrics: " + result.partitionMetrics() + ", total accounted row bytes=" + result.accountedRowBytes());
    }

    private static void printMeasurements(Mode mode, List<Measurement> samples) {
        var sorted = samples.stream().map(Measurement::nanos).sorted().toList();
        System.out.printf(Locale.ROOT, "%s | median=%.3f s, min=%.3f s, max=%.3f s%n", mode,
                seconds(sorted.get(RUNS / 2)), seconds(sorted.getFirst()), seconds(sorted.getLast()));
        System.out.println("Samples seconds: " + samples.stream().map(sample -> String.format(Locale.ROOT, "%.3f", seconds(sample.nanos()))).toList());
        System.out.println("Sampled JVM heap peaks MiB: " + samples.stream()
                .map(sample -> String.format(Locale.ROOT, "%.1f", mib(sample.sampledHeapPeak()))).toList());
    }

    private static double seconds(long nanos) {
        return nanos / 1_000_000_000.0;
    }

    private static double mib(long bytes) {
        return bytes / (1024.0 * 1024.0);
    }
}
