/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: Row. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: preservesNullAndCopiesTheSourceList, projectionPreservesColumnOrderAndDuplicates, rejectsUnsupportedValueType.
 */
package io.github.jainam2808.fqe.execution;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RowTest {

    @Test
    void preservesNullAndCopiesTheSourceList() {
        List<Object> source = new ArrayList<>(Arrays.asList("A101", null));
        Row row = new Row(source);
        source.set(0, "changed");

        assertEquals("A101", row.valueAt(0));
        assertNull(row.valueAt(1));
        assertThrows(UnsupportedOperationException.class, () -> row.values().set(0, "changed"));
    }

    @Test
    void projectionPreservesColumnOrderAndDuplicates() {
        Row row = Row.of("A101", 1L, new BigDecimal("12.50"));

        assertEquals(Row.of(new BigDecimal("12.50"), "A101", "A101"), row.project(2, 0, 0));
    }

    @Test
    void rejectsUnsupportedValueType() {
        assertThrows(IllegalArgumentException.class, () -> Row.of(12.5d));
    }
}
