/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: ResultCodec. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: preservesExactNumericValuesNullAndDeterministicRowDigest, explainContainsOnlyLogicalSourcesAndBoundPredicates.
 */
package io.github.jainam2808.fqe.jobs;

import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SqlPlanner;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ResultCodecTest {
    private static final QueryService.Timing TIMING = new QueryService.Timing(Duration.ZERO, Duration.ofMillis(10), Duration.ofMillis(10));
    private final JsonMapper json = JsonMapper.builder().build();
    private final ResultCodec codec = new ResultCodec(json);

    @Test
    void preservesExactNumericValuesNullAndDeterministicRowDigest() {
        var plan = new SqlPlanner().plan("SELECT payment_seq,amount FROM mysql.billing.payments");
        var result = new QueryExecutor.Result(List.of("payments.payment_seq", "payments.amount"),
                List.of(Row.of(Long.MAX_VALUE, new BigDecimal("1234567890123456.78")), Row.of(2L, null)),
                Map.of(), Map.of(), 2, 100, null);
        var payload = codec.encode(plan, result, TIMING);
        assertEquals(List.of("[\"9223372036854775807\",\"1234567890123456.78\"]", "[\"2\",null]"), payload.rows());
        assertEquals("INT64", json.readTree(payload.columnsJson()).get(0).get("type").asString());
        assertEquals("DECIMAL", json.readTree(payload.columnsJson()).get(1).get("type").asString());
        assertEquals(payload.sha256(), codec.encode(plan, result, TIMING).sha256());
        assertEquals(64, payload.sha256().length());
    }

    @Test
    void explainContainsOnlyLogicalSourcesAndBoundPredicates() {
        var plan = new SqlPlanner().plan("SELECT o.order_id,r.rating FROM pg.commerce.olist_orders o "
                + "JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id WHERE r.rating<=2");
        var explanation = json.readTree(codec.explain(plan, ScanPlanner.Mode.OPTIMIZED));
        assertTrue(explanation.get("partitioned").asBoolean());
        assertEquals("o.order_id = r.order_id", explanation.get("joins").get(0).asString());
        assertEquals("mongo.feedback.olist_reviews", explanation.get("scans").get(1).get("table").asString());
        assertEquals("r.rating LESS_OR_EQUAL 2", explanation.get("scans").get(1).get("pushedPredicates").get(0).asString());
    }
}
