/* Learning walkthrough
 * A hash map stores one aggregation state per group key.
 * Incremental accumulation across input partitions avoids retaining all input rows; SQL null and decimal semantics must remain consistent.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.AggregationPlan;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded hash aggregation over filtered canonical rows, shared across all input partitions. */
final class GroupAccumulator {
    static final int MAX_GROUPS = 10_000;
    private final AggregationPlan plan;
    private final RowBudget budget = new RowBudget(RowBudget.MAX_QUERY_BYTES);
    private final Map<Row, State> groups = new LinkedHashMap<>();
    private long inputRows;
    private long peakStateBytes;

    GroupAccumulator(AggregationPlan plan) {
        this.plan = plan;
        if (plan.groups().isEmpty()) addGroup(Row.of()); // SQL global aggregate over an empty input is one group.
    }

    void add(List<Row> rows, QueryControl control) {
        for (Row row : rows) {
            QueryExecutor.check(control);
            Row key = new Row(plan.groups().stream().map(column -> canonicalKey(row.valueAt(column.rowIndex()))).toList());
            State state = groups.get(key);
            if (state == null) state = addGroup(key);
            budget.release(state.accounted);
            for (int i = 0; i < plan.aggregates().size(); i++) {
                AggregationPlan.Aggregate aggregate = plan.aggregates().get(i);
                Object value = aggregate.column() == null ? null : row.valueAt(aggregate.column().rowIndex());
                state.values.get(i).add(aggregate, value);
            }
            state.accounted = state.snapshot();
            budget.add(state.accounted);
            peakStateBytes = Math.max(peakStateBytes, budget.used());
            inputRows++;
        }
    }

    private State addGroup(Row key) {
        if (groups.size() >= MAX_GROUPS) throw new QueryLimitExceededException("Aggregate group limit exceeded: " + MAX_GROUPS);
        State state = new State(key, plan.aggregates().size());
        budget.add(key);
        budget.add(state.accounted);
        groups.put(key, state);
        peakStateBytes = Math.max(peakStateBytes, budget.used());
        return state;
    }

    private static Object canonicalKey(Object value) {
        return value instanceof BigDecimal decimal ? decimal.stripTrailingZeros() : value;
    }

    List<String> columns() { return plan.outputs().stream().map(AggregationPlan.Output::label).toList(); }

    List<Row> finish(Integer limit, QueryControl control) {
        var rows = new ArrayList<Row>();
        for (State state : groups.values()) {
            QueryExecutor.check(control);
            var values = new ArrayList<>(state.key.values());
            for (int i = 0; i < plan.aggregates().size(); i++) values.add(state.values.get(i).result(plan.aggregates().get(i)));
            Row row = new Row(values);
            if (passesHaving(row)) { budget.add(row); rows.add(row); }
        }
        if (!plan.orderBy().isEmpty()) rows.sort((left, right) -> {
            for (var sort : plan.orderBy()) {
                int result = QueryExecutor.compareValues(left.valueAt(sort.slot().index()), right.valueAt(sort.slot().index()), sort.descending());
                if (result != 0) return result;
            }
            return 0;
        });
        QueryExecutor.check(control);
        List<Row> selected = limit != null && rows.size() > limit ? rows.subList(0, limit) : rows;
        int[] indexes = plan.outputs().stream().mapToInt(output -> output.slot().index()).toArray();
        return RelationalOperators.project(selected, budget, indexes);
    }

    private boolean passesHaving(Row row) {
        for (var filter : plan.having()) {
            Object slot = row.valueAt(filter.slot().index());
            Object literal = filter.literal().value();
            if (slot == null || literal == null) return false;
            int comparison = filter.literalFirst() ? SqlComparison.compareOrdered(literal, slot) : SqlComparison.compareOrdered(slot, literal);
            if (!switch (filter.comparison()) {
                case EQUAL -> comparison == 0;
                case NOT_EQUAL -> comparison != 0;
                case GREATER -> comparison > 0;
                case GREATER_OR_EQUAL -> comparison >= 0;
                case LESS -> comparison < 0;
                case LESS_OR_EQUAL -> comparison <= 0;
            }) return false;
        }
        return true;
    }

    long accountedBytes() { return budget.used(); }
    QueryExecutor.AggregationMetrics metrics() { return new QueryExecutor.AggregationMetrics(inputRows, groups.size(), peakStateBytes); }

    private static final class State {
        final Row key;
        final List<ValueState> values;
        Row accounted;

        State(Row key, int count) {
            this.key = key;
            values = new ArrayList<>();
            for (int i = 0; i < count; i++) values.add(new ValueState());
            accounted = snapshot();
        }

        Row snapshot() {
            var fields = new ArrayList<Object>();
            for (ValueState value : values) {
                fields.add(value.count);
                fields.add(value.value);
            }
            return new Row(fields);
        }
    }

    private static final class ValueState {
        long count;
        Object value;

        void add(AggregationPlan.Aggregate aggregate, Object input) {
            if (aggregate.function() == AggregationPlan.Function.COUNT) {
                if (aggregate.column() == null || input != null) count++;
                return;
            }
            if (input == null) return;
            count++;
            switch (aggregate.function()) {
                case SUM, AVG -> {
                    BigDecimal number = input instanceof Long integer ? BigDecimal.valueOf(integer) : (BigDecimal) input;
                    value = value == null ? number : ((BigDecimal) value).add(number);
                }
                case MIN -> { if (value == null || SqlComparison.compareOrdered(input, value) < 0) value = input; }
                case MAX -> { if (value == null || SqlComparison.compareOrdered(input, value) > 0) value = input; }
                case COUNT -> throw new IllegalStateException("Count already handled");
            }
        }

        Object result(AggregationPlan.Aggregate aggregate) {
            if (aggregate.function() == AggregationPlan.Function.COUNT) return count;
            if (aggregate.function() == AggregationPlan.Function.AVG && count != 0) return ((BigDecimal) value).divide(BigDecimal.valueOf(count), 6, RoundingMode.HALF_EVEN);
            return value;
        }
    }
}
