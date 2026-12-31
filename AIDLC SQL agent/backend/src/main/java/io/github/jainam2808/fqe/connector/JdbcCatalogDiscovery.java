/* Learning walkthrough
 * Reads JDBC database metadata to discover configured relations and typed columns.
 * The catalog mapping controls which fields the planner understands.
 */
package io.github.jainam2808.fqe.connector;

import io.github.jainam2808.fqe.catalog.SourceTable;

import java.math.BigDecimal;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Discovers readable base tables and supported scalar columns from JDBC metadata. */
public final class JdbcCatalogDiscovery {
    private JdbcCatalogDiscovery() { }

    public static List<SourceTable> discover(String alias, JdbcFixtureSources.Endpoint endpoint,
                                              List<String> schemas, Set<String> partitioned) throws SQLException {
        var tables = new ArrayList<SourceTable>();
        boolean postgres = endpoint.backend() == SourceTable.Backend.POSTGRES;
        try (var connection = DriverManager.getConnection(endpoint.url(), endpoint.username(), endpoint.password())) {
            connection.setReadOnly(true);
            DatabaseMetaData metadata = connection.getMetaData();
            for (String schema : schemas) {
                SourceTable.requireIdentifier(schema);
                String catalog = postgres ? connection.getCatalog() : schema;
                String schemaPattern = postgres ? schema : null;
                var names = new ArrayList<String>();
                try (var rows = metadata.getTables(catalog, schemaPattern, "%", new String[]{"TABLE"})) {
                    while (rows.next()) {
                        String actualSchema = postgres ? rows.getString("TABLE_SCHEM") : rows.getString("TABLE_CAT");
                        String name = rows.getString("TABLE_NAME");
                        if (schema.equals(actualSchema) && SourceTable.simpleIdentifier(name)) names.add(name);
                    }
                }
                names.sort(String::compareTo);
                for (String name : names) {
                    var columns = new TreeMap<Integer, SourceTable.Column>();
                    try (var rows = metadata.getColumns(catalog, schemaPattern, name, "%")) {
                        while (rows.next()) {
                            String actualSchema = postgres ? rows.getString("TABLE_SCHEM") : rows.getString("TABLE_CAT");
                            if (!schema.equals(actualSchema) || !name.equals(rows.getString("TABLE_NAME"))) continue;
                            String field = rows.getString("COLUMN_NAME");
                            Class<?> type = type(rows.getInt("DATA_TYPE"), rows.getString("TYPE_NAME"));
                            if (type != null && SourceTable.simpleIdentifier(field)) columns.put(rows.getInt("ORDINAL_POSITION"), new SourceTable.Column(field, type, field, rows.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls));
                        }
                    }
                    if (columns.isEmpty()) continue;
                    var keys = new TreeMap<Integer, String>();
                    try (var rows = metadata.getPrimaryKeys(catalog, schemaPattern, name)) {
                        while (rows.next()) {
                            String key = rows.getString("COLUMN_NAME");
                            if (SourceTable.simpleIdentifier(key) && columns.values().stream().anyMatch(column -> column.name().equals(key))) {
                                keys.put(rows.getInt("KEY_SEQ"), key);
                            }
                        }
                    }
                    String physical = schema + "." + name;
                    var table = new SourceTable(alias + "." + physical, physical, endpoint.backend(), List.copyOf(columns.values()),
                            partitioned.contains(physical), List.copyOf(keys.values()));
                    // Some drivers list metadata for objects the role cannot read. Check the selected columns without fetching rows.
                    String projection = table.columns().stream().map(column -> JdbcSourceQuery.identifier(table, column.name())).collect(Collectors.joining(","));
                    String sql = "SELECT " + projection + " FROM " + JdbcSourceQuery.identifier(table, schema) + "." + JdbcSourceQuery.identifier(table, name) + " WHERE 1=0";
                    try (var statement = connection.createStatement()) {
                        statement.setQueryTimeout(5);
                        try (var ignored = statement.executeQuery(sql)) { /* permission check, no data fetched */ }
                        if (table.isHistorical()) {
                            String key = JdbcSourceQuery.identifier(table, "order_id");
                            String invalid = postgres ? key + " !~ '^[0-9a-f]{32}$'" : "NOT REGEXP_LIKE(" + key + ",'^[0-9a-f]{32}$','c')";
                            String qualified = JdbcSourceQuery.identifier(table, schema) + "." + JdbcSourceQuery.identifier(table, name);
                            try (var rows = statement.executeQuery("SELECT 1 FROM " + qualified + " WHERE " + key + " IS NULL OR " + invalid + " LIMIT 1")) {
                                if (rows.next()) throw new SQLException("Invalid hex-order partition key domain in " + table.logicalName());
                            }
                        }
                        tables.add(table);
                    } catch (SQLException failure) {
                        if (!"42501".equals(failure.getSQLState()) && failure.getErrorCode() != 1142 && failure.getErrorCode() != 1143) throw failure;
                    }
                }
            }
        }
        for (String name : partitioned) {
            if (tables.stream().noneMatch(table -> table.physicalName().equals(name))) throw new SQLException("Configured partitioned table was not discovered: " + name);
        }
        return List.copyOf(tables);
    }

    static Class<?> type(int jdbcType, String nativeType) {
        if (nativeType != null && nativeType.toLowerCase(java.util.Locale.ROOT).contains("unsigned")) return null;
        if (jdbcType == Types.BIT && ("bool".equalsIgnoreCase(nativeType) || "boolean".equalsIgnoreCase(nativeType))) return Boolean.class;
        return switch (jdbcType) {
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR -> String.class;
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> Long.class;
            case Types.NUMERIC, Types.DECIMAL -> BigDecimal.class;
            case Types.DATE -> LocalDate.class;
            case Types.BOOLEAN -> Boolean.class;
            default -> null;
        };
    }
}
