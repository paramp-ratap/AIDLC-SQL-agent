/* Learning walkthrough
 * An interface defines the model-provider boundary.
 * Different model adapters implement the same proposal contract so the agent can validate results consistently.
 */
package io.github.jainam2808.fqe.agent;

import java.time.Duration;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/** Boundary between the deterministic planning workflow and a language model. */
public interface PlanningModel {
    record Message(String role, String content) { }
    record Reply(String action, String sql, String reason, long promptTokens, long outputTokens) { }

    String name();
    Reply propose(List<Message> messages, Duration timeout);

    static Map<String, Object> proposalSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("action", Map.of("type", "string", "enum", List.of("PROPOSE", "CLARIFY")));
        properties.put("sql", Map.of("type", "string"));
        properties.put("reason", Map.of("type", "string", "enum", List.of("READY", "MISSING_INFORMATION", "UNSUPPORTED")));
        return Map.of("type", "object", "additionalProperties", false, "properties", properties,
                "required", List.of("action", "sql", "reason"));
    }
}
