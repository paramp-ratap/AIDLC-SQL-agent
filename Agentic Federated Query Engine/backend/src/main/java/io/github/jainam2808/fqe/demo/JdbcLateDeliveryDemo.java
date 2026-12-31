/* Learning walkthrough
 * Runs the fixed investigation against independent real database fixtures.
 * Connection settings and credentials come from the environment; checked SQL exceptions make I/O failure explicit.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.connector.JdbcRowReader;
import io.github.jainam2808.fqe.execution.Row;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

/** Runs the investigation against the two independent local database fixtures. */
public final class JdbcLateDeliveryDemo {

    private static final String POSTGRES_URL = "jdbc:postgresql://127.0.0.1:15432/fqe_demo"
            + "?connectTimeout=5&socketTimeout=5&sslmode=disable";
    private static final String MYSQL_URL = "jdbc:mysql://127.0.0.1:13306/billing"
            + "?connectTimeout=5000&socketTimeout=5000&sslMode=REQUIRED";
    private static final String READER = "fqe_reader";

    private JdbcLateDeliveryDemo() {
    }

    public static List<Row> execute(String postgresPassword, String mysqlPassword) throws SQLException {
        List<Row> orders = JdbcRowReader.read(POSTGRES_URL, READER, postgresPassword,
                "SELECT order_id, status, delivered_date, estimated_delivery_date "
                        + "FROM commerce.orders ORDER BY order_id",
                result -> Row.of(result.getString("order_id"), result.getString("status"),
                        result.getObject("delivered_date", LocalDate.class),
                        result.getObject("estimated_delivery_date", LocalDate.class)), 100);

        List<Row> payments = JdbcRowReader.read(MYSQL_URL, READER, mysqlPassword,
                "SELECT order_id, payment_seq, amount FROM billing.payments ORDER BY order_id, payment_seq",
                result -> Row.of(result.getString("order_id"), result.getObject("payment_seq", Long.class),
                        result.getBigDecimal("amount")), 100);

        return LateDeliveryInvestigation.execute(orders, payments);
    }

    public static void main(String[] args) throws SQLException {
        LateDeliveryDemo.printResults(execute(requiredEnvironment("FQE_POSTGRES_READER_PASSWORD"),
                requiredEnvironment("FQE_MYSQL_READER_PASSWORD")));
    }

    static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing local environment variable " + name);
        }
        return value;
    }
}
