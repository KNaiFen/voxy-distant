package dev.voxydistant.pbt;

import dev.voxydistant.config.DistanceBands;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.data.FlatWaterSummary;
import dev.voxydistant.data.LodColumn;
import dev.voxydistant.data.LodDatabase;
import dev.voxydistant.movement.MovementPrediction;
import dev.voxydistant.network.ByteBudget;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.objects.QuaternionPoseTimeline;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.server.ObjectSendArbiter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import me.cortex.voxy.client.iris.IrisShaderPatch.WorldCurvature;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression proofs using the minimal inputs of real implicit-invariant violations found in
 * production voxy-distant code. VD-CE-8 remains a protocol-cap contract check.
 */
class ImplicitInvariantCounterexampleTest {
    @BeforeAll
    static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        //?}
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            boot.setBoolean(null, true);
            net.minecraft.core.registries.BuiltInRegistries.bootStrap();
        }
    }

    @Test
    void vdCe1ByteBudgetZeroTimestampInitializesOnlyOnce() {
        var budget = new ByteBudget();
        budget.update(0L, 1_000_000.0); // zero is a valid monotonic timestamp
        assertEquals(50_000, budget.available());
        budget.spend(40_000); // credit is now 10,000
        assertEquals(10_000, budget.available());

        // One millisecond at this rate adds exactly 1,000 bytes.
        budget.update(1_000_000L, 1_000_000.0);
        assertEquals(11_000, budget.available(), "VD-CE-1: zero is a valid timestamp, not an uninitialized sentinel");
    }

    @Test
    void vdCe2ByteBudgetInvalidRateIsClampedToZero() {
        var budget = new ByteBudget();
        budget.update(1_000_000_000L, -100_000.0);
        assertEquals(0, budget.available());
        assertDoesNotThrow(() -> budget.spend(0));
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            budget.update(2_000_000_000L, invalid);
            assertEquals(0, budget.available(), "VD-CE-2: invalid byte rate must not create invalid credit");
        }
    }

    @Test
    void vdCe3MovementPredictionInvertedThresholdKeepsProgressBounded() {
        var pred = new MovementPrediction();
        // Settings with maximum < start previously yielded a negative normalized progress.
        var inverted = new MovementPrediction.Settings(true, 10.0, 5.0, 4.0);
        Object world = new Object();
        for (int t = 0; t < 10; t++) {
            pred.sample(world, t * 2.0, 0.0, false, inverted); // speed = 40 > start(10)
        }
        assertTrue(Double.isFinite(pred.snapshot().amount()));
        assertTrue(pred.snapshot().amount() >= 0.0 && pred.snapshot().amount() <= 1.0,
                "VD-CE-3: movement progress must stay in [0,1] when maximum <= start");
    }

    @Test
    void vdCe4MovementPredictionNanCoordinateResetsWithoutPoisoningLastPosition() {
        var pred = new MovementPrediction();
        var settings = new MovementPrediction.Settings(true, 1.0, 10.0, 4.0);
        Object world = new Object();
        pred.sample(world, 100.0, 0.0, false, settings);
        pred.sample(world, Double.NaN, 0.0, false, settings);
        assertTrue(pred.snapshot().reset(), "VD-CE-4: a non-finite coordinate must reset prediction");
        assertEquals(0.0, pred.snapshot().speed());
        pred.sample(world, 101.0, 0.0, false, settings);
        assertTrue(Double.isFinite(pred.snapshot().speed()), "VD-CE-4: invalid coordinates must not poison last position");
    }

    @Test
    void vdCe5DistanceBandsUsesLongSubtractionAtExtremeCoordinates() {
        var bands = DistanceBands.parse(List.of("32:0", "64:1"));
        // The true gap is 4,294,967,295 chunks; 32-bit subtraction previously wrapped it into range.
        int level = bands.select(Integer.MIN_VALUE, 0, Integer.MAX_VALUE, 0);
        assertEquals(1, level,
                "VD-CE-5: extreme coordinates must not wrap into a near distance band");
    }

    @Test
    void vdCe6ObjectFrustumInvalidCurvatureFallsBackToStandardFrustum() throws Exception {
        Matrix4f mvp = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.1f, 2000f)
                .lookAt(0, 0, 0, 0, 0, -1, 0, 1, 0);
        var frustum = new FrustumIntersection(mvp);

        Class<?> cls = Class.forName("dev.voxydistant.client.objects.ObjectFrustum");
        Constructor<?> ctor = cls.getDeclaredConstructor(FrustumIntersection.class, WorldCurvature.class);
        ctor.setAccessible(true);
        Method box = cls.getDeclaredMethod("box", float.class, float.class, float.class, float.class, float.class, float.class);
        box.setAccessible(true);
        Method sphere = cls.getDeclaredMethod("sphere", float.class, float.class, float.class, float.class);
        sphere.setAccessible(true);

        Object zeroCurv = ctor.newInstance(frustum, new WorldCurvature(1, true, 0f, 0f));
        Object negCurv = ctor.newInstance(frustum, new WorldCurvature(1, true, -10f, 0f));
        Object nanCurv = ctor.newInstance(frustum, new WorldCurvature(1, true, Float.NaN, 0f));
        float minX = -1f, minY = -5f, minZ = -100f, maxX = 1f, maxY = 5f, maxZ = -10f;
        boolean expected = frustum.testAab(minX, minY, minZ, maxX, maxY, maxZ);
        assertEquals(expected, box.invoke(zeroCurv, minX, minY, minZ, maxX, maxY, maxZ));
        assertEquals(expected, box.invoke(negCurv, minX, minY, minZ, maxX, maxY, maxZ));
        assertEquals(expected, box.invoke(nanCurv, minX, minY, minZ, maxX, maxY, maxZ));
        boolean expectedSphere = frustum.testSphere(0, 0, -50, 5);
        assertEquals(expectedSphere, sphere.invoke(zeroCurv, 0f, 0f, -50f, 5f));
        assertEquals(expectedSphere, sphere.invoke(negCurv, 0f, 0f, -50f, 5f));
        assertEquals(expectedSphere, sphere.invoke(nanCurv, 0f, 0f, -50f, 5f));
    }

    @Test
    void vdCe7QuaternionPoseTimelineInvalidQuaternionAndDisplayTickAreSafe() {
        var timeline = new QuaternionPoseTimeline();
        var key = new SubLevelData.Key(new UUID(0, 7), "voxy:test");
        // Exercise malformed in-memory data directly, beyond the packet decode boundary.
        timeline.add(new SubLevelData.Pose(key, 1, 0, 64, 0, 0, 0, 0, 0, 0, 64, 0, 10, 1, false));
        timeline.add(new SubLevelData.Pose(key, 2, 1, 64, 0, 0, 0, 0, 1, 1, 64, 0, 10, 1, false));
        var badQ = timeline.sample(1.5);
        double badNorm = Math.sqrt((double) badQ.qx()*badQ.qx() + (double) badQ.qy()*badQ.qy()
                + (double) badQ.qz()*badQ.qz() + (double) badQ.qw()*badQ.qw());
        assertEquals(1.0, badNorm, 1e-6, "VD-CE-7a: invalid quaternions must interpolate to the unit fallback");
        assertTrue(Double.isFinite(badQ.x()));

        // A non-finite display tick must not corrupt an otherwise valid history.
        timeline.reset();
        timeline.add(new SubLevelData.Pose(key, 1, 0, 64, 0, 0, 0, 0, 1, 0, 64, 0, 10, 1, false));
        timeline.add(new SubLevelData.Pose(key, 2, 1, 64, 0, 0, 0, 0, 1, 1, 64, 0, 10, 1, false));
        var badTick = timeline.sample(Double.NaN);
        assertEquals(timeline.latest(), badTick, "VD-CE-7b: a non-finite display tick returns the latest valid sample");
    }

    @Test
    void vdCe8ObjectSendArbiterBulkRequestAbove64KiBStarvesForever() {
        var arbiter = new ObjectSendArbiter();
        UUID peer = new UUID(0, 8);
        var total = new ByteBudget();
        var personal = new ByteBudget();
        var share = new ByteBudget();
        long now = 1_000_000_000L;
        for (int tick = 0; tick < 50; tick++) {
            now += 100_000_000L;
            total.update(now, 10_000_000.0);
            personal.update(now, 10_000_000.0);
            share.update(now, 10_000_000.0);
            arbiter.begin(peer);
            // 65537 > 65536 hardcoded deficit cap in ObjectSendArbiter.advance:73
            boolean sent = arbiter.trySend(peer, ObjectSendArbiter.Lane.TRACK, 65537, 10_000_000.0, total, personal, share, now, 10_000_000.0);
            assertFalse(sent, "VD-CE-8: bulk packet > 65536 bytes can never reach deficit >= bytes");
            assertNull(arbiter.bulkLane(peer), "VD-CE-8: oversized bulk packet never becomes owner");
            arbiter.end(peer);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void vdCe9PendingRequestsPutIfAbsentKeepsHeapSynchronized() throws Exception {
        Class<?> cls = Class.forName("dev.voxydistant.server.PendingRequests");
        Constructor<?> ctor = cls.getDeclaredConstructor();
        ctor.setAccessible(true);
        var pq = (LinkedHashMap<Long, Protocol.Want>) ctor.newInstance();
        Method poll = cls.getDeclaredMethod("poll", dev.voxydistant.movement.RequestShape.class, int.class, int.class, boolean.class);
        poll.setAccessible(true);

        var w1 = new Protocol.Want(1, 1, 1, 0, 1);
        var w2 = new Protocol.Want(2, 2, 2, 0, 2);
        long k1 = (w1.x() & 0xffffffffL) | ((long) w1.z() << 32);
        long k2 = (w2.x() & 0xffffffffL) | ((long) w2.z() << 32);
        pq.put(k1, w1);
        // Trigger heap build & drain w1 so order != null and order.isEmpty()
        assertEquals(w1, poll.invoke(pq, null, 0, 0, false));
        pq.putIfAbsent(k2, w2);
        assertEquals(1, pq.size());
        assertEquals(w2, poll.invoke(pq, null, 0, 0, false),
                "VD-CE-9: inherited map mutators must not desynchronize the heap");

        var w3 = new Protocol.Want(3, 3, 3, 0, 3);
        long k3 = (w3.x() & 0xffffffffL) | ((long) w3.z() << 32);
        pq.putAll(Map.of(k3, w3));
        assertEquals(w3, poll.invoke(pq, null, 0, 0, false));

        var w4 = new Protocol.Want(4, 4, 4, 0, 4);
        var w5 = new Protocol.Want(4, 4, 4, 0, 5);
        long k4 = (w4.x() & 0xffffffffL) | ((long) w4.z() << 32);
        pq.put(k4, w4);
        pq.replace(k4, w5);
        assertEquals(w5, poll.invoke(pq, null, 0, 0, false));

        var w6 = new Protocol.Want(6, 6, 6, 0, 6);
        long k6 = (w6.x() & 0xffffffffL) | ((long) w6.z() << 32);
        assertEquals(w6, pq.computeIfAbsent(k6, ignored -> w6));
        assertEquals(w6, poll.invoke(pq, null, 0, 0, false));
    }

    @Test
    void vdCe11LodColumnVoxelMasksEveryFieldWithoutAdjacentOrWaterCodePollution() {
        // Negative / out-of-range biome, light, or opacity previously leaked into upper bitfields including FlatWaterSummary.
        long v1 = LodColumn.voxel(1, -1, 0, 0);
        assertEquals(1, LodColumn.state(v1));
        assertEquals(65535, LodColumn.biome(v1));
        assertEquals(0, LodColumn.light(v1));
        assertEquals(0L, (v1 >>> 48) & 15);
        assertEquals(0, FlatWaterSummary.code(v1));

        long v2 = LodColumn.voxel(7, 65537, 257, 31);
        assertEquals(7, LodColumn.state(v2));
        assertEquals(1, LodColumn.biome(v2));
        assertEquals(1, LodColumn.light(v2));
        assertEquals(15L, (v2 >>> 48) & 15);
        assertEquals(0, FlatWaterSummary.code(v2));

        long v3 = LodColumn.voxel(-1, -1, -1, -1);
        assertEquals(0xffffff, LodColumn.state(v3));
        assertEquals(65535, LodColumn.biome(v3));
        assertEquals(255, LodColumn.light(v3));
        assertEquals(15L, (v3 >>> 48) & 15);
        assertEquals(0, FlatWaterSummary.code(v3));
    }

    @Test
    void vdCe12LodDatabaseTruncatedLegacyColumnDoesNotCrashRecovery(@TempDir Path dir) {
        byte[] emptyKey = LodDatabase.key("minecraft:overworld", 0L, 1);
        byte[] shortKey = LodDatabase.key("minecraft:overworld", 1L, 1);
        byte[] badZstdKey = LodDatabase.key("minecraft:overworld", 2L, 1);
        try (var db = new LodDatabase(dir, 0)) {
            db.put(emptyKey, new byte[0]);
            db.put(shortKey, new byte[]{1, 2, 3, 4});
            db.put(badZstdKey, new byte[]{1, 0, 0, 0, 25, 1, 2, 3});
        }
        try (var reopened = new LodDatabase(dir, 0)) {
            boolean[] present = new boolean[1024];
            present[0] = present[1] = present[2] = true;
            boolean[] covered = assertDoesNotThrow(() -> reopened.regionCurrentColumns("minecraft:overworld", 0, 0, present));
            assertFalse(covered[0], "VD-CE-12: 0-byte legacy value must be isolated as uncovered");
            assertFalse(covered[1], "VD-CE-12: short legacy value must be isolated as uncovered");
            assertFalse(covered[2], "VD-CE-12: corrupt compressed legacy value must be isolated as uncovered");

            long columnsBeforeHeal = reopened.cacheStats().columns();
            byte[] raw = ByteBuffer.allocate(25).putInt(1).putInt(0).putInt(0).putInt(-4).putLong(10L).put((byte) 31).array();
            byte[] validPacked = LodDatabase.pack(ColumnCodec.compress(raw, 1));
            assertTrue(reopened.storeColumn(emptyKey, validPacked, 10L, 31));
            assertEquals(columnsBeforeHeal, reopened.cacheStats().columns(),
                    "VD-CE-12: healing corrupt legacy column must not inflate cached column count");
            assertTrue(reopened.regionCurrentColumns("minecraft:overworld", 0, 0, present)[0]);
        }
    }

    @Test
    void vdCe13SubLevelLightingClampsExtremeModdedLightAndOpacity() throws Exception {
        Class<?> cls = Class.forName("dev.voxydistant.client.objects.SubLevelLighting");
        Constructor<?> ctor = cls.getDeclaredConstructor(boolean.class);
        ctor.setAccessible(true);
        Method addBlock = cls.getDeclaredMethod("addBlock", BlockPos.class);
        addBlock.setAccessible(true);
        Method seed = cls.getDeclaredMethod("seed", BlockPos.class, int.class);
        seed.setAccessible(true);
        Method step = cls.getDeclaredMethod("step", BlockGetter.class, long.class);
        step.setAccessible(true);
        Method emission = cls.getDeclaredMethod("emission", BlockPos.class);
        emission.setAccessible(true);
        Method brightness = cls.getDeclaredMethod("brightness", LightLayer.class, BlockPos.class);
        brightness.setAccessible(true);
        Method sample = cls.getDeclaredMethod("sample", BlockPos.class, Direction.class, int.class);
        sample.setAccessible(true);

        BlockGetter emptyView = new BlockGetter() {
            @Override public BlockState getBlockState(BlockPos pos) { return Blocks.AIR.defaultBlockState(); }
            @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
            @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
            @Override public int getHeight() { return 4096; }
            @Override public int getMinBuildHeight() { return -2048; }
        };

        Object light = ctor.newInstance(true);
        BlockPos pOver = new BlockPos(1, 64, 1);
        BlockPos pNeg = new BlockPos(5, 64, 5);
        addBlock.invoke(light, pOver);
        addBlock.invoke(light, pNeg);
        seed.invoke(light, pOver, 200);
        seed.invoke(light, pNeg, -5);
        assertEquals(15, (int) emission.invoke(light, pOver), "VD-CE-13: emission > 15 must clamp to 15");
        assertEquals(0, (int) emission.invoke(light, pNeg), "VD-CE-13: negative emission must clamp to 0");
        assertTrue((boolean) step.invoke(light, emptyView, Long.MAX_VALUE));
        assertEquals(15, (int) brightness.invoke(light, LightLayer.BLOCK, pOver));

        int packedHigh = (int) sample.invoke(light, new BlockPos(10, 64, 10), Direction.UP, 200);
        assertEquals(15, packedHigh & 15, "VD-CE-13: sample block light must never overflow sky nibble");
        assertTrue(((packedHigh >>> 4) & 15) <= 15);
        int packedNeg = (int) sample.invoke(light, pNeg, Direction.UP, -5);
        assertEquals(6, packedNeg & 15, "VD-CE-13: negative emission clamps to 0 so diffused neighbor block light wins");
        assertEquals(0, ((int) sample.invoke(light, new BlockPos(50, 64, 50), Direction.UP, -5)) & 15);
        assertTrue(packedNeg >= 0 && packedNeg <= 255);
    }
}
