/* Learning walkthrough
 * Serializes canonical rows to API values, explains logical plans and builds stable fingerprints.
 * Exact decimal and integer representations preserve precision across JSON and JavaScript.
 */
package io.github.jainam2808.fqe.jobs;

import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.QueryLimitExceededException;
import io.github.jainam2808.fqe.execution.QueryService;
import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.ScanPlanner;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Produces stable, precision-preserving API result rows and a compact explain representation. */
final class ResultCodec {
    private static final long MAX_PAYLOAD_BYTES = 16L * 1024 * 1024;
    private final JsonMapper json;

    ResultCodec(JsonMapper json) {
        this.json = json;
    }

    record Column(String name, String type) {
    }

    record Scan(String table, List<String> fields, List<String> pushedPredicates) {
    }

    record Explain(List<Column> columns, List<String> joins, List<String> filters, List<String> orderBy,
                   Integer limit, boolean partitioned, List<Scan> scans, List<String> groupBy, List<String> aggregates, List<String> having) {
    }

    record Metrics(java.util.Map<String, Integer> fetchedRows, java.util.Map<String, Integer> fetchedCells,
                   int intermediateRows, long accountedRowBytes, QueryExecutor.PartitionMetrics partitions,
                   long engineQueueMillis, long engineExecutionMillis, long engineTotalMillis, QueryExecutor.AggregationMetrics aggregation) {
    }

    record Payload(String columnsJson, String metricsJson, List<String> rows, long bytes, String sha256) {
    }

    String explain(QueryPlan plan, ScanPlanner.Mode mode) {
        var scans = ScanPlanner.plan(plan, mode).stream().map(scan -> new Scan(scan.table().logicalName(),
                scan.columns().stream().map(index -> scan.table().columns().get(index).name()).toList(),
                scan.predicates().stream().map(ResultCodec::condition).toList())).toList();
        var aggregation = plan.aggregation();
        return json.writeValueAsString(new Explain(columns(plan),
                plan.joins().stream().map(join -> join.left().label() + " = " + join.right().label()).toList(),
                plan.filters().stream().map(ResultCodec::condition).toList(),
                aggregation == null ? plan.orderBy().stream().map(sort -> sort.column().label() + (sort.descending() ? " DESC" : " ASC")).toList()
                        : aggregation.orderBy().stream().map(sort -> sort.slot().label() + (sort.descending() ? " DESC" : " ASC")).toList(),
                plan.limit(), plan.tables().stream().anyMatch(table -> table.table().isHistorical()), scans,
                aggregation == null ? List.of() : aggregation.groups().stream().map(QueryPlan.ColumnRef::label).toList(),
                aggregation == null ? List.of() : aggregation.aggregates().stream().map(io.github.jainam2808.fqe.sql.AggregationPlan.Aggregate::label).toList(),
                aggregation == null ? List.of() : aggregation.having().stream().map(filter -> filter.literalFirst()
                        ? operand(filter.literal()) + " " + filter.comparison() + " " + filter.slot().label()
                        : filter.slot().label() + " " + filter.comparison() + " " + operand(filter.literal())).toList()));
    }

    Payload encode(QueryPlan plan, QueryExecutor.Result result, QueryService.Timing timing) {
        List<String> rows = new ArrayList<>(result.rows().size());
        long bytes = 0;
        MessageDigest digest = sha256();
        for (var row : result.rows()) {
            String encoded = json.writeValueAsString(row.values().stream().map(ResultCodec::wireValue).toList());
            byte[] data = (encoded + "\n").getBytes(StandardCharsets.UTF_8);
            bytes += data.length;
            if (bytes > MAX_PAYLOAD_BYTES) {
                throw new QueryLimitExceededException("Persisted result payload exceeds 16 MiB");
            }
            digest.update(data);
            rows.add(encoded);
        }
        var metrics = new Metrics(result.fetchedRows(), result.fetchedCells(), result.intermediateRows(),
                result.accountedRowBytes(), result.partitionMetrics(), timing.queueWait().toMillis(),
                timing.execution().toMillis(), timing.total().toMillis(), result.aggregationMetrics());
        return new Payload(json.writeValueAsString(columns(plan)), json.writeValueAsString(metrics),
                List.copyOf(rows), bytes, HexFormat.of().formatHex(digest.digest()));
    }

    private static List<Column> columns(QueryPlan plan) {
        if (plan.aggregation() != null) return plan.aggregation().outputs().stream().map(output -> new Column(output.label(), type(output.slot().type()))).toList();
        return plan.projections().stream().map(column -> new Column(column.label(), type(column.type()))).toList();
    }

    private static String type(Class<?> value) {
        if (value == Long.class) return "INT64";
        if (value == BigDecimal.class) return "DECIMAL";
        if (value == LocalDate.class) return "DATE";
        if (value == Instant.class) return "TIMESTAMP";
        if (value == Boolean.class) return "BOOLEAN";
        return "STRING";
    }

    private static Object wireValue(Object value) {
        return switch (value) {
            case BigDecimal decimal -> decimal.toPlainString();
            case Long number -> number.toString();
            case LocalDate date -> date.toString();
            case Instant timestamp -> timestamp.toString();
            case null, default -> value;
        };
    }

    private static String condition(QueryPlan.Condition value) {
        return operand(value.left()) + " " + value.comparison() + " " + operand(value.right());
    }

    private static String operand(QueryPlan.Operand value) {
        return switch (value) {
            case QueryPlan.ColumnRef column -> column.label();
            case QueryPlan.Literal literal -> String.valueOf(literal.value());
        };
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
