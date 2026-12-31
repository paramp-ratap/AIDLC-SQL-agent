/* Learning walkthrough
 * Carries the reason execution stopped, such as cancellation or timeout.
 * The coordinator uses this typed reason to distinguish normal lifecycle outcomes from connector failures.
 */
package io.github.jainam2808.fqe.execution;

/** A query was stopped before a complete result could be published. */
public final class QueryStoppedException extends RuntimeException {
    public enum Reason { CANCELLED, TIMED_OUT, SHUTDOWN, SIBLING_FAILED }

    private final Reason reason;

    public QueryStoppedException(Reason reason) {
        super("Query stopped: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
