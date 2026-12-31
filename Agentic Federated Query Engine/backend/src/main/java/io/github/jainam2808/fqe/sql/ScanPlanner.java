/* Learning walkthrough
 * Derives the physical fields and safe source predicates from the bound logical plan.
 * Baseline and optimized modes must retain equivalent SQL semantics; residual filters remain in the coordinator.
 */
package io.github.jainam2808.fqe.sql;

import io.github.jainam2808.fqe.catalog.SourceTable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.IntStream;

import static io.github.jainam2808.fqe.sql.QueryPlan.*;

/** Derives safe physical scans from the bound, typed query. */
public final class ScanPlanner {
    public enum Mode { BASELINE, OPTIMIZED }

    private ScanPlanner() {
    }

    public static List<SourceScan> plan(QueryPlan query, Mode mode) {
        return query.tables().stream().map(table -> scan(query, table, mode)).toList();
    }

    private static SourceScan scan(QueryPlan query, TableRef table, Mode mode) {
        if (mode == Mode.BASELINE) {
            return new SourceScan(table.table(), IntStream.range(0, table.table().columns().size()).boxed().toList(), List.of());
        }

        TreeSet<Integer> required = new TreeSet<>();
        query.projections().forEach(column -> add(column, table, required));
        query.orderBy().forEach(key -> add(key.column(), table, required));
        if (query.aggregation() != null) {
            query.aggregation().groups().forEach(column -> add(column, table, required));
            query.aggregation().aggregates().forEach(aggregate -> add(aggregate.column(), table, required));
        }
        for (Join join : query.joins()) {
            add(join.left(), table, required);
            add(join.right(), table, required);
        }
        for (Condition condition : query.filters()) {
            add(condition.left(), table, required);
            add(condition.right(), table, required);
        }
        // COUNT(*) still requires one field to preserve one row per source record.
        if (required.isEmpty()) required.add(0);
        List<Condition> pushed = query.filters().stream()
                .filter(condition -> eligible(condition, table)).toList();
        return new SourceScan(table.table(), List.copyOf(required), pushed);
    }

    private static void add(Operand operand, TableRef table, TreeSet<Integer> required) {
        if (operand instanceof ColumnRef column && column.table().equals(table)) {
            required.add(column.sourceIndex());
        }
    }

    private static boolean eligible(Condition condition, TableRef table) {
        if (table.table().backend() == SourceTable.Backend.MONGODB) {
            // Registered BSON fields are required scalar integers. Preserve other comparisons locally.
            return condition.comparison() != Comparison.NOT_EQUAL
                    && (mongoIntegerComparison(condition.left(), condition.right(), table)
                        || mongoIntegerComparison(condition.right(), condition.left(), table));
        }
        return compatible(condition.left(), table) && compatible(condition.right(), table);
    }

    private static boolean mongoIntegerComparison(Operand column, Operand literal, TableRef table) {
        return column instanceof ColumnRef ref && ref.table().equals(table) && ref.type() == Long.class
                && literal instanceof Literal value && value.value() instanceof Long;
    }

    private static boolean compatible(Operand operand, TableRef table) {
        // Text collation can differ across sources and the Java coordinator.
        if (operand.type() != Long.class && operand.type() != BigDecimal.class && operand.type() != LocalDate.class) {
            return false;
        }
        return switch (operand) {
            case ColumnRef column -> column.table().equals(table);
            case Literal literal -> switch (literal.value()) {
                case Long ignored -> true;
                case BigDecimal value -> value.abs().compareTo(new BigDecimal("10000000000000000")) < 0
                        && value.stripTrailingZeros().scale() <= 2;
                case LocalDate date -> date.getYear() >= 1 && date.getYear() <= 9999;
                case null, default -> false;
            };
        };
    }
}
