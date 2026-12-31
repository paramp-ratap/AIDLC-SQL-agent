/* Learning walkthrough
 * Describes a relation, backend and ordered typed columns.
 * Metadata is immutable, and logical table names identify configured sources independently of database-specific physical identifiers.
 */
package io.github.jainam2808.fqe.catalog;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Immutable description of a relation in a configured source. */
public final class SourceTable {
    public enum Backend { POSTGRES, MYSQL, MONGODB }

    // Small static fixtures remain for standalone examples and deterministic unit tests.
    public static final SourceTable ORDERS = new SourceTable("pg.commerce.orders", "commerce.orders", Backend.POSTGRES, List.of(
            new Column("order_id", String.class), new Column("status", String.class),
            new Column("delivered_date", LocalDate.class), new Column("estimated_delivery_date", LocalDate.class)), false, List.of("order_id"));
    public static final SourceTable PAYMENTS = new SourceTable("mysql.billing.payments", "billing.payments", Backend.MYSQL, List.of(
            new Column("order_id", String.class), new Column("payment_seq", Long.class), new Column("amount", BigDecimal.class)), false, List.of("order_id", "payment_seq"));
    public static final SourceTable BENCHMARK_ORDERS = new SourceTable("pg.commerce.benchmark_orders", "commerce.benchmark_orders", Backend.POSTGRES, ORDERS.columns(), false, ORDERS.orderColumns());
    public static final SourceTable BENCHMARK_PAYMENTS = new SourceTable("mysql.billing.benchmark_payments", "billing.benchmark_payments", Backend.MYSQL, PAYMENTS.columns(), false, PAYMENTS.orderColumns());
    public static final SourceTable OLIST_ORDERS = new SourceTable("pg.commerce.olist_orders", "commerce.olist_orders", Backend.POSTGRES, ORDERS.columns(), true, ORDERS.orderColumns());
    public static final SourceTable OLIST_PAYMENTS = new SourceTable("mysql.billing.olist_payments", "billing.olist_payments", Backend.MYSQL, PAYMENTS.columns(), true, PAYMENTS.orderColumns());
    public static final SourceTable OLIST_REVIEWS = new SourceTable("mongo.feedback.olist_reviews", "feedback.olist_reviews", Backend.MONGODB, List.of(
            new Column("order_id", String.class), new Column("record_id", Long.class, "_id"),
            new Column("review_id", String.class), new Column("rating", Long.class)), true, List.of("order_id", "_id"));

    private final String logicalName;
    private final String physicalName;
    private final Backend backend;
    private final List<Column> columns;
    private final boolean historical;
    private final List<String> orderColumns;

    public SourceTable(String logicalName, String physicalName, Backend backend, List<Column> columns,
                       boolean historical, List<String> orderColumns) {
        String[] logical = logicalName.split("\\.", -1);
        String[] physical = physicalName.split("\\.", -1);
        if (logical.length != 3 || physical.length != 2 || columns.isEmpty()) throw new IllegalArgumentException("Invalid relation metadata");
        for (String part : logical) requireIdentifier(part);
        for (String part : physical) requireIdentifier(part);
        for (String order : orderColumns) requireIdentifier(order);
        if (columns.stream().map(Column::name).distinct().count() != columns.size()) throw new IllegalArgumentException("Duplicate column names");
        if (historical && columns.stream().noneMatch(column -> column.name().equals("order_id") && column.physicalName().equals("order_id") && column.type() == String.class)) {
            throw new IllegalArgumentException("Hex-order partition requires a string order_id column");
        }
        this.logicalName = logicalName;
        this.physicalName = physicalName;
        this.backend = backend;
        this.columns = List.copyOf(columns);
        this.historical = historical;
        this.orderColumns = List.copyOf(orderColumns);
    }

    public String logicalName() { return logicalName; }
    public String physicalName() { return physicalName; }
    public String sourceName() { return logicalName.substring(0, logicalName.indexOf('.')); }
    public String schemaName() { return physicalName.substring(0, physicalName.indexOf('.')); }
    public String tableName() { return physicalName.substring(physicalName.indexOf('.') + 1); }
    public Backend backend() { return backend; }
    public boolean isPostgres() { return backend == Backend.POSTGRES; }
    public boolean isHistorical() { return historical; }
    public List<Column> columns() { return columns; }
    public List<String> orderColumns() { return orderColumns; }

    public static List<SourceTable> fixtures() {
        return List.of(ORDERS, PAYMENTS, BENCHMARK_ORDERS, BENCHMARK_PAYMENTS, OLIST_ORDERS, OLIST_PAYMENTS, OLIST_REVIEWS);
    }

    public static boolean simpleIdentifier(String name) {
        return name != null && name.matches("[a-z_][a-z0-9_]{0,62}");
    }

    public static void requireIdentifier(String name) {
        if (!simpleIdentifier(name)) throw new IllegalArgumentException("Unsupported catalog identifier");
    }

    public record Column(String name, Class<?> type, String physicalName, boolean nullable) {
        public Column(String name, Class<?> type) { this(name, type, name, false); }
        public Column(String name, Class<?> type, String physicalName) { this(name, type, physicalName, false); }
        public Column {
            requireIdentifier(name);
            requireIdentifier(physicalName);
        }
    }
}
