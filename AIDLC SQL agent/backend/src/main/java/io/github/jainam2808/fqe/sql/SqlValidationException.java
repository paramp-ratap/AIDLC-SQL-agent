/* Learning walkthrough
 * Represents rejected or unsupported SQL.
 * Validation fails before query execution so invalid user input does not reach source connectors.
 */
package io.github.jainam2808.fqe.sql;

/** The query is syntactically invalid or outside our registered SQL contract. */
public final class SqlValidationException extends IllegalArgumentException {
    public SqlValidationException(String message) {
        super(message);
    }
}
