/* Learning walkthrough
 * Expresses fixed late-delivery investigation logic using reusable relational operators.
 * The same condition and join behavior can be verified with in-memory and JDBC inputs.
 */
package io.github.jainam2808.fqe.demo;

import io.github.jainam2808.fqe.execution.HashJoin;
import io.github.jainam2808.fqe.execution.RelationalOperators;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.execution.SqlComparison;

import java.math.BigDecimal;
import java.util.List;

/** The fixed two-source logical plan, reusable with in-memory or JDBC input rows. */
final class LateDeliveryInvestigation {

    private LateDeliveryInvestigation() {
    }

    static List<Row> execute(List<Row> orders, List<Row> payments) {
        List<Row> lateOrders = RelationalOperators.filter(orders, row ->
                SqlComparison.equal(row.valueAt(1), "delivered")
                        .and(SqlComparison.greaterThan(row.valueAt(2), row.valueAt(3))));
        List<Row> positivePayments = RelationalOperators.filter(payments, row ->
                SqlComparison.greaterThan(row.valueAt(2), BigDecimal.ZERO));

        List<Row> joined = HashJoin.innerJoin(lateOrders, 0, positivePayments, 0, 100, 100);
        // Four order columns followed by three payment columns: order ID, payment sequence, amount.
        return RelationalOperators.project(joined, 0, 5, 6);
    }
}
