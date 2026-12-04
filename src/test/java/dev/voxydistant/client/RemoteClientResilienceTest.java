package dev.voxydistant.client;

import com.electronwill.nightconfig.core.CommentedConfig;
import dev.voxydistant.config.DistanceBands;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.compat.CoarseLodReceiver;
import dev.voxydistant.compat.VoxyBridge;
import dev.voxydistant.data.LodColumn;
import dev.voxydistant.movement.MovementPrediction;
import dev.voxydistant.network.Protocol;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.cortex.voxy.common.config.section.SectionStorage;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.remote.CoverageStore;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
//? if >=1.21.1 {
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.LoadingModList;
//?} else {
/*import net.minecraftforge.fml.ModList;
*///?}
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;

import static org.junit.jupiter.api.Assertions.*;

class RemoteClientResilienceTest {
    private static final Protocol.Hello HELLO = new Protocol.Hello("test", "minecraft:overworld", 32, 0, 1, List.of("32:2"));
    private static Unsafe allocator;
    private static Object previousModList, previousMinecraft;
    private static final MovementPrediction.Settings NO_PREDICTION = new MovementPrediction.Settings(false, 1, 2, 0);

    @TempDir Path directory;
    private WorldEngine engine;
    private CoverageStore coverage;
    private ClientLevel level;
    private Object session;
    private ThreadPoolExecutor worker;
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeAll static void bootstrap() throws Exception {
        previousModList = field(ModList.class, "INSTANCE").get(null);
        var loadedMods = ModList.class.getDeclaredMethod("setLoadedMods", List.class);
        loadedMods.setAccessible(true);
        loadedMods.invoke(ModList.of(List.of(), List.of()), List.of());
        SharedConstants.tryDetectVersion();
        var boot = field(Bootstrap.class, "isBootstrapped");
        if (!boot.getBoolean(null)) {
            //? if >=1.21.1 {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
            //?}
            boot.setBoolean(null, true);
            BuiltInRegistries.bootStrap();
        }
        allocator = (Unsafe) field(Unsafe.class, "theUnsafe").get(null);
        previousMinecraft = field(Minecraft.class, "instance").get(null);
        field(Minecraft.class, "instance").set(null, null);
        var config = CommentedConfig.inMemory();
        config.set(DistantConfig.RECEIVE_DUTY.getPath(), 0.1);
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

    @AfterAll static void restore() throws Exception {
        //? if >=1.21.1 {
        DistantConfig.SPEC.acceptConfig(null);
        //?} else {
        /*DistantConfig.SPEC.setConfig(null);
        *///?}
        field(Minecraft.class, "instance").set(null, previousMinecraft);
        field(ModList.class, "INSTANCE").set(null, previousModList);
    }

    private static WorldEngine testEngine() {
        return new WorldEngine(new SectionStorage() {
            public int loadSection(WorldSection section) { return 1; }
            public void saveSection(WorldSection section) {}
            public void putIdMapping(int id, ByteBuffer bytes) {}
            public Int2ObjectOpenHashMap<byte[]> getIdMappingsData() { return new Int2ObjectOpenHashMap<>(); }
            public void flush() {}
            public void close() {}
            public void iteratePositions(int level, LongConsumer callback) {}
        });
    }

    @BeforeEach void openSession() throws Exception {
        engine = testEngine();
        coverage = new CoverageStore(directory.resolve("coverage.bin"));
        coverage.remote(0, 1, 256);
        engine.setCoverage(coverage);
        level = (ClientLevel) allocator.allocateInstance(ClientLevel.class);
        engine.acquireRef();
        session = RemoteClient.createSession(engine, level, HELLO, DistanceBands.parse(HELLO.bands()));
        worker = state("worker");
        field(RemoteClient.class, "session").set(null, session);
        field(RemoteClient.class, "greeting").set(null, HELLO);
    }

    @AfterEach void closeSession() throws Exception {
        release.countDown();
        RemoteClient.shutdown();
        field(RemoteClient.class, "greeting").set(null, null);
        initialVersions().clear();
        field(Minecraft.class, "instance").set(null, null);
        MovementPrediction.CLIENT.sample(null, 0, 0, false, NO_PREDICTION);
        assertFalse(engine.isWorldUsed());
        engine.free();
    }

    @Test void discardedTransfersEvictLeastRecentlyUsedAndIgnoreTheirTrailingFragments() throws Exception {
        Map<Long,Object> discarded = state("discardedBatches");
        var batch = Class.forName(RemoteClient.class.getName() + "$DiscardedBatch");
        var constructor = batch.getDeclaredConstructor(int.class, int.class);
        constructor.setAccessible(true);
        var remember = method("rememberDiscarded", session.getClass(), long.class, batch);
        for (long id = 0; id < 600; id++) {
            if (id == 512) assertNotNull(discarded.get(0L));
            remember.invoke(null, session, id, constructor.newInstance(3, 1));
            assertTrue(discarded.size() <= 512);
        }
        assertEquals(512, discarded.size());
        assertEquals(89L, discarded.keySet().iterator().next());
        assertTrue(discarded.containsKey(0L));
        assertFalse(discarded.containsKey(88L));

        int epoch = state("epoch");
        var fragment = new Protocol.BatchFragment(epoch, 88, false, 3, 3, 1, List.of(), new byte[]{1});
        method("batchFragment", session.getClass(), Protocol.BatchFragment.class).invoke(null, session, fragment);
        assertEquals(512, discarded.size());
        assertHealthy();
    }

    @Test void requestsThrottleAtHalfOfTheWorkerQueue() throws Exception {
        blockWorker();
        field(session.getClass(), "radius").setInt(session, 32);
        int threshold = (int) state("workerQueueCapacity") / 2;
        var request = method("requestMore", session.getClass());
        for (int i = 0; i < threshold - 1; i++) worker.execute(() -> {});
        request.invoke(null, session);
        assertEquals("request_rate", state("requestState"));
        worker.execute(() -> {});
        request.invoke(null, session);
        assertEquals("worker_queue", state("requestState"));
        assertTrue(worker.getQueue().remainingCapacity() > 0);
    }

    @Test void remoteDirtyFloodUsesOneQueueSlotAndAppliesTheLatestVersion() throws Exception {
        blockWorker();
        Map<Long,Integer> budget = state("budgetInsufficient");
        budget.put(0L, 2);
        for (int version = 1; version <= 20_000; version++) dirty(0, 0, version);
        dirty(0, 0, 19_999);
        for (int x = 1; x <= 128; x++) dirty(x, 0, 1);
        Map<Long,?> pending = state("pendingRemoteDirty");
        assertEquals(129, pending.size());
        assertEquals(1, worker.getQueue().size());
        assertHealthy();
        var drained = worker.submit(() -> {});
        release.countDown();
        drained.get(5, TimeUnit.SECONDS);
        assertTrue(pending.isEmpty());
        assertEquals(20_000, coverage.column(0, 0, 0, 1).version());
        assertFalse(budget.containsKey(0L));
        assertHealthy();
    }

    @Test void fullQueueKeepsRemoteDirtyForTheNextTick() throws Exception {
        blockWorker();
        int capacity = state("workerQueueCapacity");
        for (int i = 0; i < capacity; i++) worker.execute(() -> {});
        dirty(1, 0, 17);
        Map<Long,?> pending = state("pendingRemoteDirty");
        assertEquals(1, pending.size());
        assertEquals(capacity, worker.getQueue().size());
        assertHealthy();
        worker.getQueue().clear();
        var next = worker.submit(() -> { tick(0); return null; });
        release.countDown();
        next.get(5, TimeUnit.SECONDS);
        assertTrue(pending.isEmpty());
        assertEquals(17, coverage.column(1, 0, 0, 1).version());
    }

    @Test void ordinaryMovementPrunesOutOfRangeBudgetAndTeleportClearsOldRetries() throws Exception {
        tick(0);
        Map<Long,Integer> budget = state("budgetInsufficient");
        Set<Long> fullRetry = state("fullRetry"), loadedFull = state("loadedFull"), captures = state("captureRequested");
        Map<Long,Long> versions = state("versions");
        long leaving = ChunkPos.asLong(-31, 0), staying = ChunkPos.asLong(5, 0), destination = ChunkPos.asLong(41, 0);
        budget.put(leaving, 2);
        budget.put(staying, 2);
        int epoch = state("epoch");
        tick(2);
        assertEquals(epoch, (int) state("epoch"));
        assertEquals(Map.of(staying, 2), budget);

        budget.put(destination, 2);
        loadedFull.add(staying);
        versions.put(staying, 1L);
        fullRetry.add(staying);
        tick(41);
        assertNotEquals(epoch, (int) state("epoch"));
        assertTrue(budget.isEmpty());
        assertTrue(fullRetry.isEmpty());
        assertFalse(captures.contains(staying));
    }

    @Test void workerSendsAreSafeWithoutAConnectionOrAfterClose() throws Exception {
        var send = method("sendToServer", session.getClass(), Object.class);
        var receipt = new Protocol.Receipt(state("epoch"), 1);
        worker.submit(() -> send.invoke(null, session, receipt)).get(5, TimeUnit.SECONDS);
        var mc = (Minecraft) allocator.allocateInstance(Minecraft.class);
        field(Minecraft.class, "instance").set(null, mc);
        worker.submit(() -> send.invoke(null, session, receipt)).get(5, TimeUnit.SECONDS);
        mc.player = (LocalPlayer) allocator.allocateInstance(LocalPlayer.class);
        var listener = (ClientPacketListener) allocator.allocateInstance(ClientPacketListener.class);
        var disconnected = new Connection(PacketFlow.CLIENTBOUND);
        field(LocalPlayer.class, "connection").set(mc.player, listener);
        //? if >=1.21.1 {
        field(ClientCommonPacketListenerImpl.class, "connection").set(listener, disconnected);
        //?} else {
        /*field(ClientPacketListener.class, "connection").set(listener, disconnected);
        *///?}
        assertFalse(disconnected.isConnected());
        worker.submit(() -> send.invoke(null, session, receipt)).get(5, TimeUnit.SECONDS);
        field(session.getClass(), "closed").setBoolean(session, true);
        worker.submit(() -> send.invoke(null, session, receipt)).get(5, TimeUnit.SECONDS);
        assertHealthy();
    }

    @Test void closeWakesPacedWorkerAndReleasesWorldReference() throws Exception {
        startLongPace();
        DistantConfig.DEBUG.set(true);
        try {
            Map<String, Integer> privateMap = new LinkedHashMap<>() {
                @Override public Set<Map.Entry<String, Integer>> entrySet() { throw new ConcurrentModificationException(); }
            };
            field(session.getClass(), "requestBlocks").set(session, privateMap);
            RemoteClient.close();
            assertStopped();
        } finally { DistantConfig.DEBUG.set(false); }
    }

    @Test void closingAnUnstartedWorkerStillReleasesItsReferenceWhenDiagnosticsThrow() throws Exception {
        DistantConfig.DEBUG.set(true);
        try {
            assertEquals(0, worker.getPoolSize());
            var logged = new AtomicBoolean();
            field(session.getClass(), "pending").set(session, new ConcurrentHashMap<>() {
                @Override public int size() { logged.set(true); throw new IllegalStateException("test diagnostic failure"); }
            });
            RemoteClient.close();
            assertTrue(logged.get());
            assertStopped();
            assertFalse(coverage.remote());
        } finally { DistantConfig.DEBUG.set(false); }
    }

    @Test void disablingReceiveFencesAnOldWorkerWaitingToSetRemoteMode() throws Exception {
        var configure = method("configureCoverage", session.getClass(), int.class);
        var entered = new CountDownLatch(1);
        Future<?> attempt;
        synchronized (coverage) {
            coverage.local();
            attempt = worker.submit(() -> { entered.countDown(); return configure.invoke(null, session, 512); });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            DistantConfig.RECEIVE.set(false);
            assertFalse(RemoteClient.handles(engine));
            RemoteClient.close();
            assertFalse(coverage.remote());
        }
        try {
            assertEquals(false, attempt.get(5, TimeUnit.SECONDS));
            assertStopped();
            assertFalse(coverage.remote());
        } finally { DistantConfig.RECEIVE.set(true); }
    }

    @Test void closingAfterRemoteRestoresLocalUnlessANewSessionOwnsTheSameEngine() throws Exception {
        blockWorker();
        RemoteClient.close();
        assertFalse(RemoteClient.handles(engine));
        assertTrue(coverage.remote());

        engine.acquireRef();
        var next = RemoteClient.createSession(engine, level, HELLO, DistanceBands.parse(HELLO.bands()));
        synchronized (coverage) { field(RemoteClient.class, "session").set(null, next); }
        var configure = method("configureCoverage", session.getClass(), int.class);
        assertEquals(false, configure.invoke(null, session, 512));
        assertEquals(true, configure.invoke(null, next, 64));
        release.countDown();
        assertTrue(((CountDownLatch) state("workerStopped")).await(5, TimeUnit.SECONDS));
        assertTrue(coverage.remote());
        assertTrue(RemoteClient.handles(engine));
        RemoteClient.shutdown();
        assertFalse(coverage.remote());
        assertFalse(engine.isWorldUsed());
    }

    @Test void attachedEngineWithoutASessionStartsLocalEvenWithGreeting() throws Exception {
        RemoteClient.close();
        assertStopped();
        coverage.closeUnconfirmed();
        var client = (me.cortex.voxy.client.VoxyClientInstance) allocator.allocateInstance(me.cortex.voxy.client.VoxyClientInstance.class);
        field(me.cortex.voxy.client.VoxyClientInstance.class, "basePath").set(client, directory);
        field(WorldEngine.class, "instanceIn").set(engine, client);
        VoxyBridge.attach(engine, new me.cortex.voxy.commonImpl.WorldIdentifier(Level.OVERWORLD, 0, null));
        assertFalse(engine.getCoverage().remote());
        assertFalse(RemoteClient.handles(engine));
    }

    @Test void finishingAnOldWorldRestoresOnlyItsOwnCoverage() throws Exception {
        blockWorker();
        RemoteClient.close();
        var other = testEngine();
        var nextCoverage = new CoverageStore(directory.resolve("next.bin"));
        other.setCoverage(nextCoverage);
        other.acquireRef();
        try {
            var nextLevel = (ClientLevel) allocator.allocateInstance(ClientLevel.class);
            var next = RemoteClient.createSession(other, nextLevel, HELLO, DistanceBands.parse(HELLO.bands()));
            synchronized (nextCoverage) { field(RemoteClient.class, "session").set(null, next); }
            assertEquals(true, method("configureCoverage", session.getClass(), int.class).invoke(null, next, 64));
            release.countDown();
            assertStopped();
            assertFalse(coverage.remote());
            assertTrue(nextCoverage.remote());
            assertTrue(RemoteClient.handles(other));
        } finally {
            RemoteClient.shutdown();
            assertFalse(other.isWorldUsed());
            other.free();
        }
    }

    @Test void waitingDirtyRevisionsAreBoundedAndUnloadedOnlyInTheCurrentWorld() throws Exception {
        RemoteClient.close();
        assertStopped();
        var mc = (Minecraft) allocator.allocateInstance(Minecraft.class);
        field(Minecraft.class, "instance").set(null, mc);
        mc.level = level;
        field(Level.class, "dimension").set(level, Level.OVERWORLD);
        for (int x = 0; x < 5_000; x++) dirty(x, 0, 1);
        assertEquals(4096, initialVersions().size());
        assertFalse(initialVersions().containsKey(0L));
        var chunk = (LevelChunk) allocator.allocateInstance(LevelChunk.class);
        field(ChunkAccess.class, "chunkPos").set(chunk, new ChunkPos(4_999, 0));
        field(LevelChunk.class, "level").set(chunk, allocator.allocateInstance(ClientLevel.class));
        RemoteClient.unload(chunk);
        assertEquals(4096, initialVersions().size());
        field(LevelChunk.class, "level").set(chunk, level);
        RemoteClient.unload(chunk);
        assertEquals(4095, initialVersions().size());
        DistantConfig.RECEIVE.set(false);
        try {
            for (int x = 0; x < 5_000; x++) dirty(x, 0, 2);
            assertTrue(initialVersions().isEmpty());
        } finally { DistantConfig.RECEIVE.set(true); }
    }

    @Test void failedColumnAbortsItsOwnAndBorrowedBatchesWithoutRepublishingPriorSaves() throws Exception {
        var registry = new MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
        var registries = new RegistryAccess.ImmutableRegistryAccess(List.of(registry));
        var published = new ArrayList<Long>();
        var saved = new ArrayList<Long>();
        engine.setDirtyCallback((section, flags, neighbors) -> published.add(section.key));
        engine.setSaveCallback((world, section, nonBlocking, acquired) -> {
            saved.add(section.key);
            section.setNotDirty();
            coverage.saved(section.key, coverage.meshGeneration(section.key));
            return true;
        });
        var batch = (CoarseLodReceiver.Batch) state("saves");
        var air = Blocks.AIR.defaultBlockState();
        var good = new long[1][5][];
        good[0][4] = new long[]{LodColumn.voxel(0, 0, 3, 0)};
        CoarseLodReceiver.receive(engine, new LodColumn(0, 0, 0, 9, List.of(air), List.of(), good), registries, true, batch);
        assertFalse(saved.isEmpty());
        int savedBeforeFailure = saved.size(), publishedBeforeFailure = published.size();
        var bad = new long[2][5][];
        bad[0][4] = new long[]{LodColumn.voxel(0, 0, 5, 0)};
        bad[1][4] = new long[]{LodColumn.voxel(1, 0, 9, 0)};
        var malformed = new LodColumn(1, 0, 0, 9, List.of(air), List.of(), bad);
        assertThrows(IndexOutOfBoundsException.class, () -> CoarseLodReceiver.receive(engine, malformed, registries, true, batch));
        batch.finish();
        assertThrows(IndexOutOfBoundsException.class, () -> CoarseLodReceiver.receive(engine, malformed, registries, true));
        assertEquals(savedBeforeFailure, saved.size());
        assertEquals(publishedBeforeFailure, published.size());
        assertEquals(new CoverageStore.Stamp(9, 4), coverage.column(0, 0, 0, 1));
    }

    private void assertStopped() throws Exception {
        assertTrue(((CountDownLatch) state("workerStopped")).await(5, TimeUnit.SECONDS));
        assertTrue(worker.isTerminated());
        assertEquals(0, ((java.util.concurrent.atomic.AtomicInteger) field(WorldEngine.class, "refCount").get(engine)).get());
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Long> initialVersions() throws Exception {
        return (Map<Long, Long>) field(RemoteClient.class, "initialVersions").get(null);
    }

    @Test void shutdownWakesPacedWorkerAndReleasesWorldReference() throws Exception {
        startLongPace();
        long started = System.nanoTime();
        RemoteClient.shutdown();
        assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(500));
        assertTrue(worker.isTerminated());
        assertFalse(engine.isWorldUsed());
    }

    @Test void shutdownInterruptsButDoesNotWaitForAnUncooperativeWorker() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        worker.execute(() -> {
            started.countDown();
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException e) { interrupted.countDown(); }
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        dirty(1, 0, 17);
        Map<Long,?> pending = state("pendingRemoteDirty");
        long before = System.nanoTime();
        RemoteClient.shutdown(25, 25);
        assertTrue(System.nanoTime() - before < TimeUnit.MILLISECONDS.toNanos(500));
        assertTrue(interrupted.await(1, TimeUnit.SECONDS));
        assertFalse(worker.isTerminated());
        assertTrue(engine.isWorldUsed());
        release.countDown();
        assertTrue(((CountDownLatch) state("workerStopped")).await(500, TimeUnit.MILLISECONDS));
        assertTrue(pending.isEmpty());
        assertFalse(engine.isWorldUsed());
    }

    @Test void interruptedShutdownRestoresTheCallerInterruptFlag() throws Exception {
        blockWorker();
        Thread.currentThread().interrupt();
        try {
            RemoteClient.shutdown();
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertTrue(((CountDownLatch) state("workerStopped")).await(500, TimeUnit.MILLISECONDS));
        assertFalse(engine.isWorldUsed());
    }

    private void startLongPace() throws Exception {
        field(session.getClass(), "paceDebt").setLong(session, TimeUnit.SECONDS.toNanos(5));
        var pace = method("pace", session.getClass(), long.class);
        worker.submit(() -> pace.invoke(null, session, System.nanoTime()));
        Thread thread = state("workerThread");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (thread.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.sleep(1);
        assertEquals(Thread.State.TIMED_WAITING, thread.getState());
    }

    private void blockWorker() throws InterruptedException {
        var started = new CountDownLatch(1);
        worker.execute(() -> {
            started.countDown();
            try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
    }

    private void tick(int x) throws Exception {
        for (int i = 0; i < 5; i++) MovementPrediction.CLIENT.sample(level, x * 16.0, 0, false, NO_PREDICTION);
        var frame = Class.forName(RemoteClient.class.getName() + "$Frame");
        var constructor = frame.getDeclaredConstructor(int.class, int.class, int.class, int.class, int.class);
        constructor.setAccessible(true);
        method("tick", session.getClass(), frame).invoke(null, session, constructor.newInstance(x, 0, 0, 32, 32));
    }

    private static void dirty(int x, int z, long version) {
        RemoteClient.dirty(new Protocol.Dirty(HELLO.dimension(), x, z, version, false));
    }

    private void assertHealthy() throws Exception { assertFalse(((AtomicBoolean) state("failed")).get()); }

    @SuppressWarnings("unchecked")
    private <T> T state(String name) throws Exception { return (T) field(session.getClass(), name).get(session); }

    private static Field field(Class<?> owner, String name) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Method method(String name, Class<?>... types) throws Exception {
        var method = RemoteClient.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }
}
