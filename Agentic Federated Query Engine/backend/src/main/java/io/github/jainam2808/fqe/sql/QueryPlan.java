/* Learning walkthrough
 * An immutable record represents validated logical operations.
 * Nested records and sealed interfaces describe table references, column references, literals and conditions with explicit allowed shapes.
 */
package io.github.jainam2808.fqe.sql;

import io.github.jainam2808.fqe.catalog.SourceTable;

import java.util.List;

/** Validated, positional query representation independent of Calcite and source SQL dialects. */
public record QueryPlan(List<TableRef> tables, List<Join> joins, List<Condition> filters,
                        List<ColumnRef> projections, List<SortKey> orderBy, Integer limit, AggregationPlan aggregation) {

    public QueryPlan(List<TableRef> tables, List<Join> joins, List<Condition> filters,
                     List<ColumnRef> projections, List<SortKey> orderBy, Integer limit) {
        this(tables, joins, filters, projections, orderBy, limit, null);
    }

    public QueryPlan {
        tables = List.copyOf(tables);
        joins = List.copyOf(joins);
        filters = List.copyOf(filters);
        projections = List.copyOf(projections);
        orderBy = List.copyOf(orderBy);
    }

    public record TableRef(SourceTable table, String alias, int tableIndex, int rowOffset) {
    }

    public sealed interface Operand permits ColumnRef, Literal {
        Class<?> type();
    }

    public record ColumnRef(TableRef table, int sourceIndex, SourceTable.Column column) implements Operand {
        public int rowIndex() {
            return table.rowOffset() + sourceIndex;
        }

        public String label() {
            return table.alias() + "." + column.name();
        }

        @Override
        public Class<?> type() {
            return column.type();
        }
    }

    public record Literal(Object value, Class<?> type) implements Operand {
    }

    public record Join(ColumnRef left, ColumnRef right) {
    }

    public enum Comparison {
        EQUAL, NOT_EQUAL, GREATER, GREATER_OR_EQUAL, LESS, LESS_OR_EQUAL
    }

    public record Condition(Operand left, Comparison comparison, Operand right) {
    }

    public record SortKey(ColumnRef column, boolean descending) {
    }
}
