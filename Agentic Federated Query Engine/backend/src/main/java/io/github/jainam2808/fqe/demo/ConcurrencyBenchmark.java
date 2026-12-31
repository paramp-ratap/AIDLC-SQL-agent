/* Learning walkthrough
 * Measures sequential and concurrent scheduling using the same logical workload.
 * Warmups and repeated samples reduce noise, while result checks protect correctness.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.connector.JdbcFixtureSources;
import io.github.jainam2808.fqe.execution.QueryControl;
import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SourceScan;
import io.github.jainam2808.fqe.sql.SqlPlanner;

import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Compares execution scheduling while holding SQL and pushdown strategy constant. */
public final class ConcurrencyBenchmark {
    private static final ScanPlanner.Mode MODE = ScanPlanner.Mode.OPTIMIZED;
    private static final Duration DEADLINE = Duration.ofSeconds(15);
    private static final int WARMUPS = 3;
    private static final int RUNS = 11;
    private static final String JOIN = "SELECT o.order_id, p.amount FROM pg.commerce.benchmark_orders o "
            + "JOIN mysql.billing.benchmark_payments p ON o.order_id=p.order_id "
            + "WHERE o.delivered_date>o.estimated_delivery_date AND p.amount>=1000 ORDER BY o.order_id,p.payment_seq";

    private record Sample(QueryExecutor.Result result, long nanos) {
    }

    public static void main(String[] args) throws Exception {
        var reader = new JdbcFixtureSources(JdbcLateDeliveryDemo.requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                JdbcLateDeliveryDemo.requiredEnvironment("FQE_MYSQL_READER_PASSWORD"));
        QueryPlan plan = new SqlPlanner().plan(JOIN);
        System.out.println("Concurrency benchmark: same optimized 800+800 source tables, " + WARMUPS + " warmups and " + RUNS + " measured pairs");
        paired("real-local-jdbc", plan, reader);
        paired("controlled-100ms-connector-delay", plan, new DelayedReader(reader, 100, 100));
        mixed(reader);
    }

    private static void paired(String name, QueryPlan plan, QueryExecutor.SourceReader reader) throws Exception {
        var executor = new QueryExecutor();
        List<Long> sequential = new ArrayList<>();
        List<Long> concurrent = new ArrayList<>();
        QueryExecutor.Result result = null;
        try (var service = new QueryService(reader, 2, 4)) {
            for (int i = 0; i < WARMUPS + RUNS; i++) {
                Sample a;
                Sample b;
                if (i % 2 == 0) {
                    a = sequential(executor, plan, reader);
                    b = concurrent(service, plan);
                } else {
                    b = concurrent(service, plan);
                    a = sequential(executor, plan, reader);
                }
                requireEqual(a.result(), b.result());
                result = b.result();
                if (result.rows().size() != 80) {
                    throw new IllegalStateException("Unexpected selective query result count");
                }
                if (i >= WARMUPS) {
                    sequential.add(a.nanos());
                    concurrent.add(b.nanos());
                }
            }
        }
        System.out.println(name + " | output=" + result.rows().size() + ", source rows=" + result.fetchedRows()
                + ", accounted row bytes=" + result.accountedRowBytes());
        print("SEQUENTIAL", sequential);
        print("CONCURRENT", concurrent);
    }

    private static Sample sequential(QueryExecutor executor, QueryPlan plan, QueryExecutor.SourceReader reader) throws SQLException {
        long start = System.nanoTime();
        var result = executor.execute(plan, reader, MODE);
        return new Sample(result, System.nanoTime() - start);
    }

    private static Sample concurrent(QueryService service, QueryPlan plan) throws Exception {
        long start = System.nanoTime();
        var result = service.submit(plan, MODE, DEADLINE).await();
        return new Sample(result, System.nanoTime() - start);
    }

    private static void mixed(JdbcFixtureSources sources) throws Exception {
        var planner = new SqlPlanner();
        var pg = planner.plan("SELECT order_id FROM pg.commerce.benchmark_orders ORDER BY order_id");
        var my = planner.plan("SELECT order_id FROM mysql.billing.payments ORDER BY order_id");
        List<QueryPlan> workload = List.of(pg, my, pg, my, pg, my);
        var executor = new QueryExecutor();
        var delayed = new DelayedReader(sources, 200, 0);
        List<QueryExecutor.Result> expected = new ArrayList<>();
        long start = System.nanoTime();
        for (QueryPlan plan : workload) {
            expected.add(executor.execute(plan, delayed, MODE));
        }
        long sequentialNanos = System.nanoTime() - start;

        var gated = new GatedReader(delayed);
        try (var service = new QueryService(gated, 2, 4)) {
            List<QueryService.Handle> accepted = new ArrayList<>();
            start = System.nanoTime();
            try {
                accepted.add(service.submit(pg, MODE, DEADLINE));
                accepted.add(service.submit(my, MODE, DEADLINE));
                if (!gated.firstTwo.await(3, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Both source workers did not start");
                }
                for (int i = 2; i < workload.size(); i++) {
                    accepted.add(service.submit(workload.get(i), MODE, DEADLINE));
                }
                var full = service.capacity();
                if (full.active() != 2 || full.queued() != 4) {
                    throw new IllegalStateException("Unexpected admission capacity: " + full);
                }
                try {
                    service.submit(my, MODE, DEADLINE);
                    throw new IllegalStateException("Overload was not rejected");
                } catch (RejectedExecutionException expectedRejection) {
                    System.out.println("mixed-load | active=" + full.active() + ", queued=" + full.queued() + ", accepted=6, rejected=1");
                }
            } finally {
                gated.release.countDown();
            }
            for (int i = 0; i < accepted.size(); i++) {
                requireEqual(expected.get(i), accepted.get(i).await());
            }
            long concurrentNanos = System.nanoTime() - start;
            if (gated.postgresPeak.get() != 1 || gated.mysqlPeak.get() != 1) {
                throw new IllegalStateException("Per-source concurrency limit violated");
            }
            System.out.printf(Locale.ROOT, "mixed-load | sequential batch=%.3f ms, scheduled batch=%.3f ms, source peak PG=%d MY=%d%n",
                    millis(sequentialNanos), millis(concurrentNanos), gated.postgresPeak.get(), gated.mysqlPeak.get());
            for (int i = 0; i < accepted.size(); i++) {
                QueryService.Timing timing = accepted.get(i).timing();
                System.out.printf(Locale.ROOT, "job=%d source=%s queue=%.3f ms execution=%.3f ms total=%.3f ms%n",
                        i + 1, i % 2 == 0 ? "PG-slow" : "MY-quick", millis(timing.queueWait().toNanos()),
                        millis(timing.execution().toNanos()), millis(timing.total().toNanos()));
            }
        }
    }

    private static void requireEqual(QueryExecutor.Result expected, QueryExecutor.Result actual) {
        if (!expected.equals(actual)) {
            throw new IllegalStateException("Concurrent result differs from sequential result");
        }
    }

    private static void print(String label, List<Long> times) {
        var sorted = times.stream().sorted().toList();
        System.out.printf(Locale.ROOT, "%s | median=%.3f ms, min=%.3f ms, max=%.3f ms%n", label,
                millis(sorted.get(RUNS / 2)), millis(sorted.getFirst()), millis(sorted.getLast()));
        System.out.println("Samples ms: " + times.stream().map(time -> String.format(Locale.ROOT, "%.3f", millis(time))).toList());
    }

    private static double millis(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static class DelayedReader implements QueryExecutor.SourceReader {
        private final JdbcFixtureSources delegate;
        private final int postgresDelay;
        private final int mysqlDelay;

        DelayedReader(JdbcFixtureSources delegate, int postgresDelay, int mysqlDelay) {
            this.delegate = delegate;
            this.postgresDelay = postgresDelay;
            this.mysqlDelay = mysqlDelay;
        }

        private void delay(SourceScan scan) throws SQLException {
            try {
                Thread.sleep(scan.table().isPostgres() ? postgresDelay : mysqlDelay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SQLException("Controlled source delay interrupted", e);
            }
        }

        @Override
        public List<Row> read(SourceScan scan) throws SQLException {
            delay(scan);
            return delegate.read(scan);
        }

        @Override
        public List<Row> read(SourceScan scan, QueryControl control) throws SQLException {
            control.check();
            delay(scan);
            return delegate.read(scan, control);
        }
    }

    private static final class GatedReader implements QueryExecutor.SourceReader {
        private final DelayedReader reader;
        private final CountDownLatch firstTwo = new CountDownLatch(2);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger postgresActive = new AtomicInteger();
        private final AtomicInteger mysqlActive = new AtomicInteger();
        private final AtomicInteger postgresPeak = new AtomicInteger();
        private final AtomicInteger mysqlPeak = new AtomicInteger();

        GatedReader(DelayedReader reader) {
            this.reader = reader;
        }

        @Override
        public List<Row> read(SourceScan scan) throws SQLException {
            return reader.read(scan);
        }

        @Override
        public List<Row> read(SourceScan scan, QueryControl control) throws SQLException {
            AtomicInteger active = scan.table().isPostgres() ? postgresActive : mysqlActive;
            AtomicInteger peak = scan.table().isPostgres() ? postgresPeak : mysqlPeak;
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            firstTwo.countDown();
            try {
                if (!release.await(3, TimeUnit.SECONDS)) {
                    throw new SQLException("Benchmark admission gate timed out");
                }
                return reader.read(scan, control);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SQLException(e);
            } finally {
                active.decrementAndGet();
            }
        }
    }
}
