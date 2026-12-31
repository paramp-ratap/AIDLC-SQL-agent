/* Learning walkthrough
 * A hash join indexes the smaller input by key and probes with the other input; duplicate matching keys must retain all matching rows.
 * Logical output column order stays stable even when the physical build side changes.
 */
package io.github.jainam2808.fqe.execution;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** In-memory inner equality join, preserving logical left/right row layout. */
public final class HashJoin {

    private HashJoin() {
    }

    public static List<Row> innerJoin(List<Row> leftRows, int leftKeyColumn,
                                      List<Row> rightRows, int rightKeyColumn,
                                      int maxBuildRows, int maxOutputRows) {
        return innerJoin(leftRows, leftKeyColumn, rightRows, rightKeyColumn, maxBuildRows, maxOutputRows, null, null);
    }

    static List<Row> innerJoin(List<Row> leftRows, int leftKeyColumn,
                               List<Row> rightRows, int rightKeyColumn,
                               int maxBuildRows, int maxOutputRows, RowBudget budget, QueryControl control) {
        return join(rightRows, rightKeyColumn, leftRows, leftKeyColumn, maxBuildRows, maxOutputRows, budget, control, false);
    }

    // Choose the smaller physical build side to reduce hash-table memory while preserving logical output ordering.
    static List<Row> innerJoinSmaller(List<Row> leftRows, int leftKeyColumn,
                                     List<Row> rightRows, int rightKeyColumn,
                                     int maxBuildRows, int maxOutputRows, RowBudget budget, QueryControl control) {
        if (leftRows.size() < rightRows.size()) {
            return join(leftRows, leftKeyColumn, rightRows, rightKeyColumn, maxBuildRows, maxOutputRows, budget, control, true);
        }
        return innerJoin(leftRows, leftKeyColumn, rightRows, rightKeyColumn, maxBuildRows, maxOutputRows, budget, control);
    }

    // Build the index, probe matching keys and account for output rows. One key may match several rows, so the index stores collections.
    private static List<Row> join(List<Row> buildRows, int buildKeyColumn, List<Row> probeRows, int probeKeyColumn,
                                  int maxBuildRows, int maxOutputRows, RowBudget budget, QueryControl control, boolean buildLeft) {
        if (maxBuildRows < 1 || maxOutputRows < 1) {
            throw new IllegalArgumentException("Join limits must be positive");
        }

        Map<Object, List<Row>> index = new HashMap<>();
        Class<?> keyType = null;
        int retainedBuildRows = 0;

        for (Row build : buildRows) {
            QueryExecutor.check(control);
            Object key = build.valueAt(buildKeyColumn);
            if (key == null) {
                continue; // SQL equality never matches two NULL join keys.
            }
            keyType = checkKeyType(keyType, key);
            if (retainedBuildRows == maxBuildRows) {
                throw new QueryLimitExceededException("Hash join build row limit exceeded: " + maxBuildRows);
            }
            index.computeIfAbsent(hashKey(key), ignored -> new ArrayList<>()).add(build);
            retainedBuildRows++;
        }

        List<Row> output = new ArrayList<>();
        for (Row probe : probeRows) {
            QueryExecutor.check(control);
            Object key = probe.valueAt(probeKeyColumn);
            if (key == null) {
                continue;
            }
            keyType = checkKeyType(keyType, key);
            List<Row> matches = index.get(hashKey(key));
            if (matches == null) {
                continue;
            }

            for (Row build : matches) {
                QueryExecutor.check(control);
                if (output.size() == maxOutputRows) {
                    throw new QueryLimitExceededException("Hash join output row limit exceeded: " + maxOutputRows);
                }
                Row joined = buildLeft ? build.concatenate(probe) : probe.concatenate(build);
                if (budget != null) {
                    budget.add(joined);
                }
                output.add(joined);
            }
        }
        QueryExecutor.check(control);
        return List.copyOf(output);
    }

    static Object hashKey(Object value) {
        // BigDecimal.equals includes scale, while SQL numeric equality compares values.
        return value instanceof BigDecimal decimal ? decimal.stripTrailingZeros() : value;
    }

    static Class<?> checkKeyType(Class<?> expected, Object key) {
        Class<?> actual = key.getClass();
        if (expected != null && expected != actual) {
            throw new IllegalArgumentException("Incompatible join key types: " + expected.getSimpleName()
                    + " and " + actual.getSimpleName());
        }
        return actual;
    }
}
