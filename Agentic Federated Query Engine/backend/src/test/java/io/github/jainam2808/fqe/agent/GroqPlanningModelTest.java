/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: GroqPlanningModel. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: validatesHostedResponseAndHandlesFreeQuota.
 */
package io.github.jainam2808.fqe.agent;

import com.sun.net.httpserver.HttpServer;
import io.github.jainam2808.fqe.jobs.JobException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GroqPlanningModelTest {
    @Test
    void validatesHostedResponseAndHandlesFreeQuota() throws Exception {
        var mapper = new JsonMapper();
        var status = new java.util.concurrent.atomic.AtomicInteger(200);
        var request = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = """
                    {"choices":[{"finish_reason":"stop","message":{"content":"{\\"action\\":\\"PROPOSE\\",\\"sql\\":\\"SELECT asset_id FROM ops_pg.operations.assets\\",\\"reason\\":\\"READY\\"}"}}],"usage":{"prompt_tokens":12,"completion_tokens":8}}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try {
            var model = new GroqPlanningModel(mapper, "test-key", "openai/gpt-oss-20b", URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/chat"));
            var messages = List.of(new PlanningModel.Message("user", "Show assets"));
            var reply = model.propose(messages, Duration.ofSeconds(5));
            assertEquals("PROPOSE", reply.action());
            assertEquals(12L, reply.promptTokens());
            assertEquals("Bearer test-key", authorization.get());
            assertTrue(mapper.readTree(request.get()).path("response_format").path("json_schema").path("strict").asBoolean());
            status.set(429);
            var failure = assertThrows(JobException.class, () -> model.propose(messages, Duration.ofSeconds(5)));
            assertEquals(JobException.Code.QUEUE_FULL, failure.code());
            status.set(500);
            assertEquals(JobException.Code.SERVICE_UNAVAILABLE, assertThrows(JobException.class, () -> model.propose(messages, Duration.ofSeconds(5))).code());
        } finally {
            server.stop(0);
        }
    }
}
