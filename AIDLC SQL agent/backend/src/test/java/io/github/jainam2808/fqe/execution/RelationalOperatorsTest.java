/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: RelationalOperators. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: whereRetainsTrueButExcludesFalseAndUnknown, projectionKeepsEveryRowAndItsDuplicates.
 */
package io.github.jainam2808.fqe.execution;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RelationalOperatorsTest {

    @Test
    void whereRetainsTrueButExcludesFalseAndUnknown() {
        Row positive = Row.of("A101", new BigDecimal("12.50"));
        Row zero = Row.of("A102", BigDecimal.ZERO);
        Row missing = Row.of("A103", null);

        List<Row> result = RelationalOperators.filter(List.of(positive, zero, missing),
                row -> SqlComparison.greaterThan(row.valueAt(1), BigDecimal.ZERO));

        assertEquals(List.of(positive), result);
    }

    @Test
    void projectionKeepsEveryRowAndItsDuplicates() {
        Row first = Row.of("A101", 1L);
        Row second = Row.of("A101", 2L);

        assertEquals(List.of(Row.of("A101"), Row.of("A101")),
                RelationalOperators.project(List.of(first, second), 0));
    }
}
