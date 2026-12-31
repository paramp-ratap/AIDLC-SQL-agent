package io.github.jainam2808.fqe.execution;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class SpillHashJoinTest {
    @Test
    void preservesOrderDuplicatesNullsAndDecimalEquality() throws Exception {
        var left = List.of(Row.of(new BigDecimal("9")), Row.of((Object) null), Row.of(new BigDecimal("2.0")));
        var right = List.of(Row.of(new BigDecimal("2.00"), 1L), Row.of(new BigDecimal("9.0"), 2L),
                Row.of(new BigDecimal("2"), 3L), Row.of(null, 4L));
        var expected = HashJoin.innerJoin(left, 0, right, 0, 10, 10);
        assertEquals(expected, spill(left, right, 10, 10).rows());
        assertEquals(3, expected.size());
        assertThrows(QueryLimitExceededException.class, () -> spill(left, right, 10, 2));
    }

    @Test
    void limitsSkewAndRejectsIncompatibleKeys() {
        var right = List.of(Row.of(3L), Row.of(3L));
        assertThrows(QueryLimitExceededException.class, () -> spill(List.of(Row.of(3L)), right, 1, 10));
        assertThrows(IllegalArgumentException.class, () -> spill(List.of(Row.of("3")), right, 10, 10));
    }

    @Test
    void largerInputUsesTheNormalSqlExecutionPath() throws Exception {
        var plan = new io.github.jainam2808.fqe.sql.SqlPlanner(io.github.jainam2808.fqe.catalog.SourceCatalog.fixtures())
                .plan("SELECT o.order_id FROM pg.commerce.orders o JOIN mysql.billing.payments p ON o.order_id=p.order_id");
        var output = new QueryExecutor().execute(plan, scan -> {
            boolean orders = scan.table().sourceName().equals("pg");
            return IntStream.range(0, orders ? 10 : 8_000)
                    .mapToObj(i -> Row.of("key-" + i)).toList();
        });
        assertEquals(10, output.rows().size());
        assertEquals(8_000, output.fetchedRows().get("mysql.billing.payments"));
    }

    private static SpillHashJoin.Result spill(List<Row> left, List<Row> right, int build, int output) throws Exception {
        return SpillHashJoin.join(left, 0, right, 0, build, output, new RowBudget(RowBudget.MAX_QUERY_BYTES), null);
    }
}
