/* Learning walkthrough
 * Routes JDBC reads using the logical source alias.
 * It adapts the common SourceReader contract to PostgreSQL and MySQL connection settings.
 */
package io.github.jainam2808.fqe.connector;

import io.github.jainam2808.fqe.catalog.SourceTable;
import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.QueryControl;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.sql.SourceScan;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Routes JDBC scans by configured logical source name. */
public final class JdbcFixtureSources implements QueryExecutor.SourceReader {
    private static final String POSTGRES_URL = "jdbc:postgresql://127.0.0.1:15432/fqe_demo"
            + "?connectTimeout=5&socketTimeout=5&sslmode=disable";
    private static final String MYSQL_URL = "jdbc:mysql://127.0.0.1:13306/billing"
            + "?connectTimeout=5000&socketTimeout=5000&sslMode=REQUIRED";
    private final Map<String, Endpoint> endpoints;

    public record Endpoint(SourceTable.Backend backend, String url, String username, String password) {
        @Override public String toString() { return "JDBC endpoint (" + backend + ")"; }
    }

    public JdbcFixtureSources(String postgresPassword, String mysqlPassword) {
        this(Map.of("pg", new Endpoint(SourceTable.Backend.POSTGRES, POSTGRES_URL, "fqe_reader", postgresPassword),
                "mysql", new Endpoint(SourceTable.Backend.MYSQL, MYSQL_URL, "fqe_reader", mysqlPassword)));
    }

    public JdbcFixtureSources(Map<String, Endpoint> endpoints) { this.endpoints = Map.copyOf(endpoints); }

    @Override public List<Row> read(SourceScan scan) throws SQLException { return read(scan, null); }

    @Override
    public List<Row> read(SourceScan scan, QueryControl control) throws SQLException {
        SourceTable table = scan.table();
        Endpoint endpoint = endpoints.get(table.sourceName());
        if (endpoint == null || endpoint.backend() != table.backend()) throw new SQLException("Unknown JDBC source");
        JdbcSourceQuery query = JdbcSourceQuery.create(scan);
        return JdbcRowReader.read(endpoint.url(), endpoint.username(), endpoint.password(), query.sql(), query.parameters(), result -> {
            List<Object> values = new ArrayList<>();
            for (int index : scan.columns()) values.add(readValue(result, table.columns().get(index)));
            return new Row(values);
        }, scan.rowLimit(), control);
    }

    private static Object readValue(ResultSet result, SourceTable.Column column) throws SQLException {
        String name = column.physicalName();
        if (column.type() == Long.class) {
            long value = result.getLong(name);
            return result.wasNull() ? null : value;
        }
        if (column.type() == Boolean.class) {
            boolean value = result.getBoolean(name);
            return result.wasNull() ? null : value;
        }
        if (column.type() == String.class) return result.getString(name);
        if (column.type() == BigDecimal.class) return result.getBigDecimal(name);
        if (column.type() == LocalDate.class) return result.getObject(name, LocalDate.class);
        throw new SQLException("Unsupported JDBC column type");
    }
}
