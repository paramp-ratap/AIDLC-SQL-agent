/* Learning walkthrough
 * Start here.
 * A Java record packages immutable values with generated accessors; the constructor protects the row from mutable input.
 * Canonical scalar types make comparisons and joining consistent across JDBC and BSON.
 */
package io.github.jainam2808.fqe.execution;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** An immutable row of canonical SQL scalar values in column order. */
public record Row(List<Object> values) {

    public Row {
        // A compact record constructor validates the incoming values before Java assigns the record field.
        for (Object value : values) {
            if (value != null && !(value instanceof String || value instanceof Long
                    || value instanceof BigDecimal || value instanceof Boolean
                    || value instanceof LocalDate || value instanceof Instant)) {
                throw new IllegalArgumentException("Unsupported row value type: " + value.getClass().getName());
            }
        }
        // List.copyOf rejects null elements, but SQL rows must be able to contain NULL.
        values = Collections.unmodifiableList(new ArrayList<>(values));
    }

    public static Row of(Object... values) {
        // Varargs allow Row.of("A101", 1L) without building a list at the call site.
        return new Row(Arrays.asList(values));
    }

    public Object valueAt(int index) {
        return values.get(index);
    }

    public Row project(int... columnIndexes) {
        // Projection creates a new row in the requested column order rather than mutating the input.
        List<Object> projected = new ArrayList<>(columnIndexes.length);
        for (int index : columnIndexes) {
            projected.add(valueAt(index));
        }
        return new Row(projected);
    }

    public Row concatenate(Row other) {
        // A join combines columns from two rows. Keep left columns first so bound indexes remain valid.
        List<Object> combined = new ArrayList<>(values.size() + other.values.size());
        combined.addAll(values);
        combined.addAll(other.values);
        return new Row(combined);
    }
}
