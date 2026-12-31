package io.github.jainam2808.fqe.execution;

import java.util.Arrays;
import java.util.List;
import java.util.stream.LongStream;

/** Run paired operator samples against the same materialized synthetic inputs and exact ordered oracle. */
public final class SpillJoinBenchmark {
    private SpillJoinBenchmark() { }

    public static void main(String[] args) throws Exception {
        for (int buildSize : new int[]{2_000, 8_000, 10_000}) {
            List<Row> right = LongStream.range(0, buildSize).mapToObj(id -> Row.of(id, id % 97)).toList();
            List<Row> left = LongStream.range(buildSize - 500L, buildSize + 500L).mapToObj(Row::of).toList();
            List<Row> expected = LongStream.range(buildSize - 500L, buildSize)
                    .mapToObj(id -> Row.of(id, id, id % 97)).toList();
            long[] memory = new long[9];
            long[] disk = new long[9];
            int peak = 0;
            long bytes = 0;
            for (int i = -4; i < memory.length; i++) {
                long elapsedMemory = 0;
                long elapsedDisk = 0;
                for (int mode = 0; mode < 2; mode++) {
                    long start = System.nanoTime();
                    List<Row> actual;
                    if ((i + mode) % 2 == 0) {
                        actual = HashJoin.innerJoin(left, 0, right, 0, buildSize, 1_000,
                                new RowBudget(RowBudget.MAX_QUERY_BYTES), null);
                        elapsedMemory = System.nanoTime() - start;
                    } else {
                        var result = SpillHashJoin.join(left, 0, right, 0, 1_000, 1_000,
                                new RowBudget(RowBudget.MAX_QUERY_BYTES), null);
                        elapsedDisk = System.nanoTime() - start;
                        actual = result.rows();
                        peak = result.peakBuildRows();
                        bytes = result.spillBytes();
                    }
                    if (!expected.equals(actual)) throw new AssertionError("Unexpected joined rows");
                }
                if (i >= 0) {
                    memory[i] = elapsedMemory;
                    disk[i] = elapsedDisk;
                }
            }
            Arrays.sort(memory);
            Arrays.sort(disk);
            System.out.printf("build=%d output=%d inMemoryMedianMs=%.3f spillMedianMs=%.3f peakBuild=%d spillBytes=%d%n",
                    buildSize, expected.size(), memory[4] / 1e6, disk[4] / 1e6, peak, bytes);
        }
    }
}
