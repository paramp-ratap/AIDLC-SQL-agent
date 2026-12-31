package io.github.jainam2808.fqe.execution;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.TreeMap;

/** Partitions the build index on disk while retaining the connector's already materialized rows. */
final class SpillHashJoin {
    private static final int PARTITIONS = 32;

    private SpillHashJoin() { }

    record Result(List<Row> rows, int peakBuildRows, long spillBytes) { }

    static Result join(List<Row> left, int leftKey, List<Row> right, int rightKey,
                       int buildLimit, int outputLimit, RowBudget budget, QueryControl control) throws IOException {
        // The spill file holds only four-byte row ordinals. All SQL values stay in the bounded input lists.
        try (var spill = new SpillFile()) {
            long[] offsets = new long[PARTITIONS];
            int[] sizes = new int[PARTITIONS];
            Class<?> keyType = null;
            for (Row row : right) {
                QueryExecutor.check(control);
                Object key = row.valueAt(rightKey);
                if (key == null) continue;
                keyType = HashJoin.checkKeyType(keyType, key);
                int partition = partition(key);
                if (++sizes[partition] > buildLimit) {
                    throw new QueryLimitExceededException("Spill partition build row limit exceeded: " + buildLimit);
                }
            }
            for (Row row : left) {
                QueryExecutor.check(control);
                Object key = row.valueAt(leftKey);
                if (key != null) keyType = HashJoin.checkKeyType(keyType, key);
            }

            long bytes = 0;
            for (int i = 0; i < PARTITIONS; i++) {
                offsets[i] = bytes;
                bytes += (long) sizes[i] * Integer.BYTES;
            }

            // Contiguous ranges let us rebuild one partition at a time without keeping the full index in RAM.
            long[] positions = offsets.clone();
            for (int i = 0; i < right.size(); i++) {
                QueryExecutor.check(control);
                Object key = right.get(i).valueAt(rightKey);
                if (key == null) continue;
                int partition = partition(key);
                spill.file.seek(positions[partition]);
                spill.file.writeInt(i);
                positions[partition] += Integer.BYTES;
            }

            // Match lists are keyed by the original left-row position to preserve probe order across partitions.
            var output = new TreeMap<Integer, List<Row>>();
            int outputSize = 0;
            int peak = 0;
            for (int partition = 0; partition < PARTITIONS; partition++) {
                QueryExecutor.check(control);
                if (sizes[partition] == 0) continue;
                peak = Math.max(peak, sizes[partition]);
                var index = new HashMap<Object, List<Row>>();
                spill.file.seek(offsets[partition]);
                for (int n = 0; n < sizes[partition]; n++) {
                    QueryExecutor.check(control);
                    Row row = right.get(spill.file.readInt());
                    index.computeIfAbsent(HashJoin.hashKey(row.valueAt(rightKey)), ignored -> new ArrayList<>()).add(row);
                }
                for (int i = 0; i < left.size(); i++) {
                    QueryExecutor.check(control);
                    Row row = left.get(i);
                    Object key = row.valueAt(leftKey);
                    if (key == null || partition(key) != partition) continue;
                    List<Row> matches = index.get(HashJoin.hashKey(key));
                    if (matches == null) continue;
                    var joinedRows = new ArrayList<Row>();
                    for (Row match : matches) {
                        QueryExecutor.check(control);
                        if (outputSize == outputLimit) {
                            throw new QueryLimitExceededException("Hash join output row limit exceeded: " + outputLimit);
                        }
                        Row joined = row.concatenate(match);
                        budget.add(joined);
                        joinedRows.add(joined);
                        outputSize++;
                    }
                    output.put(i, joinedRows);
                }
            }
            QueryExecutor.check(control);
            var ordered = new ArrayList<Row>(outputSize);
            output.values().forEach(ordered::addAll);
            return new Result(List.copyOf(ordered), peak, bytes);
        }
    }

    private static int partition(Object key) {
        int hash = HashJoin.hashKey(key).hashCode();
        return (hash ^ (hash >>> 16)) & (PARTITIONS - 1);
    }

    /** The path is private to this invocation and is removed even if execution fails. */
    private static final class SpillFile implements AutoCloseable {
        private final Path path = Files.createTempFile("fqe-join-", ".bin");
        private final RandomAccessFile file;

        SpillFile() throws IOException {
            try {
                file = new RandomAccessFile(path.toFile(), "rw");
            } catch (IOException failure) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        @Override
        public void close() throws IOException {
            try {
                file.close();
            } finally {
                Files.deleteIfExists(path);
            }
        }
    }
}
