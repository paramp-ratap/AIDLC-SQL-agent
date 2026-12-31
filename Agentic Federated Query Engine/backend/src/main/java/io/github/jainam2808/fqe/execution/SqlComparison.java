/* Learning walkthrough
 * Centralizes comparisons across canonical Java scalar values.
 * SQL NULL and numeric precision must be handled consistently, especially when comparing results from different databases.
 */
package io.github.jainam2808.fqe.execution;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public final class SqlComparison {

    private SqlComparison() {
    }

    public static SqlTruth equal(Object left, Object right) {
        if (left == null || right == null) {
            return SqlTruth.UNKNOWN;
        }
        requireSameType(left, right);
        if (left instanceof BigDecimal decimal) {
            return SqlTruth.of(decimal.compareTo((BigDecimal) right) == 0);
        }
        return SqlTruth.of(left.equals(right));
    }

    public static SqlTruth greaterThan(Object left, Object right) {
        if (left == null || right == null) {
            return SqlTruth.UNKNOWN;
        }
        return SqlTruth.of(compareOrdered(left, right) > 0);
    }

    public static int compareOrdered(Object left, Object right) {
        requireSameType(left, right);
        return switch (left) {
            case Long value -> value.compareTo((Long) right);
            case BigDecimal value -> value.compareTo((BigDecimal) right);
            case LocalDate value -> value.compareTo((LocalDate) right);
            case Instant value -> value.compareTo((Instant) right);
            case String value -> value.compareTo((String) right);
            case Boolean value -> value.compareTo((Boolean) right);
            default -> throw new IllegalArgumentException("Unsupported ordered comparison: " + left.getClass().getName());
        };
    }

    private static void requireSameType(Object left, Object right) {
        if (left.getClass() != right.getClass()) {
            throw new IllegalArgumentException("Cannot compare " + left.getClass().getSimpleName()
                    + " with " + right.getClass().getSimpleName());
        }
    }
}
