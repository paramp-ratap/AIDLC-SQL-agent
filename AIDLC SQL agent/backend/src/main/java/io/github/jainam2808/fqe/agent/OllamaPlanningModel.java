/* Learning walkthrough
 * Calls the local Ollama HTTP endpoint and decodes a constrained JSON response.
 * The adapter isolates provider protocol details from the agent's validation workflow.
 */
package io.github.jainam2808.fqe.agent;

import io.github.jainam2808.fqe.jobs.JobException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Uses Ollama's local chat API and a constrained JSON response. */
public final class OllamaPlanningModel implements PlanningModel {
    private static final Map<String, Object> FORMAT = PlanningModel.proposalSchema();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json;
    private final URI endpoint;
    private final String model;

    public OllamaPlanningModel(JsonMapper json, URI base, String model) {
        this.json = json;
        this.endpoint = base.resolve("/api/chat");
        this.model = model;
    }

    @Override public String name() { return model; }

    @Override
    public Reply propose(List<Message> messages, Duration timeout) {
        String body = json.writeValueAsString(Map.of("model", model, "messages", messages, "format", FORMAT,
                "stream", false, "think", false, "options", Map.of("temperature", 0, "num_predict", 384, "num_ctx", 4096)));
        var request = HttpRequest.newBuilder(endpoint).timeout(timeout).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200 || response.body().length() > 65536) throw unavailable();
            var envelope = json.readTree(response.body());
            if (envelope == null || !envelope.isObject() || !envelope.path("done").asBoolean() || !envelope.path("message").path("content").isTextual()) throw unavailable();
            var result = json.readTree(envelope.path("message").path("content").asText());
            if (result == null || !result.isObject()) throw unavailable();
            return new Reply(result.path("action").asText(""), result.path("sql").asText(""),
                    result.path("reason").asText(""), envelope.path("prompt_eval_count").asLong(), envelope.path("eval_count").asLong());
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | tools.jackson.core.JacksonException failure) {
            throw unavailable();
        }
    }

    private static JobException unavailable() {
        return new JobException(JobException.Code.SERVICE_UNAVAILABLE, "Local planning model is unavailable or returned an invalid response");
    }
}
