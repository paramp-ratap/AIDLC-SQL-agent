/* Learning walkthrough
 * Discovers schema from enforced collection validators.
 * Exact-name metadata filters are compatible with Atlas Free; typed metadata avoids guessing field types from samples.
 */
package io.github.jainam2808.fqe.connector;

import com.mongodb.client.MongoClient;
import com.mongodb.client.model.Filters;
import io.github.jainam2808.fqe.catalog.SourceTable;
import org.bson.Document;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Discovers typed scalar fields from enforced MongoDB collection validators, never from sampled values. */
public final class MongoCatalogDiscovery {
    private MongoCatalogDiscovery() { }

    public static List<SourceTable> discover(String alias, MongoClient client, String database, List<String> collections,
                                             Set<String> partitioned, Map<String, Map<String, String>> fieldAliases) {
        SourceTable.requireIdentifier(database);
        collections.forEach(SourceTable::requireIdentifier);
        var results = new ArrayList<SourceTable>();
        for (String collection : collections.stream().distinct().toList()) {
            Document info = client.getDatabase(database).listCollections().filter(Filters.eq("name", collection)).first();
            if (info == null) continue;
            String name = info.getString("name");
            if (!"collection".equals(info.getString("type"))) continue;
            Document options = info.get("options", Document.class);
            Document validator = options == null ? null : options.get("validator", Document.class);
            Document schema = validator == null ? null : validator.get("$jsonSchema", Document.class);
            Document properties = schema == null ? null : schema.get("properties", Document.class);
            if (properties == null || !"strict".equals(options.getString("validationLevel") == null ? "strict" : options.getString("validationLevel"))
                    || !"error".equals(options.getString("validationAction") == null ? "error" : options.getString("validationAction"))) continue;
            List<SourceTable.Column> columns = new ArrayList<>();
            List<String> required = schema.getList("required", String.class, List.of());
            Map<String, String> aliases = fieldAliases.getOrDefault(name, Map.of());
            for (var field : properties.entrySet()) {
                if (!(field.getValue() instanceof Document rule)) continue;
                Class<?> type = type(rule.get("bsonType"));
                if (type != null && SourceTable.simpleIdentifier(field.getKey())) {
                    Object bsonType = rule.get("bsonType");
                    boolean nullable = !required.contains(field.getKey()) || bsonType instanceof List<?> allowed && allowed.contains("null");
                    columns.add(new SourceTable.Column(aliases.getOrDefault(field.getKey(), field.getKey()), type, field.getKey(), nullable));
                }
            }
            if (columns.isEmpty()) continue;
            String physical = database + "." + name;
            boolean historical = partitioned.contains(physical);
            if (historical) {
                Document keyRule = properties.get("order_id", Document.class);
                if (keyRule == null || !"^[0-9a-f]{32}$".equals(keyRule.getString("pattern")) || !required.contains("order_id")) {
                    throw new IllegalArgumentException("Hex-order BSON partition requires a validated order_id domain");
                }
            }
            List<String> order = historical ? List.of("order_id", "_id") : List.of("_id");
            results.add(new SourceTable(alias + "." + physical, physical, SourceTable.Backend.MONGODB, columns, historical, order));
        }
        for (String expected : collections) {
            if (results.stream().noneMatch(table -> table.tableName().equals(expected))) throw new IllegalArgumentException("No supported enforced BSON schema for configured collection: " + expected);
        }
        return results.stream().sorted(java.util.Comparator.comparing(SourceTable::logicalName)).toList();
    }

    static Class<?> type(Object bsonType) {
        List<?> types = bsonType instanceof List<?> list ? list : bsonType instanceof String value ? List.of(value) : List.of();
        var nonNull = types.stream().filter(type -> !"null".equals(type)).toList();
        if (nonNull.isEmpty()) return null;
        if (nonNull.stream().allMatch(type -> "int".equals(type) || "long".equals(type))) return Long.class;
        if (nonNull.size() != 1) return null;
        return switch (nonNull.getFirst().toString()) {
            case "string" -> String.class;
            case "decimal" -> BigDecimal.class;
            case "bool" -> Boolean.class;
            default -> null;
        };
    }
}
