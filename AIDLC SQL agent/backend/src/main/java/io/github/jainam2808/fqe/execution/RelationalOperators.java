/* Learning walkthrough
 * Implements coordinator-side filtering, projection, ordering and limits over rows.
 * Each operator is a separate transformation; plan column positions connect these methods to the SQL planner.
 */
package io.github.jainam2808.fqe.execution;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

public final class RelationalOperators {

    private RelationalOperators() {
    }

    public static List<Row> filter(List<Row> rows, Function<Row, SqlTruth> predicate) {
        List<Row> matching = new ArrayList<>();
        for (Row row : rows) {
            // SQL WHERE accepts TRUE and excludes FALSE and UNKNOWN.
            if (predicate.apply(row) == SqlTruth.TRUE) {
                matching.add(row);
            }
        }
        return List.copyOf(matching);
    }

    public static List<Row> project(List<Row> rows, int... columnIndexes) {
        return project(rows, null, columnIndexes);
    }

    static List<Row> project(List<Row> rows, RowBudget budget, int... columnIndexes) {
        List<Row> projected = new ArrayList<>(rows.size());
        for (Row row : rows) {
            Row output = row.project(columnIndexes);
            if (budget != null) {
                budget.add(output);
            }
            projected.add(output);
        }
        return List.copyOf(projected);
    }
}
