/* Learning walkthrough
 * JUnit test: @Test marks an executable scenario; assertions compare observed behavior with the contract.
 * Focus: CatalogTypes. Read each named scenario as a requirement, then inspect its setup, action and assertions.
 */
package io.github.jainam2808.fqe.connector;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.sql.Types;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CatalogTypesTest {
    @Test void mapsSupportedTypesAndRejectsIncompatibleOnes() {
        assertEquals(Boolean.class, JdbcCatalogDiscovery.type(Types.BIT, "bool"));
        assertEquals(Long.class, JdbcCatalogDiscovery.type(Types.INTEGER, "int4"));
        assertEquals(BigDecimal.class, JdbcCatalogDiscovery.type(Types.DECIMAL, "decimal"));
        assertNull(JdbcCatalogDiscovery.type(Types.BIGINT, "BIGINT UNSIGNED"));
        assertNull(JdbcCatalogDiscovery.type(Types.BINARY, "bytea"));
        assertEquals(Long.class, MongoCatalogDiscovery.type(List.of("int", "long", "null")));
        assertEquals(Boolean.class, MongoCatalogDiscovery.type("bool"));
        assertNull(MongoCatalogDiscovery.type(List.of("string", "int")));
        assertNull(MongoCatalogDiscovery.type("array"));
    }
}
