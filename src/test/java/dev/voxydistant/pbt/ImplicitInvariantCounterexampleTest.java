package dev.voxydistant.pbt;

import com.electronwill.nightconfig.core.CommentedConfig;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.compat.sable.SableSources;
import dev.voxydistant.compat.sable.SableStore;
import dev.voxydistant.config.DistanceBands;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.data.FlatWaterSummary;
import dev.voxydistant.data.LodColumn;
import dev.voxydistant.data.LodDatabase;
import dev.voxydistant.movement.MovementPrediction;
import dev.voxydistant.movement.RequestShape;
import dev.voxydistant.network.ByteBudget;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.objects.QuaternionPoseTimeline;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.TrainPackets;
import dev.voxydistant.objects.create.CarriageData;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.server.ObjectSendArbiter;
import dev.voxydistant.server.RemoteServer;
import dev.voxydistant.server.objects.ObjectServer;
import dev.voxydistant.server.objects.SableShapes;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import me.cortex.voxy.client.iris.IrisShaderPatch.WorldCurvature;
import me.cortex.voxy.common.world.remote.CoverageStore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FluidState;
//? if >=1.21.1 {
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.LoadingModList;
//?} else {
/*import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
*///?}
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression proofs using the minimal inputs of real implicit-invariant violations found in
 * production voxy-distant code. VD-CE-8 remains a protocol-cap contract check.
 */
class ImplicitInvariantCounterexampleTest {
    private static Unsafe unsafe;
    private static Object previousModList;
    private static Path previousConfigDir;
    @TempDir static Path configDirectory;

    @BeforeAll
    static void bootstrap() throws Exception {
        var configPath = declaredField(FMLPaths.class, "absolutePath");
        previousConfigDir = (Path) configPath.get(FMLPaths.CONFIGDIR);
        configPath.set(FMLPaths.CONFIGDIR, configDirectory);
        previousModList = declaredField(ModList.class, "INSTANCE").get(null);
        var loadedMods = ModList.class.getDeclaredMethod("setLoadedMods", List.class);
        loadedMods.setAccessible(true);
        loadedMods.invoke(ModList.of(List.of(), List.of()), List.of());
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            //? if >=1.21.1 {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
            //?}
            boot.setBoolean(null, true);
            net.minecraft.core.registries.BuiltInRegistries.bootStrap();
        }
        unsafe = (Unsafe) declaredField(Unsafe.class, "theUnsafe").get(null);
        var config = CommentedConfig.inMemory();
        //? if >=1.21.1 {
        DistantConfig.SPEC.correct(config);
        var loaded = Class.forName("net.neoforged.fml.config.LoadedConfig")
                .getDeclaredConstructor(CommentedConfig.class, Path.class, ModConfig.class);
        loaded.setAccessible(true);
        DistantConfig.SPEC.acceptConfig((IConfigSpec.ILoadedConfig) loaded.newInstance(config, null, null));
        //?} else {
        /*DistantConfig.SPEC.setConfig(config);
        *///?}
    }

    @AfterAll
    static void restore() throws Exception {
        //? if >=1.21.1 {
        DistantConfig.SPEC.acceptConfig(null);
        //?} else {
        /*DistantConfig.SPEC.setConfig(null);
        *///?}
        if (previousModList != null) declaredField(ModList.class, "INSTANCE").set(null, previousModList);
        if (previousConfigDir != null) declaredField(FMLPaths.class, "absolutePath").set(FMLPaths.CONFIGDIR, previousConfigDir);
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

    @Test
    void vdCe14RegionDiscoveryHandlesEmptyFootprintsAndRecoversAcrossRandomPredictions(@TempDir Path cacheDir) throws Exception {
        Class<?> rdClass = Class.forName("dev.voxydistant.client.RegionDiscovery");
        Class<?> regionClass = Class.forName("dev.voxydistant.client.RegionDiscovery$Region");
        Constructor<?> ctor = rdClass.getDeclaredConstructor(DistanceBands.class);
        ctor.setAccessible(true);
        Method move = rdClass.getDeclaredMethod("move", RequestShape.class);
        move.setAccessible(true);
        Method poll = rdClass.getDeclaredMethod("poll");
        poll.setAccessible(true);
        Method busy = rdClass.getDeclaredMethod("busy");
        busy.setAccessible(true);
        Method nextQuery = rdClass.getDeclaredMethod("nextQuery");
        nextQuery.setAccessible(true);
        Method dirty = rdClass.getDeclaredMethod("dirty", long.class);
        dirty.setAccessible(true);
        Method updated = rdClass.getDeclaredMethod("updated", long.class, CoverageStore.Stamp.class);
        updated.setAccessible(true);
        Method buildMasks = rdClass.getDeclaredMethod("buildMasks", regionClass, RequestShape.class);
        buildMasks.setAccessible(true);
        Method applyMasks = rdClass.getDeclaredMethod("applyMasks", regionClass, RequestShape.class, long[][].class);
        applyMasks.setAccessible(true);
        Method local = rdClass.getDeclaredMethod("local", regionClass, CoverageStore.Directory.class);
        local.setAccessible(true);
        Field regionsField = rdClass.getDeclaredField("regions");
        regionsField.setAccessible(true);

        Object discovery = ctor.newInstance(DistanceBands.parse(List.of("16:0", "64:4")));
        RequestShape normal = new RequestShape(0, 0, 0.0, 0.0, 0.0, 1.0, 0.0, 64, 64);
        move.invoke(discovery, normal);
        Map<?, ?> regions = (Map<?, ?>) regionsField.get(discovery);
        assertFalse(regions.isEmpty(), "VD-CE-14 baseline normal footprint populates regions");

        double diag = 1.0 / Math.sqrt(2.0);
        List<RequestShape> emptyCases = List.of(
                new RequestShape(0, 0, 0.0, 250.0, 0.0, 1.0, 1.0, 64, 64),
                new RequestShape(0, 0, 250.0, 0.0, 1.0, 0.0, 1.0, 64, 64),
                new RequestShape(0, 0, 250.0, 250.0, diag, diag, 1.0, 64, 64),
                new RequestShape(0, 0, 0.0, 0.0, 0.0, 1.0, 0.0, 0, 0)
        );
        CoverageStore.Stamp emptyStamp = new CoverageStore.Stamp(1L, 0);
        for (RequestShape shape : emptyCases) {
            assertDoesNotThrow(() -> invokeUnchecked(move, discovery, shape),
                    "VD-CE-14: degenerate footprint must not throw NegativeArraySizeException");
            assertTrue(regions.isEmpty(), "VD-CE-14: degenerate footprint clears active regions");
            assertNull(poll.invoke(discovery));
            assertEquals(false, busy.invoke(discovery));
            assertNull(nextQuery.invoke(discovery));
            dirty.invoke(discovery, 0L);
            updated.invoke(discovery, 0L, emptyStamp);
        }

        Random rng = new Random(0xCE14L);
        for (int trial = 0; trial < 200; trial++) {
            int px = rng.nextInt(-1000, 1001);
            int pz = rng.nextInt(-1000, 1001);
            int radius = switch (rng.nextInt(6)) {
                case 0 -> 0;
                case 1 -> 1;
                case 2 -> 8;
                case 3 -> 32;
                case 4 -> 64;
                default -> 128;
            };
            int limit = rng.nextBoolean() ? radius : rng.nextInt(0, Math.max(1, radius * 2));
            double angle = rng.nextDouble() * Math.PI * 2.0;
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            double amount = rng.nextDouble();
            double shiftScale = Math.max(2, radius * 4);
            double cx = px + (rng.nextDouble() * 2.0 - 1.0) * shiftScale;
            double cz = pz + (rng.nextDouble() * 2.0 - 1.0) * shiftScale;
            RequestShape shape = new RequestShape(px, pz, cx, cz, dx, dz, amount, radius, limit);
            assertDoesNotThrow(() -> invokeUnchecked(move, discovery, shape), "trial=" + trial);
            poll.invoke(discovery);
            busy.invoke(discovery);
            nextQuery.invoke(discovery);
            if (shape.radius() <= 0 || shape.limit() < 0 || shape.minX() > shape.maxX() || shape.minZ() > shape.maxZ()) {
                assertTrue(regions.isEmpty(), "VD-CE-14 trial " + trial + " expected empty regions");
            }
        }

        move.invoke(discovery, normal);
        assertFalse(regions.isEmpty(), "VD-CE-14: RegionDiscovery must recover cleanly when valid footprint resumes");
        assertEquals(true, busy.invoke(discovery));
        CoverageStore coverage = new CoverageStore(cacheDir.resolve("cov.bin"));
        try {
            coverage.remote(0, 1, 256);
            coverage.beginWrite(0, 0, 0, 1);
            coverage.received(0, 0, 0, 10L, 0, false);
            coverage.saveAfterWorldClosed();
            coverage = new CoverageStore(cacheDir.resolve("cov.bin"));
            coverage.remote(0, 1, 256);
            CoverageStore.Directory dir = coverage.directory(0, 0, false);
            assertNotNull(dir, "VD-CE-14 persisted coverage directory expected");
            for (Object region : regions.values()) {
                long[][] masks = (long[][]) buildMasks.invoke(discovery, region, normal);
                applyMasks.invoke(discovery, region, normal, masks);
                local.invoke(discovery, region, dir);
            }
            assertNotNull(nextQuery.invoke(discovery), "VD-CE-14: recovered RegionDiscovery should produce queries");
            assertNotNull(poll.invoke(discovery), "VD-CE-14: recovered RegionDiscovery should poll columns");
        } finally {
            coverage.closeUnconfirmed();
        }
    }

    @Test
    void vdCe15And16RetryEncodingEmitsRetriesWithoutLatestIdsAndPreservesCrossEpochCredit() throws Exception {
        Class<?> sessionClass = Class.forName("dev.voxydistant.server.RemoteServer$Session");
        Method retryEncoding = RemoteServer.class.getDeclaredMethod(
                "retryEncoding", sessionClass, int.class, List.class, long.class, long.class);
        retryEncoding.setAccessible(true);
        Field sinkField = RemoteServer.class.getDeclaredField("packetSink");
        sinkField.setAccessible(true);
        Field playersField = RemoteServer.class.getDeclaredField("players");
        playersField.setAccessible(true);
        Field batchMemoryField = RemoteServer.class.getDeclaredField("batchMemory");
        batchMemoryField.setAccessible(true);

        Field epochField = sessionClass.getDeclaredField("epoch");
        epochField.setAccessible(true);
        Field creditField = sessionClass.getDeclaredField("batchCredit");
        creditField.setAccessible(true);
        Field encBytesField = sessionClass.getDeclaredField("encodingBytes");
        encBytesField.setAccessible(true);
        Field cancelledField = sessionClass.getDeclaredField("encodingCancelled");
        cancelledField.setAccessible(true);
        Field latestIdsField = sessionClass.getDeclaredField("latestRequestIds");
        latestIdsField.setAccessible(true);

        Object oldSink = sinkField.get(null);
        List<Protocol.Reply> sentReplies = new ArrayList<>();
        Object sinkProxy = Proxy.newProxyInstance(
                sinkField.getType().getClassLoader(),
                new Class<?>[]{sinkField.getType()},
                (proxy, method, args) -> {
                    if (args != null) {
                        for (Object arg : args) {
                            if (arg instanceof Protocol.Reply reply) sentReplies.add(reply);
                        }
                    }
                    return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
                });
        sinkField.set(null, sinkProxy);
        try {
            // VD-CE-15 minimal reproduction: detached columns are no longer in latestRequestIds,
            // so retryEncoding must still emit encode_retry for non-cancelled members and release credit.
            RemoteServer serverObj = (RemoteServer) unsafe.allocateInstance(RemoteServer.class);
            @SuppressWarnings("unchecked")
            Map<UUID, Object> players = new LinkedHashMap<>();
            playersField.set(serverObj, players);

            UUID pid15 = UUID.randomUUID();
            MinecraftServer stubServer = fakeMinecraftServer();
            ServerLevel stubLevel = fakeServerLevel(stubServer, Level.OVERWORLD);
            ServerPlayer player15 = fakePlayer(pid15, stubLevel);
            Object session15 = newSession(serverObj, sessionClass, player15, 3);
            epochField.setInt(session15, 3);
            players.put(pid15, session15);

            Protocol.Member keep = new Protocol.Member(4, -7, 19L, 1, 501L, 768);
            Protocol.Member cancelled = new Protocol.Member(5, -7, 20L, 1, 502L, 768);
            long held15 = 4096L;
            long credit15 = 2L;
            batchMemoryField.setLong(serverObj, held15);
            encBytesField.setLong(session15, held15);
            creditField.setLong(session15, credit15);
            @SuppressWarnings("unchecked")
            Set<Protocol.Member> cancelledSet15 = (Set<Protocol.Member>) cancelledField.get(session15);
            if (cancelledSet15 == null) {
                cancelledSet15 = new HashSet<>();
                cancelledField.set(session15, cancelledSet15);
            }
            cancelledSet15.add(cancelled);
            ((Map<?, ?>) latestIdsField.get(session15)).clear();

            retryEncoding.invoke(serverObj, session15, 3, List.of(keep, cancelled), held15, credit15);
            assertEquals(0L, creditField.getLong(session15), "VD-CE-15: same-epoch retry decrements batchCredit");
            assertEquals(0L, encBytesField.getLong(session15), "VD-CE-15: encodingBytes released");
            assertEquals(0L, batchMemoryField.getLong(serverObj), "VD-CE-15: batchMemory released");
            assertEquals(List.of(new Protocol.Reply(3, 4, -7, 19L, 1, 501L, 1)), sentReplies,
                    "VD-CE-15: retryEncoding must emit retry even after detach removed latestRequestIds");

            // VD-CE-16 minimal reproduction: stale retry from epoch 3 after player reset to epoch 4 (credit=0).
            sentReplies.clear();
            long staleHeld = 8192L;
            epochField.setInt(session15, 4);
            creditField.setLong(session15, 0L);
            encBytesField.setLong(session15, staleHeld);
            batchMemoryField.setLong(serverObj, staleHeld);

            retryEncoding.invoke(serverObj, session15, 3, List.of(keep), staleHeld, 5L);
            assertEquals(0L, creditField.getLong(session15),
                    "VD-CE-16: cross-epoch retry must NEVER drive new epoch batchCredit negative");
            assertEquals(0L, encBytesField.getLong(session15), "VD-CE-16: stale encodingBytes still reclaimed");
            assertEquals(0L, batchMemoryField.getLong(serverObj), "VD-CE-16: stale batchMemory still reclaimed");
            assertTrue(sentReplies.isEmpty(), "VD-CE-16: stale epoch must emit zero retry packets");

            // Randomized check across 100 trials mixing same-epoch and cross-epoch retries + random cancellations.
            Random rng = new Random(0xCE1516L);
            for (int trial = 0; trial < 100; trial++) {
                sentReplies.clear();
                int count = rng.nextInt(1, 10);
                int currentEpoch = rng.nextInt(1, 20);
                boolean crossEpoch = rng.nextBoolean();
                int workerEpoch = crossEpoch ? currentEpoch - 1 : currentEpoch;
                epochField.setInt(session15, currentEpoch);
                long initCredit = crossEpoch ? rng.nextLong(0, 4) : count + rng.nextLong(0, 4);
                long held = rng.nextLong(256, 32768);
                long batchCredit = rng.nextLong(1, count + 2);
                creditField.setLong(session15, initCredit);
                encBytesField.setLong(session15, held);
                batchMemoryField.setLong(serverObj, held);
                cancelledSet15.clear();
                cancelledField.set(session15, cancelledSet15);
                ((Map<?, ?>) latestIdsField.get(session15)).clear();

                List<Protocol.Member> members = new ArrayList<>(count);
                List<Protocol.Reply> expected = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    Protocol.Member m = new Protocol.Member(trial * 16 + i, -i, trial + 1L, i % 5, 10_000L + trial * 32L + i, 256);
                    members.add(m);
                    if (rng.nextInt(3) == 0) cancelledSet15.add(m);
                    else if (!crossEpoch) expected.add(new Protocol.Reply(workerEpoch, m.x(), m.z(), m.version(), m.level(), m.requestId(), 1));
                }

                retryEncoding.invoke(serverObj, session15, workerEpoch, List.copyOf(members), held, batchCredit);
                assertEquals(0L, encBytesField.getLong(session15), "trial=" + trial);
                assertEquals(0L, batchMemoryField.getLong(serverObj), "trial=" + trial);
                if (crossEpoch) {
                    assertEquals(initCredit, creditField.getLong(session15), "VD-CE-16 trial=" + trial);
                    assertTrue(sentReplies.isEmpty(), "VD-CE-16 trial=" + trial);
                } else {
                    assertEquals(initCredit - batchCredit, creditField.getLong(session15), "VD-CE-15 trial=" + trial);
                    assertEquals(expected, sentReplies, "VD-CE-15 trial=" + trial);
                }
            }
        } finally {
            sinkField.set(null, oldSink);
        }
    }

    @Test
    void vdCe17SableSourcesSleepAwaitsPendingScanBeforeRegressingStoredVersion(@TempDir Path root) throws Exception {
        SableStore store = new SableStore(root);
        UUID subId = UUID.randomUUID();
        SubLevelData.Key key = new SubLevelData.Key(subId, "minecraft:overworld");
        SubLevelData.Pose v42Pose = new SubLevelData.Pose(key, 1L, 0, 64, 0, 0, 0, 0, 1, 0, 64, 0, 4f, 42, true);
        SubLevelData.Shape shape42 = new SubLevelData.Shape(
                subId, 42, 0, 64, 0, List.of(new SubLevelData.Block(0, 0, 0, Blocks.STONE.defaultBlockState())));
        SableStore.Body body42 = new SableStore.Body(SubLevelShapeCodec.encode(shape42), 1);
        SableStore.Generation seedGuard = new SableStore.Generation();
        long seedGen = seedGuard.advance();
        assertTrue(store.write(v42Pose, body42, seedGuard, seedGen));

        SableShapes shapes = new SableShapes(store);
        Field workerField = SableShapes.class.getDeclaredField("worker");
        workerField.setAccessible(true);
        ExecutorService worker = (ExecutorService) workerField.get(shapes);
        CountDownLatch scanGateEntered = new CountDownLatch(1);
        CountDownLatch releaseScan = new CountDownLatch(1);
        worker.submit(() -> {
            scanGateEntered.countDown();
            releaseScan.await(10, TimeUnit.SECONDS);
            return null;
        });
        assertTrue(scanGateEntered.await(5, TimeUnit.SECONDS));

        MinecraftServer server = fakeMinecraftServer();
        ServerLevel level = fakeServerLevel(server, Level.OVERWORLD);
        @SuppressWarnings("unchecked")
        Map<Object, Object> serverLevels = new LinkedHashMap<>();
        declaredField(MinecraftServer.class, "levels").set(server, serverLevels);
        LevelChunk chunk = fakeStoneChunk(level);
        Object dummyPlot = new Object();
        Object dummyPose = new Object();
        Object dummyWorldBox = new Object();
        Object subLevel = new Object();
        SableBridge.Server bridge = fakeSableServerBridge(subId, dummyPlot, subLevel, dummyPose, dummyWorldBox, chunk);

        AtomicLong clock = new AtomicLong(1_000_000L);
        Field sourcesInstance = SableSources.class.getDeclaredField("instance");
        sourcesInstance.setAccessible(true);
        Object oldSources = sourcesInstance.get(null);

        try {
            Constructor<SableSources> ctor = SableSources.class.getDeclaredConstructor(
                    MinecraftServer.class, SableBridge.Server.class, SableShapes.class, LongSupplier.class);
            ctor.setAccessible(true);
            SableSources sources = ctor.newInstance(server, bridge, shapes, (LongSupplier) () -> clock.getAndAdd(5_000_000_000L));
            sourcesInstance.set(null, sources);

            // 1) While worker still blocks scan and budget expires immediately, unload must NOT write v1 over v42.
            Method onRemoved = SableSources.class.getDeclaredMethod("onRemoved", ServerLevel.class, Object.class, boolean.class);
            onRemoved.setAccessible(true);
            onRemoved.invoke(sources, level, subLevel, true);
            List<SableStore.Header> headersBefore = store.scan();
            assertEquals(1, headersBefore.size());
            assertEquals(42, headersBefore.get(0).pose().shapeVersion(),
                    "VD-CE-17: timed-out unload before scan must never overwrite stored v42 with v1");

            // 2) Release worker so stop() waits within deadline and merges v42 before advancing to v43.
            releaseScan.countDown();
            serverLevels.put(Level.OVERWORLD, level);
            SableSources.stop(server, false);
            assertNull(sourcesInstance.get(null));

            List<SableStore.Header> headersAfter = store.scan();
            assertEquals(1, headersAfter.size());
            assertEquals(43, headersAfter.get(0).pose().shapeVersion(),
                    "VD-CE-17: stop awaits scan and advances stored v42 -> v43 instead of resetting to 1");
        } finally {
            releaseScan.countDown();
            sourcesInstance.set(null, oldSources);
            worker.shutdownNow();
            worker.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void vdCe18ObjectServerAcceptShapeCreditIgnoresPrematureCreditAndClearsSends() throws Exception {
        MinecraftServer server = fakeMinecraftServer();
        Field osInstanceField = ObjectServer.class.getDeclaredField("instance");
        osInstanceField.setAccessible(true);
        Object oldOs = osInstanceField.get(null);
        Field rsInstanceField = RemoteServer.class.getDeclaredField("instance");
        rsInstanceField.setAccessible(true);
        Object oldRs = rsInstanceField.get(null);

        try {
            Constructor<ObjectServer> osCtor = ObjectServer.class.getDeclaredConstructor(MinecraftServer.class);
            osCtor.setAccessible(true);
            ObjectServer os = osCtor.newInstance(server);
            osInstanceField.set(null, os);
            rsInstanceField.set(null, null);

            UUID pid = UUID.randomUUID();
            ServerLevel stubLevel = fakeServerLevel(server, Level.OVERWORLD);
            ServerPlayer player = fakePlayer(pid, stubLevel);

            Class<?> obsClass = Class.forName("dev.voxydistant.server.objects.ObjectServer$Observer");
            Constructor<?> obsCtor = obsClass.getDeclaredConstructor(ServerPlayer.class, int.class);
            obsCtor.setAccessible(true);
            Object observer = obsCtor.newInstance(player, 1);
            declaredField(obsClass, "enabled").setBoolean(observer, true);
            declaredField(obsClass, "reset").setBoolean(observer, false);

            @SuppressWarnings("unchecked")
            Map<UUID, Object> observers = (Map<UUID, Object>) declaredField(ObjectServer.class, "observers").get(os);
            observers.put(pid, observer);

            Class<?> sendClass = Class.forName("dev.voxydistant.server.objects.ObjectServer$ShapeSend");
            Constructor<?> sendCtor = sendClass.getDeclaredConstructor(long.class);
            sendCtor.setAccessible(true);
            Field offeredField = declaredField(sendClass, "offered");

            Class<?> trainKeyClass = Class.forName("dev.voxydistant.server.objects.TrainShapes$Key");
            Constructor<?> trainKeyCtor = trainKeyClass.getDeclaredConstructor(CarriageData.CarriageKey.class, int.class);
            trainKeyCtor.setAccessible(true);
            Class<?> trainKnownClass = Class.forName("dev.voxydistant.server.objects.ObjectServer$TrainKnown");
            Constructor<?> trainKnownCtor = trainKnownClass.getDeclaredConstructor(int.class, CarriageData.Pose.class);
            trainKnownCtor.setAccessible(true);

            @SuppressWarnings("unchecked")
            Map<CarriageData.CarriageKey, Object> trains = (Map<CarriageData.CarriageKey, Object>) declaredField(obsClass, "trains").get(observer);
            @SuppressWarnings("unchecked")
            Map<Object, Object> trainShapes = (Map<Object, Object>) declaredField(obsClass, "shapes").get(observer);

            CarriageData.CarriageKey carriageKey = new CarriageData.CarriageKey(UUID.randomUUID(), 0);
            CarriageData.Pose trainPose = new CarriageData.Pose(
                    new CarriageData.Key(carriageKey, "minecraft:overworld"),
                    1L, 0, 64, 0, 0, 0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE, -1, null, 5);
            trains.put(carriageKey, trainKnownCtor.newInstance(1, trainPose));
            Object trainKey = trainKeyCtor.newInstance(carriageKey, 5);
            Object trainSend = sendCtor.newInstance(77L);
            assertFalse(offeredField.getBoolean(trainSend));
            trainShapes.put(trainKey, trainSend);

            assertDoesNotThrow(() -> ObjectServer.shapeCredit(player, new TrainPackets.ShapeCredit(1, carriageKey, 5, 77L, true)),
                    "VD-CE-18: premature Train ShapeCredit(accepted=true) before offer must not throw");
            assertFalse(trainShapes.containsKey(trainKey), "VD-CE-18: premature Train ShapeSend must be removed");
            assertTrue(trains.containsKey(carriageKey), "VD-CE-18: TrainKnown entry remains intact");

            Class<?> subKnownClass = Class.forName("dev.voxydistant.server.objects.ObjectServer$SubLevelKnown");
            Constructor<?> subKnownCtor = subKnownClass.getDeclaredConstructor(int.class, SubLevelData.Pose.class);
            subKnownCtor.setAccessible(true);

            @SuppressWarnings("unchecked")
            Map<SubLevelData.Key, Object> subLevels = (Map<SubLevelData.Key, Object>) declaredField(obsClass, "subLevels").get(observer);
            @SuppressWarnings("unchecked")
            Map<Object, Object> subLevelShapes = (Map<Object, Object>) declaredField(obsClass, "subLevelShapes").get(observer);

            UUID subId = UUID.randomUUID();
            SubLevelData.Key subKey = new SubLevelData.Key(subId, "minecraft:overworld");
            SubLevelData.Pose subPose = new SubLevelData.Pose(subKey, 1L, 0, 64, 0, 0, 0, 0, 1, 0, 64, 0, 4f, 9, false);
            subLevels.put(subKey, subKnownCtor.newInstance(2, subPose));
            SableShapes.Key sableKey = new SableShapes.Key(subKey, 9);
            Object subSend = sendCtor.newInstance(88L);
            assertFalse(offeredField.getBoolean(subSend));
            subLevelShapes.put(sableKey, subSend);

            assertDoesNotThrow(() -> ObjectServer.subLevelShapeCredit(player, new SubLevelPackets.ShapeCredit(1, subId, 9, 88L, true)),
                    "VD-CE-18: premature SubLevel ShapeCredit(accepted=true) before offer must not throw");
            assertFalse(subLevelShapes.containsKey(sableKey), "VD-CE-18: premature SubLevel ShapeSend must be removed");
            assertTrue(subLevels.containsKey(subKey), "VD-CE-18: SubLevelKnown entry remains intact");

            Random rng = new Random(0xCE18L);
            for (int trial = 0; trial < 100; trial++) {
                boolean isTrain = rng.nextBoolean();
                boolean accepted = rng.nextBoolean();
                int reqEpoch = rng.nextBoolean() ? 1 : 2;
                long reqId = 1000L + trial;
                long sendReqId = rng.nextBoolean() ? reqId : reqId + 1;
                if (isTrain) {
                    Object send = sendCtor.newInstance(sendReqId);
                    trainShapes.put(trainKey, send);
                    assertDoesNotThrow(() -> ObjectServer.shapeCredit(
                            player, new TrainPackets.ShapeCredit(reqEpoch, carriageKey, 5, reqId, accepted)));
                    if (reqEpoch == 1 && reqId == sendReqId) {
                        assertFalse(trainShapes.containsKey(trainKey), "trial=" + trial);
                    }
                    trainShapes.remove(trainKey);
                } else {
                    Object send = sendCtor.newInstance(sendReqId);
                    subLevelShapes.put(sableKey, send);
                    assertDoesNotThrow(() -> ObjectServer.subLevelShapeCredit(
                            player, new SubLevelPackets.ShapeCredit(reqEpoch, subId, 9, reqId, accepted)));
                    if (reqEpoch == 1 && reqId == sendReqId) {
                        assertFalse(subLevelShapes.containsKey(sableKey), "trial=" + trial);
                    }
                    subLevelShapes.remove(sableKey);
                }
            }
        } finally {
            osInstanceField.set(null, oldOs);
            rsInstanceField.set(null, oldRs);
        }
    }

    private static Object invokeUnchecked(Method method, Object target, Object... args) {
        try { return method.invoke(target, args); }
        catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    private static Field declaredField(Class<?> owner, String name) throws NoSuchFieldException {
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }

    private static ServerPlayer fakePlayer(UUID uuid, ServerLevel level) throws Exception {
        ServerPlayer player = (ServerPlayer) unsafe.allocateInstance(ServerPlayer.class);
        declaredField(Entity.class, "uuid").set(player, uuid);
        declaredField(Entity.class, "level").set(player, level);
        return player;
    }

    private static Object newSession(RemoteServer server, Class<?> sessionClass, ServerPlayer player, int minEpoch) throws Exception {
        for (Constructor<?> c : sessionClass.getDeclaredConstructors()) {
            c.setAccessible(true);
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length == 2 && pt[0] == ServerPlayer.class && pt[1] == int.class) {
                return c.newInstance(player, minEpoch);
            }
            if (pt.length == 3 && pt[0] == RemoteServer.class && pt[1] == ServerPlayer.class && pt[2] == int.class) {
                return c.newInstance(server, player, minEpoch);
            }
        }
        throw new IllegalStateException("Unexpected RemoteServer$Session constructor layout");
    }

    private static MinecraftServer fakeMinecraftServer() throws Exception {
        MinecraftServer server = (MinecraftServer) unsafe.allocateInstance(net.minecraft.server.dedicated.DedicatedServer.class);
        declaredField(MinecraftServer.class, "levels").set(server, new LinkedHashMap<>());
        declaredField(MinecraftServer.class, "tickCount").setInt(server, 1);
        PlayerList playerList = (PlayerList) unsafe.allocateInstance(net.minecraft.server.dedicated.DedicatedPlayerList.class);
        for (Field f : PlayerList.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && List.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                f.set(playerList, new ArrayList<>());
            }
        }
        declaredField(MinecraftServer.class, "playerList").set(server, playerList);
        for (Field f : BlockableEventLoop.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && Queue.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                f.set(server, new ConcurrentLinkedQueue<>());
            }
        }
        return server;
    }

    private static ServerLevel fakeServerLevel(MinecraftServer server, net.minecraft.resources.ResourceKey<Level> key) throws Exception {
        ServerLevel level = (ServerLevel) unsafe.allocateInstance(ServerLevel.class);
        DimensionType dimType = new DimensionType(
                OptionalLong.empty(), true, false, false, false, 1.0, false, false,
                0, 128, 128, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS,
                0.0f, new DimensionType.MonsterSettings(false, false, ConstantInt.of(0), 0));
        declaredField(Level.class, "dimension").set(level, key);
        declaredField(Level.class, "dimensionTypeRegistration").set(level, Holder.direct(dimType));
        declaredField(Level.class, "worldBorder").set(level, new WorldBorder());
        for (Field f : ServerLevel.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == MinecraftServer.class) {
                f.setAccessible(true);
                f.set(level, server);
            }
        }
        return level;
    }

    private static LevelChunk fakeStoneChunk(ServerLevel level) throws Exception {
        LevelChunk chunk = (LevelChunk) unsafe.allocateInstance(LevelChunk.class);
        declaredField(ChunkAccess.class, "chunkPos").set(chunk, new ChunkPos(0, 0));
        declaredField(ChunkAccess.class, "levelHeightAccessor").set(chunk, level);
        declaredField(ChunkAccess.class, "blockEntities").set(chunk, new HashMap<>());
        declaredField(LevelChunk.class, "level").set(chunk, level);
        LevelChunkSection section = (LevelChunkSection) unsafe.allocateInstance(LevelChunkSection.class);
        PalettedContainer<BlockState> states = new PalettedContainer<>(
                Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        states.set(0, 0, 0, Blocks.STONE.defaultBlockState());
        for (Field f : LevelChunkSection.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            if (f.getType() == PalettedContainer.class) f.set(section, states);
            else if (f.getType() == short.class) f.setShort(section, (short) 1);
        }
        LevelChunkSection[] sections = new LevelChunkSection[8];
        for (int i = 0; i < sections.length; i++) {
            sections[i] = i == 4 ? section : emptySection();
        }
        declaredField(ChunkAccess.class, "sections").set(chunk, sections);
        return chunk;
    }

    private static LevelChunkSection emptySection() throws Exception {
        LevelChunkSection empty = (LevelChunkSection) unsafe.allocateInstance(LevelChunkSection.class);
        PalettedContainer<BlockState> states = new PalettedContainer<>(
                Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        for (Field f : LevelChunkSection.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == PalettedContainer.class) {
                f.setAccessible(true);
                f.set(empty, states);
            }
        }
        return empty;
    }

    private static SableBridge.Server fakeSableServerBridge(
            UUID id, Object plot, Object subLevel, Object pose, Object worldBox, LevelChunk chunk) throws Exception {
        SableBridge.Server bridge = (SableBridge.Server) unsafe.allocateInstance(SableBridge.Server.class);
        Class<?> common = SableBridge.Server.class.getSuperclass();
        MethodHandles.Lookup l = MethodHandles.lookup();
        declaredField(common, "id").set(bridge, l.findStatic(ImplicitInvariantCounterexampleTest.class, "retUuid", MethodType.methodType(UUID.class, UUID.class, Object.class)).bindTo(id));
        declaredField(common, "removed").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(boolean.class, false), 0, Object.class));
        declaredField(common, "getPlot").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Object.class, plot), 0, Object.class));
        declaredField(common, "plotBounds").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Object.class, plot), 0, Object.class));
        for (var entry : Map.of("minX", 0, "minY", 64, "minZ", 0, "maxX", 0, "maxY", 64, "maxZ", 0).entrySet()) {
            declaredField(common, entry.getKey()).set(bridge, MethodHandles.dropArguments(MethodHandles.constant(int.class, entry.getValue()), 0, Object.class));
        }

        Object container = new Object();
        declaredField(SableBridge.Server.class, "getContainer").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Object.class, container), 0, ServerLevel.class));
        declaredField(SableBridge.Server.class, "all").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(List.class, List.of(subLevel)), 0, Object.class));
        declaredField(SableBridge.Server.class, "logicalPose").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Object.class, pose), 0, Object.class));
        declaredField(SableBridge.Server.class, "worldBounds").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Object.class, worldBox), 0, Object.class));
        declaredField(SableBridge.Server.class, "chunks").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Collection.class, List.of(chunk)), 0, Object.class));
        declaredField(SableBridge.Server.class, "chunk").set(bridge, l.findStatic(ImplicitInvariantCounterexampleTest.class, "retChunk", MethodType.methodType(LevelChunk.class, LevelChunk.class, Object.class)).bindTo(chunk));
        for (String name : List.of("worldMinX", "worldMinY", "worldMinZ", "worldMaxX", "worldMaxY", "worldMaxZ")) {
            declaredField(SableBridge.Server.class, name).set(bridge, MethodHandles.dropArguments(MethodHandles.constant(double.class, name.endsWith("Y") ? 64.0 : 0.0), 0, Object.class));
        }
        Vector3dc pos = new Vector3d(0.0, 64.0, 0.0);
        Quaterniondc rot = new Quaterniond();
        declaredField(SableBridge.Server.class, "position").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Vector3dc.class, pos), 0, Object.class));
        declaredField(SableBridge.Server.class, "rotationPoint").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Vector3dc.class, pos), 0, Object.class));
        declaredField(SableBridge.Server.class, "orientation").set(bridge, MethodHandles.dropArguments(MethodHandles.constant(Quaterniondc.class, rot), 0, Object.class));
        return bridge;
    }

    @SuppressWarnings("unused")
    private static UUID retUuid(UUID id, Object unused) { return id; }

    @SuppressWarnings("unused")
    private static LevelChunk retChunk(LevelChunk chunk, Object unused) { return chunk; }
}
