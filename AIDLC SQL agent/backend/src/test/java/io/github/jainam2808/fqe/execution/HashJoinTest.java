/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: HashJoin. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 * Scenarios: emitsAllDuplicateMatchesAndKeepsLeftThenRightColumnOrder, nullJoinKeysDoNotMatchButNonKeyNullValuesArePreserved, decimalKeysWithDifferentScalesMatch.
 */
package io.github.jainam2808.fqe.execution;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HashJoinTest {

    @Test
    void emitsAllDuplicateMatchesAndKeepsLeftThenRightColumnOrder() {
        List<Row> left = List.of(Row.of("A", "left1"), Row.of("A", "left2"), Row.of("unmatched", "left3"));
        List<Row> right = List.of(Row.of("A", 1L), Row.of("A", 2L), Row.of("different", 3L));

        assertEquals(List.of(
                Row.of("A", "left1", "A", 1L), Row.of("A", "left1", "A", 2L),
                Row.of("A", "left2", "A", 1L), Row.of("A", "left2", "A", 2L)
        ), HashJoin.innerJoin(left, 0, right, 0, 10, 10));
    }

    @Test
    void nullJoinKeysDoNotMatchButNonKeyNullValuesArePreserved() {
        List<Row> left = List.of(Row.of(null, "left"), Row.of("A", null));
        List<Row> right = List.of(Row.of(null, "right"), Row.of("A", 1L));

        assertEquals(List.of(Row.of("A", null, "A", 1L)), HashJoin.innerJoin(left, 0, right, 0, 10, 10));
    }

    @Test
    void decimalKeysWithDifferentScalesMatch() {
        Row left = Row.of(new BigDecimal("12.5"), "left");
        Row right = Row.of(new BigDecimal("12.500"), "right");

        assertEquals(List.of(Row.of(new BigDecimal("12.5"), "left", new BigDecimal("12.500"), "right")),
                HashJoin.innerJoin(List.of(left), 0, List.of(right), 0, 1, 1));
    }

    @Test
    void handlesEmptyInputs() {
        assertTrue(HashJoin.innerJoin(List.of(), 0, List.of(Row.of("A")), 0, 10, 10).isEmpty());
        assertTrue(HashJoin.innerJoin(List.of(Row.of("A")), 0, List.of(), 0, 10, 10).isEmpty());
    }

    @Test
    void rejectsIncompatibleKeyTypes() {
        assertThrows(IllegalArgumentException.class,
                () -> HashJoin.innerJoin(List.of(Row.of("1")), 0, List.of(Row.of(1L)), 0, 10, 10));
    }

    @Test
    void failsWhenBuildSideExceedsItsLimit() {
        assertThrows(QueryLimitExceededException.class,
                () -> HashJoin.innerJoin(List.of(Row.of("A")), 0, List.of(Row.of("A"), Row.of("B")), 0, 1, 10));
    }

    @Test
    void allowsExactOutputLimitButRejectsAdditionalMatches() {
        List<Row> left = List.of(Row.of("A"));
        List<Row> right = List.of(Row.of("A", 1L), Row.of("A", 2L));

        assertEquals(2, HashJoin.innerJoin(left, 0, right, 0, 2, 2).size());
        assertThrows(QueryLimitExceededException.class,
                () -> HashJoin.innerJoin(left, 0, right, 0, 2, 1));
    }

    @Test
    void rejectsNonPositiveLimits() {
        assertThrows(IllegalArgumentException.class,
                () -> HashJoin.innerJoin(List.of(), 0, List.of(), 0, 0, 1));
    }
    @Test
    void stopsDuringBuildWithoutReadingAnotherRow() {
        var control = new QueryControl(java.time.Duration.ofSeconds(30), ignored -> {});
        List<Row> build = new java.util.AbstractList<>() {
            @Override
            public Row get(int index) {
                if (index == 0) {
                    control.stop(QueryStoppedException.Reason.CANCELLED);
                    return Row.of("A");
                }
                throw new AssertionError("Join consumed another build row after cancellation");
            }

            @Override
            public int size() {
                return 2;
            }
        };

        var stopped = assertThrows(QueryStoppedException.class,
                () -> HashJoin.innerJoin(List.of(Row.of("A")), 0, build, 0, 10, 10, null, control));
        assertEquals(QueryStoppedException.Reason.CANCELLED, stopped.reason());
    }
}
