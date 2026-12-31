/* Learning walkthrough
 * A typed runtime exception carries an application error code.
 * The HTTP advice maps this code to a meaningful status instead of exposing database implementation details.
 */
package io.github.jainam2808.fqe.jobs;

public final class JobException extends RuntimeException {
    public enum Code { NOT_FOUND, QUEUE_FULL, IDEMPOTENCY_CONFLICT, RESULT_NOT_READY, SERVICE_UNAVAILABLE }

    private final Code code;

    public JobException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
