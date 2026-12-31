/* Learning walkthrough
 * An unchecked exception communicates a resource-budget violation up the execution stack.
 * The job layer converts the failure into a terminal outcome instead of returning incomplete results.
 */
package io.github.jainam2808.fqe.execution;

public final class QueryLimitExceededException extends RuntimeException {
    public QueryLimitExceededException(String message) {
        super(message);
    }
}
