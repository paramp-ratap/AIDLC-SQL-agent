/* Learning walkthrough
 * Holds a PostgreSQL session advisory lock through a dedicated connection.
 * A second coordinator cannot acquire the same lock while the first session owns it; closing the connection releases the session resource.
 */
package io.github.jainam2808.fqe.jobs;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/** A session advisory lock prevents two local coordinator instances from recovering each other's jobs. */
final class CoordinatorLease implements AutoCloseable {
    private static final long LOCK_ID = 19220401L;
    private final Connection connection;

    private final boolean shared;

    private CoordinatorLease(Connection connection, boolean shared) {
        this.connection = connection;
        this.shared = shared;
    }

    static CoordinatorLease acquire(DataSource source, boolean shared) throws SQLException {
        Connection connection = source.getConnection();
        boolean acquired = false;
        try (var statement = connection.prepareStatement(shared
                ? "SELECT pg_try_advisory_lock_shared(?)" : "SELECT pg_try_advisory_lock(?)")) {
            statement.setLong(1, LOCK_ID);
            try (var result = statement.executeQuery()) {
                result.next();
                acquired = result.getBoolean(1);
            }
            if (!acquired) {
                throw new IllegalStateException("Another API coordinator owns the metadata database");
            }
            return new CoordinatorLease(connection, shared);
        } finally {
            if (!acquired) {
                connection.close();
            }
        }
    }

    @Override
    public void close() throws SQLException {
        try (var statement = connection.prepareStatement(shared
                ? "SELECT pg_advisory_unlock_shared(?)" : "SELECT pg_advisory_unlock(?)")) {
            statement.setLong(1, LOCK_ID);
            statement.execute();
        } finally {
            connection.close();
        }
    }
}
