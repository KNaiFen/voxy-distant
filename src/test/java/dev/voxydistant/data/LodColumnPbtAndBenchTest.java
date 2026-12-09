package dev.voxydistant.data;

import com.sun.management.ThreadMXBean;
import dev.voxydistant.pbt.PropertyTestSupport;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property equivalence proofs & same-JVM Before/After microbenchmark for LodColumn.reduceInto.
 */
class LodColumnPbtAndBenchTest {
    private static final int[] INPUT_SIZES = {4096, 512, 64, 8};

    /** Exact pre-optimization nested-loop reference implementation. */
    private static void legacyReduceInto(long[] input, long[] result) {
        int size = switch (input.length) {
            case 4096 -> 16;
            case 512 -> 8;
            case 64 -> 4;
            case 8 -> 2;
            default -> throw new IllegalArgumentException("Invalid LOD dimensions");
        };
        int out = size / 2;
        for (int y = 0; y < out; y++) {
            for (int z = 0; z < out; z++) {
                for (int x = 0; x < out; x++) {
                    long selected = 0;
                    int score = -1, sky = 0, block = 0;
                    for (int dy = 0; dy < 2; dy++) {
                        for (int dx = 0; dx < 2; dx++) {
                            for (int dz = 0; dz < 2; dz++) {
                                long v = input[((y * 2 + dy) * size + z * 2 + dz) * size + x * 2 + dx];
                                sky += LodColumn.light(v) & 15;
                                block += LodColumn.light(v) >>> 4;
                                int candidate = (int) ((v >>> 48) & 15) * 16 + dx * 4 + dy * 2 + dz;
                                if (LodColumn.state(v) != 0 && candidate > score) {
                                    selected = v;
                                    score = candidate;
                                }
                            }
                        }
                    }
                    if (score < 0) selected = LodColumn.voxel(0, 0, ((block / 8) << 4) | ((sky + 7) / 8), 0);
                    int i = (y * 2 * size + z * 2) * size + x * 2;
                    int code = FlatWaterSummary.merge(16 / size, input[i], input[i + 1], input[i + size], input[i + size + 1],
                            input[i + size * size], input[i + size * size + 1], input[i + size * size + size], input[i + size * size + size + 1]);
                    result[(y * out + z) * out + x] = FlatWaterSummary.withCode(selected, code);
                }
            }
        }
    }

    @Test
    void optimizedReduceIntoMatchesLegacyAcrossAllFourSizes() {
        PropertyTestSupport.forAll("LodColumn_ReduceInto_MatchesLegacy", 300, 0x10DC01AL, (rng, trial) -> {
            int len = INPUT_SIZES[trial % INPUT_SIZES.length];
            long[] input = new long[len];
            int mode = rng.nextInt(4);
            if (mode == 0) {
                long fill = randomVoxel(rng, len);
                Arrays.fill(input, fill);
            } else if (mode == 1) {
                long base = randomVoxel(rng, len);
                Arrays.fill(input, base);
                int edits = 1 + rng.nextInt(Math.max(1, len / 16));
                for (int e = 0; e < edits; e++) input[rng.nextInt(len)] = randomVoxel(rng, len);
            } else if (mode == 2) {
                for (int i = 0; i < len; i++) input[i] = randomVoxel(rng, len);
            } else {
                for (int i = 0; i < len; i++) input[i] = rng.nextLong();
            }

            long[] expected = new long[len / 8];
            long[] actual = new long[len / 8];
            legacyReduceInto(input, expected);
            LodColumn.reduceInto(input, actual);
            assertArrayEquals(expected, actual, "reduceInto diverged at trial=" + trial + " len=" + len + " mode=" + mode);
        });
    }

    @Test
    void benchmarkReduceIntoBeforeAfterAcrossWorkloads() {
        ThreadMXBean cpu = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        cpu.setThreadAllocatedMemoryEnabled(true);
        SplittableRandom rng = new SplittableRandom(0xB34C810DL);

        long[] uniform = new long[4096];
        Arrays.fill(uniform, FlatWaterSummary.withCode(LodColumn.voxel(1, 3, 0xf4, 15), 2));

        long[] sparse = new long[4096];
        Arrays.fill(sparse, FlatWaterSummary.withCode(LodColumn.voxel(0, 0, 0x0f, 0), 1));
        for (int i = 0; i < 4096; i += 37) {
            sparse[i] = FlatWaterSummary.withCode(LodColumn.voxel(1 + (i % 5), i % 3, i & 255, 15), 0);
        }

        long[] mixed = new long[4096];
        for (int i = 0; i < 4096; i++) mixed[i] = randomVoxel(rng, 4096);

        runWorkloadBenchmark(cpu, "uniform", uniform, 2000, 5000, 5.0);
        runWorkloadBenchmark(cpu, "sparse", sparse, 2000, 5000, 1.2);
        runWorkloadBenchmark(cpu, "mixed", mixed, 2000, 5000, 1.1);
    }

    private static void runWorkloadBenchmark(ThreadMXBean cpu, String name, long[] level0,
                                             int warmup, int runs, double minSpeedup) {
        long[] l1Leg = new long[512], l2Leg = new long[64], l3Leg = new long[8], l4Leg = new long[1];
        long[] l1Opt = new long[512], l2Opt = new long[64], l3Opt = new long[8], l4Opt = new long[1];
        long legWall = 0, optWall = 0, legAlloc = 0, optAlloc = 0;
        long sumLeg = 0, sumOpt = 0;
        long tid = Thread.currentThread().threadId();

        for (int r = -warmup; r < runs; r++) {
            long t0 = System.nanoTime(), a0 = cpu.getThreadAllocatedBytes(tid);
            legacyReduceInto(level0, l1Leg);
            legacyReduceInto(l1Leg, l2Leg);
            legacyReduceInto(l2Leg, l3Leg);
            legacyReduceInto(l3Leg, l4Leg);
            long dt0 = System.nanoTime() - t0, da0 = cpu.getThreadAllocatedBytes(tid) - a0;

            long t1 = System.nanoTime(), a1 = cpu.getThreadAllocatedBytes(tid);
            LodColumn.reduceInto(level0, l1Opt);
            LodColumn.reduceInto(l1Opt, l2Opt);
            LodColumn.reduceInto(l2Opt, l3Opt);
            LodColumn.reduceInto(l3Opt, l4Opt);
            long dt1 = System.nanoTime() - t1, da1 = cpu.getThreadAllocatedBytes(tid) - a1;

            if (r == 0) {
                assertArrayEquals(l1Leg, l1Opt);
                assertArrayEquals(l2Leg, l2Opt);
                assertArrayEquals(l3Leg, l3Opt);
                assertArrayEquals(l4Leg, l4Opt);
            }
            if (r >= 0) {
                legWall += dt0;
                optWall += dt1;
                legAlloc += da0;
                optAlloc += da1;
                sumLeg = sumLeg * 31 + l4Leg[0] ^ l1Leg[r & 511];
                sumOpt = sumOpt * 31 + l4Opt[0] ^ l1Opt[r & 511];
            }
        }
        assertEquals(sumLeg, sumOpt);
        double speedup = (double) legWall / Math.max(1L, optWall);
        System.out.printf(Locale.ROOT,
                "LOD_REDUCE_BENCH workload=%s runs=%d legacy_ms=%.3f opt_ms=%.3f speedup=%.1fx legacy_kib=%.1f opt_kib=%.1f checksum=%d%n",
                name, runs, legWall / 1e6, optWall / 1e6, speedup,
                legAlloc / 1024.0, optAlloc / 1024.0, sumOpt);
        assertTrue(speedup >= minSpeedup, "Expected >=" + minSpeedup + "x for " + name + ", got " + speedup + "x");
    }

    private static long randomVoxel(SplittableRandom rng, int inputLen) {
        int state = rng.nextInt(5) == 0 ? 0 : rng.nextInt(1, 20);
        int biome = rng.nextInt(0, 64);
        int light = rng.nextInt(256);
        int opacity = rng.nextInt(16);
        int scale = 16 / switch (inputLen) { case 4096 -> 16; case 512 -> 8; case 64 -> 4; default -> 2; };
        int code = rng.nextInt(scale + 2);
        return FlatWaterSummary.withCode(LodColumn.voxel(state, biome, light, opacity), code);
    }
}
