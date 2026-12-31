/* Learning walkthrough
 * An enum defines the finite lifecycle states of a durable query.
 * State transitions are enforced by repository SQL, rather than allowing arbitrary assignments.
 */
package io.github.jainam2808.fqe.jobs;

public enum JobState {
    QUEUED, RUNNING, CANCELLING, SUCCEEDED, FAILED, CANCELLED, TIMED_OUT, INTERRUPTED
}
