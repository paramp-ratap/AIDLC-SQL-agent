/* Learning walkthrough
 * Represents grouping and aggregate expressions as positional slots.
 * Binding once lets the executor accumulate groups and project results in the requested order.
 */
package io.github.jainam2808.fqe.sql;

import java.math.BigDecimal;
import java.util.List;

/** Bound grouping stage. Slots are group keys followed by unique aggregate expressions. */
public record AggregationPlan(List<QueryPlan.ColumnRef> groups, List<Aggregate> aggregates,
                              List<Output> outputs, List<Having> having, List<Sort> orderBy) {
    public AggregationPlan {
        groups = List.copyOf(groups);
        aggregates = List.copyOf(aggregates);
        outputs = List.copyOf(outputs);
        having = List.copyOf(having);
        orderBy = List.copyOf(orderBy);
    }

    public enum Function { COUNT, SUM, AVG, MIN, MAX }

    public record Aggregate(Function function, QueryPlan.ColumnRef column) {
        public Class<?> type() {
            return switch (function) {
                case COUNT -> Long.class;
                case SUM, AVG -> BigDecimal.class;
                case MIN, MAX -> column.type();
            };
        }
        public String label() { return function.name().toLowerCase(java.util.Locale.ROOT) + "(" + (column == null ? "*" : column.label()) + ")"; }
    }

    public record Slot(int index, String label, Class<?> type) { }
    public record Output(Slot slot, String label) { }
    public record Having(Slot slot, QueryPlan.Comparison comparison, QueryPlan.Literal literal, boolean literalFirst) { }
    public record Sort(Slot slot, boolean descending) { }
}
