/* Learning walkthrough
 * Parses SQL through Calcite, validates supported syntax and resolves names against discovered metadata.
 * Binding transforms identifiers into typed column positions, so execution does not repeatedly resolve SQL strings.
 */
package io.github.jainam2808.fqe.sql;

import io.github.jainam2808.fqe.catalog.SourceTable;
import io.github.jainam2808.fqe.catalog.SourceCatalog;
import org.apache.calcite.config.Lex;
import org.apache.calcite.sql.JoinConditionType;
import org.apache.calcite.sql.JoinType;
import org.apache.calcite.sql.SqlCall;
import org.apache.calcite.sql.SqlDateLiteral;
import org.apache.calcite.sql.SqlIdentifier;
import org.apache.calcite.sql.SqlJoin;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlLiteral;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlNodeList;
import org.apache.calcite.sql.SqlNumericLiteral;
import org.apache.calcite.sql.SqlOrderBy;
import org.apache.calcite.sql.SqlSelect;
import org.apache.calcite.sql.SqlSelectKeyword;
import org.apache.calcite.sql.SqlUnknownLiteral;
import org.apache.calcite.sql.parser.SqlParseException;
import org.apache.calcite.sql.parser.SqlParser;
import org.apache.calcite.sql.type.SqlTypeName;
import org.apache.calcite.util.DateString;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;

import static io.github.jainam2808.fqe.sql.QueryPlan.*;

/** Uses Calcite for syntax, then explicitly validates and binds our limited SQL grammar. */
public final class SqlPlanner {
    private static final int MAX_SQL_LENGTH = 8192;
    private static final int MAX_LIMIT = 1000;
    private final SourceCatalog catalog;

    public SqlPlanner() { this(SourceCatalog.fixtures()); }
    public SqlPlanner(SourceCatalog catalog) { this.catalog = catalog; }

    // Entry point from text to plan. Parse first, then bind source names, expressions and output positions before allowing execution.
    public QueryPlan plan(String sql) {
        if (sql == null || sql.isBlank() || sql.length() > MAX_SQL_LENGTH) {
            throw invalid("SQL must contain between 1 and " + MAX_SQL_LENGTH + " characters");
        }

        SqlNode statement;
        try {
            statement = SqlParser.create(sql, SqlParser.config().withLex(Lex.MYSQL_ANSI)).parseQuery();
        } catch (SqlParseException e) {
            throw invalid("Invalid SELECT at " + e.getPos());
        }

        SqlOrderBy order = statement instanceof SqlOrderBy wrapper ? wrapper : null;
        SqlNode query = order == null ? statement : order.query;
        if (!(query instanceof SqlSelect select)) {
            throw invalid("Only a single SELECT is supported");
        }
        checkSelect(select);

        BoundSources sources = bindSources(select.getFrom());
        List<Condition> filters = new ArrayList<>();
        bindFilters(select.getWhere(), sources.tables(), filters);

        SqlNodeList orderList = order == null ? select.getOrderList() : order.orderList;
        SqlNode offset = order == null ? select.getOffset() : order.offset;
        SqlNode fetch = order == null ? select.getFetch() : order.fetch;
        if (offset != null) {
            throw invalid("OFFSET is not supported");
        }
        if (select.getGroup() != null || select.getHaving() != null || select.getSelectList().stream().anyMatch(SqlPlanner::aggregateSelection)) {
            var aggregation = new AggregateBinder(sources.tables(), select.getGroup()).bind(select.getSelectList(), select.getHaving(), orderList);
            return new QueryPlan(sources.tables(), sources.joins(), filters, List.of(), List.of(), bindLimit(fetch), aggregation);
        }
        List<ColumnRef> projections = new ArrayList<>();
        for (SqlNode item : select.getSelectList()) projections.add(resolveColumn(item, sources.tables()));
        List<SortKey> sortKeys = new ArrayList<>();
        if (orderList != null) {
            for (SqlNode item : orderList) {
                boolean descending = item.getKind() == SqlKind.DESCENDING;
                SqlNode column = descending ? ((SqlCall) item).operand(0) : item;
                sortKeys.add(new SortKey(resolveColumn(column, sources.tables()), descending));
            }
        }

        return new QueryPlan(sources.tables(), sources.joins(), filters, projections, sortKeys, bindLimit(fetch));
    }

    private static void checkSelect(SqlSelect select) {
        if (select.isDistinct() || select.getModifierNode(SqlSelectKeyword.STREAM) != null
                || select.getQualify() != null
                || !select.getWindowList().isEmpty() || select.hasHints()) {
            throw invalid("DISTINCT, STREAM, window expressions and hints are not supported");
        }
        if (select.getFrom() == null) {
            throw invalid("SELECT must read a registered table");
        }
    }

    private BoundSources bindSources(SqlNode from) {
        List<TableRef> tables = new ArrayList<>();
        List<Join> joins = new ArrayList<>();
        bindFrom(from, tables, joins);
        return new BoundSources(tables, joins);
    }

    // Recursively traverses the FROM tree and records logical table order and join relationships.
    private void bindFrom(SqlNode from, List<TableRef> tables, List<Join> joins) {
        if (!(from instanceof SqlJoin join)) {
            appendTable(from, tables);
            return;
        }
        if (join.getJoinType() != JoinType.INNER || join.isNatural()
                || join.getConditionType() != JoinConditionType.ON) {
            throw invalid("Only INNER JOIN with an explicit equality ON condition is supported");
        }

        bindFrom(join.getLeft(), tables, joins);
        TableRef right = appendTable(join.getRight(), tables);
        if (!(join.getCondition() instanceof SqlCall condition) || condition.getKind() != SqlKind.EQUALS
                || condition.operandCount() != 2) {
            throw invalid("JOIN ON must compare two columns for equality");
        }
        ColumnRef first = resolveColumn(condition.operand(0), tables);
        ColumnRef second = resolveColumn(condition.operand(1), tables);
        boolean firstNew = first.table().equals(right);
        boolean secondNew = second.table().equals(right);
        if (firstNew == secondNew || first.type() != second.type()) {
            throw invalid("JOIN requires an equality between the new input and an existing input of the same type");
        }
        joins.add(firstNew ? new Join(second, first) : new Join(first, second));
    }

    private TableRef appendTable(SqlNode node, List<TableRef> tables) {
        if (tables.size() == 3) {
            throw invalid("At most three registered tables are supported");
        }
        int offset = tables.stream().mapToInt(table -> table.table().columns().size()).sum();
        TableRef reference = bindTable(node, tables.size(), offset);
        if (tables.stream().anyMatch(table -> table.alias().equals(reference.alias()) || table.table() == reference.table())) {
            throw invalid("Join requires distinct tables and aliases");
        }
        tables.add(reference);
        return reference;
    }

    private TableRef bindTable(SqlNode node, int tableIndex, int offset) {
        String alias = null;
        if (node instanceof SqlCall call && call.getKind() == SqlKind.AS && call.operandCount() == 2) {
            if (!(call.operand(1) instanceof SqlIdentifier identifier) || !identifier.isSimple()) {
                throw invalid("Table alias must be a simple identifier");
            }
            alias = normalize(identifier.getSimple());
            node = call.operand(0);
        }
        if (!(node instanceof SqlIdentifier identifier) || identifier.names.size() != 3 || identifier.isStar()) {
            throw invalid("Expected a registered source.schema.table (subqueries and nested right joins are unsupported)");
        }
        String name = normalize(String.join(".", identifier.names));
        SourceTable table = catalog.find(name).orElseThrow(() -> invalid("Unknown table: " + name));
        return new TableRef(table, alias == null ? normalize(identifier.names.getLast()) : alias, tableIndex, offset);
    }

    // Resolve names now so the executor can later use numeric positions. Ambiguous and missing columns are validation errors.
    private static ColumnRef resolveColumn(SqlNode node, List<TableRef> tables) {
        if (!(node instanceof SqlIdentifier identifier) || identifier.isStar()
                || identifier.names.isEmpty() || identifier.names.size() > 2) {
            throw invalid("Expected a column name or alias.column; expressions and wildcard SELECT are unsupported");
        }
        String alias = identifier.names.size() == 2 ? normalize(identifier.names.getFirst()) : null;
        String name = normalize(identifier.names.getLast());
        List<ColumnRef> matches = new ArrayList<>();
        for (TableRef table : tables) {
            if (alias != null && !table.alias().equals(alias)) {
                continue;
            }
            for (int i = 0; i < table.table().columns().size(); i++) {
                SourceTable.Column column = table.table().columns().get(i);
                if (column.name().equals(name)) {
                    matches.add(new ColumnRef(table, i, column));
                }
            }
        }
        if (matches.size() != 1) {
            throw invalid((matches.isEmpty() ? "Unknown column: " : "Ambiguous column: ") + identifier);
        }
        return matches.getFirst();
    }

    // Translate the supported predicate tree into typed conditions, retaining logical SQL semantics.
    private static void bindFilters(SqlNode node, List<TableRef> tables, List<Condition> output) {
        if (node == null) {
            return;
        }
        if (!(node instanceof SqlCall call) || call.operandCount() != 2) {
            throw invalid("WHERE supports comparisons combined with AND");
        }
        if (call.getKind() == SqlKind.AND) {
            bindFilters(call.operand(0), tables, output);
            bindFilters(call.operand(1), tables, output);
            return;
        }
        Comparison comparison = switch (call.getKind()) {
            case EQUALS -> Comparison.EQUAL;
            case NOT_EQUALS -> Comparison.NOT_EQUAL;
            case GREATER_THAN -> Comparison.GREATER;
            case GREATER_THAN_OR_EQUAL -> Comparison.GREATER_OR_EQUAL;
            case LESS_THAN -> Comparison.LESS;
            case LESS_THAN_OR_EQUAL -> Comparison.LESS_OR_EQUAL;
            default -> throw invalid("Unsupported WHERE operator: " + call.getKind());
        };

        SqlNode leftNode = call.operand(0);
        SqlNode rightNode = call.operand(1);
        ColumnRef leftColumn = leftNode instanceof SqlIdentifier ? resolveColumn(leftNode, tables) : null;
        ColumnRef rightColumn = rightNode instanceof SqlIdentifier ? resolveColumn(rightNode, tables) : null;
        if (leftColumn == null && rightColumn == null) {
            throw invalid("Each comparison must reference at least one column");
        }
        Class<?> type = leftColumn == null ? rightColumn.type() : leftColumn.type();
        Operand left = leftColumn == null ? bindLiteral(leftNode, type) : leftColumn;
        Operand right = rightColumn == null ? bindLiteral(rightNode, type) : rightColumn;
        if (left.type() != right.type()) {
            throw invalid("Comparison requires compatible column and literal types");
        }
        output.add(new Condition(left, comparison, right));
    }

    private static boolean aggregateSelection(SqlNode node) {
        if (node instanceof SqlCall call && call.getKind() == SqlKind.AS) node = call.operand(0);
        return aggregateFunction(node) != null;
    }

    private static AggregationPlan.Function aggregateFunction(SqlNode node) {
        if (!(node instanceof SqlCall call)) return null;
        try { return AggregationPlan.Function.valueOf(call.getOperator().getName().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException unknown) { return null; }
    }

    /** Binds expressions against the post-group row layout, independently of source row positions. */
    private static final class AggregateBinder {
        private final List<TableRef> tables;
        private final List<ColumnRef> groups = new ArrayList<>();
        private final List<AggregationPlan.Aggregate> aggregates = new ArrayList<>();
        private final Map<String, AggregationPlan.Slot> aliases = new LinkedHashMap<>();

        AggregateBinder(List<TableRef> tables, SqlNodeList group) {
            this.tables = tables;
            if (group != null) for (SqlNode node : group) {
                ColumnRef column = resolveColumn(node, tables);
                if (!groups.contains(column)) groups.add(column);
            }
        }

        AggregationPlan bind(SqlNodeList selected, SqlNode having, SqlNodeList order) {
            var outputs = new ArrayList<AggregationPlan.Output>();
            for (SqlNode item : selected) {
                String alias = null;
                SqlNode expression = item;
                if (item instanceof SqlCall call && call.getKind() == SqlKind.AS) {
                    if (!(call.operand(1) instanceof SqlIdentifier id) || !id.isSimple()) throw invalid("Output alias must be a simple identifier");
                    alias = normalize(id.getSimple());
                    if (!SourceTable.simpleIdentifier(alias)) throw invalid("Output alias must be a simple identifier");
                    expression = call.operand(0);
                }
                var slot = slot(expression, false);
                if (alias != null && aliases.putIfAbsent(alias, slot) != null) throw invalid("Duplicate output alias: " + alias);
                outputs.add(new AggregationPlan.Output(slot, alias == null ? slot.label() : alias));
            }
            var filters = new ArrayList<AggregationPlan.Having>();
            bindHaving(having, filters);
            var sorts = new ArrayList<AggregationPlan.Sort>();
            if (order != null) for (SqlNode item : order) {
                boolean descending = item.getKind() == SqlKind.DESCENDING;
                SqlNode expression = descending ? ((SqlCall) item).operand(0) : item;
                sorts.add(new AggregationPlan.Sort(slot(expression, true), descending));
            }
            return new AggregationPlan(groups, aggregates, outputs, filters, sorts);
        }

        private AggregationPlan.Slot slot(SqlNode node, boolean allowAlias) {
            if (allowAlias && node instanceof SqlIdentifier id && id.isSimple()) {
                AggregationPlan.Slot alias = aliases.get(normalize(id.getSimple()));
                if (alias != null) return alias;
            }
            AggregationPlan.Function function = aggregateFunction(node);
            if (function == null) {
                ColumnRef column = resolveColumn(node, tables);
                int index = groups.indexOf(column);
                if (index < 0) throw invalid("Column must appear in GROUP BY: " + column.label());
                return new AggregationPlan.Slot(index, column.label(), column.type());
            }
            SqlCall call = (SqlCall) node;
            if (call.operandCount() != 1 || call.getFunctionQuantifier() != null) throw invalid("Aggregate requires one column or COUNT(*); DISTINCT is unsupported");
            SqlNode argument = call.operand(0);
            ColumnRef column = null;
            if (!(function == AggregationPlan.Function.COUNT && argument instanceof SqlIdentifier id && id.isStar() && id.names.size() == 1)) {
                column = resolveColumn(argument, tables);
            }
            if ((function == AggregationPlan.Function.SUM || function == AggregationPlan.Function.AVG)
                    && column.type() != Long.class && column.type() != BigDecimal.class) throw invalid(function + " requires a numeric column");
            var aggregate = new AggregationPlan.Aggregate(function, column);
            int index = aggregates.indexOf(aggregate);
            if (index < 0) {
                if (aggregates.size() >= 32) throw invalid("At most 32 distinct aggregate expressions are supported");
                index = aggregates.size();
                aggregates.add(aggregate);
            }
            return new AggregationPlan.Slot(groups.size() + index, aggregate.label(), aggregate.type());
        }

        private void bindHaving(SqlNode node, List<AggregationPlan.Having> filters) {
            if (node == null) return;
            if (!(node instanceof SqlCall call) || call.operandCount() != 2) throw invalid("HAVING supports comparisons combined with AND");
            if (call.getKind() == SqlKind.AND) {
                bindHaving(call.operand(0), filters);
                bindHaving(call.operand(1), filters);
                return;
            }
            Comparison comparison = switch (call.getKind()) {
                case EQUALS -> Comparison.EQUAL;
                case NOT_EQUALS -> Comparison.NOT_EQUAL;
                case GREATER_THAN -> Comparison.GREATER;
                case GREATER_THAN_OR_EQUAL -> Comparison.GREATER_OR_EQUAL;
                case LESS_THAN -> Comparison.LESS;
                case LESS_THAN_OR_EQUAL -> Comparison.LESS_OR_EQUAL;
                default -> throw invalid("Unsupported HAVING operator: " + call.getKind());
            };
            SqlNode left = call.operand(0), right = call.operand(1);
            boolean literalFirst = left instanceof SqlLiteral;
            SqlNode expression = literalFirst ? right : left;
            SqlNode value = literalFirst ? left : right;
            AggregationPlan.Slot slot = slot(expression, true);
            filters.add(new AggregationPlan.Having(slot, comparison, bindLiteral(value, slot.type()), literalFirst));
        }
    }
    private static Literal bindLiteral(SqlNode node, Class<?> expected) {
        if (node instanceof SqlLiteral literal && literal.getTypeName() == SqlTypeName.NULL) {
            return new Literal(null, expected);
        }
        if (node instanceof SqlNumericLiteral numeric && numeric.isExact()) {
            BigDecimal value = numeric.bigDecimalValue();
            if (expected == BigDecimal.class) {
                return new Literal(value, expected);
            }
            if (expected == Long.class) {
                try {
                    return new Literal(value.longValueExact(), expected);
                } catch (ArithmeticException e) {
                    throw invalid("Invalid integer literal: " + value);
                }
            }
        }
        if (expected == Boolean.class && node instanceof SqlLiteral literal && literal.getTypeName() == SqlTypeName.BOOLEAN) {
            return new Literal(literal.getValueAs(Boolean.class), expected);
        }
        if (expected == String.class && node instanceof SqlLiteral literal && literal.getTypeName() == SqlTypeName.CHAR) {
            return new Literal(literal.getValueAs(String.class), expected);
        }
        if (expected == LocalDate.class && node instanceof SqlDateLiteral literal) {
            return new Literal(LocalDate.parse(literal.getValueAs(DateString.class).toString()), expected);
        }
        if (expected == LocalDate.class && node instanceof SqlUnknownLiteral literal && "DATE".equals(literal.tag)) {
            try {
                return new Literal(LocalDate.parse(literal.getValue()), expected);
            } catch (DateTimeParseException e) {
                throw invalid("Invalid DATE literal");
            }
        }
        throw invalid("Unsupported or incompatible literal for " + expected.getSimpleName());
    }

    private static Integer bindLimit(SqlNode node) {
        if (node == null) {
            return null;
        }
        if (node instanceof SqlNumericLiteral literal && literal.isExact()) {
            try {
                int value = literal.bigDecimalValue().intValueExact();
                if (value >= 1 && value <= MAX_LIMIT) {
                    return value;
                }
            } catch (ArithmeticException ignored) {
                // The literal is not representable as an integer.
            }
        }
        throw invalid("LIMIT must be an integer from 1 to " + MAX_LIMIT);
    }

    private static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static SqlValidationException invalid(String message) {
        return new SqlValidationException(message);
    }

    private record BoundSources(List<TableRef> tables, List<Join> joins) {
    }
}
