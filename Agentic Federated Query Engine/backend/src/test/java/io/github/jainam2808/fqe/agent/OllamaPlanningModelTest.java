/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: OllamaPlanningModel. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 */
package io.github.jainam2808.fqe.agent;

import com.sun.net.httpserver.HttpServer;
import io.github.jainam2808.fqe.jobs.JobException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class OllamaPlanningModelTest {
    @Test void usesStructuredChatAndHandlesMalformedEnvelope() throws Exception {
        var json = JsonMapper.builder().build();
        String reply = json.writeValueAsString(Map.of("action", "PROPOSE", "sql", "SELECT order_id FROM pg.commerce.olist_orders", "reason", "READY"));
        var response = new AtomicReference<>(json.writeValueAsString(Map.of("done", true, "message", Map.of("content", reply),
                "prompt_eval_count", 123, "eval_count", 47)));
        var request = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            try (exchange) {
                request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] payload = response.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        try {
            var model = new OllamaPlanningModel(json, URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "local-model");
            var messages = List.of(new PlanningModel.Message("user", "Show order identifiers"));
            var actual = model.propose(messages, Duration.ofSeconds(5));
            assertEquals("PROPOSE", actual.action());
            assertEquals(123, actual.promptTokens());
            assertEquals(47, actual.outputTokens());
            var sent = json.readTree(request.get());
            assertEquals("local-model", sent.path("model").asText());
            assertEquals("object", sent.path("format").path("type").asText());
            assertFalse(sent.path("stream").asBoolean());
            assertFalse(sent.path("think").asBoolean());
            response.set("null");
            assertEquals(JobException.Code.SERVICE_UNAVAILABLE,
                    assertThrows(JobException.class, () -> model.propose(messages, Duration.ofSeconds(5))).code());
        } finally { server.stop(0); }
    }
}
