/* Learning walkthrough
 * SQL uses TRUE, FALSE and UNKNOWN because NULL represents missing information.
 * An enum limits values to the three legal states; WHERE retains only TRUE.
 */
package io.github.jainam2808.fqe.execution;

/** The three truth values used when SQL evaluates a predicate. */
public enum SqlTruth {
    TRUE,
    FALSE,
    UNKNOWN;

    public SqlTruth and(SqlTruth other) {
        if (this == FALSE || other == FALSE) {
            return FALSE;
        }
        if (this == UNKNOWN || other == UNKNOWN) {
            return UNKNOWN;
        }
        return TRUE;
    }

    static SqlTruth of(boolean value) {
        return value ? TRUE : FALSE;
    }
}
