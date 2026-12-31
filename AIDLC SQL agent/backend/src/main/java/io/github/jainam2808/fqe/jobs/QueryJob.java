/* Learning walkthrough
 * A record represents a persisted job snapshot, including timestamps, SQL, mode, state and error information.
 * Spring serializes this shape for status responses.
 */
package io.github.jainam2808.fqe.jobs;

import io.github.jainam2808.fqe.sql.ScanPlanner;

import java.time.Instant;
import java.util.UUID;

public record QueryJob(UUID queryId, String sql, ScanPlanner.Mode mode, int timeoutSeconds, JobState state,
                       Instant createdAt, Instant deadline, Instant startedAt, Instant finishedAt,
                       String errorCode, String errorMessage, Integer rowCount) {
}
