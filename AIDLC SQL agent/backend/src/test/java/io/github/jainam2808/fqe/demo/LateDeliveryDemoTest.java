/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: LateDeliveryDemo. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: producesHandCalculatedEvidenceRows.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.execution.Row;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LateDeliveryDemoTest {

    @Test
    void producesHandCalculatedEvidenceRows() {
        assertEquals(List.of(
                Row.of("A101", 1L, new BigDecimal("500.00")),
                Row.of("A101", 2L, new BigDecimal("250.00")),
                Row.of("C103", 2L, new BigDecimal("1500.00"))
        ), LateDeliveryDemo.execute());
    }
}
