/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: SqlComparison. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: nullComparisonsAreUnknownEvenWhenBothOperandsAreNull, decimalsCompareByNumericValueNotScale, comparesCalendarDatesAndRejectsIncompatibleTypes.
 */
package io.github.jainam2808.fqe.execution;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class SqlComparisonTest {

    @Test
    void nullComparisonsAreUnknownEvenWhenBothOperandsAreNull() {
        assertEquals(SqlTruth.UNKNOWN, SqlComparison.equal(null, null));
        assertEquals(SqlTruth.UNKNOWN, SqlComparison.equal("A101", null));
        assertEquals(SqlTruth.UNKNOWN, SqlComparison.greaterThan(null, LocalDate.of(2026, 6, 10)));
    }

    @Test
    void decimalsCompareByNumericValueNotScale() {
        assertEquals(SqlTruth.TRUE, SqlComparison.equal(new BigDecimal("12.50"), new BigDecimal("12.500")));
        assertEquals(SqlTruth.TRUE, SqlComparison.greaterThan(new BigDecimal("12.51"), new BigDecimal("12.50")));
    }

    @Test
    void comparesCalendarDatesAndRejectsIncompatibleTypes() {
        assertEquals(SqlTruth.TRUE, SqlComparison.greaterThan(LocalDate.of(2026, 6, 13), LocalDate.of(2026, 6, 10)));
        assertEquals(SqlTruth.FALSE, SqlComparison.greaterThan(LocalDate.of(2026, 6, 10), LocalDate.of(2026, 6, 10)));
        assertThrows(IllegalArgumentException.class, () -> SqlComparison.equal("1", 1L));
    }

    @Test
    void andFollowsSqlThreeValuedLogic() {
        assertEquals(SqlTruth.FALSE, SqlTruth.UNKNOWN.and(SqlTruth.FALSE));
        assertEquals(SqlTruth.FALSE, SqlTruth.FALSE.and(SqlTruth.UNKNOWN));
        assertEquals(SqlTruth.UNKNOWN, SqlTruth.TRUE.and(SqlTruth.UNKNOWN));
        assertEquals(SqlTruth.TRUE, SqlTruth.TRUE.and(SqlTruth.TRUE));
    }
}
