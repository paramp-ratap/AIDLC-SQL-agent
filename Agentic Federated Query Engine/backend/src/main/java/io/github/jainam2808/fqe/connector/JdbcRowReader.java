/* Learning walkthrough
 * Uses JDBC statements and result sets to read canonical rows.
 * Try-with-resources closes JDBC handles even on exceptions; bound parameters keep values separate from SQL syntax.
 */
package io.github.jainam2808.fqe.connector;

import io.github.jainam2808.fqe.execution.QueryLimitExceededException;
import io.github.jainam2808.fqe.execution.QueryControl;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.execution.RowBudget;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Reads a bounded result of an internally defined source query. */
public final class JdbcRowReader {

    private JdbcRowReader() {
    }

    public static List<Row> read(String jdbcUrl, String username, String password,
                                  String sql, RowMapper mapper, int maxRows) throws SQLException {
        return read(jdbcUrl, username, password, sql, List.of(), mapper, maxRows);
    }

    public static List<Row> read(String jdbcUrl, String username, String password,
                                  String sql, List<Object> parameters, RowMapper mapper, int maxRows) throws SQLException {
        return read(jdbcUrl, username, password, sql, parameters, mapper, maxRows, null);
    }

    public static List<Row> read(String jdbcUrl, String username, String password,
                                  String sql, List<Object> parameters, RowMapper mapper, int maxRows,
                                  QueryControl control) throws SQLException {
        if (maxRows < 1 || maxRows == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Source row limit must be positive and below Integer.MAX_VALUE");
        }

        check(control);
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password)) {
            check(control);
            connection.setReadOnly(true);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                if (control != null) {
                    control.register(statement);
                }
                try {
                    statement.setQueryTimeout(control == null ? 5 : control.jdbcTimeoutSeconds());
                    for (int i = 0; i < parameters.size(); i++) {
                        statement.setObject(i + 1, parameters.get(i));
                    }
                    // Read one extra row to detect truncation, rather than silently returning incomplete results.
                    statement.setMaxRows(maxRows + 1);
                    check(control);
                    try (ResultSet result = statement.executeQuery()) {
                        List<Row> rows = new ArrayList<>();
                        RowBudget budget = new RowBudget(RowBudget.MAX_SCAN_BYTES);
                        while (result.next()) {
                            check(control);
                            if (rows.size() == maxRows) {
                                throw new QueryLimitExceededException("Source row limit exceeded: " + maxRows);
                            }
                            Row row = mapper.map(result);
                            budget.add(row);
                            rows.add(row);
                        }
                        check(control);
                        return List.copyOf(rows);
                    }
                } finally {
                    if (control != null) {
                        control.unregister(statement);
                    }
                }
            }
        }
    }

    private static void check(QueryControl control) {
        if (control != null) {
            control.check();
        }
    }

    @FunctionalInterface
    public interface RowMapper {
        Row map(ResultSet result) throws SQLException;
    }
}
