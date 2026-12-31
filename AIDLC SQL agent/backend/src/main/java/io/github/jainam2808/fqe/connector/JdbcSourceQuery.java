/* Learning walkthrough
 * Translates a validated physical scan into database-specific SQL and parameters.
 * Identifier handling and parameter binding preserve source dialect correctness and safe predicate pushdown.
 */
package io.github.jainam2808.fqe.connector;

import io.github.jainam2808.fqe.catalog.SourceTable;
import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.SourceScan;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Renders registered identifiers and parameterized literals for a validated scan. */
record JdbcSourceQuery(String sql, List<Object> parameters) {
    static JdbcSourceQuery create(SourceScan scan) {
        SourceTable table = scan.table();
        String columns = scan.columns().stream().map(index -> identifier(table, table.columns().get(index).physicalName()))
                .collect(Collectors.joining(", "));
        List<Object> parameters = new ArrayList<>();
        List<String> predicates = new ArrayList<>();
        for (QueryPlan.Condition condition : scan.predicates()) {
            String left = render(condition.left(), table, parameters);
            String right = render(condition.right(), table, parameters);
            String operator = switch (condition.comparison()) {
                case EQUAL -> "=";
                case NOT_EQUAL -> "<>";
                case GREATER -> ">";
                case GREATER_OR_EQUAL -> ">=";
                case LESS -> "<";
                case LESS_OR_EQUAL -> "<=";
            };
            predicates.add(left + " " + operator + " " + right);
        }
        if (scan.range() != null) {
            predicates.add(identifier(table, "order_id") + " >= ? AND " + identifier(table, "order_id") + " < ?");
            parameters.add(scan.range().lowerInclusive());
            parameters.add(scan.range().upperExclusive());
        }
        String sql = "SELECT " + columns + " FROM " + identifier(table, table.schemaName()) + "." + identifier(table, table.tableName());
        if (!predicates.isEmpty()) {
            sql += " WHERE " + String.join(" AND ", predicates);
        }
        if (!table.orderColumns().isEmpty()) sql += " ORDER BY " + table.orderColumns().stream().map(name -> identifier(table, name)).collect(Collectors.joining(", "));
        return new JdbcSourceQuery(sql, List.copyOf(parameters));
    }

    static String identifier(SourceTable table, String name) {
        SourceTable.requireIdentifier(name);
        String quote = table.isPostgres() ? "\"" : "`";
        return quote + name + quote;
    }

    private static String render(QueryPlan.Operand operand, SourceTable table, List<Object> parameters) {
        return switch (operand) {
            case QueryPlan.ColumnRef column -> {
                if (column.table().table() != table) {
                    throw new IllegalArgumentException("Source predicate references another table");
                }
                yield identifier(table, table.columns().get(column.sourceIndex()).physicalName());
            }
            case QueryPlan.Literal literal -> {
                parameters.add(literal.value());
                yield "?";
            }
        };
    }
}
