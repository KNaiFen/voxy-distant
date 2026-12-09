package dev.voxydistant.generation;

import com.sun.management.ThreadMXBean;
import dev.voxydistant.movement.RequestShape;
import dev.voxydistant.pbt.PropertyTestSupport;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.util.*;
import me.cortex.voxy.common.world.remote.CoverageStore;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property equivalence proofs & same-JVM Before/After microbenchmark for LocalDiscovery.take(limit)
 * (covers historical fixes 40da0a7, dd21d22 and zero-behavior-change algorithmic speedup).
 */
class LocalDiscoveryPbtAndBenchTest {
    @SuppressWarnings("unchecked")
    private static Map<Long, Object> regionsOf(LocalDiscovery d) throws Exception {
        Field f = LocalDiscovery.class.getDeclaredField("regions");
        f.setAccessible(true);
        return (Map<Long, Object>) f.get(d);
    }

    private static BitSet candidatesOf(Object region) throws Exception {
        Field f = region.getClass().getDeclaredField("candidates");
        f.setAccessible(true);
        return (BitSet) f.get(region);
    }

    private static void setUpdate(Object region, boolean value) throws Exception {
        Field f = region.getClass().getDeclaredField("update");
        f.setAccessible(true);
        f.setBoolean(region, value);
    }

    /** Exact pre-optimization full-scan reference implementation. */
    private static List<ChunkPos> legacyTake(LocalDiscovery d, RequestShape shape, int limit) throws Exception {
        if (limit <= 0) return List.of();
        var regions = regionsOf(d);
        var selected = new ArrayList<ChunkPos>();
        Field updateF = null, xF = null, zF = null, candF = null;
        for (var r : regions.values()) {
            if (updateF == null) {
                updateF = r.getClass().getDeclaredField("update"); updateF.setAccessible(true);
                xF = r.getClass().getDeclaredField("x"); xF.setAccessible(true);
                zF = r.getClass().getDeclaredField("z"); zF.setAccessible(true);
                candF = r.getClass().getDeclaredField("candidates"); candF.setAccessible(true);
            }
            if (updateF.getBoolean(r)) continue;
            int rx = xF.getInt(r), rz = zF.getInt(r);
            BitSet c = (BitSet) candF.get(r);
            for (int i = c.nextSetBit(0); i >= 0; i = c.nextSetBit(i + 1)) {
                selected.add(new ChunkPos(rx * 32 + (i & 31), rz * 32 + (i >> 5)));
            }
        }
        selected.sort((a, b) -> shape.compare(a.x, a.z, b.x, b.z));
        if (selected.size() > limit) selected.subList(limit, selected.size()).clear();
        for (var pos : selected) {
            var r = regions.get(ChunkPos.asLong(pos.x >> 5, pos.z >> 5));
            ((BitSet) candF.get(r)).clear((pos.x & 31) | ((pos.z & 31) << 5));
        }
        return selected;
    }

    @Test
    void optimizedTakeMatchesLegacyFullSortElementByElementAcross300RandomShapes() {
        PropertyTestSupport.forAll("LocalDiscovery_Take_MatchesLegacyFullSort", 300, 0x10CA1D15L, (rng, trial) -> {
            RequestShape shape = PropertyTestSupport.randomShape(rng, 96);
            int view = rng.nextInt(0, 12);
            var opt = new LocalDiscovery();
            var legacy = new LocalDiscovery();
            opt.move(shape, view);
            legacy.move(shape, view);

            var optRegions = regionsOf(opt);
            var legRegions = regionsOf(legacy);
            for (var entry : optRegions.entrySet()) {
                var rOpt = entry.getValue();
                var rLeg = legRegions.get(entry.getKey());
                boolean upd = rng.nextInt(8) == 0;
                setUpdate(rOpt, upd);
                setUpdate(rLeg, upd);
                if (!upd) {
                    BitSet cOpt = candidatesOf(rOpt);
                    BitSet cLeg = candidatesOf(rLeg);
                    int bits = rng.nextInt(40);
                    for (int k = 0; k < bits; k++) {
                        int slot = rng.nextInt(1024);
                        cOpt.set(slot);
                        cLeg.set(slot);
                    }
                }
            }

            int totalBefore = opt.candidateCount();
            assertEquals(totalBefore, legacy.candidateCount());
            int[] limits = {0, 1, 1 + rng.nextInt(16), 1 + rng.nextInt(128), totalBefore + 10};
            for (int limit : limits) {
                List<ChunkPos> actual = opt.take(limit);
                List<ChunkPos> expected = legacyTake(legacy, shape, limit);
                assertEquals(expected, actual, "take(" + limit + ") diverged");
                assertEquals(legacy.candidateCount(), opt.candidateCount(), "remaining candidateCount diverged");
            }
            assertEquals(0, opt.candidateCount());
        });
    }

    @Test
    void singlePlayerCoverageLevelZeroNeverEntersCandidates() throws Exception {
        var dirCtor = CoverageStore.Directory.class.getDeclaredConstructor(int.class, int.class);
        dirCtor.setAccessible(true);
        PropertyTestSupport.forAll("LocalDiscovery_CoverageLevelZeroExcluded", 150, 0x40DA0A7L, (rng, trial) -> {
            RequestShape shape = PropertyTestSupport.randomShape(rng, 48);
            var discovery = new LocalDiscovery();
            discovery.move(shape, 4);
            var covered = new HashSet<Long>();
            var dirs = new HashMap<Long, CoverageStore.Directory>();
            for (long rkey : new ArrayList<>(regionsOf(discovery).keySet())) {
                int rx = ChunkPos.getX(rkey), rz = ChunkPos.getZ(rkey);
                var dir = dirCtor.newInstance(-4, 20);
                for (int i = 0; i < 1024; i++) {
                    if (rng.nextBoolean()) {
                        dir.levels[i] = 0;
                        dir.versions[i] = 1;
                        covered.add(ChunkPos.asLong(rx * 32 + (i & 31), rz * 32 + (i >> 5)));
                    }
                }
                dirs.put(rkey, dir);
            }
            discovery.step(512, 512, (rx, rz) -> {
                var dir = dirs.get(ChunkPos.asLong(rx, rz));
                if (dir != null) discovery.coverage(rx, rz, dir);
                return true;
            }, (x, z) -> true);
            for (ChunkPos pos : discovery.take(1024)) {
                assertFalse(covered.contains(pos.toLong()), "Already covered level-0 chunk scheduled: " + pos);
                assertTrue(discovery.contains(pos.x, pos.z), "Selected chunk outside shape/view: " + pos);
            }
        });
    }

    @Test
    void benchmarkLocalDiscoveryTakeBeforeAfterAtLargeRadius() throws Exception {
        ThreadMXBean cpu = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        cpu.setThreadAllocatedMemoryEnabled(true);

        RequestShape shape = new RequestShape(-7, 3, 25, 19, 0.8, 0.6, 0.85, 256, 256);
        int[] takeLimits = {16, 64, 256};
        for (int limit : takeLimits) {
            int warmup = 10;
            int runs = 40;
            long legacyWall = 0, optWall = 0, legacyAlloc = 0, optAlloc = 0;
            long sumLegacy = 0, sumOpt = 0;
            int totalCandidates = 0;

            for (int r = -warmup; r < runs; r++) {
                var leg = populateLargeRadius(shape);
                var opt = populateLargeRadius(shape);
                totalCandidates = opt.candidateCount();
                long tid = Thread.currentThread().threadId();

                long t0 = System.nanoTime(), a0 = cpu.getThreadAllocatedBytes(tid);
                List<ChunkPos> expected = legacyTake(leg, shape, limit);
                long legDt = System.nanoTime() - t0, legDa = cpu.getThreadAllocatedBytes(tid) - a0;

                long t1 = System.nanoTime(), a1 = cpu.getThreadAllocatedBytes(tid);
                List<ChunkPos> actual = opt.take(limit);
                long optDt = System.nanoTime() - t1, optDa = cpu.getThreadAllocatedBytes(tid) - a1;

                assertEquals(expected, actual, "Benchmark output diverged for limit=" + limit);
                if (r >= 0) {
                    legacyWall += legDt; optWall += optDt;
                    legacyAlloc += legDa; optAlloc += optDa;
                    for (var p : expected) sumLegacy = sumLegacy * 31 + p.toLong();
                    for (var p : actual) sumOpt = sumOpt * 31 + p.toLong();
                }
            }
            assertEquals(sumLegacy, sumOpt);
            double speedup = (double) legacyWall / Math.max(1L, optWall);
            double allocReduction = 100.0 * (1.0 - (double) optAlloc / Math.max(1L, legacyAlloc));
            System.out.printf(Locale.ROOT,
                    "LOCAL_TAKE_BENCH radius=256 candidates=%d limit=%d runs=%d legacy_ms=%.3f opt_ms=%.3f speedup=%.1fx legacy_mib=%.2f opt_mib=%.3f alloc_saved=%.1f%% checksum=%d%n",
                    totalCandidates, limit, runs, legacyWall / 1e6, optWall / 1e6, speedup,
                    legacyAlloc / 1048576.0, optAlloc / 1048576.0, allocReduction, sumOpt);
            assertTrue(speedup > 10.0, "Expected >10x speedup at radius=256, got " + speedup + "x");
        }
    }

    private static LocalDiscovery populateLargeRadius(RequestShape shape) throws Exception {
        var d = new LocalDiscovery();
        d.move(shape, 8);
        for (var entry : regionsOf(d).entrySet()) {
            var region = entry.getValue();
            setUpdate(region, false);
            BitSet c = candidatesOf(region);
            // Realistic ~25% pending candidates across the 256-chunk radius (~50k candidates)
            for (int i = 0; i < 1024; i += 4) c.set(i);
        }
        return d;
    }
}
