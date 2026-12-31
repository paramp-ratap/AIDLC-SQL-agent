/* Learning walkthrough
 * Partitions historical scans into bounded ranges, combines partial results and maintains global aggregation or ordering.
 * Partition-local correctness alone is insufficient for a global result.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.SourceScan;
import io.github.jainam2808.fqe.sql.SqlValidationException;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/** Bounded range-partitioned execution over the pinned Olist hexadecimal order-key domain. */
final class HistoricalExecutor {
    private static final int RANGE_WIDTH = 2;
    private static final int RANGE_COUNT = 256 / RANGE_WIDTH;
    private static final int MAX_RETAINED_ROWS = 10_000;

    private record JoinedBatch(List<Row> rows, int peakBuildRows, int totalBuildRows, boolean firstBuildLeft,
                               int firstJoinRows, String order) {
    }

    private HistoricalExecutor() {
    }

    static QueryExecutor.Result execute(QueryPlan plan, List<SourceScan> scans, QueryExecutor.ScanLoader loader,
                                         QueryControl control) throws SQLException {
        validate(plan, scans);
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Integer> cells = new LinkedHashMap<>();
        List<Row> retained = new ArrayList<>();
        RowBudget retainedBudget = new RowBudget(RowBudget.MAX_QUERY_BYTES);
        GroupAccumulator accumulator = plan.aggregation() == null ? null : new GroupAccumulator(plan.aggregation());
        long cumulativeBatchBytes = 0;
        long peakBatchBytes = 0;
        long peakRetainedBytes = 0;
        int peakSourceRows = 0;
        int peakBuildRows = 0;
        int totalBuildRows = 0;
        int leftBuildBatches = 0;
        int firstJoinRows = 0;
        int intermediateRows = 0;
        Map<String, Integer> joinOrders = new LinkedHashMap<>();

        for (int start = 0; start < 256; start += RANGE_WIDTH) {
            QueryExecutor.check(control);
            SourceScan.OrderIdRange range = range(start);
            List<SourceScan> partition = scans.stream()
                    .map(scan -> new SourceScan(scan.table(), scan.columns(), scan.predicates(), range)).toList();
            List<List<Row>> inputs = loader.load(partition);
            QueryExecutor.check(control);
            RowBudget batchBudget = new RowBudget(RowBudget.MAX_QUERY_BYTES);
            for (List<Row> input : inputs) {
                peakSourceRows = Math.max(peakSourceRows, input.size());
            }
            List<List<Row>> expanded = new ArrayList<>();
            for (int index = 0; index < partition.size(); index++) {
                expanded.add(QueryExecutor.expand(partition.get(index), inputs.get(index), counts, cells, batchBudget));
            }
            JoinedBatch joined = joinBatch(plan, expanded, batchBudget, control);
            List<Row> rows = joined.rows();
            peakBuildRows = Math.max(peakBuildRows, joined.peakBuildRows());
            totalBuildRows += joined.totalBuildRows();
            firstJoinRows += joined.firstJoinRows();
            if (joined.firstBuildLeft()) {
                leftBuildBatches++;
            }
            if (partition.size() > 1) {
                joinOrders.merge(joined.order(), 1, Integer::sum);
            }
            intermediateRows += rows.size();
            List<Row> filtered = RelationalOperators.filter(rows, row -> QueryExecutor.matches(row, plan.filters()));
            if (accumulator != null) {
                accumulator.add(filtered, control);
                peakRetainedBytes = Math.max(peakRetainedBytes, accumulator.accountedBytes());
            } else {
                peakRetainedBytes = Math.max(peakRetainedBytes, retain(plan, retained, filtered, retainedBudget));
            }
            cumulativeBatchBytes += batchBudget.used();
            peakBatchBytes = Math.max(peakBatchBytes, batchBudget.used());
        }

        QueryExecutor.check(control);
        if (accumulator != null) {
            List<Row> output = accumulator.finish(plan.limit(), control);
            var metrics = new QueryExecutor.PartitionMetrics(RANGE_COUNT, peakSourceRows, peakBuildRows, totalBuildRows, leftBuildBatches,
                    firstJoinRows, joinOrders, peakBatchBytes, Math.max(peakRetainedBytes, accumulator.accountedBytes()));
            return new QueryExecutor.Result(accumulator.columns(), output, counts, cells, intermediateRows,
                    cumulativeBatchBytes + accumulator.accountedBytes(), metrics, accumulator.metrics());
        }
        if (!plan.orderBy().isEmpty()) {
            retained.sort((left, right) -> QueryExecutor.compareRows(left, right, plan.orderBy()));
        }
        int[] indexes = plan.projections().stream().mapToInt(QueryPlan.ColumnRef::rowIndex).toArray();
        List<String> labels = plan.projections().stream().map(QueryPlan.ColumnRef::label).toList();
        List<Row> output = RelationalOperators.project(retained, retainedBudget, indexes);
        QueryExecutor.check(control);
        var metrics = new QueryExecutor.PartitionMetrics(RANGE_COUNT, peakSourceRows, peakBuildRows, totalBuildRows, leftBuildBatches,
                firstJoinRows, joinOrders,
                peakBatchBytes, Math.max(peakRetainedBytes, retainedBudget.used()));
        return new QueryExecutor.Result(labels, output, counts, cells, intermediateRows,
                cumulativeBatchBytes + retainedBudget.used(), metrics);
    }

    private static JoinedBatch joinBatch(QueryPlan plan, List<List<Row>> inputs, RowBudget budget, QueryControl control) {
        List<Integer> logicalOrder = IntStream.range(0, inputs.size()).boxed().toList();
        // All connected historical equalities compare the same non-null order ID.
        // For three inputs, observed range cardinality is available before joining.
        List<Integer> order = inputs.size() == 3 ? logicalOrder.stream()
                .sorted(Comparator.comparingInt((Integer index) -> inputs.get(index).size()).thenComparingInt(Integer::intValue))
                .toList() : logicalOrder;
        List<Row> rows = inputs.get(order.getFirst());
        int joinedKeyIndex = orderKeyIndex(plan.tables().get(order.getFirst()));
        int peakBuild = 0;
        int totalBuild = 0;
        boolean firstBuildLeft = false;
        int firstJoinRows = 0;
        for (int stage = 1; stage < order.size(); stage++) {
            List<Row> right = inputs.get(order.get(stage));
            int buildRows = Math.min(rows.size(), right.size());
            peakBuild = Math.max(peakBuild, buildRows);
            totalBuild += buildRows;
            if (stage == 1) {
                firstBuildLeft = rows.size() < right.size();
            }
            // The joined row retains the first input prefix; the next key comes from its discovered position.
            int rightKeyIndex = orderKeyIndex(plan.tables().get(order.get(stage)));
            rows = HashJoin.innerJoinSmaller(rows, joinedKeyIndex, right, rightKeyIndex, QueryExecutor.MAX_ROWS, QueryExecutor.MAX_ROWS, budget, control);
            if (stage == 1) {
                firstJoinRows = rows.size();
            }
        }
        if (!order.equals(logicalOrder)) {
            int[] layout = logicalLayout(plan, order);
            rows = RelationalOperators.project(rows, budget, layout);
        }
        String orderName = String.join(" -> ", order.stream().map(index -> plan.tables().get(index).table().logicalName()).toList());
        return new JoinedBatch(rows, peakBuild, totalBuild, firstBuildLeft, firstJoinRows, orderName);
    }

    private static int orderKeyIndex(QueryPlan.TableRef table) {
        var columns = table.table().columns();
        for (int i = 0; i < columns.size(); i++) if (columns.get(i).name().equals("order_id")) return i;
        throw new SqlValidationException("Partitioned relation has no order_id column");
    }

    private static int[] logicalLayout(QueryPlan plan, List<Integer> order) {
        int width = plan.tables().stream().mapToInt(table -> table.table().columns().size()).sum();
        int[] layout = new int[width];
        int physicalOffset = 0;
        for (int index : order) {
            QueryPlan.TableRef table = plan.tables().get(index);
            int columns = table.table().columns().size();
            for (int column = 0; column < columns; column++) {
                layout[table.rowOffset() + column] = physicalOffset + column;
            }
            physicalOffset += columns;
        }
        return layout;
    }

    private static long retain(QueryPlan plan, List<Row> retained, List<Row> filtered, RowBudget budget) {
        Integer limit = plan.limit();
        boolean sortedLimit = limit != null && !plan.orderBy().isEmpty();
        for (Row row : filtered) {
            if (limit != null && !sortedLimit && retained.size() == limit) {
                break;
            }
            if (retained.size() == MAX_RETAINED_ROWS) {
                throw new QueryLimitExceededException("Historical result row limit exceeded: " + MAX_RETAINED_ROWS);
            }
            budget.add(row);
            retained.add(row);
        }
        long peak = budget.used();
        if (sortedLimit && retained.size() > limit) {
            retained.sort((left, right) -> QueryExecutor.compareRows(left, right, plan.orderBy()));
            List<Row> discarded = retained.subList(limit, retained.size());
            discarded.forEach(budget::release);
            discarded.clear();
        }
        return peak;
    }

    static SourceScan.OrderIdRange range(int start) {
        String lower = HexFormat.of().toHexDigits((byte) start);
        int end = start + RANGE_WIDTH;
        String upper = end == 256 ? "g" : HexFormat.of().toHexDigits((byte) end);
        return new SourceScan.OrderIdRange(lower, upper);
    }

    private static void validate(QueryPlan plan, List<SourceScan> scans) {
        if (scans.stream().anyMatch(scan -> !scan.table().isHistorical())) {
            throw new SqlValidationException("Hex-order partitioned execution requires compatible partitioned tables");
        }
        if (plan.joins().stream().anyMatch(join -> !join.left().column().name().equals("order_id")
                || !join.right().column().name().equals("order_id"))) {
            throw new SqlValidationException("Hex-order partitioned joins require equality on order_id for range-local correctness");
        }
    }
}
