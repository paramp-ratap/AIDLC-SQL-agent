/* Learning walkthrough
 * Tracks an estimated byte budget as rows are accepted.
 * A size estimate guards memory even when a small number of unusually large rows arrives; it is not JVM heap measurement.
 */
package io.github.jainam2808.fqe.execution;

import java.math.BigDecimal;

/** Conservative canonical row accounting, local to one scan or coordinator thread. */
public final class RowBudget {
    public static final long MAX_SCAN_BYTES = 2L * 1024 * 1024;
    public static final long MAX_QUERY_BYTES = 16L * 1024 * 1024;

    private final long limit;
    private long used;

    public RowBudget(long limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Row budget must be positive");
        }
        this.limit = limit;
    }

    public void add(Row row) {
        long bytes = estimate(row);
        if (bytes > limit - used) {
            throw new QueryLimitExceededException("Accounted row byte limit exceeded: " + limit);
        }
        used += bytes;
    }

    void release(Row row) {
        long bytes = estimate(row);
        if (bytes > used) {
            throw new IllegalStateException("Cannot release unaccounted row bytes");
        }
        used -= bytes;
    }

    private static long estimate(Row row) {
        long bytes = 64L + 8L * row.values().size();
        for (Object value : row.values()) {
            bytes += switch (value) {
                case null -> 0;
                case String text -> 40L + 2L * text.length();
                case BigDecimal decimal -> 64L + decimal.precision();
                default -> 32L;
            };
        }
        return bytes;
    }

    public long used() {
        return used;
    }
}
