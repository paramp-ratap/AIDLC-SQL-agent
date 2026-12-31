/* Learning walkthrough
 * Exposes the natural-language planning route.
 * The controller delegates model interaction and SQL validation to the agent; a generated proposal is a separate operation from query execution.
 */
package io.github.jainam2808.fqe.api;

import io.github.jainam2808.fqe.agent.QueryPlanningAgent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/agent")
public final class AgentController {
    public record PlanRequest(String question) { }
    private final QueryPlanningAgent agent;

    public AgentController(QueryPlanningAgent agent) { this.agent = agent; }

    @PostMapping("/plan")
    public QueryPlanningAgent.Proposal plan(@RequestBody PlanRequest request) {
        return agent.plan(request == null ? null : request.question());
    }
}
