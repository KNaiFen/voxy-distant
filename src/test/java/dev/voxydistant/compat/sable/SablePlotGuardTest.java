package dev.voxydistant.compat.sable;

import dev.voxydistant.client.RemoteClient;
import dev.voxydistant.objects.SubLevelPackets.UnavailableReason;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.server.objects.SableShapes;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
//? if >=1.21.1 {
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.LoadingModList;
//?} else {
/*import net.minecraftforge.fml.ModList;
*///?}
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collection;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class SablePlotGuardTest {
    private static final int PLOT = 1_280_000;
    private static ServerLevel level;
    private static Unsafe allocator;
    private static Field modListInstance;
    private static Object previousModList;

    @BeforeAll static void bootstrapLevelTypes() throws Exception {
        modListInstance = ModList.class.getDeclaredField("INSTANCE");
        modListInstance.setAccessible(true);
        previousModList = modListInstance.get(null);
        var setLoadedMods = ModList.class.getDeclaredMethod("setLoadedMods", List.class);
        setLoadedMods.setAccessible(true);
        setLoadedMods.invoke(ModList.of(List.of(), List.of()), List.of());
        SharedConstants.tryDetectVersion();
        var boot = Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            //? if >=1.21.1 {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
            //?}
            boot.setBoolean(null, true);
            BuiltInRegistries.bootStrap();
        }
        // Stand-ins for coordinate guards: no chunk source, save, or Minecraft server is started.
        var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        allocator = (Unsafe) unsafe.get(null);
        level = (ServerLevel) allocator.allocateInstance(ServerLevel.class);
        set(Level.class, level, "dimension", Level.OVERWORLD);
    }

    @AfterAll static void restoreModList() throws Exception {
        modListInstance.set(null, previousModList);
    }

    @Test void nullAndMissingSableAreSafe() {
        assertFalse(SableBridge.isPlotChunk((LevelChunk) null));
        assertFalse(SableBridge.isPlotChunk((Level) null, PLOT, PLOT));
        assertSame(SableBridge.NO_PLOTS, SableBridge.plotFilter(null));
        assertFalse(SableBridge.isPlotChunk(level, PLOT, PLOT));
        assertSame(SableBridge.NO_PLOTS, SableBridge.plotFilter(level));
        assertFalse(SableBridge.plotFilter(level).test(PLOT, PLOT));
        assertNull(SableBridge.renderDataId(new Object()));
    }

    @Test void capturedFilterWorksOnAnotherThreadAndOverrideCanBeCleared() {
        SableBridge.ChunkPredicate filter;
        SableBridge.plotOverride = (x, z) -> x == PLOT && z == PLOT;
        try {
            assertTrue(SableBridge.isPlotChunk(level, PLOT, PLOT));
            assertFalse(SableBridge.isPlotChunk(level, PLOT + 1, PLOT));
            assertFalse(SableBridge.isPlotChunk(null, PLOT, PLOT));
            filter = SableBridge.plotFilter(level);
        } finally {
            SableBridge.plotOverride = null;
        }
        assertFalse(filter.test(PLOT + 1, PLOT));
        assertFalse(SableBridge.isPlotChunk(level, PLOT, PLOT));
        assertSame(SableBridge.NO_PLOTS, SableBridge.plotFilter(level));
        assertTrue(CompletableFuture.supplyAsync(() -> filter.test(PLOT, PLOT)).join());
    }

    @Test void clientFullConsumesPlotWithoutStartingVanillaCapture() throws Exception {
        var chunk = (LevelChunk) allocator.allocateInstance(LevelChunk.class);
        var chunkLevel = LevelChunk.class.getDeclaredField("level");
        chunkLevel.setAccessible(true);
        chunkLevel.set(chunk, level);
        var position = ChunkAccess.class.getDeclaredField("chunkPos");
        position.setAccessible(true);
        SableBridge.plotOverride = (x, z) -> x == PLOT && z == PLOT;
        try {
            position.set(chunk, new ChunkPos(PLOT, PLOT));
            assertTrue(SableBridge.isPlotChunk(chunk));
            assertTrue(RemoteClient.full(null, chunk), "Plot must be handled even without a remote session");
            position.set(chunk, new ChunkPos(PLOT + 1, PLOT));
            assertFalse(SableBridge.isPlotChunk(chunk));
            assertFalse(RemoteClient.full(null, chunk), "ordinary chunks keep the existing no-session path");
        } finally {
            SableBridge.plotOverride = null;
        }
    }

    @Test void sableSourceWithoutAnInstanceReportsMissing() {
        var key = new SableShapes.Key(new SubLevelData.Key(UUID.randomUUID(), "minecraft:overworld"), 1);
        assertEquals(UnavailableReason.MISSING, SableSources.unavailable(key));
    }

    @Test void sableStopClosesTheStoreWhenTheBridgeFails(@TempDir Path directory) throws Exception {
        var server = allocator.allocateInstance(DedicatedServer.class);
        set(MinecraftServer.class, server, "levels", Map.of(Level.OVERWORLD, level));
        var bridge = allocator.allocateInstance(SableBridge.Server.class);
        MethodHandle broken = MethodHandles.throwException(Object.class, NoSuchMethodError.class)
                .bindTo(new NoSuchMethodError("container getter changed"));
        set(SableBridge.Server.class, bridge, "getContainer", MethodHandles.dropArguments(broken, 0, ServerLevel.class));
        var instance = allocator.allocateInstance(SableSources.class);
        var shapes = new SableShapes(new SableStore(directory));
        try {
            set(SableSources.class, instance, "server", server);
            set(SableSources.class, instance, "bridge", bridge);
            set(SableSources.class, instance, "shapes", shapes);
            set(SableSources.class, null, "instance", instance);
            assertDoesNotThrow(()->SableSources.stop((MinecraftServer)server,false));
            assertTrue(SableBridge.serverFailed());
            assertFalse(SableSources.active());
            assertThrows(RejectedExecutionException.class, shapes::scan);
        } finally {
            set(SableSources.class, null, "instance", null);
            SableBridge.Capability.SERVER.failed.set(false);
            shapes.stop();
        }
    }

    @Test void sableDiscoveryClearsFailedPersistenceAndReportsMissing(@TempDir Path directory) throws Exception {
        var server = allocator.allocateInstance(DedicatedServer.class);
        set(MinecraftServer.class, server, "levels", Map.of());
        var shapes = new SableShapes(new SableStore(directory));
        var instance = new SableSources((MinecraftServer) server, null, shapes, System::nanoTime);
        var key = new SubLevelData.Key(UUID.randomUUID(), "minecraft:overworld");
        var type = Class.forName(SableSources.class.getName() + "$Source");
        var source = allocator.allocateInstance(type);
        set(type, source, "version", 1);
        set(type, source, "pose", new SubLevelData.Pose(key, 1, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 1, true));
        set(type, source, "persisted", CompletableFuture.failedFuture(new IllegalStateException("test write failed")));
        try {
            set(SableSources.class, instance, "sources", new LinkedHashMap<>(Map.of(key, source)));
            set(SableSources.class, null, "instance", instance);
            assertDoesNotThrow(SableSources::serverTick);
            assertEquals(UnavailableReason.MISSING, SableSources.unavailable(new SableShapes.Key(key, 1)));
            var persisted = type.getDeclaredField("persisted");
            persisted.setAccessible(true);
            assertNull(persisted.get(source));
        } finally {
            SableSources.stop((MinecraftServer)server,false);
        }
    }

    @Test void runtimeColdUnloadUsesFifteenMillisEvenWhenOrdinaryBudgetIsSpent(@TempDir Path directory) throws Exception {
        try (var f = new Fixture(new SableStore(directory), false)) {
            var ship = f.ship();
            set(SableSources.class, f.sources, "budgetTick", 9L);
            set(SableSources.class, f.sources, "captureNanos", 500_000L);
            ship.sampleNanos = 8_000_000;
            f.unload(ship);
            f.drain();
            assertEquals(1, ship.captures);
            assertEquals(500_000L, field(SableSources.class, "captureNanos").getLong(f.sources));
            assertEquals(8_000_000L, field(SableSources.class, "unloadCaptureNanos").getLong(f.sources));
            assertEquals(1, f.store.read(ship.key(), 1).blocks());
        }
    }

    @Test void aggregateUnloadBudgetIncludesSamplingAndConstructionAndResetsNextTick(@TempDir Path directory) throws Exception {
        var store = new SableStore(directory);
        var thirdId = UUID.randomUUID();
        var old = seed(store, thirdId, 7);
        try (var f = new Fixture(store, false)) {
            f.drain();
            for (int i = 0; i < 2; i++) {
                var ship = f.ship();
                ship.sampleNanos = 10_000_000; ship.holdersNanos = 5_000_000;
                f.unload(ship);
                assertEquals(1, ship.captures);
                assertEquals(UnavailableReason.CAPTURE_LIMIT, SableSources.unavailable(new SableShapes.Key(ship.key(), 1)));
            }
            var third = f.ship(); third.id = thirdId;
            var existing = f.sample(third);
            third.sampleNanos = 1_000_000;
            f.unload(third);
            assertEquals(0, third.captures);
            assertNull(field(existing.getClass(), "live").get(existing));
            assertEquals(30_000_000L, field(SableSources.class, "unloadCaptureNanos").getLong(f.sources));
            assertEquals(List.of(old), new SableStore(directory).scan().stream().map(SableStore.Header::pose).toList());
            set(MinecraftServer.class, f.server, "tickCount", 10);
            var next = f.ship();
            f.unload(next);
            f.drain();
            assertEquals(1, next.captures);
            assertNotNull(store.read(next.key(), 1));
        }
    }

    @Test void emptyPlotBeforeScanMergesDeletesOldDiskAndCannotBeResurrected(@TempDir Path directory) throws Exception {
        var store = new SableStore(directory);
        var id = UUID.randomUUID();
        seed(store, id, 7);
        try (var f = new Fixture(store, true)) {
            var ship = f.ship(); ship.id = id;
            ship.bounds = new ClientSableView.Bounds(1, 1, 1, 0, 0, 0);
            f.unload(ship);
            assertTrue(Files.exists(store.path(ship.key())));
            f.releaseWorker();
            f.drain();
            assertTrue(SableSources.poses().isEmpty());
            assertTrue(new SableStore(directory).scan().isEmpty());
        }
    }

    @Test void coldUnloadBeforeScanMergesPublishesFreshSnapshotAndKeepsItsSource(@TempDir Path directory) throws Exception {
        var store = new SableStore(directory);
        var id = UUID.randomUUID();
        var old = seed(store, id, 7);
        try (var f = new Fixture(store, true)) {
            var ship = f.ship(); ship.id = id;
            // When scan exceeds the unload budget, cold unload preserves the stored disk version instead of regressing to 1.
            f.unload(ship);
            assertEquals(List.of(old), store.scan().stream().map(SableStore.Header::pose).toList());
            f.releaseWorker(); f.drain();
            var preserved = SableSources.poses().iterator().next();
            assertTrue(preserved.dormant());
            assertEquals(7, preserved.shapeVersion());
            assertEquals(List.of(old), new SableStore(directory).scan().stream().map(SableStore.Header::pose).toList());
        }

        // When startup scan finishes within the unload budget, sleep merges v7 and publishes fresh v8.
        var id2 = UUID.randomUUID();
        seed(store, id2, 7);
        try (var f = new Fixture(store, true)) {
            var ship = f.ship(); ship.id = id2;
            var releaser = new Thread(() -> {
                try { Thread.sleep(2); } catch (InterruptedException ignored) {}
                f.releaseWorker();
            });
            releaser.start();
            f.unload(ship);
            releaser.join(5000);
            f.drain();
            var dormant = SableSources.poses().stream().filter(p -> p.key().id().equals(id2)).findFirst().orElseThrow();
            assertTrue(dormant.dormant());
            assertEquals(8, dormant.shapeVersion());
            assertTrue(new SableStore(directory).scan().stream().anyMatch(h -> h.pose().equals(dormant)));
        }
    }

    @Test void missingAndThrowingFinalPosesDetachLiveStateWithoutDeletingDisk(@TempDir Path directory) throws Exception {
        var store = new SableStore(directory);
        try (var f = new Fixture(store, false)) {
            for (boolean throwsError : List.of(false, true)) {
                var ship = f.ship();
                var seed = seed(store, ship.id, 1);
                var source = f.sample(ship);
                var shape = new SableShapes.Key(ship.key(), 1);
                set(SableSources.class, f.sources, "budgetTick", 9L);
                set(SableSources.class, f.sources, "captureNanos", 500_000L);
                SableSources.demand(Set.of(shape));
                assertNotNull(field(SableSources.class, "capture").get(f.sources));
                var type = source.getClass();
                var checks = (it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet) field(type, "pendingBeChecks").get(source);
                var hashes = (it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap) field(type, "capturedBeHashes").get(source);
                hashes.put(1L, 1);
                set(type, source, "parts", List.of(new Object()));
                if (throwsError) ship.failure = new IllegalStateException("test final sample failed");
                else ship.hasPose = false;
                f.unload(ship);
                assertNull(field(type, "live").get(source));
                assertNull(field(type, "level").get(source));
                assertNull(field(SableSources.class, "capture").get(f.sources));
                assertEquals(List.of(), field(type, "parts").get(source));
                assertTrue(checks.isEmpty()); assertTrue(hashes.isEmpty());
                assertTrue(((SubLevelData.Pose) field(type, "pose").get(source)).dormant());
                assertEquals(seed, store.scan().stream().filter(h -> h.pose().key().equals(ship.key())).findFirst().orElseThrow().pose());
                assertTrue(SableSources.poses().stream().anyMatch(p -> p.key().equals(ship.key()) && p.dormant()));
                SableSources.demand(Set.of(shape));
                f.drain(); f.shapes.tick(Set.of(shape), 9);
                assertNull(SableSources.unavailable(shape));
                assertNotNull(f.shapes.ready(shape));
            }
        }
    }

    @Test void sectionLimitDeletesOldOnDiskSnapshot(@TempDir Path directory) throws Exception {
        var store = new SableStore(directory);
        try (var f = new Fixture(store, false)) {
            var ship = f.ship();
            seed(store, ship.id, 1);
            f.sample(ship);
            ship.holders = Collections.nCopies(513, ship.holders.getFirst());
            f.unload(ship);
            f.drain();
            assertEquals(UnavailableReason.CAPTURE_LIMIT, SableSources.unavailable(new SableShapes.Key(ship.key(), 1)));
            assertTrue(new SableStore(directory).scan().isEmpty());
        }
    }

    @Test void boundsChangeSamplesCreateBeforeAdvancingOnAnOffTick(@TempDir Path directory) throws Exception {
        try (var f = new Fixture(new SableStore(directory), false)) {
            var ship = f.ship();
            var bridge = field(SableSources.class, "bridge").get(f.sources);
            set(SableBridge.Server.class, bridge, "serverPlotClass", Ship.class);
            set(SableBridge.Server.class, bridge, "getContraptions", Fixture.virtual(Ship.class, "contraptions", Collection.class));
            var sample = SableSources.class.getDeclaredMethod("sample", ServerLevel.class, SubLevelData.Key.class,
                    Object.class, boolean.class, boolean.class);
            sample.setAccessible(true);
            var source = sample.invoke(f.sources, level, ship.key(), ship, false, true);
            var version = field(source.getClass(), "version");
            assertEquals(1, version.getInt(source));
            assertEquals(1, ship.contraptionSamples);

            set(MinecraftServer.class, f.server, "tickCount", 11);
            SableSources.serverTick();
            sample.invoke(f.sources, level, ship.key(), ship, false, true);
            assertEquals(1, ship.contraptionSamples);

            set(MinecraftServer.class, f.server, "tickCount", 31);
            SableSources.serverTick();
            ship.bounds = new ClientSableView.Bounds(0, 0, 0, 2, 0, 0);
            sample.invoke(f.sources, level, ship.key(), ship, false, true);
            assertEquals(2, ship.contraptionSamples);
            assertEquals(2, version.getInt(source));
            assertEquals(ship.bounds, field(source.getClass(), "bounds").get(source));

            sample.invoke(f.sources, level, ship.key(), ship, true, true);
            assertEquals(3, ship.contraptionSamples);
        }
    }

    @Test void copyPosesKeepsDormantSourcesWhenBridgeFails(@TempDir Path directory) throws Exception {
        var store = new SableStore(directory);
        var saved = seed(store, UUID.randomUUID(), 1);
        try (var f = new Fixture(store, false)) {
            var live = f.ship();
            f.sample(live);
            var target = new LinkedHashMap<SubLevelData.Key, SubLevelData.Pose>();
            SableSources.copyPosesInto(target);
            assertEquals(List.of(saved.key(), live.key()), List.copyOf(target.keySet()));
            assertFalse(target.get(live.key()).dormant());

            SableBridge.Capability.SERVER.failed.set(true);
            target.clear();
            SableSources.copyPosesInto(target);
            assertEquals(Set.of(saved.key()), target.keySet());
            assertTrue(target.get(saved.key()).dormant());
        }
    }

    @Test void forceSampleRefreshesVersionAndLateUnloadCannotPublishOverReload(@TempDir Path directory) throws Exception {
        try (var f = new Fixture(new SableStore(directory), false)) {
            var first = f.ship();
            var old = seed(f.store, first.id, 1);
            var source = f.sample(first);
            var original = new SableShapes.Key(first.key(), 1);
            f.shapes.read(original, 9);
            f.drain(); f.shapes.tick(Set.of(original), 9);
            assertNotNull(f.shapes.ready(original));
            f.blockWorker();
            first.bounds = new ClientSableView.Bounds(0, 0, 0, 2, 0, 0);
            f.unload(first);
            assertEquals(2, field(source.getClass(), "version").getInt(source));
            assertEquals(1, first.captures);
            var second = f.ship(); second.id = first.id;
            ((LevelChunk) second.holders.getFirst()).getSections()[0].setBlockState(0, 0, 0, Blocks.GOLD_BLOCK.defaultBlockState());
            f.sample(second);
            f.unload(second);
            assertEquals(List.of(old), f.store.scan().stream().map(SableStore.Header::pose).toList());
            f.releaseWorker(); f.drain();
            var saved = f.store.scan().getFirst().pose();
            assertEquals(3, saved.shapeVersion());
            var body = f.store.read(second.key(), 3);
            assertEquals(Blocks.GOLD_BLOCK.defaultBlockState(), SubLevelShapeCodec.decode(second.id, 3, body.encoded(), body.blocks()).blocks().getFirst().state());
        }
    }

    @Test void queueRejectionAndWriteIoFailureKeepSameVersionReadyAndRetainOldFile(@TempDir Path directory) throws Exception {
        try (var f = new Fixture(new SableStore(directory), false)) {
            var ship = f.ship();
            var persisted = seed(f.store, ship.id, 1);
            f.sample(ship);
            var shape = new SableShapes.Key(ship.key(), 1);
            f.shapes.read(shape, 9);
            f.drain(); f.shapes.tick(Set.of(shape), 9);
            var ready = f.shapes.ready(shape);
            assertNotNull(ready);
            var path = f.store.path(ship.key());
            byte[] old = Files.readAllBytes(path);
            Files.createDirectory(path.resolveSibling(path.getFileName() + ".tmp"));
            f.blockWorker();
            var fillerGuard = new SableStore.Generation(1);
            for (int i = 0; i < 32; i++) assertFalse(f.shapes.persist(persisted, null, fillerGuard, 1).isDone());
            f.unload(ship);
            SableSources.serverTick();
            assertNull(SableSources.unavailable(shape));
            assertSame(ready, f.shapes.ready(shape));
            assertArrayEquals(old, Files.readAllBytes(path));
            fillerGuard.advance();
            f.releaseWorker(); f.drain();
            // Repeat the removal of the same live version with a full filesystem write path.
            var source = ((Map<?, ?>) field(SableSources.class, "sources").get(f.sources)).get(ship.key());
            set(source.getClass(), source, "live", ship);
            set(source.getClass(), source, "level", level);
            f.unload(ship); f.drain();
            assertNull(SableSources.unavailable(shape));
            assertSame(ready, f.shapes.ready(shape));
            assertArrayEquals(old, Files.readAllBytes(path));
            assertEquals(persisted, new SableStore(directory).scan().getFirst().pose());
        }
    }

    private static SubLevelData.Pose seed(SableStore store, UUID id, int version) throws Exception {
        var key = new SubLevelData.Key(id, "minecraft:overworld");
        var pose = new SubLevelData.Pose(key, 1, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, version, true);
        var encoded = SubLevelShapeCodec.encode(new SubLevelData.Shape(id, version, 0, 0, 0,
                List.of(new SubLevelData.Block(0, 0, 0, Blocks.STONE.defaultBlockState()))));
        assertTrue(store.write(pose, new SableStore.Body(encoded, 1), new SableStore.Generation(version), version));
        return pose;
    }

    private static final class Ship {
        UUID id = UUID.randomUUID();
        final AtomicLong clock;
        ClientSableView.Bounds bounds = new ClientSableView.Bounds(0, 0, 0, 0, 0, 0);
        List<?> holders;
        boolean hasPose = true;
        RuntimeException failure;
        long sampleNanos, holdersNanos;
        int captures, contraptionSamples;
        Ship(AtomicLong clock) { this.clock = clock; }
        UUID id() { return id; }
        SubLevelData.Key key() { return new SubLevelData.Key(id, "minecraft:overworld"); }
        Object sample() {
            clock.addAndGet(sampleNanos);
            if (failure != null) throw failure;
            return hasPose ? this : null;
        }
        Collection<?> chunks() { captures++; clock.addAndGet(holdersNanos); return holders; }
        Collection<?> contraptions() { contraptionSamples++; return List.of(); }
        Object bounds() { return bounds; }
    }

    private static final class Fixture implements AutoCloseable {
        final SableStore store;
        final SableShapes shapes;
        final SableSources sources;
        final MinecraftServer server;
        final AtomicLong clock = new AtomicLong(1);
        private CountDownLatch release;

        Fixture(SableStore store, boolean blockScan) throws Exception {
            this.store = store;
            shapes = new SableShapes(store);
            if (blockScan) blockWorker();
            server = (MinecraftServer) allocator.allocateInstance(DedicatedServer.class);
            set(MinecraftServer.class, server, "levels", Map.of());
            set(MinecraftServer.class, server, "tickCount", 9);
            var bridge = (SableBridge.Server) allocator.allocateInstance(SableBridge.Server.class);
            var common = SableBridge.Server.class.getSuperclass();
            set(common, bridge, "id", virtual(Ship.class, "id", UUID.class));
            set(common, bridge, "getPlot", MethodHandles.identity(Object.class));
            set(common, bridge, "plotBounds", virtual(Ship.class, "bounds", Object.class));
            for (String axis : List.of("X", "Y", "Z")) for (String end : List.of("min", "max")) {
                set(common, bridge, end + axis, virtual(ClientSableView.Bounds.class, end + axis, int.class));
                set(SableBridge.Server.class, bridge, "world" + (end.equals("min") ? "Min" : "Max") + axis, constant(double.class, 0d));
            }
            set(SableBridge.Server.class, bridge, "logicalPose", virtual(Ship.class, "sample", Object.class));
            set(SableBridge.Server.class, bridge, "worldBounds", MethodHandles.identity(Object.class));
            set(SableBridge.Server.class, bridge, "position", constant(Vector3dc.class, new Vector3d()));
            set(SableBridge.Server.class, bridge, "rotationPoint", constant(Vector3dc.class, new Vector3d()));
            set(SableBridge.Server.class, bridge, "orientation", constant(Quaterniondc.class, new Quaterniond()));
            set(SableBridge.Server.class, bridge, "chunks", virtual(Ship.class, "chunks", Collection.class));
            set(SableBridge.Server.class, bridge, "chunk", MethodHandles.identity(LevelChunk.class)
                    .asType(MethodType.methodType(LevelChunk.class, Object.class)));
            sources = new SableSources(server, bridge, shapes, clock::get);
            set(SableSources.class, null, "instance", sources);
            if (!blockScan) drain();
        }

        Ship ship() throws Exception {
            var ship = new Ship(clock);
            var chunk = (LevelChunk) allocator.allocateInstance(LevelChunk.class);
            var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
            var biomes = new PalettedContainer<>(new IdMapper<Holder<Biome>>(), Holder.direct((Biome) allocator.allocateInstance(Biome.class)),
                    PalettedContainer.Strategy.SECTION_BIOMES);
            var section = new LevelChunkSection(states, biomes);
            section.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
            set(ChunkAccess.class, chunk, "chunkPos", new ChunkPos(0, 0));
            set(ChunkAccess.class, chunk, "levelHeightAccessor", LevelHeightAccessor.create(0, 16));
            set(ChunkAccess.class, chunk, "sections", new LevelChunkSection[]{section});
            set(ChunkAccess.class, chunk, "blockEntities", Map.of());
            ship.holders = List.of(chunk);
            return ship;
        }

        Object sample(Ship ship) throws Exception {
            SableSources.serverTick();
            var method = SableSources.class.getDeclaredMethod("sample", ServerLevel.class, SubLevelData.Key.class, Object.class, boolean.class);
            method.setAccessible(true);
            return method.invoke(sources, level, ship.key(), ship, false);
        }

        void unload(Ship ship) { sources.onRemoved(level, ship, true); }
        void drain() throws Exception { shapes.scan().get(10, SECONDS); SableSources.serverTick(); }

        void blockWorker() throws Exception {
            var worker = (ExecutorService) field(SableShapes.class, "worker").get(shapes);
            var entered = new CountDownLatch(1);
            var gate = release = new CountDownLatch(1);
            worker.submit(() -> { entered.countDown(); assertTrue(gate.await(10, SECONDS)); return null; });
            assertTrue(entered.await(10, SECONDS));
        }
        void releaseWorker() { if (release != null) { release.countDown(); release = null; } }
        public void close() {
            releaseWorker();
            SableBridge.Capability.SERVER.failed.set(false);
            SableSources.stop(server,false);
        }

        private static MethodHandle constant(Class<?> result, Object value) {
            return MethodHandles.dropArguments(MethodHandles.constant(result, value), 0, Object.class);
        }
        private static MethodHandle virtual(Class<?> receiver, String name, Class<?> result) throws ReflectiveOperationException {
            return MethodHandles.lookup().findVirtual(receiver, name, MethodType.methodType(result)).asType(MethodType.methodType(result, Object.class));
        }
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name); field.setAccessible(true); return field;
    }

    private static void set(Class<?> type, Object receiver, String name, Object value) throws ReflectiveOperationException {
        field(type, name).set(receiver, value);
    }
}
