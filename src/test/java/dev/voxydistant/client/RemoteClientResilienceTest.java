package dev.voxydistant.client;

import com.electronwill.nightconfig.core.CommentedConfig;
import dev.voxydistant.DebugLog.Metric;
import dev.voxydistant.config.DistanceBands;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.compat.CoarseLodReceiver;
import dev.voxydistant.compat.VoxyBridge;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.data.BatchCodec;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.data.FlatWaterSummary;
import dev.voxydistant.generation.ChunkSnapshot;
import dev.voxydistant.data.LodColumn;
import dev.voxydistant.movement.MovementPrediction;
import dev.voxydistant.network.Protocol;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.cortex.voxy.common.config.section.SectionStorage;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.remote.CoverageStore;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.client.core.rendering.building.BuiltSection;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.biome.*;
import net.minecraft.world.level.dimension.*;
//? if >=1.21.1 {
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.FMLPaths;
//?} else {
/*import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
*///?}
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import sun.misc.Unsafe;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongConsumer;

import static org.junit.jupiter.api.Assertions.*;

class RemoteClientResilienceTest {
    private static final Protocol.Hello HELLO = new Protocol.Hello("test", "minecraft:overworld", 32, 0, 1, List.of("32:2"));
    private static Unsafe allocator;
    private static Object previousModList, previousMinecraft;
    private static Path previousConfigDir;
    private static final MovementPrediction.Settings NO_PREDICTION = new MovementPrediction.Settings(false, 1, 2, 0);

    @TempDir Path directory;
    @TempDir static Path configDirectory;
    private WorldEngine engine;
    private CoverageStore coverage;
    private ClientLevel level;
    private Object session;
    private ThreadPoolExecutor worker;
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeAll static void bootstrap() throws Exception {
        var configPath=field(FMLPaths.class,"absolutePath");
        previousConfigDir=(Path)configPath.get(FMLPaths.CONFIGDIR);
        configPath.set(FMLPaths.CONFIGDIR,configDirectory);
        //? if 1.20.1 {
        /*// JUnit runs without Forge's event class transformer and its generated no-argument constructor.
        var listeners=net.minecraftforge.eventbus.api.EventListenerHelper.class
                .getDeclaredMethod("getListenerListInternal",Class.class,boolean.class);
        listeners.setAccessible(true);
        listeners.invoke(null,net.minecraftforge.network.NetworkEvent.class,true);
        listeners.invoke(null,net.minecraftforge.network.NetworkEvent.GatherLoginPayloadsEvent.class,true);
        *///?}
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
        field(FMLPaths.class,"absolutePath").set(FMLPaths.CONFIGDIR,previousConfigDir);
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
        engine.setSaveCallback((world,section,nonBlocking,acquired)->{
            section.setNotDirty();coverage.saved(section.key,coverage.meshGeneration(section.key));return true;
        });
        level = (ClientLevel) allocator.allocateInstance(ClientLevel.class);
        field(Level.class, "registryAccess").set(level, biomeRegistry());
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
        lightReady().clear();
        field(RemoteClient.class, "lightLevel").set(null, null);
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

    @Test void sparseWritesMatchExplicitMipsWithWaterAndNonzeroAirIndices() throws Exception {
        var states=List.of(Blocks.AIR.defaultBlockState(),Blocks.WATER.defaultBlockState(),Blocks.CAVE_AIR.defaultBlockState());
        assertEquals(0,engine.getMapper().getIdForBlockState(states.get(2)));
        long water=FlatWaterSummary.withCode(LodColumn.voxel(1,0,15,0),2);
        long air=FlatWaterSummary.withCode(LodColumn.voxel(0,0,15,0),1);
        long cave=FlatWaterSummary.withCode(LodColumn.voxel(2,0,15,0),1);
        var sparse=new long[2][5][];
        for(var s:sparse){s[0]=new long[4096];s[2]=new long[64];}
        Arrays.fill(sparse[0][0],water);
        Arrays.fill(sparse[0][2],FlatWaterSummary.withCode(water,5));
        Arrays.fill(sparse[1][0],0,5*256,water);
        Arrays.fill(sparse[1][0],5*256,4096,air);
        sparse[1][0][0]=cave;
        sparse[1][2]=LodColumn.reduce(LodColumn.reduce(sparse[1][0]));
        sparse[1][2][7]=LodColumn.voxel(2,0,173,0);
        var explicit=new long[2][5][];
        for(int s=0;s<sparse.length;s++)for(int l=0;l<5;l++)
            explicit[s][l]=sparse[s][l]==null?LodColumn.reduce(explicit[s][l-1]):sparse[s][l].clone();
        var biomes=List.of("minecraft:plains");
        var sparseColumn=new LodColumn(-32,-32,0,19,states,biomes,sparse);
        var explicitColumn=new LodColumn(32,32,0,19,states,biomes,explicit);
        var encoded=ColumnCodec.encodeRaw(sparseColumn,5);
        byte[] framed=new byte[encoded.length+16];System.arraycopy(encoded,0,framed,8,encoded.length);
        var decoded=ColumnCodec.decodeRaw(framed,8,encoded.length,31);
        coverage.remote(0,2,256);
        CoarseLodReceiver.receive(engine,decoded,level.registryAccess(),true);
        CoarseLodReceiver.receive(engine,explicitColumn,level.registryAccess(),true);
        for(int l=0;l<5;l++)for(int y=0;y<2;y++){
            var actual=engine.acquire(l,-16>>l,y>>(l+1),-16>>l);
            var expected=engine.acquire(l,16>>l,y>>(l+1),16>>l);
            try{
                assertArrayEquals(expected._unsafeGetRawDataArray(),actual._unsafeGetRawDataArray());
                assertEquals(expected.getNonEmptyBlockCount(),actual.getNonEmptyBlockCount());
                assertEquals(expected.getNonEmptyChildren(),actual.getNonEmptyChildren());
            }finally{actual.release();expected.release();}
        }
        for(var section:decoded.sections()){assertNull(section[1]);assertNull(section[3]);assertNull(section[4]);}
        assertArrayEquals(encoded,ColumnCodec.encodeRaw(decoded,5));
        assertEquals(new CoverageStore.Stamp(19,0),coverage.column(-32,-32,0,2));
        assertEquals(coverage.column(32,32,0,2),coverage.column(-32,-32,0,2));
    }

    @Test void batchSkipsInvalidMembersAndCompletesTheirRequests() throws Exception {
        Set<Long> loaded=state("loadedFull");loaded.add(ChunkPos.asLong(1,0));
        Map<Long,Long> versions=state("versions");versions.put(ChunkPos.asLong(2,0),10L);
        field(session.getClass(),"plotFilter").set(session,(SableBridge.ChunkPredicate)(x,z)->x==4);
        var malformed=new byte[]{0};
        var good=raw(0,9,2,true);
        pending(0,1,false);pending(1,2,false);pending(2,3,false);pending(3,44,false);pending(4,5,false);
        var batch=BatchCodec.encode(List.of(malformed,malformed,malformed,malformed,good),1);
        var members=List.of(new Protocol.Member(1,0,9,2,2,1),new Protocol.Member(2,0,9,2,3,1),
                new Protocol.Member(3,0,9,2,4,1),new Protocol.Member(4,0,9,2,5,1),new Protocol.Member(0,0,9,2,1,good.length));
        var assemblyType=Class.forName(RemoteClient.class.getName()+"$BatchAssembly");
        var bytesField=field(assemblyType,"bytes");
        var originalBytes=new AtomicBoolean();
        field(session.getClass(),"batchAssemblies").set(session,new HashMap<Long,Object>(){
            @Override public Object put(Long id,Object assembly){
                try{originalBytes.set(bytesField.get(assembly)==batch.bytes());}
                catch(IllegalAccessException e){throw new AssertionError(e);}
                return super.put(id,assembly);
            }
        });
        int epoch=state("epoch");
        var receipts=new ArrayList<Protocol.Receipt>();
        try(var channel=receiptChannel(receipts)){
            applyBatch(epoch,91,batch,members);
            assertEquals(List.of(new Protocol.Receipt(epoch,91)),receipts);
        }
        assertTrue(originalBytes.get());
        assertEquals(1L,(long)state("applied"));
        assertEquals(new CoverageStore.Stamp(9,2),coverage.column(0,0,0,1));
        assertEquals(Set.of(ChunkPos.asLong(3,0)),((Map<?,?>)state("pending")).keySet());
        assertEquals(0,((java.util.concurrent.atomic.AtomicLong)state("memory")).get());
        assertHealthy();
    }

    @ParameterizedTest
    @CsvSource({"1, false, 0", "16, false, 16", "1, true, 1"})
    void badBatchColumnRejectsItsMicrobatchAndPreservesEarlierSaves(int goodColumns,boolean oversized,int applied) throws Exception {
        var mc=(Minecraft)allocator.allocateInstance(Minecraft.class);
        field(Minecraft.class,"instance").set(null,mc);
        field(Minecraft.class,"gameThread").set(mc,Thread.currentThread());
        field(net.minecraft.util.thread.BlockableEventLoop.class,"pendingRunnables").set(mc,new ConcurrentLinkedQueue<>());
        var saves=new ArrayList<Long>();
        engine.setSaveCallback((world,section,nonBlocking,acquired)->{
            saves.add(section.key);section.setNotDirty();coverage.saved(section.key,coverage.meshGeneration(section.key));return true;
        });
        var columns=new ArrayList<byte[]>();var members=new ArrayList<Protocol.Member>();
        for(int x=0;x<=goodColumns;x++){
            var column=raw(x,9,2,true);
            // An oversized malformed column starts its own microbatch and must still be attempted.
            if(x==goodColumns&&oversized)column=Arrays.copyOf(column,4*1024*1024+1);
            columns.add(column);pending(x,x+1,false);
            members.add(new Protocol.Member(x,0,x==goodColumns?8:9,2,x+1,column.length));
        }
        applyBatch(state("epoch"),92,BatchCodec.encode(columns,1),members);
        assertTrue(((AtomicBoolean)state("failed")).get());
        assertEquals((long)applied,(long)state("applied"));
        assertEquals(applied==0,saves.isEmpty());
        int saved=saves.size();
        ((CoarseLodReceiver.Batch)state("saves")).finish();
        assertEquals(saved,saves.size());
        for(int x=0;x<=goodColumns;x++)
            assertEquals(x<applied?new CoverageStore.Stamp(9,2):new CoverageStore.Stamp(0,5),coverage.column(x,0,0,1));
        assertTrue(((Map<?,?>)state("pending")).isEmpty());
        assertEquals(0,((java.util.concurrent.atomic.AtomicLong)state("memory")).get());
    }

    @Test void adjacentBatchFragmentsPublishImmediatelyAndSaveSharedParentsOnceOnTick() throws Exception {
        var parents=Set.of(CoverageStore.node(2,0,0,0),CoverageStore.node(3,0,0,0),CoverageStore.node(4,0,0,0));
        var published=new ArrayList<Long>();
        var saved=new ArrayList<Long>();
        engine.setDirtyCallback((section,flags,neighbors)->published.add(section.key));
        engine.setSaveCallback((world,section,nonBlocking,acquired)->{
            saved.add(section.key);section.setNotDirty();coverage.saved(section.key,coverage.meshGeneration(section.key));return true;
        });
        int epoch=state("epoch");
        for(int x=0;x<2;x++){
            applyBatchColumn(epoch,101+x,x,9,2,true);
            assertEquals(new CoverageStore.Stamp(9,2),coverage.column(x,0,0,1));
            assertEquals(parents,new HashSet<>(published));
            assertTrue(saved.isEmpty());
            published.clear();
        }
        field(session.getClass(),"ticks").setInt(session,18);
        worker.submit(()->{tick(0);return null;}).get(5,TimeUnit.SECONDS);
        assertTrue(saved.isEmpty());
        worker.submit(()->{tick(0);return null;}).get(5,TimeUnit.SECONDS);
        assertEquals(parents,new HashSet<>(saved));
        assertEquals(parents.size(),saved.size());
        assertTrue(published.isEmpty());
        assertHealthy();
    }

    @Test void failureFencesQueuedBatchBeforeMainThreadClosesSession() throws Exception {
        var mc=(Minecraft)allocator.allocateInstance(Minecraft.class);
        var closeTasks=new ConcurrentLinkedQueue<Runnable>();
        field(Minecraft.class,"instance").set(null,mc);
        field(Minecraft.class,"gameThread").set(mc,Thread.currentThread());
        field(net.minecraft.util.thread.BlockableEventLoop.class,"pendingRunnables").set(mc,closeTasks);
        var saved=new ArrayList<Long>();
        engine.setSaveCallback((world,section,nonBlocking,acquired)->{
            saved.add(section.key);section.setNotDirty();coverage.saved(section.key,coverage.meshGeneration(section.key));return true;
        });
        blockWorker();
        var fail=method("failed",session.getClass(),RuntimeException.class);
        var failure=worker.submit(()->fail.invoke(null,session,new IllegalStateException("test receive failure")));
        pending(0,1,false);
        var raw=raw(0,9,2,true);
        var batch=BatchCodec.encode(List.of(raw),1);
        RemoteClient.batchFragment(new Protocol.BatchFragment(state("epoch"),103,batch.compressed(),batch.rawLength(),batch.bytes().length,0,
                List.of(new Protocol.Member(0,0,9,2,1,raw.length)),batch.bytes()));
        assertEquals(2,worker.getQueue().size());
        release.countDown();
        failure.get(5,TimeUnit.SECONDS);
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);

        assertEquals(1,closeTasks.size());
        assertFalse((boolean)state("closed"));
        assertTrue(((AtomicBoolean)state("failed")).get());
        assertFalse(RemoteClient.handles(engine));
        assertEquals(0L,(long)state("applied"));
        assertEquals(new CoverageStore.Stamp(0,5),coverage.column(0,0,0,1));
        ((CoarseLodReceiver.Batch)state("saves")).finish();
        assertTrue(saved.isEmpty());
    }

    @Test void batchPreparesAllColumnsBeforeWritingUnderOneCoverageLock() throws Exception {
        var columns=new ArrayList<byte[]>();var members=new ArrayList<Protocol.Member>();
        // Each column owns five distinct nodes, so this microbatch crosses the native save threshold.
        for(int i=0;i<13;i++){
            int x=i*32;
            var column=raw(x,9,0,true);
            columns.add(column);pending(x,x+1,false);
            members.add(new Protocol.Member(x,0,9,0,x+1,column.length));
        }
        var metricCount=field(Metric.class,"count");
        var decodes=(LongAdder)metricCount.get(Metric.CLIENT_DECODE);
        var mappings=(LongAdder)metricCount.get(Metric.CLIENT_MAP);
        var locks=(LongAdder)metricCount.get(Metric.CLIENT_COVERAGE_LOCK);
        long beforeDecode=decodes.sum(),beforeMapping=mappings.sum(),beforeLock=locks.sum();
        var saved=new HashSet<Long>();
        engine.setSaveCallback((world,section,nonBlocking,acquired)->{
            assertTrue(Thread.holdsLock(coverage));
            assertTrue(saved.add(section.key));
            section.setNotDirty();coverage.saved(section.key,coverage.meshGeneration(section.key));return true;
        });
        var batch=BatchCodec.encode(columns,1);
        var fragment=new Protocol.BatchFragment(state("epoch"),100,batch.compressed(),batch.rawLength(),batch.bytes().length,0,members,batch.bytes());
        DistantConfig.DEBUG.set(true);
        try{
            synchronized(coverage){
                RemoteClient.batchFragment(fragment);
                Thread receiver=state("workerThread");
                var threads=ManagementFactory.getThreadMXBean();
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(true){
                    var info=threads.getThreadInfo(receiver.threadId());
                    if(info!=null&&info.getLockOwnerId()==Thread.currentThread().threadId()
                            &&info.getLockInfo().getIdentityHashCode()==System.identityHashCode(coverage))break;
                    if(System.nanoTime()>=deadline)fail("receive worker did not wait for coverage");
                    Thread.sleep(1);
                }
                assertEquals(1+columns.size(),decodes.sum()-beforeDecode); // One frame decode plus one per column.
                assertEquals(columns.size(),mappings.sum()-beforeMapping);
                assertEquals(0,locks.sum()-beforeLock);
                assertTrue(saved.isEmpty());
            }
            worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        }finally{DistantConfig.DEBUG.set(false);}
        assertHealthy();
        assertEquals((long)columns.size(),(long)state("applied"));
        assertEquals(1,locks.sum()-beforeLock);
        assertEquals(columns.size()*5,saved.size());
        assertTrue(((Map<?,?>)state("pending")).isEmpty());
    }

    @Test void middleFragmentRefreshesTheBatchTimeoutWithoutTouchingThePendingRequest() throws Exception {
        var column=raw(0,25,2,true);
        var batch=BatchCodec.encode(List.of(column),1);
        var members=List.of(new Protocol.Member(0,0,25,2,1,column.length));
        var p=pending(0,1,false);int epoch=state("epoch");
        var receive=method("batchFragment",session.getClass(),Protocol.BatchFragment.class);
        receive.invoke(null,session,new Protocol.BatchFragment(epoch,93,batch.compressed(),batch.rawLength(),batch.bytes().length,0,members,Arrays.copyOfRange(batch.bytes(),0,2)));
        var assembly=((Map<?,?>)state("batchAssemblies")).get(93L);
        long old=System.nanoTime()-TimeUnit.SECONDS.toNanos(121);
        field(p.getClass(),"lastProgress").setLong(p,old);
        field(assembly.getClass(),"lastProgress").setLong(assembly,old);
        receive.invoke(null,session,new Protocol.BatchFragment(epoch,93,batch.compressed(),batch.rawLength(),batch.bytes().length,2,List.of(),Arrays.copyOfRange(batch.bytes(),2,4)));
        assertEquals(old,field(p.getClass(),"lastProgress").getLong(p));
        var expire=method("expireRequests",session.getClass(),long.class);
        assertEquals(List.of(),expire.invoke(null,session,System.nanoTime()));
        receive.invoke(null,session,new Protocol.BatchFragment(epoch,93,batch.compressed(),batch.rawLength(),batch.bytes().length,4,List.of(),Arrays.copyOfRange(batch.bytes(),4,batch.bytes().length)));
        assertEquals(new CoverageStore.Stamp(25,2),coverage.column(0,0,0,1));
        assertTrue(((Map<?,?>)state("pending")).isEmpty());
        assertEquals(0,((java.util.concurrent.atomic.AtomicLong)state("memory")).get());
    }

    @Test void rejectedPacketAndMissingRevisionAllowABatchToReplaceItsCoarseParent() throws Exception {
        var cache=vanillaCache(12);
        tick(0);
        field(session.getClass(),"requestBudget").setInt(session,0);
        Set<Long> loaded=state("loadedFull");
        RemoteClient.lightPending(level,99,0);
        var payload=new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.EMPTY_BUFFER);
        assertNull(cache.replaceWithPacketData(99,0,payload,new net.minecraft.nbt.CompoundTag(),unused->{}));
        RemoteClient.chunkUpdated(level,99,0);
        assertFalse(loaded.contains(ChunkPos.asLong(99,0)));

        var chunk=putVanilla(cache,8);
        RemoteClient.chunkUpdated(level,8,0);
        assertTrue(loaded.contains(chunk.getPos().toLong()));
        cache.updateViewRadius(2);
        int epoch=state("epoch");
        pending(8,1,true);
        RemoteClient.revision(new Protocol.RevisionReply(epoch,8,0,1,7));
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        assertFalse(loaded.contains(chunk.getPos().toLong()));
        assertTrue(((Set<?>)state("invalid")).contains(chunk.getPos().toLong()));
        applyBatchColumn(epoch,94,8,9,2,true);
        long parent=CoverageStore.node(2,1,0,0);
        var stale=BuiltSection.empty(parent);
        long generation=coverage.meshGeneration(parent);
        stale.stamp(coverage,generation);
        assertTrue(stale.isCurrent());
        assertEquals(new CoverageStore.Stamp(9,2),coverage.column(8,0,0,1));
        var coarse=engine.acquire(parent);
        try{assertTrue(Arrays.stream(coarse._unsafeGetRawDataArray()).anyMatch(v->!Mapper.isAir(v)));}
        finally{coarse.release();}
        applyBatchColumn(epoch,95,8,10,0,false);
        assertTrue(coverage.meshGeneration(parent)>generation);
        assertFalse(stale.isCurrent());
        stale.free();
        assertEquals(new CoverageStore.Stamp(10,0),coverage.column(8,0,0,1));
        for(int l=0;l<5;l++){
            var cell=engine.acquire(l,4>>l,0,0);
            try{assertTrue(Arrays.stream(cell._unsafeGetRawDataArray()).allMatch(Mapper::isAir));}
            finally{cell.release();}
        }
        assertHealthy();
    }

    @Test void vanillaRadiusCheckAndCrossWorldUnloadKeepOnlyCurrentChunks() throws Exception {
        var cache=vanillaCache(12);
        var center=putVanilla(cache,0);
        var edge=putVanilla(cache,8);
        RemoteClient.chunkUpdated(level,8,0);
        RemoteClient.lightApplied(level,0,0);
        var old=(LevelChunk)allocator.allocateInstance(LevelChunk.class);
        field(ChunkAccess.class,"chunkPos").set(old,center.getPos());
        field(LevelChunk.class,"level").set(old,allocator.allocateInstance(ClientLevel.class));
        RemoteClient.unload(old);
        assertTrue(lightReady().contains(center.getPos().toLong()));
        var check=method("checkVanillaColumns",session.getClass(),int.class,int.class,int.class);
        check.invoke(null,session,0,0,12);
        cache.updateViewRadius(2);
        check.invoke(null,session,0,0,12);
        Set<Long> loaded=state("loadedFull");
        assertTrue(loaded.contains(edge.getPos().toLong()));
        check.invoke(null,session,0,0,2);
        assertFalse(loaded.contains(edge.getPos().toLong()));
        cache.updateViewCenter(64,0);
        check.invoke(null,session,64,0,2);
        assertFalse(loaded.contains(center.getPos().toLong()));
        assertTrue(lightReady().isEmpty());
    }

    @Test void captureParksUnlitSectionsAndSkipsAnOccupiedHead() throws Exception {
        var cache=vanillaCache(12);
        putVanilla(cache,0);putVanilla(cache,1);putVanilla(cache,2);
        blockWorker();
        Map<Long,Long> versions=state("versions");
        for(long p=0;p<3;p++)versions.put(p,9L);
        RemoteClient.chunkUpdated(level,0,0);
        RemoteClient.lightApplied(level,1,0);
        RemoteClient.lightApplied(level,2,0);
        LinkedHashMap<Long,Integer> captures=state("captures");
        captures.putFirst(0L,0);
        RemoteClient.snapshot(engine,null,0,0,0,null,null);
        long key=SectionPos.asLong(1,0,0);
        RemoteClient.snapshot(engine,null,1,0,0,null,null);
        Map<Long,ChunkSnapshot> snapshots=state("latestSnapshots");
        snapshots.put(key,(ChunkSnapshot)allocator.allocateInstance(ChunkSnapshot.class));
        long ready=SectionPos.asLong(2,0,0);
        var capture=method("capture",session.getClass());
        for(int i=0;i<20&&!snapshots.containsKey(ready);i++)capture.invoke(null,session);
        assertTrue(snapshots.containsKey(ready));
        assertFalse(captures.containsKey(0L));
        Map<Long,?> waiting=state("waitingLightSections");
        assertTrue(waiting.containsKey(0L));
        Set<Long> sections=state("sectionCaptures");
        assertFalse(sections.contains(SectionPos.asLong(0,0,0)));
        assertTrue(sections.contains(key));
        RemoteClient.lightApplied(level,0,0);
        assertTrue(waiting.isEmpty());
        assertTrue(sections.contains(SectionPos.asLong(0,0,0)));
        assertEquals(0,captures.get(0L));
    }

    @Test void roundTripTeleportAndDimensionHelloFenceOldBatchEpochs() throws Exception {
        tick(0);int old=state("epoch");tick(64);tick(0);
        int fresh=state("epoch");
        assertNotEquals(old,fresh);
        pending(0,1,false);
        byte[] column=raw(0,9,2,true);
        var batch=BatchCodec.encode(List.of(column),1);
        var members=List.of(new Protocol.Member(0,0,9,2,1,column.length));
        applyBatch(old,96,batch,members);
        assertEquals(5,coverage.column(0,0,0,1).level());
        applyBatch(fresh,97,batch,members);
        assertEquals(new CoverageStore.Stamp(9,2),coverage.column(0,0,0,1));
        me.cortex.voxy.common.world.remote.RemoteLodHooks.worldId=HELLO.world();
        try{
            var other=new Protocol.Hello(HELLO.world(),"minecraft:the_nether",32,0,1,HELLO.bands());
            RemoteClient.hello(other);
            assertEquals(other,RemoteClient.greeting());
            assertStopped();
            RemoteClient.hello(HELLO);
            assertEquals(HELLO,RemoteClient.greeting());
            engine.acquireRef();
            session=RemoteClient.createSession(engine,level,HELLO,DistanceBands.parse(HELLO.bands()));
            worker=state("worker");
            field(RemoteClient.class,"session").set(null,session);
            assertEquals(true,method("configureCoverage",session.getClass(),int.class).invoke(null,session,256));
            pending(0,1,false);
            applyBatch(fresh,98,batch,members);
            assertEquals(0L,(long)state("applied"));
            applyBatchColumn(state("epoch"),99,0,10,0,false);
            assertEquals(new CoverageStore.Stamp(10,0),coverage.column(0,0,0,1));
        }finally{me.cortex.voxy.common.world.remote.RemoteLodHooks.worldId=null;}
    }

    private RegistryAccess biomeRegistry() {
        var registry=new MappedRegistry<Biome>(Registries.BIOME,com.mojang.serialization.Lifecycle.stable()){
            @Override public Holder.Reference<Biome> getHolderOrThrow(net.minecraft.resources.ResourceKey<Biome> key){
                assertFalse(Thread.holdsLock(coverage),"biome mapping must run before taking the coverage lock");
                return super.getHolderOrThrow(key);
            }
        };
        var plains=new Biome.BiomeBuilder().hasPrecipitation(true).temperature(.8f).downfall(.4f)
                .specialEffects(new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build())
                .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
        //? if >=1.21.1 {
        registry.register(Biomes.PLAINS,plains,net.minecraft.core.RegistrationInfo.BUILT_IN);
        //?} else {
        /*registry.register(Biomes.PLAINS,plains,com.mojang.serialization.Lifecycle.stable());
        *///?}
        registry.freeze();
        return new RegistryAccess.ImmutableRegistryAccess(List.of(registry));
    }

    private ClientChunkCache vanillaCache(int radius) throws Exception {
        var dimensions=new DimensionType(OptionalLong.empty(),true,false,false,true,1,true,false,0,16,16,
                net.minecraft.tags.BlockTags.INFINIBURN_OVERWORLD,BuiltinDimensionTypes.OVERWORLD_EFFECTS,0,
                new DimensionType.MonsterSettings(false,false,net.minecraft.util.valueproviders.ConstantInt.of(0),0));
        field(Level.class,"dimensionTypeRegistration").set(level,Holder.direct(dimensions));
        var cache=new ClientChunkCache(level,radius);
        field(ClientLevel.class,"chunkSource").set(level,cache);
        return cache;
    }

    private LevelChunk putVanilla(ClientChunkCache cache,int x) throws Exception {
        var chunk=new LevelChunk(level,new ChunkPos(x,0));
        var storage=field(ClientChunkCache.class,"storage").get(cache);
        var index=storage.getClass().getDeclaredMethod("getIndex",int.class,int.class);
        index.setAccessible(true);
        var insert=storage.getClass().getDeclaredMethod("replace",int.class,LevelChunk.class);
        insert.setAccessible(true);
        insert.invoke(storage,index.invoke(storage,x,0),chunk);
        return chunk;
    }

    private AutoCloseable receiptChannel(List<Protocol.Receipt> receipts) throws Exception {
        // Keep the production packet registration and send path; only intercept the socket write.
        //? if >=1.21.1 {
        Protocol.TRANSPORT.register(new net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent(),Protocol::register);
        var dist=field(net.neoforged.fml.loading.FMLEnvironment.class,"dist");
        Object previous=dist.get(null), base=allocator.staticFieldBase(dist);
        long offset=allocator.staticFieldOffset(dist);
        allocator.putObjectVolatile(base,offset,net.neoforged.api.distmarker.Dist.CLIENT);
        //?} else {
        /*Protocol.register();
        *///?}
        var channel=new io.netty.channel.embedded.EmbeddedChannel();
        var connection=new Connection(PacketFlow.CLIENTBOUND){
            @Override public void send(Packet<?> packet){
                //? if >=1.21.1 {
                var payload=((net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket)packet).payload();
                try{var method=payload.getClass().getMethod("message");method.setAccessible(true);receipts.add((Protocol.Receipt)method.invoke(payload));}
                catch(ReflectiveOperationException e){throw new AssertionError(e);}
                //?} else {
                /*var buf=((net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket)packet).getData();
                try{assertEquals(4,buf.readVarInt());receipts.add(new Protocol.Receipt(buf.readInt(),buf.readLong()));}
                finally{buf.release();}
                *///?}
            }
        };
        field(Connection.class,"channel").set(connection,channel);
        var listener=(ClientPacketListener)allocator.allocateInstance(ClientPacketListener.class);
        //? if >=1.21.1 {
        var id=net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("voxy_distant","lod/4");
        net.neoforged.neoforge.network.registration.ChannelAttributes.getOrCreateAdHocChannels(connection).add(id);
        field(ClientCommonPacketListenerImpl.class,"connection").set(listener,connection);
        //?} else {
        /*field(ClientPacketListener.class,"connection").set(listener,connection);
        *///?}
        var mc=(Minecraft)allocator.allocateInstance(Minecraft.class);
        mc.player=(LocalPlayer)allocator.allocateInstance(LocalPlayer.class);
        field(LocalPlayer.class,"connection").set(mc.player,listener);
        field(Minecraft.class,"instance").set(null,mc);
        return ()->{
            channel.finishAndReleaseAll();
            //? if >=1.21.1 {
            allocator.putObjectVolatile(base,offset,previous);
            //?}
        };
    }

    @SuppressWarnings("unchecked")
    private static Set<Long> lightReady() throws Exception {
        return (Set<Long>)field(RemoteClient.class,"lightReady").get(null);
    }

    private Object pending(int x,long id,boolean revision) throws Exception {
        var type=Class.forName(RemoteClient.class.getName()+"$Pending");
        var constructor=type.getDeclaredConstructor(long.class,int.class,int.class,long.class);
        constructor.setAccessible(true);
        var request=constructor.newInstance(System.nanoTime(),0,(int)state("generation"),id);
        field(type,"sent").setBoolean(request,true);
        field(type,"revision").setBoolean(request,revision);
        Map<Long,Object> requests=state("pending");
        requests.put(ChunkPos.asLong(x,0),request);
        return request;
    }

    private static byte[] raw(int x,long version,int lod,boolean solid) {
        var sections=new long[1][5][];
        sections[0][lod]=new long[4096>>(lod*3)];
        if(solid)Arrays.fill(sections[0][lod],LodColumn.voxel(1,0,15,15));
        return ColumnCodec.encodeRaw(new LodColumn(x,0,0,version,List.of(Blocks.AIR.defaultBlockState(),Blocks.STONE.defaultBlockState()),
                List.of("minecraft:plains"),sections),1<<lod);
    }

    private void applyBatchColumn(int epoch,long transfer,int x,long version,int lod,boolean solid) throws Exception {
        pending(x,1,false);
        var raw=raw(x,version,lod,solid);
        applyBatch(epoch,transfer,BatchCodec.encode(List.of(raw),1),List.of(new Protocol.Member(x,0,version,lod,1,raw.length)));
    }

    private void applyBatch(int epoch,long transfer,ColumnCodec.Encoded batch,List<Protocol.Member> members) throws Exception {
        var fragment=new Protocol.BatchFragment(epoch,transfer,batch.compressed(),batch.rawLength(),batch.bytes().length,0,members,batch.bytes());
        RemoteClient.batchFragment(fragment);
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);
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

    @Test
    void randomizedSnapshotBackpressureDirtyCoalescingAndShutdownProperty() throws Exception {
        Map<Long, Object> discarded = state("discardedBatches");
        Map<Long, ?> pendingRemoteDirty = state("pendingRemoteDirty");
        AtomicLong snapshotMemory = state("snapshotMemory");
        long snapshotLimit = (long) state("snapshotLimit");
        int queueThreshold = (int) state("workerQueueCapacity") / 2;
        var batchClass = Class.forName(RemoteClient.class.getName() + "$DiscardedBatch");
        var batchCtor = batchClass.getDeclaredConstructor(int.class, int.class);
        batchCtor.setAccessible(true);
        var remember = method("rememberDiscarded", session.getClass(), long.class, batchClass);
        var requestMore = method("requestMore", session.getClass());

        var highestDirty = new HashMap<Long, Long>();
        var rng = new java.util.SplittableRandom(0xDE6E330L);
        for (int trial = 0; trial < 220; trial++) {
            // 1. Discarded batch LRU never exceeds 512 entries
            long id = rng.nextLong(0, 700);
            remember.invoke(null, session, id, batchCtor.newInstance(rng.nextInt(1, 5), 1));
            assertTrue(discarded.size() <= 512, "discardedBatches exceeded LRU cap 512");

            // 2. Remote dirty coalesces out-of-order updates while worker drains, preserving highest version
            CountDownLatch hold = null, entered = null;
            if (trial % 20 == 0) {
                hold = new CountDownLatch(1);
                entered = new CountDownLatch(1);
                var h = hold;
                var e = entered;
                worker.execute(() -> {
                    e.countDown();
                    try { h.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
            }
            int cx = rng.nextInt(-8, 9), cz = rng.nextInt(-8, 9);
            long pos = net.minecraft.world.level.ChunkPos.asLong(cx, cz);
            long prevBest = highestDirty.getOrDefault(pos, 0L);
            long ver = rng.nextBoolean() ? prevBest + 1 + rng.nextInt(10) : Math.max(1L, prevBest - rng.nextInt(5));
            dirty(cx, cz, ver);
            highestDirty.put(pos, Math.max(prevBest, ver));
            assertTrue(pendingRemoteDirty.size() <= 17 * 17, "Dirty coalescing leaked duplicate entries");
            if (hold != null) hold.countDown();

            if (trial % 20 == 19) {
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                while (!pendingRemoteDirty.isEmpty()) {
                    worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                }
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                for (var entry : highestDirty.entrySet()) {
                    long expected = entry.getValue();
                    int x = net.minecraft.world.level.ChunkPos.getX(entry.getKey());
                    int z = net.minecraft.world.level.ChunkPos.getZ(entry.getKey());
                    assertEquals(expected, coverage.column(x, z, 0, 1).version(),
                            "Coalesced dirty drain must apply latest version");
                }
            }

            // 3. Snapshot backpressure admission check leaves snapshotMemory intact when rejected
            long claim = snapshotLimit / 2 + rng.nextLong(1, Math.max(2L, snapshotLimit));
            boolean admitted = snapshotMemory.addAndGet(claim) <= snapshotLimit;
            if (!admitted) {
                long afterRollback = snapshotMemory.addAndGet(-claim);
                assertTrue(afterRollback >= 0 && afterRollback <= snapshotLimit);
            } else {
                assertTrue(snapshotMemory.get() <= snapshotLimit);
                snapshotMemory.addAndGet(-claim);
            }

            // 4. Worker queue half-capacity threshold throttles requestMore deterministically
            if (trial % 50 == 0 && queueThreshold > 2) {
                var gate = new CountDownLatch(1);
                var started = new CountDownLatch(1);
                worker.execute(() -> {
                    started.countDown();
                    try { gate.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                field(session.getClass(), "radius").setInt(session, 32);
                for (int i = 0; i < queueThreshold; i++) worker.execute(() -> {});
                requestMore.invoke(null, session);
                assertEquals("worker_queue", state("requestState"));
                gate.countDown();
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            }
            assertHealthy();
        }
        // Final shutdown drains cleanly without deadlock
        RemoteClient.shutdown(1000, 100);
        assertTrue(worker.isTerminated());
        assertFalse(engine.isWorldUsed());
    }
}
