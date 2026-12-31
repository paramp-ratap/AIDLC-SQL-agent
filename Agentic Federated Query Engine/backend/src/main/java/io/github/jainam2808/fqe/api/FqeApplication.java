/* Learning walkthrough
 * The Spring Boot entry point assembles application dependencies as beans.
 * Dependency injection supplies the same catalog, connectors, repositories and services to controllers; lifecycle callbacks start and close managed resources.
 */
package io.github.jainam2808.fqe.api;

import io.github.jainam2808.fqe.agent.OllamaPlanningModel;
import io.github.jainam2808.fqe.agent.GroqPlanningModel;
import io.github.jainam2808.fqe.agent.PlanningModel;
import io.github.jainam2808.fqe.agent.QueryPlanningAgent;
import io.github.jainam2808.fqe.jobs.JobException;
import io.github.jainam2808.fqe.catalog.SourceCatalog;
import io.github.jainam2808.fqe.connector.ConfiguredSources;
import org.springframework.core.env.Environment;
import org.slf4j.LoggerFactory;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.jobs.JobRepository;
import io.github.jainam2808.fqe.jobs.PersistentQueryService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;

@SpringBootApplication
public class FqeApplication {
    public static void main(String[] args) {
        // Spring creates the application context, discovers components and starts the embedded web server.
        SpringApplication.run(FqeApplication.class, args);
    }

    @Bean
    QueryPlanningAgent queryPlanningAgent(JsonMapper json, @Value("${fqe.agent.ollama-url}") java.net.URI endpoint,
                                          @Value("${fqe.agent.model}") String model, SourceCatalog catalog,
                                          @Value("${fqe.agent.provider}") String provider,
                                          @Value("${fqe.agent.groq-key}") String groqKey,
                                          @Value("${fqe.agent.groq-model}") String groqModel) {
        // The interface type allows interchangeable providers while keeping the agent's behavior shared.
        PlanningModel planningModel = switch (provider) {
            case "ollama" -> new OllamaPlanningModel(json, endpoint, model);
            case "groq" -> new GroqPlanningModel(json, groqKey, groqModel);
            case "disabled" -> new PlanningModel() {
                public String name() { return "disabled"; }
                public Reply propose(java.util.List<Message> messages, java.time.Duration timeout) {
                    throw new JobException(JobException.Code.SERVICE_UNAVAILABLE, "Hosted AI is disabled; direct SQL remains available");
                }
            };
            default -> throw new IllegalArgumentException("Unknown planning model provider");
        };
        return new QueryPlanningAgent(planningModel, catalog);
    }

    @Bean(destroyMethod = "close")
    ConfiguredSources sources(JsonMapper json, Environment env, @Value("${fqe.catalog.file}") String file) throws Exception {
        // Spring supplies JSON parsing and configuration. try-with-resources closes the configuration stream.
        try (var input = file.isBlank() ? FqeApplication.class.getResourceAsStream("/catalog.json")
                : java.nio.file.Files.newInputStream(java.nio.file.Path.of(file))) {
            if (input == null) throw new IllegalStateException("Catalog configuration missing");
            var sources = ConfiguredSources.load(json, input, env::getProperty);
            LoggerFactory.getLogger(FqeApplication.class).info("Discovered {} relations in {} ms", sources.catalog().tables().size(), sources.discoveryMillis());
            return sources;
        }
    }

    @Bean
    SourceCatalog catalog(ConfiguredSources sources) { return sources.catalog(); }

    @Bean(destroyMethod = "close")
    QueryService queryEngine(ConfiguredSources sources, @Value("${fqe.query.active-limit}") int activeLimit) {
        return new QueryService(sources.reader(), activeLimit, 1);
    }

    @Bean
    @DependsOnDatabaseInitialization
    JobRepository jobRepository(JdbcTemplate jdbc, PlatformTransactionManager transactions, JsonMapper json,
                                @Value("${fqe.query.active-limit}") int activeLimit,
                                @Value("${fqe.query.queued-limit}") int queuedLimit,
                                @Value("${fqe.query.retention-hours}") int retentionHours,
                                @Value("${fqe.query.daily-limit}") int dailyLimit) {
        return new JobRepository(jdbc, transactions, json, activeLimit, queuedLimit, retentionHours, dailyLimit);
    }

    @Bean(initMethod = "start", destroyMethod = "close")
    PersistentQueryService persistentQueries(JobRepository repository, QueryService engine, DataSource dataSource, JsonMapper json, SourceCatalog catalog,
                                             @Value("${fqe.query.idle-poll-millis}") int idlePollMillis,
                                             @Value("${fqe.query.shared-workers}") boolean shared,
                                             @Value("${fqe.query.local-workers}") int localWorkers) {
        // The bean's start and close methods tie durable worker ownership to the application's lifecycle.
        return new PersistentQueryService(repository, engine, dataSource, json, catalog, idlePollMillis, shared, localWorkers);
    }
}
