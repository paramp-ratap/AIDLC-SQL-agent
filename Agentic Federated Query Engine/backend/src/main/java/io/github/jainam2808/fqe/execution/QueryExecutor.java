/* Learning walkthrough
 * The coordinator executes a validated logical plan using a SourceReader interface.
 * It collects scans, joins rows, applies residual filters and produces projected or aggregated results and metrics.
 * The interface separates algorithm code from database I/O.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import io.github.jainam2808.fqe.sql.SourceScan;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Executes a bound plan with source reads followed by coordinator operations. */
public final class QueryExecutor {
    static final int MAX_ROWS = 1000;

    @FunctionalInterface
    public interface SourceReader {
        List<Row> read(SourceScan scan) throws SQLException;

        default List<Row> read(SourceScan scan, QueryControl control) throws SQLException {
            control.check();
            List<Row> rows = read(scan);
            control.check();
            return rows;
        }
    }

    @FunctionalInterface
    interface ScanLoader {
        List<List<Row>> load(List<SourceScan> scans) throws SQLException;
    }

    public record Result(List<String> columns, List<Row> rows, Map<String, Integer> fetchedRows,
                         Map<String, Integer> fetchedCells, int intermediateRows, long accountedRowBytes,
                         PartitionMetrics partitionMetrics, AggregationMetrics aggregationMetrics) {
        public Result(List<String> columns, List<Row> rows, Map<String, Integer> fetchedRows,
                      Map<String, Integer> fetchedCells, int intermediateRows, long accountedRowBytes, PartitionMetrics partitionMetrics) {
            this(columns, rows, fetchedRows, fetchedCells, intermediateRows, accountedRowBytes, partitionMetrics, null);
        }

        public Result {
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
            fetchedRows = Map.copyOf(fetchedRows);
            fetchedCells = Map.copyOf(fetchedCells);
        }
    }

    public record AggregationMetrics(long inputRows, int groups, long peakStateAccountedBytes) { }

    public record PartitionMetrics(int batches, int peakSourceRows, int peakBuildRows, int totalBuildRows, int leftBuildBatches,
                                   int firstJoinRows, Map<String, Integer> joinOrders,
                                   long peakBatchAccountedBytes, long peakRetainedAccountedBytes) {
        public PartitionMetrics {
            joinOrders = Map.copyOf(joinOrders);
        }
    }

    public Result execute(QueryPlan plan, SourceReader reader) throws SQLException {
        return execute(plan, reader, ScanPlanner.Mode.OPTIMIZED);
    }

    public Result execute(QueryPlan plan, SourceReader reader, ScanPlanner.Mode mode) throws SQLException {
        return execute(plan, mode, scans -> {
            List<List<Row>> sourceRows = new ArrayList<>();
            for (SourceScan scan : scans) {
                sourceRows.add(reader.read(scan));
            }
            return sourceRows;
        }, null);
    }

    Result execute(QueryPlan plan, ScanPlanner.Mode mode, ScanLoader loader, QueryControl control) throws SQLException {
        List<SourceScan> scans = ScanPlanner.plan(plan, mode);
        if (scans.stream().anyMatch(scan -> scan.table().isHistorical())) {
            return HistoricalExecutor.execute(plan, scans, loader, control);
        }
        check(control);
        List<List<Row>> inputs = loader.load(scans);
        check(control);
        RowBudget budget = new RowBudget(RowBudget.MAX_QUERY_BYTES);
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Integer> cells = new LinkedHashMap<>();
        List<Row> rows = expand(scans.getFirst(), inputs.getFirst(), counts, cells, budget);
        for (QueryPlan.Join join : plan.joins()) {
            int index = join.right().table().tableIndex();
            List<Row> right = expand(scans.get(index), inputs.get(index), counts, cells, budget);
            rows = right.size() <= MAX_ROWS
                    ? HashJoin.innerJoin(rows, join.left().rowIndex(), right, join.right().sourceIndex(),
                            MAX_ROWS, MAX_ROWS, budget, control)
                    : spill(rows, join.left().rowIndex(), right, join.right().sourceIndex(),
                            MAX_ROWS, MAX_ROWS, budget, control);
        }
        check(control);
        int intermediateRows = rows.size();
        rows = RelationalOperators.filter(rows, row -> matches(row, plan.filters()));
        if (plan.aggregation() != null) {
            var accumulator = new GroupAccumulator(plan.aggregation());
            accumulator.add(rows, control);
            var output = accumulator.finish(plan.limit(), control);
            return new Result(accumulator.columns(), output, counts, cells, intermediateRows, budget.used() + accumulator.accountedBytes(), null, accumulator.metrics());
        }
        if (!plan.orderBy().isEmpty()) {
            rows = new ArrayList<>(rows);
            rows.sort((left, right) -> compareRows(left, right, plan.orderBy()));
        }
        if (plan.limit() != null && rows.size() > plan.limit()) {
            rows = rows.subList(0, plan.limit());
        }
        int[] indexes = plan.projections().stream().mapToInt(QueryPlan.ColumnRef::rowIndex).toArray();
        List<String> labels = plan.projections().stream().map(QueryPlan.ColumnRef::label).toList();
        check(control);
        List<Row> output = RelationalOperators.project(rows, budget, indexes);
        return new Result(labels, output, counts, cells, intermediateRows, budget.used(), null);
    }

    private static List<Row> spill(List<Row> left, int leftKey, List<Row> right, int rightKey,
                                   int buildLimit, int outputLimit, RowBudget budget, QueryControl control) throws SQLException {
        try {
            return SpillHashJoin.join(left, leftKey, right, rightKey, buildLimit, outputLimit, budget, control).rows();
        } catch (java.io.IOException failure) {
            throw new SQLException("Temporary hash join storage failed", failure);
        }
    }

    static void check(QueryControl control) {
        if (control != null) {
            control.check();
        }
    }

    // Restore each scan's positional layout so later joins and residual predicates reference the correct source columns.
    static List<Row> expand(SourceScan scan, List<Row> rows, Map<String, Integer> counts,
                                    Map<String, Integer> cells, RowBudget budget) {
        if (rows.size() > scan.rowLimit()) {
            throw new QueryLimitExceededException("Source row limit exceeded: " + scan.rowLimit());
        }
        counts.merge(scan.table().logicalName(), rows.size(), Integer::sum);
        cells.merge(scan.table().logicalName(), rows.size() * scan.columns().size(), Integer::sum);
        // Restore catalog positions so the original bound join/filter/project indexes remain valid.
        List<Row> expanded = new ArrayList<>(rows.size());
        for (Row row : rows) {
            budget.add(row);
            if (row.values().size() != scan.columns().size()) {
                throw new IllegalStateException("Source returned an unexpected column count");
            }
            if (scan.columns().size() == scan.table().columns().size()) {
                expanded.add(row);
                continue;
            }
            List<Object> values = new ArrayList<>(Collections.nCopies(scan.table().columns().size(), null));
            for (int i = 0; i < scan.columns().size(); i++) {
                values.set(scan.columns().get(i), row.valueAt(i));
            }
            Row restored = new Row(values);
            budget.add(restored);
            expanded.add(restored);
        }
        return expanded;
    }

    // Evaluate conditions using three-valued SQL truth so UNKNOWN is treated consistently.
    static SqlTruth matches(Row row, List<QueryPlan.Condition> filters) {
        SqlTruth result = SqlTruth.TRUE;
        for (QueryPlan.Condition condition : filters) {
            Object left = value(row, condition.left());
            Object right = value(row, condition.right());
            if (left == null || right == null) {
                result = result.and(SqlTruth.UNKNOWN);
                continue;
            }
            int comparison = SqlComparison.compareOrdered(left, right);
            result = result.and(SqlTruth.of(switch (condition.comparison()) {
                case EQUAL -> comparison == 0;
                case NOT_EQUAL -> comparison != 0;
                case GREATER -> comparison > 0;
                case GREATER_OR_EQUAL -> comparison >= 0;
                case LESS -> comparison < 0;
                case LESS_OR_EQUAL -> comparison <= 0;
            }));
        }
        return result;
    }

    private static Object value(Row row, QueryPlan.Operand operand) {
        return switch (operand) {
            case QueryPlan.ColumnRef column -> row.valueAt(column.rowIndex());
            case QueryPlan.Literal literal -> literal.value();
        };
    }

    static int compareRows(Row left, Row right, List<QueryPlan.SortKey> keys) {
        for (QueryPlan.SortKey key : keys) {
            int comparison = compareValues(left.valueAt(key.column().rowIndex()), right.valueAt(key.column().rowIndex()), key.descending());
            if (comparison != 0) return comparison;
        }
        return 0;
    }

    static int compareValues(Object a, Object b, boolean descending) {
        int comparison = a == null ? (b == null ? 0 : 1) : b == null ? -1 : SqlComparison.compareOrdered(a, b);
        return descending ? -Integer.signum(comparison) : comparison;
    }
}
