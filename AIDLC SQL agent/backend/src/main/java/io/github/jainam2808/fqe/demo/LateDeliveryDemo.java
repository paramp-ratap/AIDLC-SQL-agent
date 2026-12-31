/* Learning walkthrough
 * A minimal executable Java demonstration uses hand-checkable rows to explain cross-system joining before live connector complexity.
 * The main method is the JVM entry point.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.execution.Row;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** A tiny, independently checkable investigation before connecting real databases. */
public final class LateDeliveryDemo {

    private LateDeliveryDemo() {
    }

    public static List<Row> execute() {
        LocalDate estimatedDate = LocalDate.of(2026, 6, 10);

        // Columns: order_id, status, delivered_date, estimated_delivery_date.
        List<Row> orders = List.of(
                Row.of("A101", "delivered", LocalDate.of(2026, 6, 13), estimatedDate),
                Row.of("B102", "delivered", estimatedDate, estimatedDate),
                Row.of("C103", "delivered", LocalDate.of(2026, 6, 15), estimatedDate),
                Row.of("D104", "delivered", null, estimatedDate),
                Row.of("E105", "delivered", LocalDate.of(2026, 6, 14), estimatedDate)
        );

        // Columns: order_id, payment_seq, amount. A101 deliberately has two payment rows.
        List<Row> payments = List.of(
                Row.of("A101", 1L, new BigDecimal("500.00")),
                Row.of("A101", 2L, new BigDecimal("250.00")),
                Row.of("B102", 1L, new BigDecimal("100.00")),
                Row.of("C103", 1L, new BigDecimal("0.00")),
                Row.of("C103", 2L, new BigDecimal("1500.00")),
                Row.of("D104", 1L, new BigDecimal("50.00"))
        );

        return LateDeliveryInvestigation.execute(orders, payments);
    }

    public static void main(String[] args) {
        printResults(execute());
    }

    static void printResults(List<Row> results) {
        System.out.println("order_id | payment_seq | amount");
        for (Row row : results) {
            System.out.printf("%s | %s | %s%n", row.valueAt(0), row.valueAt(1), row.valueAt(2));
        }
        System.out.println("Returned evidence rows: " + results.size());
    }
}
