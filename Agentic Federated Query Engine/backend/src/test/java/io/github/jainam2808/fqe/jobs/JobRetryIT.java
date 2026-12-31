package io.github.jainam2808.fqe.jobs;

import io.github.jainam2808.fqe.sql.ScanPlanner;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class JobRetryIT {
    @Test
    void expiredAttemptCannotPublishOrFailTheReplacement() throws Exception {
        String base = "jdbc:postgresql://127.0.0.1:15432/fqe_demo?sslmode=disable";
        String password = System.getenv("FQE_POSTGRES_ADMIN_PASSWORD");
        assertNotNull(password);
        var admin = new JdbcTemplate(new DriverManagerDataSource(base, "fqe_admin", password));
        String schema = "retry_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE SCHEMA " + schema);
        try {
            var source = new DriverManagerDataSource(base + "&currentSchema=" + schema, "fqe_admin", password);
            new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
            var jdbc = new JdbcTemplate(source);
            var repository = new JobRepository(jdbc, new DataSourceTransactionManager(source),
                    JsonMapper.builder().build(), 1, 4, 0, 0);
            UUID worker = UUID.randomUUID();
            repository.heartbeat(worker, 2, 1);
            var healthy = repository.workerHealth().getFirst();
            assertEquals("HEALTHY", healthy.status());
            assertEquals(1, healthy.activeHandles());
            jdbc.update("UPDATE execution_workers SET last_heartbeat_at=statement_timestamp()-interval '4 seconds' WHERE worker_id=?", worker);
            assertEquals("STALE", repository.workerHealth().getFirst().status());
            repository.heartbeat(worker, 2, 0);
            assertEquals("HEALTHY", repository.workerHealth().getFirst().status());
            repository.stopWorker(worker);
            repository.heartbeat(worker, 2, 1);
            assertEquals("STOPPED", repository.workerHealth().getFirst().status());
            assertEquals(0, repository.workerHealth().getFirst().activeHandles());

            var payload = new ResultCodec.Payload("[]", "{}", List.of("[]"), 2, "0".repeat(64));
            UUID id = admit(repository);
            int first = repository.claimNext(true).orElseThrow().attempt();
            var firstStarted = repository.get(id).startedAt();
            expire(jdbc, id);
            assertFalse(repository.renew(id, first));
            assertFalse(repository.succeed(id, first, payload));
            repository.expireRunning();
            int second = repository.claimNext(true).orElseThrow().attempt();
            assertEquals(first + 1, second);
            assertEquals(firstStarted, jdbc.queryForObject("SELECT first_started_at FROM query_jobs WHERE id=?",
                    java.time.OffsetDateTime.class, id).toInstant());
            assertFalse(repository.succeed(id, first, payload));
            repository.fail(id, first, JobState.FAILED, "STALE", "stale");
            assertEquals(JobState.RUNNING, repository.get(id).state());
            var gate = new CyclicBarrier(2);
            try (var contenders = Executors.newFixedThreadPool(2)) {
                java.util.concurrent.Callable<Boolean> publish = () -> {
                    gate.await(2, TimeUnit.SECONDS);
                    return repository.succeed(id, second, payload);
                };
                var a = contenders.submit(publish);
                var b = contenders.submit(publish);
                assertNotEquals(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
            }
            assertFalse(repository.succeed(id, second, payload));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM query_results WHERE job_id=?", Integer.class, id));

            UUID exhausted = admit(repository);
            repository.claimNext(true).orElseThrow();
            expire(jdbc, exhausted);
            repository.expireRunning();
            repository.claimNext(true).orElseThrow();
            expire(jdbc, exhausted);
            repository.expireRunning();
            assertEquals(JobState.INTERRUPTED, repository.get(exhausted).state());
            assertTrue(repository.claimNext(true).isEmpty());

            UUID cancelled = admit(repository);
            repository.claimNext(true).orElseThrow();
            repository.cancel("owner", cancelled);
            expire(jdbc, cancelled);
            repository.expireRunning();
            assertEquals(JobState.CANCELLED, repository.get(cancelled).state());

            UUID timedOut = admit(repository);
            repository.claimNext(true).orElseThrow();
            jdbc.update("UPDATE query_jobs SET deadline=clock_timestamp()-interval '1 second' WHERE id=?", timedOut);
            expire(jdbc, timedOut);
            repository.expireRunning();
            assertEquals(JobState.TIMED_OUT, repository.get(timedOut).state());
            UUID failed = admit(repository);
            int claim = repository.claimNext(true).orElseThrow().attempt();
            repository.fail(failed, claim, JobState.FAILED, "SOURCE_FAILURE", "Synthetic failure");
            assertTrue(repository.claimNext(true).isEmpty());

            var metrics = repository.workerMetrics("owner");
            assertEquals(5, metrics.jobs());
            assertEquals(5, metrics.queueSamples());
            assertEquals(2, metrics.retriedJobs());
            assertEquals(1, metrics.failed());
            assertEquals(1, metrics.interrupted());
            assertEquals(1, metrics.cancelled());
            assertEquals(1, metrics.timedOut());
            assertEquals(1, metrics.succeeded());
            assertTrue(metrics.queueMedianMillis() >= 0);
            assertTrue(metrics.queueP95Millis() >= metrics.queueMedianMillis());
            assertEquals(0, repository.workerMetrics("reviewer").jobs());
            assertNull(repository.workerMetrics("reviewer").queueMedianMillis());
        } finally {
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private static UUID admit(JobRepository repository) {
        return repository.admit("owner", "SELECT id FROM pg.example.test", ScanPlanner.Mode.OPTIMIZED,
                30, null, "{}").job().queryId();
    }

    private static void expire(JdbcTemplate jdbc, UUID id) {
        jdbc.update("UPDATE query_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?", id);
    }
}
