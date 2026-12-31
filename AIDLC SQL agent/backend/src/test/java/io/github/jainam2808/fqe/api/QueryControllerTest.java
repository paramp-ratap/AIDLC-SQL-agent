/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: QueryController. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: livenessPreservesLocalResponseAndReportsOnlyValidReleaseSha.
 */
package io.github.jainam2808.fqe.api;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QueryControllerTest {
    @Test
    void livenessPreservesLocalResponseAndReportsOnlyValidReleaseSha() {
        assertEquals(Map.of("status", "UP"), new QueryController(null, null, null, "").liveness());
        assertEquals(Map.of("status", "UP"), new QueryController(null, null, null, "invalid-release").liveness());

        String commit = "a".repeat(40);
        assertEquals(Map.of("status", "UP", "commit", commit),
                new QueryController(null, null, null, commit).liveness());
    }
}
