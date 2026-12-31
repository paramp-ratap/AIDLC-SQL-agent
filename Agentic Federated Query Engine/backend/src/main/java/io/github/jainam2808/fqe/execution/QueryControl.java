/* Learning walkthrough
 * Shares a monotonic deadline and cancellation reason among query and source workers.
 * Volatile state makes cancellation visible across threads; synchronized registration protects active JDBC statements.
 */
package io.github.jainam2808.fqe.execution;

import java.sql.Statement;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static io.github.jainam2808.fqe.execution.QueryStoppedException.Reason;

/** Shares one monotonic deadline and cancellation signal with every scan in a query. */
public final class QueryControl {
    private final long deadline;
    private final Consumer<Statement> cancelStatement;
    private final Set<Statement> statements = new HashSet<>();
    private volatile Reason reason;

    QueryControl(Duration timeout, Consumer<Statement> cancelStatement) {
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("Query deadline must be positive and at most one minute");
        }
        this.deadline = System.nanoTime() + timeout.toNanos();
        this.cancelStatement = cancelStatement;
    }

    public void check() {
        if (reason != null) {
            throw new QueryStoppedException(reason);
        }
        if (remainingNanos() <= 0) {
            throw new QueryStoppedException(Reason.TIMED_OUT);
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new QueryStoppedException(Reason.CANCELLED);
        }
    }

    long remainingNanos() {
        return deadline - System.nanoTime();
    }

    public int jdbcTimeoutSeconds() {
        check();
        long remaining = remainingNanos();
        return (int) Math.max(1, Math.min(5, TimeUnit.NANOSECONDS.toSeconds(remaining - 1) + 1));
    }

    public long sourceTimeoutMillis() {
        check();
        return Math.max(1, Math.min(5000, TimeUnit.NANOSECONDS.toMillis(remainingNanos() - 1) + 1));
    }

    public synchronized void register(Statement statement) {
        check();
        statements.add(statement);
    }

    public synchronized void unregister(Statement statement) {
        statements.remove(statement);
    }

    synchronized boolean stop(Reason requested) {
        if (reason != null) {
            return false;
        }
        reason = requested;
        statements.forEach(cancelStatement);
        return true;
    }

    Reason reason() {
        return reason;
    }
}
