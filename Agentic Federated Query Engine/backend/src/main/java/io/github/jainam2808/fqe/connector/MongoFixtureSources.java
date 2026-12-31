/* Learning walkthrough
 * Adapts MongoDB BSON documents and cursors to canonical rows.
 * It translates supported predicates, limits and projection, checks cancellation and closes resources reliably.
 */
package io.github.jainam2808.fqe.connector;

import com.mongodb.MongoClientSettings;
import com.mongodb.ConnectionString;
import com.mongodb.MongoCredential;
import com.mongodb.MongoException;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import com.mongodb.client.model.Collation;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import io.github.jainam2808.fqe.catalog.SourceTable;
import io.github.jainam2808.fqe.execution.QueryControl;
import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.QueryLimitExceededException;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.execution.RowBudget;
import io.github.jainam2808.fqe.sql.QueryPlan;
import io.github.jainam2808.fqe.sql.SourceScan;
import org.bson.Document;
import org.bson.types.Decimal128;
import java.math.BigDecimal;
import java.util.Map;
import org.bson.conversions.Bson;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Routes MongoDB scans to a bounded BSON cursor and relational scans to existing JDBC readers. */
public final class MongoFixtureSources implements QueryExecutor.SourceReader, AutoCloseable {
    private final JdbcFixtureSources jdbc;
    private final Map<String, MongoClient> clients;

    public MongoFixtureSources(JdbcFixtureSources jdbc, String password) {
        this(jdbc, Map.of("mongo", connect("127.0.0.1", 17017, "feedback", "fqe_reader", password)));
    }

    public MongoFixtureSources(JdbcFixtureSources jdbc, Map<String, MongoClient> clients) {
        this.jdbc = jdbc;
        this.clients = Map.copyOf(clients);
    }

    public static MongoClient connect(String host, int port, String authDatabase, String username, String password) {
        MongoClientSettings settings = MongoClientSettings.builder()
                .credential(MongoCredential.createCredential(username, authDatabase, password.toCharArray()))
                .applyToClusterSettings(builder -> builder.hosts(List.of(new ServerAddress(host, port)))
                        .serverSelectionTimeout(5, TimeUnit.SECONDS))
                .applyToSocketSettings(builder -> builder.connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS))
                .applyToConnectionPoolSettings(builder -> builder.maxSize(1).maxWaitTime(5, TimeUnit.SECONDS))
                .retryReads(false)
                .build();
        return MongoClients.create(settings);
    }
    public static MongoClient connectUri(String uri) {
        try {
            var settings = MongoClientSettings.builder()
                    .applyConnectionString(new ConnectionString(uri))
                    .applyToClusterSettings(builder -> builder.serverSelectionTimeout(10, TimeUnit.SECONDS))
                    .applyToSocketSettings(builder -> builder.connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS))
                    .applyToConnectionPoolSettings(builder -> builder.maxSize(1).maxWaitTime(10, TimeUnit.SECONDS))
                    .retryReads(false)
                    .build();
            return MongoClients.create(settings);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid configured MongoDB connection URI");
        }
    }
    @Override
    public List<Row> read(SourceScan scan) throws SQLException {
        return read(scan, null);
    }

    @Override
    public List<Row> read(SourceScan scan, QueryControl control) throws SQLException {
        if (scan.table().backend() != SourceTable.Backend.MONGODB) {
            return jdbc.read(scan, control);
        }
        check(control);
        MongoClient client = clients.get(scan.table().sourceName());
        if (client == null) throw new SQLException("Unknown MongoDB source");
        var collection = client.getDatabase(scan.table().schemaName()).getCollection(scan.table().tableName());
        List<String> fields = scan.columns().stream().map(index -> scan.table().columns().get(index).physicalName()).toList();
        Bson projection = fields.contains("_id") ? Projections.include(fields)
                : Projections.fields(Projections.include(fields), Projections.excludeId());
        long timeout = control == null ? 5000 : control.sourceTimeoutMillis();
        List<Row> rows = new ArrayList<>();
        RowBudget budget = new RowBudget(RowBudget.MAX_SCAN_BYTES);
        try (var cursor = collection.find(filter(scan)).projection(projection)
                .collation(Collation.builder().locale("simple").build())
                .sort(scan.table().orderColumns().isEmpty() ? new Document() : Sorts.ascending(scan.table().orderColumns())).batchSize(128).limit(scan.rowLimit() + 1)
                .maxTime(timeout, TimeUnit.MILLISECONDS).cursor()) {
            while (cursor.hasNext()) {
                check(control);
                if (rows.size() == scan.rowLimit()) {
                    throw new QueryLimitExceededException("MongoDB source row limit exceeded: " + scan.rowLimit());
                }
                Document document = cursor.next();
                List<Object> values = new ArrayList<>();
                for (int index : scan.columns()) {
                    SourceTable.Column column = scan.table().columns().get(index);
                    values.add(canonical(document.get(column.physicalName()), column));
                }
                Row row = new Row(values);
                budget.add(row);
                rows.add(row);
            }
            check(control);
            return List.copyOf(rows);
        } catch (MongoException e) {
            check(control);
            throw new SQLException("MongoDB source read failed", e);
        }
    }

    private static Bson filter(SourceScan scan) {
        List<Bson> filters = new ArrayList<>();
        if (scan.range() != null) {
            filters.add(Filters.gte("order_id", scan.range().lowerInclusive()));
            filters.add(Filters.lt("order_id", scan.range().upperExclusive()));
        }
        for (QueryPlan.Condition condition : scan.predicates()) {
            boolean columnLeft = condition.left() instanceof QueryPlan.ColumnRef;
            QueryPlan.ColumnRef column = (QueryPlan.ColumnRef) (columnLeft ? condition.left() : condition.right());
            QueryPlan.Literal literal = (QueryPlan.Literal) (columnLeft ? condition.right() : condition.left());
            String field = column.column().physicalName();
            var comparison = columnLeft ? condition.comparison() : reverse(condition.comparison());
            filters.add(switch (comparison) {
                case EQUAL -> Filters.eq(field, literal.value());
                case GREATER -> Filters.gt(field, literal.value());
                case GREATER_OR_EQUAL -> Filters.gte(field, literal.value());
                case LESS -> Filters.lt(field, literal.value());
                case LESS_OR_EQUAL -> Filters.lte(field, literal.value());
                case NOT_EQUAL -> throw new IllegalArgumentException("Unsupported MongoDB pushed comparison");
            });
        }
        return filters.isEmpty() ? Filters.empty() : Filters.and(filters);
    }

    private static QueryPlan.Comparison reverse(QueryPlan.Comparison comparison) {
        return switch (comparison) {
            case GREATER -> QueryPlan.Comparison.LESS;
            case GREATER_OR_EQUAL -> QueryPlan.Comparison.LESS_OR_EQUAL;
            case LESS -> QueryPlan.Comparison.GREATER;
            case LESS_OR_EQUAL -> QueryPlan.Comparison.GREATER_OR_EQUAL;
            case EQUAL, NOT_EQUAL -> comparison;
        };
    }

    private static Object canonical(Object value, SourceTable.Column column) throws SQLException {
        if (value == null && column.nullable()) return null;
        if (column.type() == BigDecimal.class && value instanceof Decimal128 decimal) return decimal.bigDecimalValue();
        if (column.type() == Boolean.class && value instanceof Boolean flag) return flag;
        if (column.type() == String.class && value instanceof String text) {
            return text;
        }
        if (column.type() == Long.class && (value instanceof Integer || value instanceof Long)) {
            return ((Number) value).longValue();
        }
        throw new SQLException("Unexpected missing or incompatible BSON field: " + column.name());
    }

    private static void check(QueryControl control) {
        if (control != null) {
            control.check();
        }
    }

    @Override
    public void close() {
        clients.values().forEach(MongoClient::close);
    }
}
