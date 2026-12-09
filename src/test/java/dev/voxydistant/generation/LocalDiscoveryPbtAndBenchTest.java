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

    private static BitSet activeOf(Object region) throws Exception {
        Field f = region.getClass().getDeclaredField("active");
        f.setAccessible(true);
        return (BitSet) f.get(region);
    }

    private static BitSet todoOf(Object region) throws Exception {
        Field f = region.getClass().getDeclaredField("todo");
        f.setAccessible(true);
        return (BitSet) f.get(region);
    }

    private static boolean updateOf(Object region) throws Exception {
        Field f = region.getClass().getDeclaredField("update");
        f.setAccessible(true);
        return f.getBoolean(region);
    }

    private static int regionXOf(Object region) throws Exception {
        Field f = region.getClass().getDeclaredField("x");
        f.setAccessible(true);
        return f.getInt(region);
    }

    private static int regionZOf(Object region) throws Exception {
        Field f = region.getClass().getDeclaredField("z");
        f.setAccessible(true);
        return f.getInt(region);
    }

    /** Exact pre-optimization per-cell boundary mask builder. */
    private static BitSet legacyBuildMask(LocalDiscovery d, int x, int z) {
        var mask = new BitSet(1024);
        for (int i = 0; i < 1024; i++) {
            if (d.contains(x + (i & 31), z + (i >> 5))) mask.set(i);
        }
        return mask;
    }

    private static void legacyStepMasks(LocalDiscovery d, RequestShape shape, int view) throws Exception {
        Field seqF = LocalDiscovery.class.getDeclaredField("sequence");
        seqF.setAccessible(true);
        long seq = seqF.getLong(d);
        for (var region : regionsOf(d).values()) {
            if (!updateOf(region)) continue;
            int x = regionXOf(region) * 32, z = regionZOf(region) * 32;
            var mask = new BitSet(1024);
            int relation = shape.relation(x, z, x + 31, z + 31);
            boolean outsideVanilla = view < 0 || (long) x + 31 < (long) shape.playerX() - view
                    || (long) x > (long) shape.playerX() + view || (long) z + 31 < (long) shape.playerZ() - view
                    || (long) z > (long) shape.playerZ() + view;
            if (relation == 1 && outsideVanilla) mask.set(0, 1024);
            else mask = legacyBuildMask(d, x, z);
            var active = activeOf(region);
            var todo = todoOf(region);
            var candidates = candidatesOf(region);
            var added = (BitSet) mask.clone();
            added.andNot(active);
            todo.and(mask);
            todo.or(added);
            candidates.and(mask);
            Field activeF = region.getClass().getDeclaredField("active"); activeF.setAccessible(true); activeF.set(region, mask);
            setUpdate(region, false);
            Field prepF = region.getClass().getDeclaredField("preparedAt"); prepF.setAccessible(true); prepF.setLong(region, ++seq);
            Field fullF = region.getClass().getDeclaredField("full"); fullF.setAccessible(true);
            if (!added.isEmpty()) fullF.set(region, null);
            BitSet full = (BitSet) fullF.get(region);
            if (full != null) todo.andNot(full);
        }
        seqF.setLong(d, seq);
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

    @Test
    void optimizedStepMaskMatchesLegacyPerCellAcross300RandomShapes() throws Exception {
        PropertyTestSupport.forAll("LocalDiscovery_StepMask_MatchesLegacyPerCell", 300, 0x57E9A5C1L, (rng, trial) -> {
            RequestShape s1 = rng.nextInt(15) == 0
                    ? new RequestShape(0, 0, rng.nextDouble(-20, 20), rng.nextDouble(-20, 20), 0, 0, 0.6, 24, 24)
                    : PropertyTestSupport.randomShape(rng, 96);
            if (rng.nextInt(5) == 0 && s1.amount() > 0) {
                s1 = new RequestShape(s1.playerX(), s1.playerZ(), s1.centerX(), s1.centerZ(),
                        s1.directionX(), s1.directionZ(), 1.85 + rng.nextDouble() * 0.14, s1.radius(), s1.limit());
            }
            int v1 = rng.nextInt(12) == 0 ? -1 : rng.nextInt(0, 20);
            var opt = new LocalDiscovery();
            var legacy = new LocalDiscovery();
            opt.move(s1, v1);
            legacy.move(s1, v1);
            runAllStepMasks(opt, s1, v1, false);
            runAllStepMasks(legacy, s1, v1, true);
            assertRegionsMatch(legacy, opt);

            // Seed realistic todo/candidates/full state then move to a second shifted shape.
            for (var entry : regionsOf(opt).entrySet()) {
                var rOpt = entry.getValue();
                var rLeg = regionsOf(legacy).get(entry.getKey());
                for (int k = 0; k < 20; k++) {
                    int slot = rng.nextInt(1024);
                    if (activeOf(rOpt).get(slot)) {
                        candidatesOf(rOpt).set(slot);
                        candidatesOf(rLeg).set(slot);
                    }
                }
            }
            int dx = rng.nextInt(-36, 37), dz = rng.nextInt(-36, 37);
            RequestShape s2 = new RequestShape(s1.playerX() + dx, s1.playerZ() + dz,
                    Math.clamp(s1.centerX() + dx, -RequestShape.MAX_CENTER, RequestShape.MAX_CENTER),
                    Math.clamp(s1.centerZ() + dz, -RequestShape.MAX_CENTER, RequestShape.MAX_CENTER),
                    s1.directionX(), s1.directionZ(), s1.amount(), Math.max(1, s1.radius() + rng.nextInt(-8, 9)),
                    Math.max(1, s1.limit() + rng.nextInt(-8, 9)));
            int v2 = rng.nextInt(12) == 0 ? 0 : rng.nextInt(1, 20);
            opt.move(s2, v2);
            legacy.move(s2, v2);
            runAllStepMasks(opt, s2, v2, false);
            runAllStepMasks(legacy, s2, v2, true);
            assertRegionsMatch(legacy, opt);
        });
    }

    @Test
    void benchmarkLocalDiscoveryStepMaskBeforeAfterAtLargeRadius() throws Exception {
        ThreadMXBean cpu = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        cpu.setThreadAllocatedMemoryEnabled(true);

        RequestShape shape = new RequestShape(-7, 3, 25, 19, 0.8, 0.6, 0.85, 256, 256);
        int view = 8;
        var optSetup = new LocalDiscovery();
        optSetup.move(shape, view);
        var boundaryCoords = new ArrayList<int[]>();
        for (var region : regionsOf(optSetup).values()) {
            int x = regionXOf(region) * 32, z = regionZOf(region) * 32;
            boolean outside = (long) x + 31 < (long) shape.playerX() - view || (long) x > (long) shape.playerX() + view
                    || (long) z + 31 < (long) shape.playerZ() - view || (long) z > (long) shape.playerZ() + view;
            if (!(shape.relation(x, z, x + 31, z + 31) == 1 && outside)) {
                boundaryCoords.add(new int[]{x, z});
            }
        }

        int warmup = 250, runs = 400;
        long legMaskWall = 0, optMaskWall = 0, cachedMaskWall = 0, legMaskAlloc = 0, optMaskAlloc = 0, cachedMaskAlloc = 0;
        long sumLeg = 0, sumOpt = 0, sumCached = 0;
        long tid = Thread.currentThread().threadId();
        Field rowSpansForField = LocalDiscovery.class.getDeclaredField("rowSpansFor");
        rowSpansForField.setAccessible(true);
        int n = boundaryCoords.size();
        BitSet[] legMasks = new BitSet[n];
        BitSet[] optMasks = new BitSet[n];
        BitSet[] cachedMasks = new BitSet[n];

        for (int r = -warmup; r < runs; r++) {
            long t0 = System.nanoTime(), a0 = cpu.getThreadAllocatedBytes(tid);
            for (int i = 0; i < n; i++) legMasks[i] = legacyBuildMask(optSetup, boundaryCoords.get(i)[0], boundaryCoords.get(i)[1]);
            long dt0 = System.nanoTime() - t0, da0 = cpu.getThreadAllocatedBytes(tid) - a0;

            rowSpansForField.set(optSetup, null); // include full row-span build on first region
            long t1 = System.nanoTime(), a1 = cpu.getThreadAllocatedBytes(tid);
            for (int i = 0; i < n; i++) optMasks[i] = optSetup.buildMask(boundaryCoords.get(i)[0], boundaryCoords.get(i)[1]);
            long dt1 = System.nanoTime() - t1, da1 = cpu.getThreadAllocatedBytes(tid) - a1;

            long t2 = System.nanoTime(), a2 = cpu.getThreadAllocatedBytes(tid);
            for (int i = 0; i < n; i++) cachedMasks[i] = optSetup.buildMask(boundaryCoords.get(i)[0], boundaryCoords.get(i)[1]);
            long dt2 = System.nanoTime() - t2, da2 = cpu.getThreadAllocatedBytes(tid) - a2;

            long runLegSum = 0, runOptSum = 0, runCachedSum = 0;
            for (int i = 0; i < n; i++) {
                assertEquals(legMasks[i], optMasks[i], "Boundary mask diverged at index " + i);
                assertEquals(legMasks[i], cachedMasks[i], "Cached boundary mask diverged at index " + i);
                runLegSum = runLegSum * 31 + checksumBitSet(legMasks[i]);
                runOptSum = runOptSum * 31 + checksumBitSet(optMasks[i]);
                runCachedSum = runCachedSum * 31 + checksumBitSet(cachedMasks[i]);
            }
            if (r >= 0) {
                legMaskWall += dt0; optMaskWall += dt1; cachedMaskWall += dt2;
                legMaskAlloc += da0; optMaskAlloc += da1; cachedMaskAlloc += da2;
                sumLeg = sumLeg * 31 + runLegSum;
                sumOpt = sumOpt * 31 + runOptSum;
                sumCached = sumCached * 31 + runCachedSum;
            }
        }
        assertEquals(sumLeg, sumOpt);
        assertEquals(sumLeg, sumCached);
        double maskSpeedup = (double) legMaskWall / Math.max(1L, optMaskWall);
        double cachedSpeedup = (double) legMaskWall / Math.max(1L, cachedMaskWall);
        double allocSaved = 100.0 * (1.0 - (double) optMaskAlloc / Math.max(1L, legMaskAlloc));
        double cachedAllocSaved = 100.0 * (1.0 - (double) cachedMaskAlloc / Math.max(1L, legMaskAlloc));
        System.out.printf(Locale.ROOT,
                "LOCAL_STEP_MASK_BENCH radius=256 boundary_regions=%d runs=%d legacy_ms=%.3f opt_ms=%.3f speedup=%.1fx cached_ms=%.3f cached_speedup=%.1fx legacy_mib=%.2f opt_mib=%.3f alloc_saved=%.1f%% cached_mib=%.3f cached_alloc_saved=%.1f%% checksum=%d%n",
                boundaryCoords.size(), runs, legMaskWall / 1e6, optMaskWall / 1e6, maskSpeedup,
                cachedMaskWall / 1e6, cachedSpeedup,
                legMaskAlloc / 1048576.0, optMaskAlloc / 1048576.0, allocSaved,
                cachedMaskAlloc / 1048576.0, cachedAllocSaved, sumOpt);
        assertTrue(maskSpeedup > 2.0, "Expected >2x amortized speedup for boundary mask building, got " + maskSpeedup + "x");
        assertTrue(cachedSpeedup > 5.0, "Expected >5x per-region mask speedup, got " + cachedSpeedup + "x");
    }

    @Test
    void shrinkRadiusReusesRowSpansWithoutDirtyActiveBitsAndHandlesBoundaries() throws Exception {
        var discovery = new LocalDiscovery();
        Field rowLeftField = LocalDiscovery.class.getDeclaredField("rowLeft");
        Field rowCountField = LocalDiscovery.class.getDeclaredField("rowCount");
        Field rowSpansForField = LocalDiscovery.class.getDeclaredField("rowSpansFor");
        rowLeftField.setAccessible(true);
        rowCountField.setAccessible(true);
        rowSpansForField.setAccessible(true);

        // 1. Large radius (256) populates a large reusable rowLeft/rowRight buffer.
        var large = new RequestShape(0, 0, 12.0, -8.0, 0.8, 0.6, 0.75, 256, 256);
        discovery.move(large, 8);
        runAllStepMasks(discovery, large, 8, false);
        int[] largeBuf = (int[]) rowLeftField.get(discovery);
        int largeCount = rowCountField.getInt(discovery);
        assertNotNull(largeBuf);
        assertTrue(largeCount > 500 && largeBuf.length >= largeCount);

        // 2. Shrink on the same instance (256 -> 64 -> 32 -> 16) and verify active matches contains() bit-for-bit.
        for (RequestShape small : List.of(
                new RequestShape(4, -2, 6.0, -1.0, 0.6, 0.8, 0.5, 64, 64),
                new RequestShape(-3, 5, -5.0, 7.0, -1.0, 0.0, 0.9, 32, 32),
                new RequestShape(0, 0, 0.0, 0.0, 1.0, 0.0, 0.0, 16, 16))) {
            discovery.move(small, 4);
            runAllStepMasks(discovery, small, 4, false);
            assertSame(largeBuf, rowLeftField.get(discovery), "Expected rowLeft buffer reuse on shrink");
            assertTrue(rowCountField.getInt(discovery) > 0 && rowCountField.getInt(discovery) < largeBuf.length);
            for (var region : regionsOf(discovery).values()) {
                int x = regionXOf(region) * 32, z = regionZOf(region) * 32;
                assertEquals(legacyBuildMask(discovery, x, z), activeOf(region),
                        "Shrunk active mask diverged at region (" + regionXOf(region) + "," + regionZOf(region) + ")");
            }
        }

        // 3. Randomized large -> small radius shrink sequence on one reused LocalDiscovery instance.
        PropertyTestSupport.forAll("LocalDiscovery_ShrinkReuse_MatchesContains", 60, 0x54914B1L, (rng, trial) -> {
            var d = new LocalDiscovery();
            var base = PropertyTestSupport.randomShape(rng, 256);
            int rBig = 128 + rng.nextInt(128);
            var big = new RequestShape(base.playerX(), base.playerZ(), base.centerX(), base.centerZ(),
                    base.directionX(), base.directionZ(), base.amount(), rBig, Math.max(base.limit(), rBig), base.precisionScale());
            int vBig = rng.nextInt(0, 12);
            d.move(big, vBig);
            runAllStepMasks(d, big, vBig, false);
            int[] buf = (int[]) rowLeftField.get(d);

            for (int step = 0; step < 3; step++) {
                var shrunk = PropertyTestSupport.randomShape(rng, 64);
                int vSmall = rng.nextInt(-1, 10);
                d.move(shrunk, vSmall);
                runAllStepMasks(d, shrunk, vSmall, false);
                if (buf != null && rowCountField.getInt(d) > 0 && rowCountField.getInt(d) <= buf.length) {
                    assertSame(buf, rowLeftField.get(d));
                }
                for (var region : regionsOf(d).values()) {
                    int x = regionXOf(region) * 32, z = regionZOf(region) * 32;
                    assertEquals(legacyBuildMask(d, x, z), activeOf(region));
                }
            }
        });

        // 4. Empty footprint clears regions and direct row mask handles Integer.MAX_VALUE / MIN_VALUE safely.
        discovery.move(new RequestShape(0, 0, 250.0, 0.0, 1.0, 0.0, 1.0, 64, 64), 4);
        assertTrue(regionsOf(discovery).isEmpty());
        assertFalse(discovery.busy());

        var maxEdge = new RequestShape(Integer.MAX_VALUE - 10, 0, Integer.MAX_VALUE - 10.0, 0.0, -1.0, 0.0, 1.0, 16, 16);
        discovery.move(maxEdge, 4);
        rowSpansForField.set(discovery, maxEdge);
        rowLeftField.set(discovery, null); // force rowMaskDirect path at Integer.MAX_VALUE
        int rxMax = Math.floorDiv(Integer.MAX_VALUE, 32);
        assertEquals(legacyBuildMask(discovery, rxMax * 32, 0), discovery.buildMask(rxMax * 32, 0));

        var minEdge = new RequestShape(Integer.MIN_VALUE + 10, 0, Integer.MIN_VALUE + 10.0, 0.0, 1.0, 0.0, 1.0, 16, 16);
        discovery.move(minEdge, 4);
        rowSpansForField.set(discovery, minEdge);
        rowLeftField.set(discovery, null); // force rowMaskDirect path at Integer.MIN_VALUE
        int rxMin = Math.floorDiv(Integer.MIN_VALUE, 32);
        assertEquals(legacyBuildMask(discovery, rxMin * 32, 0), discovery.buildMask(rxMin * 32, 0));
    }

    private static void runAllStepMasks(LocalDiscovery d, RequestShape shape, int view, boolean legacy) throws Exception {
        if (legacy) {
            legacyStepMasks(d, shape, view);
            return;
        }
        boolean any;
        do {
            d.step(0, 0, (rx, rz) -> false, (x, z) -> false);
            any = false;
            for (var r : regionsOf(d).values()) {
                if (updateOf(r)) { any = true; break; }
            }
        } while (any);
    }

    private static void assertRegionsMatch(LocalDiscovery legacy, LocalDiscovery opt) throws Exception {
        var legMap = regionsOf(legacy);
        var optMap = regionsOf(opt);
        assertEquals(legMap.keySet(), optMap.keySet());
        for (var entry : legMap.entrySet()) {
            var rLeg = entry.getValue();
            var rOpt = optMap.get(entry.getKey());
            assertEquals(updateOf(rLeg), updateOf(rOpt));
            assertEquals(activeOf(rLeg), activeOf(rOpt), "active BitSet diverged at region " + entry.getKey());
            assertEquals(todoOf(rLeg), todoOf(rOpt), "todo BitSet diverged at region " + entry.getKey());
            assertEquals(candidatesOf(rLeg), candidatesOf(rOpt), "candidates BitSet diverged at region " + entry.getKey());
        }
    }

    private static long checksumBitSet(BitSet bits) {
        long h = bits.cardinality();
        for (long w : bits.toLongArray()) h = h * 31 + w;
        return h;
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
