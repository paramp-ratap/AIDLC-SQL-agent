/* Learning walkthrough
 * Loads an operator-provided configuration and resolves credentials separately.
 * It constructs readers and a shared catalog snapshot at startup, so query execution operates on discovered source metadata.
 */
package io.github.jainam2808.fqe.connector;

import com.mongodb.client.MongoClient;
import io.github.jainam2808.fqe.catalog.SourceCatalog;
import io.github.jainam2808.fqe.catalog.SourceTable;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Loads operator-controlled source configuration and builds one immutable runtime snapshot. */
public final class ConfiguredSources implements AutoCloseable {
    public record Config(List<JdbcSpec> jdbc, List<MongoSpec> mongo) { }
    public record JdbcSpec(String alias, SourceTable.Backend backend, String url, String username, String passwordEnv,
                           List<String> schemas, List<String> hexOrderTables, String urlEnv, String usernameEnv) { }
    public record MongoSpec(String alias, String host, Integer port, String authDatabase, String username, String passwordEnv,
                            String database, List<String> collections, List<String> hexOrderTables,
                            Map<String, Map<String, String>> fieldAliases, String uriEnv) { }

    private final SourceCatalog catalog;
    private final MongoFixtureSources reader;
    private final long discoveryMillis;

    private ConfiguredSources(SourceCatalog catalog, MongoFixtureSources reader, long discoveryMillis) {
        this.catalog = catalog;
        this.reader = reader;
        this.discoveryMillis = discoveryMillis;
    }

    public static ConfiguredSources load(JsonMapper json, InputStream input, Function<String, String> secrets) throws IOException, SQLException {
        long began = System.nanoTime();
        Config config = json.readValue(input, Config.class);
        Map<String, JdbcFixtureSources.Endpoint> jdbc = new HashMap<>();
        Map<String, MongoClient> mongo = new HashMap<>();
        var aliases = new HashSet<String>();
        List<SourceTable> relations = new ArrayList<>();
        try {
            for (JdbcSpec spec : config.jdbc() == null ? List.<JdbcSpec>of() : config.jdbc()) {
                register(aliases, spec.alias());
                String prefix = spec.backend() == SourceTable.Backend.POSTGRES ? "jdbc:postgresql:" : spec.backend() == SourceTable.Backend.MYSQL ? "jdbc:mysql:" : "";
                String url = spec.urlEnv() == null ? spec.url() : secret(secrets, spec.urlEnv());
                String username = spec.usernameEnv() == null ? spec.username() : secret(secrets, spec.usernameEnv());
                if (prefix.isEmpty() || url == null || !url.startsWith(prefix) || username == null || username.isBlank() || spec.schemas() == null || spec.schemas().isEmpty()) throw new IllegalArgumentException("Invalid JDBC source configuration");
                var endpoint = new JdbcFixtureSources.Endpoint(spec.backend(), url, username, secret(secrets, spec.passwordEnv()));
                jdbc.put(spec.alias(), endpoint);
                relations.addAll(JdbcCatalogDiscovery.discover(spec.alias(), endpoint, spec.schemas(), partitioned(spec.hexOrderTables())));
            }
            for (MongoSpec spec : config.mongo() == null ? List.<MongoSpec>of() : config.mongo()) {
                register(aliases, spec.alias());
                if (spec.collections() == null || spec.collections().isEmpty()) throw new IllegalArgumentException("MongoDB collections must be explicitly allowed");
                if (spec.uriEnv() == null && (spec.host() == null || spec.port() == null || spec.port() < 1 || spec.port() > 65535)) {
                    throw new IllegalArgumentException("MongoDB host and port are required when a URI is not configured");
                }
                MongoClient client = spec.uriEnv() == null
                        ? MongoFixtureSources.connect(spec.host(), spec.port(), spec.authDatabase(), spec.username(), secret(secrets, spec.passwordEnv()))
                        : MongoFixtureSources.connectUri(secret(secrets, spec.uriEnv()));
                mongo.put(spec.alias(), client);
                relations.addAll(MongoCatalogDiscovery.discover(spec.alias(), client, spec.database(), spec.collections(),
                        partitioned(spec.hexOrderTables()), spec.fieldAliases() == null ? Map.of() : spec.fieldAliases()));
            }
            SourceCatalog catalog = new SourceCatalog(relations);
            var reader = new MongoFixtureSources(new JdbcFixtureSources(jdbc), mongo);
            return new ConfiguredSources(catalog, reader, (System.nanoTime() - began) / 1_000_000);
        } catch (RuntimeException | SQLException failure) {
            mongo.values().forEach(MongoClient::close);
            throw failure;
        }
    }

    private static void register(Set<String> aliases, String alias) {
        SourceTable.requireIdentifier(alias);
        if (!aliases.add(alias)) throw new IllegalArgumentException("Duplicate source alias: " + alias);
    }

    private static Set<String> partitioned(List<String> names) { return names == null ? Set.of() : Set.copyOf(names); }

    private static String secret(Function<String, String> secrets, String name) {
        if (name == null || !name.matches("[A-Z][A-Z0-9_]*")) throw new IllegalArgumentException("Expected an environment variable name for source credentials");
        String value = secrets.apply(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing source credential: " + name);
        return value;
    }

    public SourceCatalog catalog() { return catalog; }
    public MongoFixtureSources reader() { return reader; }
    public long discoveryMillis() { return discoveryMillis; }
    @Override public void close() { reader.close(); }
}
