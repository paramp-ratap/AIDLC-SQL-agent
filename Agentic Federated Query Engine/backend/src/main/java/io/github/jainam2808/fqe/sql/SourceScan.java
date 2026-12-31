/* Learning walkthrough
 * A record specifies one source-local scan and optional historical partition.
 * It contains projected column positions and supported predicates rather than an arbitrary user-supplied SQL string.
 */
package io.github.jainam2808.fqe.sql;

import io.github.jainam2808.fqe.catalog.SourceTable;

import java.util.List;

/** The source-local fields and predicates selected for a single JDBC scan. */
public record SourceScan(SourceTable table, List<Integer> columns, List<QueryPlan.Condition> predicates,
                         OrderIdRange range) {
    public SourceScan(SourceTable table, List<Integer> columns, List<QueryPlan.Condition> predicates) {
        this(table, columns, predicates, null);
    }

    public SourceScan {
        columns = List.copyOf(columns);
        predicates = List.copyOf(predicates);
    }

    public int rowLimit() {
        return table.isHistorical() ? 1_000 : 10_000;
    }

    /** Half-open interval over the pinned archive's lowercase hexadecimal order IDs. */
    public record OrderIdRange(String lowerInclusive, String upperExclusive) {
    }
}
