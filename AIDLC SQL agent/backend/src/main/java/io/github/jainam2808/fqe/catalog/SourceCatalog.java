/* Learning walkthrough
 * Builds an immutable catalog snapshot with name lookup and stable iteration order.
 * Optional represents a lookup that may have no matching table.
 */
package io.github.jainam2808.fqe.catalog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One immutable catalog snapshot shared by planning, execution and the API. */
public final class SourceCatalog {
    private final Map<String, SourceTable> tables;
    private final List<SourceTable> ordered;

    public SourceCatalog(List<SourceTable> relations) {
        var byName = new LinkedHashMap<String, SourceTable>();
        for (var table : relations) {
            if (byName.putIfAbsent(table.logicalName(), table) != null) throw new IllegalArgumentException("Duplicate logical relation: " + table.logicalName());
        }
        if (byName.isEmpty()) throw new IllegalArgumentException("Catalog has no queryable relations");
        tables = Map.copyOf(byName);
        ordered = List.copyOf(byName.values());
    }

    public List<SourceTable> tables() { return ordered; }
    public Optional<SourceTable> find(String name) { return Optional.ofNullable(tables.get(name)); }
    public static SourceCatalog fixtures() { return new SourceCatalog(SourceTable.fixtures()); }
}
