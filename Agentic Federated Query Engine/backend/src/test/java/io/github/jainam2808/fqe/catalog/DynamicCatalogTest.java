/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: DynamicCatalog. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 */
package io.github.jainam2808.fqe.catalog;

import io.github.jainam2808.fqe.execution.QueryExecutor;
import io.github.jainam2808.fqe.execution.Row;
import io.github.jainam2808.fqe.sql.SqlPlanner;
import io.github.jainam2808.fqe.sql.SqlValidationException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DynamicCatalogTest {
    @Test void bindsAndExecutesUnknownDomainWithoutFixtureConstants() throws Exception {
        var sensors = new SourceTable("custom.site.sensors", "site.sensors", SourceTable.Backend.POSTGRES,
                List.of(new SourceTable.Column("sensor_id", Long.class), new SourceTable.Column("active", Boolean.class)), false, List.of("sensor_id"));
        var readings = new SourceTable("telemetry.data.readings", "data.readings", SourceTable.Backend.MYSQL,
                List.of(new SourceTable.Column("sensor_id", Long.class), new SourceTable.Column("temperature", Long.class)), false, List.of());
        var planner = new SqlPlanner(new SourceCatalog(List.of(sensors, readings)));
        var plan = planner.plan("SELECT s.sensor_id,r.temperature FROM custom.site.sensors s JOIN telemetry.data.readings r ON s.sensor_id=r.sensor_id WHERE s.active=TRUE AND r.temperature>50 ORDER BY s.sensor_id");
        var result = new QueryExecutor().execute(plan, scan -> scan.table() == sensors
                ? List.of(Row.of(1L, true), Row.of(2L, false)) : List.of(Row.of(1L, 65L), Row.of(2L, 70L)));
        assertEquals(List.of(Row.of(1L, 65L)), result.rows());
        assertThrows(SqlValidationException.class, () -> planner.plan("SELECT order_id FROM pg.commerce.orders"));
    }

    @Test void partitionJoinUsesDiscoveredKeyPositions() throws Exception {
        var left = new SourceTable("custom.site.orders", "site.orders", SourceTable.Backend.POSTGRES,
                List.of(new SourceTable.Column("status", String.class), new SourceTable.Column("order_id", String.class)), true, List.of("order_id"));
        var right = new SourceTable("telemetry.data.events", "data.events", SourceTable.Backend.MONGODB,
                List.of(new SourceTable.Column("record_id", Long.class), new SourceTable.Column("order_id", String.class)), true, List.of("order_id"));
        var plan = new SqlPlanner(new SourceCatalog(List.of(left, right))).plan("SELECT o.status,e.record_id FROM custom.site.orders o JOIN telemetry.data.events e ON o.order_id=e.order_id");
        String key = "00" + "0".repeat(30);
        var result = new QueryExecutor().execute(plan, scan -> !scan.range().lowerInclusive().equals("00") ? List.of()
                : scan.table() == left ? List.of(Row.of("ok", key)) : List.of(Row.of(7L, key)));
        assertEquals(List.of(Row.of("ok", 7L)), result.rows());
    }

    @Test void rejectsUnsafeIdentifiersAndDuplicateLogicalNames() {
        assertThrows(IllegalArgumentException.class, () -> new SourceTable.Column("id;drop", Long.class));
        assertThrows(IllegalArgumentException.class, () -> new SourceCatalog(List.of(SourceTable.ORDERS, SourceTable.ORDERS)));
    }
}
