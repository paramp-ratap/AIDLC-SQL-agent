/* Learning walkthrough
 * Calls hosted inference with a bounded request and structured response.
 * The credential belongs to the server; the returned SQL still passes deterministic validation.
 */
package io.github.jainam2808.fqe.agent;

import io.github.jainam2808.fqe.jobs.JobException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Hosted inference adapter. The same planner validates all generated SQL. */
public final class GroqPlanningModel implements PlanningModel {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper json;
    private final URI endpoint;
    private final String key;
    private final String model;

    public GroqPlanningModel(JsonMapper json, String key, String model) {
        this(json, key, model, URI.create("https://api.groq.com/openai/v1/chat/completions"));
    }

    GroqPlanningModel(JsonMapper json, String key, String model, URI endpoint) {
        this.json = json;
        this.key = key;
        this.model = model;
        this.endpoint = endpoint;
    }

    @Override public String name() { return model; }

    @Override public Reply propose(List<Message> messages, Duration timeout) {
        if (key.isBlank()) throw unavailable();
        var schema = Map.of("type", "json_schema", "json_schema", Map.of("name", "sql_proposal", "strict", true,
                "schema", PlanningModel.proposalSchema()));
        String body = json.writeValueAsString(Map.of("model", model, "messages", messages, "response_format", schema,
                "max_completion_tokens", 1024, "reasoning_effort", "low", "temperature", 0));
        Duration boundedTimeout = timeout.compareTo(Duration.ofSeconds(30)) > 0 ? Duration.ofSeconds(30) : timeout;
        var request = HttpRequest.newBuilder(endpoint).timeout(boundedTimeout)
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) throw new JobException(JobException.Code.QUEUE_FULL, "Hosted model free quota or rate limit reached; try direct SQL");
            if (response.statusCode() != 200 || response.body().length() > 65536) throw unavailable();
            var envelope = json.readTree(response.body());
            if (envelope == null || !envelope.isObject()) throw unavailable();
            var choice = envelope.path("choices").path(0);
            var content = choice.path("message").path("content");
            if (!"stop".equals(choice.path("finish_reason").asText()) || !content.isTextual()) throw unavailable();
            var result = json.readTree(content.asText());
            if (result == null || !result.isObject()) throw unavailable();
            var usage = envelope.path("usage");
            return new Reply(result.path("action").asText(""), result.path("sql").asText(""),
                    result.path("reason").asText(""), usage.path("prompt_tokens").asLong(), usage.path("completion_tokens").asLong());
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | tools.jackson.core.JacksonException failure) {
            throw unavailable();
        }
    }

    private static JobException unavailable() {
        return new JobException(JobException.Code.SERVICE_UNAVAILABLE, "Hosted planning model unavailable; direct SQL remains available");
    }
}
