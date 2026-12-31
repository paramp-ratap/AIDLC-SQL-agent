/* Learning walkthrough
 * Defines REST routes for catalog lookup, job admission, polling, cancellation, plans and results.
 * Request records describe JSON bodies; Principal provides authenticated ownership and ResponseEntity controls HTTP status.
 */
package io.github.jainam2808.fqe.api;

import io.github.jainam2808.fqe.catalog.SourceTable;
import io.github.jainam2808.fqe.catalog.SourceCatalog;
import io.github.jainam2808.fqe.jobs.JobRepository;
import io.github.jainam2808.fqe.jobs.JobState;
import io.github.jainam2808.fqe.jobs.PersistentQueryService;
import io.github.jainam2808.fqe.jobs.QueryJob;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.security.Principal;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/v1")
public final class QueryController {
    private final PersistentQueryService queries;
    private final JobRepository repository;
    private final SourceCatalog catalog;
    private final String releaseCommit;

    public QueryController(PersistentQueryService queries, JobRepository repository, SourceCatalog catalog,
                           @Value("${RENDER_GIT_COMMIT:}") String releaseCommit) {
        this.queries = queries;
        this.repository = repository;
        this.catalog = catalog;
        this.releaseCommit = releaseCommit.matches("[0-9a-f]{40}") ? releaseCommit : "";
    }

    public record SubmitRequest(String sql, ScanPlanner.Mode mode, Integer timeoutSeconds) {
    }

    public record Submission(UUID queryId, JobState state, String statusUrl, boolean replay) {
    }

    public record CatalogColumn(String name, String javaType, boolean nullable) {
    }

    public record CatalogTable(String name, SourceTable.Backend backend, List<CatalogColumn> columns, boolean partitioned) {
    }

    @PostMapping("/queries")
    public ResponseEntity<Submission> submit(Principal principal, @RequestBody SubmitRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        if (request == null) throw new IllegalArgumentException("Request body is required");
        var mode = request.mode() == null ? ScanPlanner.Mode.OPTIMIZED : request.mode();
        int timeout = request.timeoutSeconds() == null ? 15 : request.timeoutSeconds();
        var accepted = queries.submit(principal.getName(), request.sql(), mode, timeout, key);
        QueryJob job = accepted.job();
        String url = "/v1/queries/" + job.queryId();
        return ResponseEntity.status(accepted.replay() ? 200 : 202).location(URI.create(url))
                .body(new Submission(job.queryId(), job.state(), url, accepted.replay()));
    }

    @GetMapping("/queries/{id}")
    public QueryJob status(Principal principal, @PathVariable("id") UUID id) {
        return repository.getOwned(principal.getName(), id);
    }

    @GetMapping("/queries")
    public List<QueryJob> recent(Principal principal, @RequestParam(name = "limit", defaultValue = "20") int limit) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("limit must be between 1 and 100");
        return repository.recent(principal.getName(), limit);
    }

    @GetMapping("/queries/{id}/plan")
    public JobRepository.PlanView plan(Principal principal, @PathVariable("id") UUID id) {
        return repository.plan(principal.getName(), id);
    }

    @GetMapping("/queries/{id}/results")
    public JobRepository.ResultPage results(Principal principal, @PathVariable("id") UUID id,
            @RequestParam(name = "offset", defaultValue = "0") int offset,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        if (offset < 0 || offset > 10000 || limit < 1 || limit > 250) {
            throw new IllegalArgumentException("offset must be 0–10000 and limit must be 1–250");
        }
        return repository.results(principal.getName(), id, offset, limit);
    }

    @PostMapping("/queries/{id}/cancel")
    public QueryJob cancel(Principal principal, @PathVariable("id") UUID id) {
        return queries.cancel(principal.getName(), id);
    }

    @GetMapping("/catalog")
    public List<CatalogTable> catalog() {
        return catalog.tables().stream().map(table -> new CatalogTable(table.logicalName(), table.backend(),
                table.columns().stream().map(column -> new CatalogColumn(column.name(), column.type().getSimpleName(), column.nullable())).toList(), table.isHistorical())).toList();
    }

    @GetMapping("/healthz")
    public Map<String, String> liveness() {
        return releaseCommit.isEmpty() ? Map.of("status", "UP") : Map.of("status", "UP", "commit", releaseCommit);
    }

    @GetMapping("/me")
    public Map<String, String> me(Principal principal) { return Map.of("user", principal.getName()); }

    public record WorkerHealth(UUID localWorkerId, List<JobRepository.WorkerStatus> workers) { }

    @GetMapping("/workers/health")
    public WorkerHealth workerHealth() {
        return new WorkerHealth(queries.workerId(), repository.workerHealth());
    }

    @GetMapping("/workers/metrics")
    public JobRepository.WorkerMetrics workerMetrics(Principal principal) {
        return repository.workerMetrics(principal.getName());
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "capacity", repository.capacity());
    }
}
