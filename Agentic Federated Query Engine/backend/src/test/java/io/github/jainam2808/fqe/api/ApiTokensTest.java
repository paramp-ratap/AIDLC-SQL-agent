/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: ApiTokens. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 */
package io.github.jainam2808.fqe.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApiTokensTest {
    @Test void identifiesOnlyExactDistinctTokens() {
        var tokens = new ApiTokens("A".repeat(64), "b".repeat(64));
        assertEquals("jainam", tokens.identify("A".repeat(64)));
        assertEquals("reviewer", tokens.identify("b".repeat(64)));
        assertNull(tokens.identify("a".repeat(64)));
        assertNull(tokens.identify("c".repeat(64)));
        assertNull(tokens.identify("A".repeat(63)));
        assertNull(tokens.identify(null));
    }

    @Test void failsClosedForMissingOrDuplicateCredentials() {
        assertThrows(IllegalArgumentException.class, () -> new ApiTokens("", "b".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> new ApiTokens("b".repeat(64), "b".repeat(64)));
    }
}
