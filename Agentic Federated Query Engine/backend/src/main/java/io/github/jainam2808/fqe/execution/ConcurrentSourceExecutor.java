/* Learning walkthrough
 * Owns bounded executor lanes for independent database backends.
 * Futures represent scheduled tasks; the completion queue observes results while latches track actual worker exit before resources are reused.
 */
package io.github.jainam2808.fqe.execution;

import io.github.jainam2808.fqe.sql.SourceScan;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static io.github.jainam2808.fqe.execution.QueryStoppedException.Reason;

/** Independent, globally bounded source lanes; one physical worker per database. */
final class ConcurrentSourceExecutor implements AutoCloseable {
    private final ThreadPoolExecutor postgres;
    private final ThreadPoolExecutor mysql;
    private final ThreadPoolExecutor mongo;

    ConcurrentSourceExecutor(int maxActiveQueries) {
        postgres = lane("fqe-postgres-scan", maxActiveQueries * 3);
        mysql = lane("fqe-mysql-scan", maxActiveQueries * 3);
        mongo = lane("fqe-mongo-scan", maxActiveQueries * 3);
    }

    private static ThreadPoolExecutor lane(String name, int capacity) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(capacity),
                task -> new Thread(task, name), new ThreadPoolExecutor.AbortPolicy());
    }

    List<List<Row>> load(List<SourceScan> scans, QueryExecutor.SourceReader reader, QueryControl control)
            throws SQLException {
        BlockingQueue<ScanTask> completed = new ArrayBlockingQueue<>(scans.size());
        List<ScanTask> tasks = new ArrayList<>();
        List<List<Row>> results = new ArrayList<>(Collections.nCopies(scans.size(), null));
        boolean success = false;
        try {
            for (int i = 0; i < scans.size(); i++) {
                control.check();
                SourceScan scan = scans.get(i);
                ThreadPoolExecutor pool = switch (scan.table().backend()) {
                    case POSTGRES -> postgres;
                    case MYSQL -> mysql;
                    case MONGODB -> mongo;
                };
                ScanTask task = new ScanTask(i, pool, completed, () -> reader.read(scan, control));
                tasks.add(task);
                try {
                    pool.execute(task);
                } catch (RuntimeException e) {
                    task.exited.countDown();
                    throw e;
                }
            }
            for (int i = 0; i < scans.size(); i++) {
                control.check();
                ScanTask task = completed.poll(Math.max(0, control.remainingNanos()), TimeUnit.NANOSECONDS);
                if (task == null) {
                    throw new QueryStoppedException(Reason.TIMED_OUT);
                }
                control.check();
                results.set(task.index, task.get());
            }
            control.check();
            success = true;
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            control.check();
            throw new QueryStoppedException(Reason.CANCELLED);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof QueryStoppedException stopped) {
                control.stop(stopped.reason());
                throw stopped;
            }
            if (cause instanceof SQLException failure) {
                throw failure;
            }
            if (cause instanceof RuntimeException failure) {
                throw failure;
            }
            if (cause instanceof Error failure) {
                throw failure;
            }
            throw new IllegalStateException("Unexpected scan failure", cause);
        } catch (QueryStoppedException e) {
            control.stop(e.reason());
            throw e;
        } finally {
            if (!success) {
                control.stop(Reason.SIBLING_FAILED);
                for (ScanTask task : tasks) {
                    task.cancel(true);
                    if (task.pool.remove(task)) {
                        task.exited.countDown();
                    }
                }
            }
            // Future.cancel changes the Future immediately. Real worker exit is a separate event.
            awaitExit(tasks);
        }
    }

    private static void awaitExit(List<ScanTask> tasks) {
        boolean interrupted = Thread.interrupted();
        for (ScanTask task : tasks) {
            while (true) {
                try {
                    task.exited.await();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class ScanTask extends FutureTask<List<Row>> {
        private final int index;
        private final ThreadPoolExecutor pool;
        private final BlockingQueue<ScanTask> completed;
        private final CountDownLatch exited = new CountDownLatch(1);

        private ScanTask(int index, ThreadPoolExecutor pool, BlockingQueue<ScanTask> completed, Callable<List<Row>> work) {
            super(work);
            this.index = index;
            this.pool = pool;
            this.completed = completed;
        }

        @Override
        protected void done() {
            completed.add(this);
        }

        @Override
        public void run() {
            try {
                super.run();
            } finally {
                exited.countDown();
            }
        }
    }

    @Override
    public void close() {
        postgres.shutdown();
        mysql.shutdown();
        mongo.shutdown();
        try {
            if (!postgres.awaitTermination(5, TimeUnit.SECONDS) || !mysql.awaitTermination(5, TimeUnit.SECONDS)
                    || !mongo.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Source workers did not terminate after query cleanup");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while closing source workers", e);
        }
    }
}
