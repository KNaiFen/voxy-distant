package dev.voxydistant.client.objects;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import dev.voxydistant.api.client.BogeyModel;
import dev.voxydistant.api.client.BogeyModels;
import dev.voxydistant.client.RemoteClient;
import dev.voxydistant.compat.VoxyBridge;
import dev.voxydistant.compat.create.CreateClient;
import dev.voxydistant.compat.sable.SableHandoff;
import dev.voxydistant.compat.create.CreateTrackModels;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.generation.ChunkSnapshot;
import dev.voxydistant.objects.*;
import dev.voxydistant.objects.create.CarriageData;
import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.objects.sable.SubLevelData;
import me.cortex.voxy.client.VoxyClientInstance;
import me.cortex.voxy.client.config.VoxyConfig;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.gl.GlBuffer;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.service.VoxelIngestService;
import me.cortex.voxy.commonImpl.VoxyInstance;
import me.cortex.voxy.commonImpl.VoxyCommon;
import net.createmod.catnip.data.Couple;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintCache;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Holder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.IdMapper;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.phys.Vec3;
//? if >=1.21.1 {
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.LoadingModList;
//?} else {
/*import net.minecraftforge.fml.ModList;
*///?}
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import sun.misc.Unsafe;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class ClientIsolationTest {
    private static final String DIMENSION = "minecraft:overworld";
    private static final ResourceLocation OVERWORLD = ResourceLocation.tryParse(DIMENSION);
    private static final ResourceLocation NETHER = ResourceLocation.tryParse("minecraft:the_nether");
    private static final int EPOCH = 25;
    private static Unsafe allocator;
    private static Object previousModList, previousMinecraft;

    @BeforeAll static void bootstrap() throws Exception {
        previousModList = read(ModList.class, "INSTANCE", null);
        var setLoadedMods = method(ModList.class, "setLoadedMods", List.class);
        setLoadedMods.invoke(ModList.of(List.of(), List.of()), List.of());
        SharedConstants.tryDetectVersion();
        var boot = field(Bootstrap.class, "isBootstrapped");
        if (!boot.getBoolean(null)) {
            //? if >=1.21.1 {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
            //?}
            boot.setBoolean(null, true);
            BuiltInRegistries.bootStrap();
        }
        allocator = (Unsafe) read(Unsafe.class, "theUnsafe", null);
        previousMinecraft = read(Minecraft.class, "instance", null);
        set(Minecraft.class, "instance", null, allocate(Minecraft.class));
    }

    @AfterEach void clearClients() throws Exception {
        method(ObjectClient.class, "closeScene").invoke(null);
        method(ObjectClient.class, "clearWire").invoke(null);
        set(ObjectClient.class, "wireEpoch", null, 0);
        set(ObjectClient.class, "wireConnection", null, null);
        set(ObjectClient.class, "epoch", null, 0);
        TrainClient.drainRetired();
        SubLevelClient.drainRetired();
        TrackClient.drainRetired();
    }

    @AfterAll static void restore() throws Exception {
        set(Minecraft.class, "instance", null, previousMinecraft);
        set(ModList.class, "INSTANCE", null, previousModList);
    }

    @Test void armorProbeFailureIsScopedToTheVariantAndClearedOnReload() throws Exception {
        var models = (ArmorModels) read(ObjectClient.class, "armorModels", null);
        var mcWithoutLevel = allocate(Minecraft.class);
        var slot = PlayerArmor.Slot.HEAD;
        var id = ResourceLocation.tryParse("minecraft:leather_helmet");
        var dyed = new PlayerArmor.Piece(id, true, 0);
        var undyed = new PlayerArmor.Piece(id, false, 0);

        var unavailable = models.probe(mcWithoutLevel, slot, dyed);
        assertNotNull(unavailable);
        assertTrue(unavailable.layers().isEmpty());
        assertSame(unavailable, models.lookup(slot, dyed));
        assertNull(models.lookup(slot, undyed));
        ObjectClient.reloadModels();
        assertNull(models.lookup(slot, dyed));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void playerInstancesResolveTexturesAfterTheOnlyArmorProbe(boolean probeFindsGeometry) throws Exception {
        var mc = Minecraft.getInstance();
        var listener = allocate(ClientPacketListener.class);
        set(ClientPacketListener.class, "playerInfoMap", listener, Map.of());
        var localPlayer = allocate(LocalPlayer.class);
        set(LocalPlayer.class, "connection", localPlayer, listener);
        var textures = new FrameTextures();
        var view = allocate(FrameViewport.class);
        view.height = 720;
        view.projection = new Matrix4f();
        set(Viewport.class, "frustum", view, new FrustumIntersection(view.projection));
        assertFalse(view.frustum.testSphere(4, 0, 0, 1.2f));
        assertTrue(view.frustum.testSphere(4, 0, 0, 4));

        var skinOwners = new LinkedHashMap<ResourceLocation, UUID>();
        for (long i = 0; skinOwners.size() < 3; i++) {
            var uuid = new UUID(0, i);
//? if >=1.21.1 {
            skinOwners.putIfAbsent(DefaultPlayerSkin.get(uuid).texture(), uuid);
//?} else {
/*            skinOwners.putIfAbsent(DefaultPlayerSkin.getDefaultSkin(uuid), uuid);
*///?}
        }
        var owners = new ArrayList<>(skinOwners.values());
        var shared = ResourceLocation.tryParse("test:shared_armor");
        var old = new FrameTexture(21);
        textures.register(shared, old);
        textures.register(new ArrayList<>(skinOwners.keySet()).get(1), new FrameTexture(101));

        var slot = PlayerArmor.Slot.HEAD;
        var cached = new PlayerArmor.Piece(ResourceLocation.tryParse("test:cached_helmet"), false, 0);
        var missing = new PlayerArmor.Piece(ResourceLocation.tryParse("test:large_helmet"), false, 0);
        var waiting = new PlayerArmor.Piece(ResourceLocation.tryParse("test:waiting_helmet"), false, 0);
        var mesh = allocate(ObjectMesh.class);
        var meshSet = new PlayerMeshes();
        Arrays.fill((ObjectMesh[]) read(PlayerMeshes.class, "meshes", meshSet), mesh);
        var layer = new ArmorModels.Layer(0, shared, new Vector4f(1));
        var original = new ArmorModels.Appearance(List.of(layer), mesh, null);
        var shape = new ArmorModels.ShapeKey(slot, missing.itemId(), new ArmorModelExtractor.Geometry(new float[0], 4));
        var large = new ArmorModels.Appearance(List.of(layer), mesh, shape);
        var models = (ArmorModels) read(ObjectClient.class, "armorModels", null);
        var appearances = (Map<?, ?>) read(ArmorModels.class, "appearances", models);
        var key = Class.forName(ArmorModels.class.getName() + "$Key").getDeclaredConstructor(PlayerArmor.Slot.class, PlayerArmor.Piece.class);
        key.setAccessible(true);
        @SuppressWarnings("unchecked") var cache = (Map<Object, ArmorModels.Appearance>) appearances;
        cache.put(key.newInstance(slot, cached), original);

        var subscription = read(ObjectClient.class, "subscription", null);
        var uploads = read(ObjectClient.class, "textureUploads", null);
        mc.player = localPlayer;
        set(Minecraft.class, "textureManager", mc, textures);
        set(ObjectClient.class, "subscription", null, new ObjectPackets.Subscription(EPOCH, true, 64, 32, 0));
        set(ObjectClient.class, "textureUploads", null, 0);
        set(ObjectClient.class, "meshes", null, meshSet);
        try {
            var pose = new PoseTimeline.Sample(1, 10, 0, -.9, 0, 0, 0, 0, 0);
            var edge = new PoseTimeline.Sample(1, 10, 4, -.9, 0, 0, 0, 0, 0);
            var empty = PlayerArmor.Piece.EMPTY;
            method(ObjectClient.class, "applyControls", List.class).invoke(null, List.of(
                    new ObjectPackets.PlayerAdded(EPOCH, 1, owners.get(0), 1, 1, new PlayerArmor(cached, empty, empty, empty), pose),
                    new ObjectPackets.PlayerAdded(EPOCH, 2, owners.get(1), 2, 1, new PlayerArmor(missing, empty, empty, empty), edge),
                    new ObjectPackets.PlayerAdded(EPOCH, 3, owners.get(2), 3, 1, new PlayerArmor(waiting, empty, empty, empty), pose)));
            var players = map(ObjectClient.class, "players");
            for (var player : players.values()) {
                var timeline = (RelationTimeline) read(player.getClass(), "timeline", player);
                var frame = timeline.sample(10);
                set(player.getClass(), "frame", player, frame);
                set(player.getClass(), "renderedRelation", player, frame.relationVersion());
            }
            var limited = players.get(3);
            var previous = new PoseTimeline.Sample(0, 9, -1, -.9, 0, 0, 0, 0, 0);
            set(limited.getClass(), "previousDraw", limited, previous);
            set(limited.getClass(), "previousDisplayTick", limited, 9d);
            set(limited.getClass(), "walkPhase", limited, 2d);
            set(limited.getClass(), "stride", limited, .3f);

            var probes = new ArrayList<PlayerArmor.Piece>();
            assertTrue(ObjectClient.renderPlayers(mc, view, new ObjectFrustum(view.frustum,
                    me.cortex.voxy.client.iris.IrisShaderPatch.WorldCurvature.OFF), 10, true, (probedSlot, piece) -> {
                assertEquals(slot, probedSlot);
                probes.add(piece);
                cache.clear(); // A subsequent capture can evict a previously selected appearance.
                textures.register(shared, new FrameTexture(22));
                return probeFindsGeometry ? large : null;
            }));
            assertEquals(List.of(missing), probes);
            assertEquals(0, old.getId());
            var instances = (List<?>) read(ObjectClient.class, "instances", null);
            assertEquals(probeFindsGeometry ? List.of(100, 22, 101, 22) : List.of(100, 22),
                    instances.stream().map(DistantObjectRenderer.Instance.class::cast).map(DistantObjectRenderer.Instance::texture).toList());
            if (probeFindsGeometry) assertEquals(4, ((DistantObjectRenderer.Instance) instances.getLast()).x());
            assertSame(previous, read(limited.getClass(), "previousDraw", limited));
            assertEquals(9d, read(limited.getClass(), "previousDisplayTick", limited));
            assertEquals(2d, read(limited.getClass(), "walkPhase", limited));
            assertEquals(.3f, read(limited.getClass(), "stride", limited));
            assertEquals(1, textures.uploads);
            assertTrue(((List<?>) read(ObjectClient.class, "framePlayers", null)).isEmpty());
            for (var player : players.values()) {
                assertNull(read(player.getClass(), "framePose", player));
                assertTrue(Arrays.stream((Object[]) read(player.getClass(), "frameArmor", player)).allMatch(Objects::isNull));
            }
        } finally {
            set(ObjectClient.class, "meshes", null, null); // The dummy mesh has no GL allocation to free.
            set(ObjectClient.class, "subscription", null, subscription);
            set(ObjectClient.class, "textureUploads", null, uploads);
            set(Minecraft.class, "textureManager", mc, null);
            mc.player = null;
        }
    }

    @Test void captureQueuesSurviveIngestAndSavingBackpressureAndResume() throws Exception {
        assertFalse(VoxyBridge.backedUp(null));
        var engine = allocate(WorldEngine.class);
        assertFalse(VoxyBridge.backedUp(engine));

        var instance = allocate(VoxyClientInstance.class);
        var ingest = allocate(VoxelIngestService.class);
        var pending = new HashMap<>();
        var saving = new AtomicBoolean(true);
        set(WorldEngine.class, "instanceIn", engine, instance);
        set(VoxyInstance.class, "ingestService", instance, ingest);
        set(VoxyInstance.class, "savingServiceRateLimiter", instance, (BooleanSupplier) saving::get);
        set(VoxelIngestService.class, "pending", ingest, pending);

        var level = allocate(ClientLevel.class);
        set(Level.class, "dimension", level, Level.OVERWORLD);
        var cache = allocate(SnapshotCache.class);
        cache.light = new LevelLightEngine(cache, false, false);
        set(ClientLevel.class, "chunkSource", level, cache);
        var chunk = allocate(SnapshotChunk.class);
        set(ChunkAccess.class, "chunkPos", chunk, new ChunkPos(9, 9));
        var blockStates = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        var biomes = new PalettedContainer<>(new IdMapper<Holder<Biome>>(), Holder.direct(allocate(Biome.class)), PalettedContainer.Strategy.SECTION_BIOMES);
        set(ChunkAccess.class, "sections", chunk, new LevelChunkSection[] {
                new LevelChunkSection(blockStates, biomes), new LevelChunkSection(blockStates, biomes)});
        cache.chunk = chunk;

        var sessionType = Class.forName(RemoteClient.class.getName() + "$Session");
        var session = allocate(sessionType);
        var captures = new LinkedHashMap<Long, Integer>();
        var sections = new LinkedHashSet<Long>();
        var snapshots = new ConcurrentHashMap<Long, ChunkSnapshot>();
        var memory = new AtomicLong();
        var column = chunk.getPos().toLong();
        var second = SectionPos.asLong(9, 1, 9);
        captures.put(column, 0);
        sections.add(second);
        var worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>()) {
            // Stop before disk ingest and apply saving pressure immediately after the first accepted snapshot.
            @Override public void execute(Runnable task) { getQueue().add(task); if (getQueue().size() == 1) saving.set(false); }
        };
        var lightReady = (Set<?>) read(RemoteClient.class, "lightReady", null);
        @SuppressWarnings("unchecked") var ready = (Set<Long>) lightReady;
        assertTrue(ready.add(column));
        try {
            set(sessionType, "engine", session, engine);
            set(sessionType, "level", session, level);
            set(sessionType, "snapshotLimit", session, 4 * ChunkSnapshot.RESERVED_BYTES);
            set(sessionType, "worker", session, worker);
            set(sessionType, "captures", session, captures);
            set(sessionType, "sectionCaptures", session, sections);
            set(sessionType, "captureRequested", session, ConcurrentHashMap.newKeySet());
            set(sessionType, "versions", session, new ConcurrentHashMap<>(Map.of(column, 1L)));
            set(sessionType, "latestSnapshots", session, snapshots);
            set(sessionType, "snapshotMemory", session, memory);
            set(sessionType, "memory", session, new AtomicLong());
            var capture = method(RemoteClient.class, "capture", sessionType);
            var captureSection = method(RemoteClient.class, "capture", sessionType, LevelChunk.class, int.class);
            for (int i = 0; i < 512; i++) pending.put(i, i);
            assertTrue(VoxyBridge.backedUp(engine));
            capture.invoke(null, session);
            assertEquals(Map.of(column, 0), captures);
            assertEquals(Set.of(second), sections);
            assertEquals(0, memory.get());
            assertTrue(worker.getQueue().isEmpty());

            pending.remove(511);
            saving.set(false);
            assertTrue(VoxyBridge.backedUp(engine));
            capture.invoke(null, session);
            assertEquals(Map.of(column, 0), captures);
            assertEquals(Set.of(second), sections);
            assertEquals(0, memory.get());
            assertTrue(worker.getQueue().isEmpty());

            saving.set(true);
            assertFalse(VoxyBridge.backedUp(engine));
            for (int i = 0; i < 100 && !sections.isEmpty(); i++) capture.invoke(null, session);
            assertTrue(sections.isEmpty());
            assertEquals(Map.of(column, 0), captures);
            assertEquals(Set.of(second), snapshots.keySet());
            assertEquals(ChunkSnapshot.RESERVED_BYTES, memory.get());
            assertEquals(1, worker.getQueue().size());
            assertEquals(false, captureSection.invoke(null, session, chunk, 0));

            // The next owner pass sees the first snapshot finish and can capture both sections of the column.
            snapshots.clear();
            saving.set(true);
            for (int i = 0; i < 100 && !captures.isEmpty(); i++) capture.invoke(null, session);
            assertTrue(captures.isEmpty());
            assertEquals(Set.of(SectionPos.asLong(9, 0, 9), second), snapshots.keySet());
            assertEquals(3 * ChunkSnapshot.RESERVED_BYTES, memory.get());
            assertEquals(3, worker.getQueue().size());
        } finally {
            ready.remove(column);
            worker.shutdownNow();
        }
    }

    @Test void controlInboxDiscardsOnlyFailedEpochAndAcceptsNewReset() throws Exception {
        var peer = peer();
        for (int i = 0; i < 1023; i++) ObjectClient.receive(peer, new ObjectPackets.Removed(EPOCH, 1, 0));
        assertFalse(desynced());
        ObjectClient.receive(peer, new ObjectPackets.Removed(EPOCH + 1, 1, 0));
        assertFalse(desynced(), "a stale/noncurrent control does not overflow a full inbox");
        assertDoesNotThrow(() -> ObjectClient.receive(peer, new ObjectPackets.Removed(EPOCH, 1, 0)));
        assertRecovery(peer);
    }

    @Test void trackControlInboxCoalescesKeysAndDegradesOnOverflow() throws Exception {
        var peer = peer();
        for (int i = 0; i < 2048; i++)
            ObjectClient.receive(peer, new TrackPackets.Removed(EPOCH, new TrackData.CurveKey(OVERWORLD, i, i + 1), 1));
        ObjectClient.receive(peer, new TrackPackets.Removed(EPOCH, new TrackData.CurveKey(OVERWORLD, 0, 1), 2));
        assertFalse(desynced(), "replacement does not consume a slot");
        assertDoesNotThrow(() -> ObjectClient.receive(peer, new TrackPackets.Removed(EPOCH, new TrackData.CurveKey(OVERWORLD, 2048, 2049), 1)));
        assertRecovery(peer);
    }

    @Test void identityAndMissingParentQuarantineTheirEpoch() throws Exception {
        var peer = peer();
        var original = trainPose(new CarriageData.CarriageKey(UUID.randomUUID(), 1), 1);
        var replacement = trainPose(new CarriageData.CarriageKey(UUID.randomUUID(), 1), 2);
        ObjectClient.receive(peer, new TrainPackets.Added(EPOCH, 1, original));
        assertDoesNotThrow(() -> ObjectClient.receive(peer, new TrainPackets.Poses(EPOCH, List.of(new TrainPackets.PoseItem(1, replacement)))));
        assertRecovery(peer);

        var sample = new PoseTimeline.Sample(1, 1, 0, 0, 0, 0, 0, 0, 0);
        var empty = PlayerArmor.Piece.EMPTY;
        var player = new ObjectPackets.PlayerAdded(EPOCH + 1, 1, UUID.randomUUID(), 7, 1, new PlayerArmor(empty, empty, empty, empty), sample, 1, 2);
        assertDoesNotThrow(() -> ObjectClient.receive(peer, player));
        assertWireCleared(EPOCH + 1);
        ObjectClient.receive(peer, new ObjectPackets.Reset(EPOCH + 2, DIMENSION, 4, 32));
        assertFalse(desynced());
    }

    @Test void ownerTickDropsStaleTracksAndInvalidRelationWithoutLosingOtherObjects() throws Exception {
        var peer = peer();
        var level = allocate(ClientLevel.class);
        var player = allocate(LocalPlayer.class);
        var listener = allocate(ClientPacketListener.class);
        set(Level.class, "dimension", level, Level.OVERWORLD);
        set(LocalPlayer.class, "connection", player, listener);
        //? if >=1.21.1 {
        set(ClientCommonPacketListenerImpl.class, "connection", listener, peer);
        //?} else {
        /*set(ClientPacketListener.class, "connection", listener, peer);
        *///?}
        var config = CommentedConfig.inMemory();
        config.set(DistantConfig.OBJECTS.getPath(), false);
        config.set(DistantConfig.TRACKS.getPath(), false);
        //? if >=1.21.1 {
        DistantConfig.SPEC.correct(config);
        var loaded = Class.forName("net.neoforged.fml.config.LoadedConfig")
                .getDeclaredConstructor(CommentedConfig.class, java.nio.file.Path.class, ModConfig.class);
        loaded.setAccessible(true);
        DistantConfig.SPEC.acceptConfig((IConfigSpec.ILoadedConfig) loaded.newInstance(config, null, null));
        //?} else {
        /*DistantConfig.SPEC.setConfig(config);
        *///?}
        var mc = Minecraft.getInstance();
        mc.level = level;
        mc.player = player;
        try {
            // The Reset was applied on the preceding owner tick. Seed the already advertised
            // subscriptions so this test exercises only incoming traffic.
            var controls = (ArrayDeque<?>) read(ObjectClient.class, "controls", null);
            method(ObjectClient.class, "applyControls", List.class).invoke(null, List.of(controls.removeFirst()));
            set(ObjectClient.class, "connection", null, peer);
            set(ObjectClient.class, "subscription", null, new ObjectPackets.Subscription(EPOCH, false, DistantConfig.OBJECT_RADIUS.get(),
                    Math.min(32, DistantConfig.OBJECT_LIMIT.get()), 0));
            set(TrackClient.class, "subscription", null, new TrackPackets.Subscription(EPOCH, false, DistantConfig.TRACK_RADIUS.get(),
                    DistantConfig.TRACK_LIMIT.get(), DistantConfig.TRACK_CHUNK_LIMIT.get()));
            ObjectClient.receive(peer, new TrackPackets.Added(EPOCH, curve(NETHER, 4)));
            ObjectClient.receive(peer, new TrackPackets.StraightAdded(EPOCH, straight(NETHER)));
            ObjectClient.receive(peer, new TrackPackets.Added(EPOCH, curve(OVERWORLD, 4)));
            ObjectClient.receive(peer, new TrackPackets.StraightAdded(EPOCH, straight(OVERWORLD)));
            var sample = new PoseTimeline.Sample(3, 3, 0, 0, 0, 0, 0, 0, 0);
            var empty = PlayerArmor.Piece.EMPTY;
            var armor = new PlayerArmor(empty, empty, empty, empty);
            ObjectClient.receive(peer, new ObjectPackets.PlayerAdded(EPOCH, 1, UUID.randomUUID(), 6, 1, armor, sample));
            ObjectClient.receive(peer, new ObjectPackets.PlayerAdded(EPOCH, 2, UUID.randomUUID(), 7, 1, armor, sample));
            ObjectClient.receive(peer, new ObjectPackets.Relation(EPOCH, 1, 2, 0, sample, false));
            assertDoesNotThrow(ObjectClient::tick);
            assertDoesNotThrow(ObjectClient::tick); // straight updates are limited to one per tick
            assertEquals(Set.of(2), map(ObjectClient.class, "players").keySet());
            assertEquals(1L, TrackClient.diagnostics().get("trackCurves"));
            assertEquals(1, TrackClient.diagnostics().get("trackChunks"));
            assertTrue(map(ObjectClient.class, "trackControls").isEmpty());
            assertFalse(desynced());
        } finally {
            mc.player = null;
            mc.level = null;
            set(ObjectClient.class, "connection", null, null);
            set(ObjectClient.class, "level", null, null);
            //? if >=1.21.1 {
            DistantConfig.SPEC.acceptConfig(null);
            //?} else {
            /*DistantConfig.SPEC.setConfig(null);
            *///?}
        }
    }

    @Test void trainRejectsMismatchedPoseAndReturnsCreditForOutOfOrderFragments() throws Exception {
        var key = new CarriageData.CarriageKey(UUID.randomUUID(), 1);
        var original = trainPose(key, 1);
        TrainClient.reset(EPOCH);
        TrainClient.add(new TrainPackets.Added(EPOCH, 1, original), 1);
        assertDoesNotThrow(() -> TrainClient.pose(new TrainPackets.PoseItem(1, trainPose(new CarriageData.CarriageKey(UUID.randomUUID(), 1), 2)), 2));
        assertEquals(original.key().toString(), TrainClient.parents().getFirst().get("key"));

        var resource = trainResource(key);
        var fragment = new TrainPackets.ShapeChunk(EPOCH, key, 1, 11, 2, new byte[2]);
        assertDoesNotThrow(() -> TrainClient.chunk(fragment));
        assertEquals("fragment-order", read(resource.getClass(), "failure", resource));
        assertEquals(0L, TrainClient.diagnostics(1).get("trainReservedBytes"));
        assertNull(read(resource.getClass(), "encoded", resource));
        assertEquals(false, read(resource.getClass(), "requested", resource));
        assertDoesNotThrow(() -> TrainClient.chunk(fragment));
        assertEquals(0L, TrainClient.diagnostics(1).get("trainReservedBytes"));
    }

    @Test void failedAndCancelledTrainDecodesDoNotRetainAnyCredit() throws Exception {
        for (boolean cancelled : new boolean[] {false, true}) {
            var key = new CarriageData.CarriageKey(UUID.randomUUID(), 1);
            TrainClient.reset(EPOCH);
            TrainClient.add(new TrainPackets.Added(EPOCH, 1, trainPose(key, 1)), 1);
            var resource = trainResource(key);
            var future = new CompletableFuture<TrainMeshes.ShapeView>();
            if (cancelled) future.cancel(false);
            else future.completeExceptionally(new IllegalArgumentException("damaged test shape"));
            set(resource.getClass(), "decode", resource, future);
            assertDoesNotThrow(() -> TrainClient.tick(true));
            assertEquals("decode", TrainClient.diagnostics(1).get("trainFailure"));
            assertEquals(0L, TrainClient.diagnostics(1).get("trainReservedBytes"));
        }
    }

    @Test void badBogeyFactoriesCacheAnUnchargedFailure() throws Exception {
        var cache = method(TrainClient.class, "cacheBogey", BogeyModels.Entry.class);
        var throwsFactory = new BogeyModels.Entry(new BogeyModels.Key("test:throws", "test:style", "test:size"),
                () -> { throw new IllegalStateException("damaged test bogey"); });
        var invalidFactory = new BogeyModels.Entry(new BogeyModels.Key("test:invalid", "test:style", "test:size"), () -> new BogeyModel() {
            public int parts() { return 65; }
            public float radius() { return Float.NaN; }
            public BakedModel model(int part) { throw new AssertionError("invalid model must not be captured"); }
            public Pose pose(double radians) { throw new AssertionError("invalid model must not be animated"); }
        });
        for (var entry : List.of(throwsFactory, invalidFactory)) {
            var asset = (BogeyMeshes) assertDoesNotThrow(() -> cache.invoke(null, entry));
            assertSame(asset, map(TrainClient.class, "bogeyMeshes").get(entry));
            assertFalse(asset.complete());
            assertEquals("model-error", asset.failure());
            assertEquals(0, asset.bytes());
        }
        assertEquals(0L, TrainClient.diagnostics(0).get("bogeyGpuReservedBytes"));
        TrainClient.tick(true); // no live train uses them; eviction must not subtract any bytes
        assertTrue(map(TrainClient.class, "bogeyMeshes").isEmpty());
        assertEquals(0L, TrainClient.diagnostics(0).get("bogeyGpuReservedBytes"));
    }

    @Test void straightTrackCaptureBuildsFiniteFallbackNormalsAndPreservesPackedNormals() throws Exception {
        var state = Blocks.STONE.defaultBlockState();
        var capture = new CreateTrackModels.Capture(state);
        set(capture.getClass(), "quads", capture, List.of(quad(0xff000000, 0), quad(0x00810000, 0)).iterator());
        set(capture.getClass(), "layers", capture, Collections.emptyIterator());
        for (int i = 0; i < 100 && !capture.ready(); i++) capture.step();
        assertTrue(capture.ready(), capture.failure());
        var straight = CreateTrackModels.buildStraight(List.of(new TrackData.Block(2048 << 8, state)), 0, Map.of(state, capture.models()[0]));
        assertNull(straight.failure());
        var vertices = straight.chunks().getFirst();
        for (int offset = 0; offset < 96; offset += 8) {
            assertEquals(offset < 48 ? 1f : 0f, vertices[offset + 3], 0f);
            assertEquals(0f, vertices[offset + 4], 0f);
            assertEquals(offset < 48 ? 0f : -1f, vertices[offset + 5], 0f);
        }
    }

    @Test void bogeyCaptureSkipsTranslucentWithoutRenumberingPartsAndKeepsZeroPartsLegal() throws Exception {
        //? if >=1.21.1 {
        var mixedLayers = net.neoforged.neoforge.client.ChunkRenderTypeSet.of(RenderType.solid(), RenderType.translucent());
        var translucent = net.neoforged.neoforge.client.ChunkRenderTypeSet.of(RenderType.translucent());
        //?} else {
        /*var mixedLayers = net.minecraftforge.client.ChunkRenderTypeSet.of(RenderType.solid(), RenderType.translucent());
        var translucent = net.minecraftforge.client.ChunkRenderTypeSet.of(RenderType.translucent());
        *///?}
        var requested = new ArrayList<RenderType>();
        var mixedModel = (BakedModel) Proxy.newProxyInstance(BakedModel.class.getClassLoader(), new Class<?>[]{BakedModel.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getRenderTypes" -> mixedLayers;
                    case "getQuads" -> {
                        requested.add((RenderType) args[4]);
                        yield args[1] == null ? List.of(quad(0, 0)) : List.of();
                    }
                    default -> throw new AssertionError(method);
                });
        var translucentModel = (BakedModel) Proxy.newProxyInstance(BakedModel.class.getClassLoader(), new Class<?>[]{BakedModel.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getRenderTypes")) return translucent;
                    throw new AssertionError(method);
                });
        var nextPart = new AssertionError("stop before upload");
        try (var mixed = bogeyFixture(3, part -> {
            if (part == 0) return translucentModel;
            if (part == 1) return mixedModel;
            throw nextPart;
        }); var unsupported = bogeyFixture(1, part -> translucentModel); var empty = bogeyFixture(0, part -> { throw nextPart; })) {
            assertSame(nextPart, assertThrows(AssertionError.class, () -> {
                for (int i = 0; i < 100; i++) mixed.step();
            }));
            assertEquals(Collections.nCopies(7, RenderType.solid()), requested);
            var vertices = (it.unimi.dsi.fastutil.floats.FloatArrayList) read(BogeyMeshes.class, "vertices", mixed);
            assertEquals(54, vertices.size());
            for (int p = 8; p < vertices.size(); p += 9) assertEquals(1f, vertices.getFloat(p));
            assertNull(mixed.failure());
            for (int i = 0; i < 100 && unsupported.failure() == null; i++) unsupported.step();
            assertEquals("unsupported-bogey-layer", unsupported.failure());
            assertFalse(unsupported.complete());
            empty.step();
            assertTrue(empty.complete());
            assertNull(empty.failure());
        }
    }

    @Test void sableStaticCoverageDistinguishesSkippedGeometryFromInvisibleAndTranslucentLayers() throws Exception {
        var block = new SubLevelData.Block(0, 0, 0, Blocks.STONE.defaultBlockState());
        var water = new SubLevelData.Block(1, 0, 0, Blocks.WATER.defaultBlockState());
        var meshes = new SubLevelMeshes(new SubLevelData.Shape(UUID.randomUUID(), 1, 0, 0, 0, List.of(block, water)), false);
        var quadType = Class.forName(SubLevelMeshes.class.getName() + "$Quad");
        var constructor = quadType.getDeclaredConstructor(BakedQuad.class, Direction.class);
        constructor.setAccessible(true);
        var emit = method(SubLevelMeshes.class, "emitQuad", VirtualShapeLevel.class, quadType);
        try (meshes) {
            set(SubLevelMeshes.class, "block", meshes, block);
            emit.invoke(meshes, null, constructor.newInstance(quad(0, 0), null));
            assertTrue(meshes.coversStaticLayers());
            method(SubLevelMeshes.class, "beginBlock", VirtualShapeLevel.class, AbstractRenderPipeline.class, SubLevelData.Block.class)
                    .invoke(meshes, null, null, water);
            assertTrue(meshes.coversStaticLayers());
            var collect = method(SubLevelMeshes.class, "collectQuad");
            set(SubLevelMeshes.class, "building", meshes, new ArrayList<>());
            set(SubLevelMeshes.class, "layers", meshes, List.of(RenderType.translucent()).iterator());
            collect.invoke(meshes);
            collect.invoke(meshes);
            assertTrue(meshes.coversStaticLayers());
            set(SubLevelMeshes.class, "block", meshes, block);
            emit.invoke(meshes, null, constructor.newInstance(quad(0, Float.NaN), null));
            assertFalse(meshes.coversStaticLayers());
        }
    }

    private static BogeyMeshes bogeyFixture(int count, java.util.function.IntFunction<BakedModel> model) {
        return new BogeyMeshes(new BogeyModels.Entry(new BogeyModels.Key("test:type", "test:style", "test:size"), () -> new BogeyModel() {
            public int parts() { return count; }
            public float radius() { return 1; }
            public BakedModel model(int part) { return model.apply(part); }
            public Pose pose(double radians) { throw new AssertionError("capture must not animate"); }
        }));
    }

    private static BakedQuad quad(int normal, float u) {
        int[] vertices = new int[32];
        for (int i = 0; i < vertices.length; i += 8) {
            vertices[i + 3] = -1;
            vertices[i + 4] = Float.floatToRawIntBits(u);
            vertices[i + 7] = normal;
        }
        return new BakedQuad(vertices, -1, Direction.EAST, null, true);
    }

    @Test void trackTickReturnsOnlyTheFailedBuildsCpuAndGpuReservations() throws Exception {
        var bad = curve(OVERWORLD, 0);
        var overBudget = curve(OVERWORLD, 1);
        var good = curve(OVERWORLD, 2);
        for (var track : List.of(bad, overBudget, good)) TrackClient.add(new TrackPackets.Added(EPOCH, track));
        var entries = map(TrackClient.class, "entries");
        attachBuild(entries.get(bad.key()), CompletableFuture.failedFuture(new IllegalStateException("damaged test track")));
        attachBuild(entries.get(overBudget.key()), CompletableFuture.completedFuture(new CreateTrackModels.Built(List.of(), 196, 1, 0, null, 0, 0)));
        attachBuild(entries.get(good.key()), CompletableFuture.completedFuture(new CreateTrackModels.Built(List.of(), 96, 1, 0, null, 0, 0)));
        for (var entry : entries.values()) set(entry.getClass(), "buildTemplates", entry, List.of());
        set(TrackClient.class, "pending", null, 3);
        set(TrackClient.class, "cpuReserved", null, 3 * 256L);
        set(TrackClient.class, "gpuReserved", null, 3 * 128L);
        assertDoesNotThrow(() -> TrackClient.tick(false));
        assertEquals("build", read(entries.get(bad.key()).getClass(), "failure", entries.get(bad.key())));
        assertEquals("gpu-budget", read(entries.get(overBudget.key()).getClass(), "failure", entries.get(overBudget.key())));
        for (var track : List.of(bad, overBudget)) {
            var entry = entries.get(track.key());
            assertNull(read(entry.getClass(), "built", entry));
            assertNull(read(entry.getClass(), "future", entry));
            assertEquals(0L, read(entry.getClass(), "cpuReserved", entry));
            assertEquals(0L, read(entry.getClass(), "gpuReserved", entry));
        }
        assertEquals(96L, TrackClient.diagnostics().get("trackCpuReserved"));
        assertEquals(96L, TrackClient.diagnostics().get("trackGpuReserved"));
        TrackClient.close();
        assertEquals(0L, TrackClient.diagnostics().get("trackCpuReserved"));
        assertEquals(0L, TrackClient.diagnostics().get("trackGpuReserved"));
    }

    @Test void trackResidencyReclaimsAcrossFramesIncludingVanillaOwnedMeshes() throws Exception {
        var entries = map(TrackClient.class, "entries");
        var candidates = new ArrayList<Object>();
        long now = 6_000_000_000L, limit = 64L << 20;
        for (int i = 0; i < 12; i++) {
            var track = curve(OVERWORLD, i * 2);
            TrackClient.add(new TrackPackets.Added(EPOCH, track));
            var entry = entries.get(track.key());
            var type = entry.getClass();
            set(type, "ready", entry, true);
            set(type, "gpuReserved", entry, i == 0 ? limit - 11 : 1L);
            if (i == 0) set(type, "demanded", entry, true);
            if (i == 1) set(type, "lastDraw", entry, now - 1);
            if (i == 2) set(type, "near", entry, true);
            candidates.add(entry);
        }
        set(TrackClient.class, "gpuReserved", null, limit);
        var reclaim = method(TrackClient.class, "reclaim", long.class, long.class);
        set(TrackClient.class, "residencyChecked", null, 0);
        reclaim.invoke(null, 9L, now);
        assertEquals(limit - 6, TrackClient.diagnostics().get("trackGpuReserved"));
        set(TrackClient.class, "residencyChecked", null, 0);
        reclaim.invoke(null, 9L, now);
        assertEquals(limit - 9, TrackClient.diagnostics().get("trackGpuReserved"));
        var type = candidates.getFirst().getClass();
        assertEquals(false, read(type, "sleeping", candidates.get(0)));
        assertEquals(false, read(type, "sleeping", candidates.get(1)));
        assertEquals(true, read(type, "sleeping", candidates.get(2)));
        assertEquals(false, read(type, "sleeping", candidates.getLast()));
    }

    @Test void fullTemplateTablesEvictUnreferencedKeysAndRetainOldGenerationUntilTheWorkerDrains() throws Exception {
        var states = BuiltInRegistries.BLOCK.stream().limit(66).map(Block::defaultBlockState).toList();
        var section = new TrackData.StraightChunk(new TrackData.ChunkKey(OVERWORLD, 7, 7), 1,
                List.of(new TrackData.Block(2048 << 8, states.get(0))), 0);
        TrackClient.add(new TrackPackets.StraightAdded(EPOCH, section));
        var entries = map(TrackClient.class, "entries");
        var target = entries.values().iterator().next();
        var type = target.getClass();
        var templateType = Class.forName(TrackClient.class.getName() + "$Template");
        var constructor = templateType.getDeclaredConstructor(CreateTrackModels.Capture.class);
        constructor.setAccessible(true);
        var templates = map(TrackClient.class, "templates");
        for (int i = 0; i < 16; i++)
            templates.put(ResourceLocation.tryParse("test:curve_" + i), constructor.newInstance(allocate(CreateTrackModels.Capture.class)));
        for (int i = 0; i < 64; i++)
            templates.put(states.get(i), constructor.newInstance(allocate(CreateTrackModels.Capture.class)));
        set(TrackClient.class, "curveTemplates", null, 16);
        set(TrackClient.class, "straightTemplates", null, 64);
        var pinnedStraight = templates.get(states.get(1));
        var curveKey = ResourceLocation.tryParse("test:curve_0");
        var pinnedCurve = templates.get(curveKey);
        set(templateType, "users", pinnedStraight, 1);
        set(templateType, "users", pinnedCurve, 1);
        var evict = method(TrackClient.class, "evictTemplate", boolean.class, type);
        assertEquals(true, evict.invoke(null, false, target));
        assertTrue(templates.containsKey(states.get(0)));
        assertTrue(templates.containsKey(states.get(1)));
        assertFalse(templates.containsKey(states.get(2)));
        assertEquals(true, evict.invoke(null, true, target));
        assertTrue(templates.containsKey(curveKey));
        assertEquals(78, TrackClient.diagnostics().get("trackTemplates"));

        var track = curve(OVERWORLD, 0);
        TrackClient.add(new TrackPackets.Added(EPOCH, track));
        var curveEntry = entries.get(track.key());
        var future = new CompletableFuture<CreateTrackModels.Built>();
        var curveFuture = new CompletableFuture<CreateTrackModels.Built>();
        set(type, "future", target, future);
        set(type, "future", curveEntry, curveFuture);
        set(type, "buildTemplates", target, List.of(pinnedStraight));
        set(type, "buildTemplates", curveEntry, List.of(pinnedCurve));
        set(TrackClient.class, "pending", null, 2);
        TrackClient.reload();
        assertTrue(templates.isEmpty());
        assertEquals(2, TrackClient.diagnostics().get("trackTemplates"));
        TrackClient.drainRetired();
        assertEquals(2, TrackClient.diagnostics().get("trackTemplates"));
        future.cancel(false);
        curveFuture.cancel(false);
        TrackClient.drainRetired();
        assertEquals(0, TrackClient.diagnostics().get("trackTemplates"));
    }

    @Test void oversizedStraightDoesNotHoldCaptureAndCompletedUploadGetsTheNextFrame() throws Exception {
        var states = BuiltInRegistries.BLOCK.stream().limit(65).map(Block::defaultBlockState).toList();
        var blocks = new ArrayList<TrackData.Block>();
        for (int i = 0; i < states.size(); i++) blocks.add(new TrackData.Block((2048 << 8) + i, states.get(i)));
        TrackClient.add(new TrackPackets.StraightAdded(EPOCH,
                new TrackData.StraightChunk(new TrackData.ChunkKey(OVERWORLD, 8, 8), 1, blocks, 0)));
        var entries = map(TrackClient.class, "entries");
        var oversized = entries.values().iterator().next();
        var type = oversized.getClass();
        assertEquals("track-template-capacity", read(type, "failure", oversized));
        var capture = curve(OVERWORLD, 0);
        var built = curve(OVERWORLD, 2);
        TrackClient.add(new TrackPackets.Added(EPOCH, capture));
        TrackClient.add(new TrackPackets.Added(EPOCH, built));
        var capturing = entries.get(capture.key());
        var upload = entries.get(built.key());
        set(type, "demanded", capturing, true);
        set(type, "demanded", upload, true);
        set(type, "built", upload, new CreateTrackModels.Built(List.of(new float[]{Float.NaN}), 4, 1, 0, null, 1, 0));
        set(TrackClient.class, "uploadFirst", null, true);
        assertEquals(true, method(TrackClient.class, "renderWork", boolean.class, long.class).invoke(null, true, 1L));
        assertEquals("mesh-upload", read(type, "failure", upload)); // Reached upload without a GL context.
        assertNull(read(type, "failure", capturing));
    }

    @Test void sublevelRejectsOverflowingFragmentAndReturnsCreditOnce() throws Exception {
        var id = UUID.randomUUID();
        var resource = subResource(id);
        set(resource.getClass(), "request", resource, 11L);
        set(resource.getClass(), "offer", resource, new SubLevelPackets.ShapeOffer(EPOCH, id, 1, 11, false, 4, 4, 1));
        set(resource.getClass(), "encoded", resource, new byte[4]);
        set(resource.getClass(), "receiveBytes", resource, 123L);
        set(SubLevelClient.class, "reserved", null, 123L);
        var badFragment = new SubLevelPackets.ShapeChunk(EPOCH, id, 1, 11, 0, new byte[5]);
        assertDoesNotThrow(() -> SubLevelClient.chunk(badFragment));
        assertEquals("fragment-order", read(resource.getClass(), "failure", resource));
        assertNull(read(resource.getClass(), "encoded", resource));
        assertEquals(0L, read(resource.getClass(), "request", resource));
        assertDoesNotThrow(() -> SubLevelClient.chunk(badFragment));
        assertEquals(0L, SubLevelClient.diagnostics(0).get("subLevelReceiveBytes"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void trainAndSableKeepOneSharedFallbackAcrossSkippedVersionsUntilActualSwap(boolean sable) throws Exception {
        var fixture = new ShapeFixture(sable);
        fixture.add(1, 1);
        fixture.add(2, 1);
        var old = fixture.resource(1, true);
        var oldMeshes = fixture.meshes(old);
        oldMeshes.add(allocate(ObjectMesh.class));
        try {
            assertSame(old, fixture.select(1));
            assertSame(old, fixture.select(2));
            long initialHistory = fixture.history(1), sharedHistory = fixture.history(2);
            fixture.update(1, 2, 2);
            fixture.update(1, 3, 3);
            var latest = fixture.resource(3, false);
            fixture.tick();
            assertEquals(2, map(fixture.owner, "resources").size());
            assertSame(old, fixture.select(1));
            assertEquals(initialHistory, fixture.history(1));

            fixture.complete(latest);
            // An empty successful result ends the old draw; a train may still have a separate bogey.
            assertSame(sable ? null : latest, fixture.select(1));
            assertNull(read(fixture.object(1).getClass(), "selected", fixture.object(1)));
            assertNotEquals(initialHistory, fixture.history(1));
            assertSame(old, fixture.select(2));
            assertEquals(sharedHistory, fixture.history(2));
            fixture.tick();
            assertEquals(2, map(fixture.owner, "resources").size());

            fixture.update(1, 4, 4);
            var replacement = fixture.resource(4, true);
            var newMeshes = fixture.meshes(replacement);
            newMeshes.add(allocate(ObjectMesh.class));
            try {
                long before = fixture.history(1);
                assertSame(replacement, fixture.select(1));
                assertNotEquals(before, fixture.history(1));
            } finally { newMeshes.clear(); }
            fixture.remove(1);
            fixture.add(1, 5);
            fixture.resource(5, false);
            assertNull(fixture.select(1));
            if (!sable) {
                fixture.update(2, 0, 5);
                assertNull(fixture.select(2));
                assertNotEquals(sharedHistory, fixture.history(2));
            }
        } finally { oldMeshes.clear(); }
        fixture.remove(2);
        fixture.tick();
        assertEquals(1, map(fixture.owner, "resources").size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void trainAndSableReclaimOnlyFallbacksUnderReceiveOrGpuPressure(boolean sable) throws Exception {
        var fixture = new ShapeFixture(sable);
        fixture.add(1, 3);
        fixture.add(2, 1);
        fixture.add(3, 4);
        var target1 = fixture.resource(1, true);
        var cpuFallback = fixture.resource(2, true);
        var target3 = fixture.resource(3, false);
        var target4 = fixture.resource(4, true);
        String gpuBytes = sable ? "gpuBytes" : "gpuReserved";
        String receiveBytes = sable ? "receiveBytes" : "reserved";
        String gpuTotal = sable ? "gpu" : "gpuReservation";
        String receiveTotal = sable ? "reserved" : "reservation";
        long mib = 1L << 20;
        set(target1.getClass(), gpuBytes, target1, 16 * mib);
        set(target4.getClass(), gpuBytes, target4, 16 * mib);
        set(cpuFallback.getClass(), gpuBytes, cpuFallback, 16 * mib);
        set(cpuFallback.getClass(), receiveBytes, cpuFallback, 10 * mib);
        set(target1.getClass(), receiveBytes, target1, 54 * mib);
        set(fixture.owner, receiveTotal, null, 64 * mib);
        set(fixture.owner, gpuTotal, null, 48 * mib);
        var targets = method(fixture.owner, "targets");

        var fallbackMeshes = fixture.meshes(cpuFallback);
        var dummy = allocate(ObjectMesh.class);
        fallbackMeshes.add(dummy);
        var submitted = (List<?>) read(ObjectClient.class, "retiredShapeMeshes", null);
        set(ObjectClient.class, "submitted", null, true);
        try {
            method(fixture.owner, "reclaimReceive", long.class, Set.class).invoke(null, 8 * mib, targets.invoke(null));
            assertFalse(map(fixture.owner, "resources").containsValue(cpuFallback));
            assertTrue(map(fixture.owner, "resources").containsValue(target1));
            assertEquals(54 * mib, read(fixture.owner, receiveTotal, null));
            assertEquals(48 * mib, read(fixture.owner, gpuTotal, null));
            assertTrue(fallbackMeshes.isEmpty());
            assertEquals(1, submitted.size());
            var pending = submitted.getFirst();
            assertEquals(List.of(dummy), read(pending.getClass(), "meshes", pending));
        } finally {
            for (var pending : submitted) ((List<?>) read(pending.getClass(), "meshes", pending)).clear(); // No GL context.
            method(ObjectClient.class, "clearDraws").invoke(null);
        }
        assertEquals(32 * mib, read(fixture.owner, gpuTotal, null));

        var gpuFallback1 = fixture.resource(5, true);
        var gpuFallback2 = fixture.resource(6, true);
        set(gpuFallback1.getClass(), gpuBytes, gpuFallback1, 16 * mib);
        set(gpuFallback2.getClass(), gpuBytes, gpuFallback2, 16 * mib);
        set(fixture.owner, gpuTotal, null, 64 * mib);
        assertSame(target3, method(fixture.owner, "captureCandidate").invoke(null));
        var resources = map(fixture.owner, "resources");
        assertFalse(resources.containsValue(gpuFallback1));
        assertTrue(resources.containsValue(gpuFallback2));
        assertTrue(resources.containsValue(target1));
        assertTrue(resources.containsValue(target4));
        assertEquals(48 * mib, read(fixture.owner, gpuTotal, null));
    }

    private static final class ShapeFixture {
        final boolean sable;
        final Class<?> owner;
        final UUID id = UUID.randomUUID();
        final CarriageData.CarriageKey carriage = new CarriageData.CarriageKey(id, 1);
        ShapeFixture(boolean sable) { this.sable = sable; owner = sable ? SubLevelClient.class : TrainClient.class; }
        SubLevelData.Pose subPose(int version, long tick) {
            return new SubLevelData.Pose(new SubLevelData.Key(id, DIMENSION), tick, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 5, version, false);
        }
        CarriageData.Pose trainPose(int version, long tick) {
            return new CarriageData.Pose(new CarriageData.Key(carriage, DIMENSION), tick, 0, 0, 0, 0, 0, 0,
                    Integer.MIN_VALUE, Integer.MAX_VALUE, -1, null, version);
        }
        void add(int handle, int version) {
            if (sable) SubLevelClient.add(new SubLevelPackets.Added(EPOCH, handle, subPose(version, 1)), 1);
            else TrainClient.add(new TrainPackets.Added(EPOCH, handle, trainPose(version, 1)), 1);
        }
        void update(int handle, int version, long tick) {
            if (sable) assertTrue(SubLevelClient.pose(new SubLevelPackets.PoseItem(handle, subPose(version, tick)), tick));
            else TrainClient.pose(new TrainPackets.PoseItem(handle, trainPose(version, tick)), tick);
        }
        void remove(int handle) { if (sable) SubLevelClient.remove(handle); else TrainClient.remove(handle); }
        void tick() { if (sable) SubLevelClient.tick(true); else TrainClient.tick(true); }
        Object object(int handle) throws Exception { return map(owner, sable ? "vehicles" : "trains").get(handle); }
        Object select(int handle) throws Exception {
            var object = object(handle);
            var type = object.getClass();
            if (!sable) return method(type, "selectShape").invoke(object);
            var target = method(type, "target");
            return method(type, "selectShape", target.getReturnType()).invoke(object, target.invoke(object));
        }
        long history(int handle) throws Exception {
            return sable ? ((SableHandoff.Ownership) read(object(handle).getClass(), "owner", object(handle))).history()
                    : TrainClient.parentHistory(handle);
        }
        Object resource(int version, boolean complete) throws Exception {
            var resource = addResource(owner, sable ? "Key" : "ShapeKey", sable ? UUID.class : CarriageData.CarriageKey.class,
                    sable ? id : carriage, version);
            if (sable) {
                set(resource.getClass(), "request", resource, 1L);
                set(resource.getClass(), "shape", resource, new SubLevelData.Shape(id, version, 10 * version, 0, 0, List.of()));
            } else {
                set(resource.getClass(), "requested", resource, true);
                set(resource.getClass(), "shape", resource, new TrainMeshes.ShapeView(new CarriageData.Shape(carriage, version, List.of(), 0)));
            }
            if (complete) complete(resource);
            return resource;
        }
        void complete(Object resource) throws Exception {
            var shape = read(resource.getClass(), "shape", resource);
            Object meshes = sable ? new SubLevelMeshes((SubLevelData.Shape) shape, false) : new TrainMeshes((TrainMeshes.ShapeView) shape);
            set(meshes.getClass(), "complete", meshes, true);
            set(resource.getClass(), "meshes", resource, meshes);
        }
        List<ObjectMesh> meshes(Object resource) throws Exception {
            var meshes = read(resource.getClass(), "meshes", resource);
            return sable ? ((SubLevelMeshes) meshes).meshes() : ((TrainMeshes) meshes).meshes();
        }
    }

    @Test void sableSuppressesOnlyMeshedLayersAndClearsDrawsAfterLookupFailure() throws Exception {
        var originalFactory = read(VoxyCommon.class, "FACTORY", null);
        var originalConfig = VoxyConfig.CONFIG;
        var draws = (SableHandoff.Draws) read(SubLevelClient.class, "draws", null);
        var id = UUID.randomUUID();
        try {
            set(VoxyCommon.class, "FACTORY", null, (VoxyCommon.IInstanceFactory) () -> null);
            VoxyConfig.CONFIG = new VoxyConfig();
            draws.publish(Set.of(id), ObjectClient.localTick());
            for (var layer : List.of(RenderType.solid(), RenderType.cutout(), RenderType.cutoutMipped()))
                assertTrue(SubLevelClient.isVanillaRenderDataSuppressed(id, layer, value -> UUID.class.cast(value)));
            assertFalse(SubLevelClient.isVanillaRenderDataSuppressed(id, RenderType.translucent(), value -> {
                throw new AssertionError("translucent must not query the Sable bridge");
            }));
            assertFalse(draws.empty());
            assertFalse(SubLevelClient.isVanillaRenderDataSuppressed(id, RenderType.solid(), value -> {
                throw new IllegalStateException("test gate");
            }));
            assertTrue(draws.empty());
            draws.publish(Set.of(id), ObjectClient.localTick());
            assertFalse(SubLevelClient.isVanillaRenderDataSuppressed(id, RenderType.solid(), value -> {
                throw new NoSuchMethodError("test gate linkage");
            }));
            assertTrue(draws.empty());
        } finally {
            set(VoxyCommon.class, "FACTORY", null, originalFactory);
            VoxyConfig.CONFIG = originalConfig;
        }
    }

    @Test void sableRenderReturnsWithoutDiscardingOtherObjectStateAfterBridgeFailure() throws Exception {
        var id = UUID.randomUUID();
        var pose = new SubLevelData.Pose(new SubLevelData.Key(id, DIMENSION), 1, 0, 0, 0, 0, 0, 0, 1,
                0, 0, 0, 1, 1, false);
        SubLevelClient.add(new SubLevelPackets.Added(EPOCH, 1, pose), 1);
        var draws = (SableHandoff.Draws) read(SubLevelClient.class, "draws", null);
        for (var error : List.of(new IllegalStateException("test bridge"), new NoSuchMethodError("test bridge"))) {
            draws.publish(Set.of(id), ObjectClient.localTick());
            assertFalse(SubLevelClient.render(null, null, 1, 1, List.of(), false, level -> {
                if (error instanceof RuntimeException e) throw e;
                throw (LinkageError) error;
            }));
            assertTrue(draws.empty());
            assertEquals(1, SubLevelClient.diagnostics(1).get("subLevels"));
        }
    }

    @Test void offlineBlockEntityCaptureIsolatesLinkageButPropagatesOtherErrors() throws Exception {
        var id = UUID.randomUUID();
        var block = new SubLevelData.Block(0, 0, 0, Blocks.STONE.defaultBlockState());
        try (var mesh = new SubLevelMeshes(new SubLevelData.Shape(id, 1, 0, 0, 0, List.of(block)), false)) {
            var create = method(SubLevelMeshes.class, "createEntity", VirtualShapeLevel.class, SubLevelData.Block.class, EntityBlock.class);
            EntityBlock broken = (pos, state) -> { throw new NoSuchMethodError("test block entity"); };
            assertDoesNotThrow(() -> create.invoke(mesh, null, block, broken));
            var fatal = new OutOfMemoryError("test block entity");
            EntityBlock fatalFactory = (pos, state) -> { throw fatal; };
            assertSame(fatal, assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> create.invoke(mesh, null, block, fatalFactory)).getCause());
        }
    }

    @Test void offlineSablePlotRestoresAbsoluteEntityLinksAndKeepsGeometryAndSamplingLocal() throws Exception {
        var client = allocate(ClientLevel.class);
        var lookup = VanillaRegistries.createLookup();
        var dimensions = copyRegistry(lookup, Registries.DIMENSION_TYPE);
        set(Level.class, "registryAccess", client, new RegistryAccess.ImmutableRegistryAccess(List.of(dimensions,
                copyRegistry(lookup, Registries.BIOME), copyRegistry(lookup, Registries.DAMAGE_TYPE))));
        set(Level.class, "dimensionTypeRegistration", client, dimensions.getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD));
        set(Level.class, "dimension", client, Level.OVERWORLD);
        set(ClientLevel.class, "clientLevelData", client, new ClientLevel.ClientLevelData(Difficulty.NORMAL, false, false));
        ColorResolver resolver = (biome, x, z) -> fail("expected the client tint cache");
        var samples = new ArrayList<BlockPos>();
        var caches = new it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap<ColorResolver, BlockTintCache>();
        caches.put(resolver, new BlockTintCache(pos -> { samples.add(pos.immutable()); return 0x123456; }));
        set(ClientLevel.class, "tintCaches", client, caches);
        var virtual = VirtualShapeLevel.of(client);

        var origin = new BlockPos(20_000_000, 64, -12_000_000);
        var local = new BlockPos(2, -3, 4);
        var plot = origin.offset(local);
        var chest = Blocks.CHEST.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        var first = new SubLevelData.Block(2, -3, 4, chest);
        var second = new SubLevelData.Block(3, -3, 4, chest);
        var solid = new SubLevelData.Block(4, -3, 4, stone);
        var nbt = new CompoundTag();
        nbt.putIntArray("partner", new int[]{plot.getX() + 1, plot.getY(), plot.getZ()});
        var tag = new SubLevelData.BlockEntityTag(2, -3, 4, nbt);
        var shape = new SubLevelData.Shape(UUID.randomUUID(), 1, origin.getX(), origin.getY(), origin.getZ(),
                List.of(first, second, solid), List.of(new SubLevelData.LightEmitter(2, -3, 4, 9)), List.of(tag), List.of());

        class LinkedChest extends BlockEntity {
            BlockPos partner;
            LinkedChest(BlockPos pos, BlockState state) { super(BlockEntityType.CHEST, pos, state); }
            //? if >=1.21.1 {
            @Override public void handleUpdateTag(CompoundTag update, HolderLookup.Provider registries) {
            //?} else {
            /*@Override public void handleUpdateTag(CompoundTag update) {
            *///?}
                var coords = update.getIntArray("partner");
                partner = new BlockPos(coords[0], coords[1], coords[2]);
            }
        }
        EntityBlock factory = (pos, state) -> {
            assertFalse(pos instanceof BlockPos.MutableBlockPos);
            return new LinkedChest(pos, state);
        };
        try (var mesh = new SubLevelMeshes(shape, false)) {
            var view = (SubLevelMeshes.ShapeView) read(SubLevelMeshes.class, "view", mesh);
            var light = (SubLevelLighting) read(SubLevelMeshes.class, "lighting", mesh);
            virtual.attach(view, light);
            var emitter = shape.emitters().getFirst();
            view.emission.put(emitter.pos(), (byte) emitter.emission());
            var states = shapeStates(view);
            for (var item : shape.blocks()) states.put(item.pos(), item.state());
            var create = method(SubLevelMeshes.class, "createEntity", VirtualShapeLevel.class, SubLevelData.Block.class, EntityBlock.class);
            create.invoke(mesh, virtual, first, factory);
            create.invoke(mesh, virtual, second, factory);
            var entity = (LinkedChest) virtual.getBlockEntity(plot);
            method(SubLevelMeshes.class, "restoreTag", VirtualShapeLevel.class, BlockEntity.class, SubLevelData.BlockEntityTag.class)
                    .invoke(mesh, virtual, entity, tag);
            assertEquals(plot, entity.getBlockPos());
            assertEquals(plot.east(), virtual.getBlockEntity(plot.east()).getBlockPos());
            assertSame(virtual.getBlockEntity(plot.east()), entity.getLevel().getBlockEntity(entity.partner));
            assertSame(chest, virtual.getBlockState(plot));
            assertEquals(9, view.getEmission(plot));
            //? if >=1.21.1
            assertEquals(9, virtual.getAuxLightManager(new ChunkPos(plot)).getLightAt(plot));
            for (var outside : List.of(local, plot.east(1 << 26), plot.above(1 << 12), plot.south(1 << 26),
                    new BlockPos(Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE))) {
                assertTrue(virtual.getBlockState(outside).isAir());
                assertNull(virtual.getBlockEntity(outside));
                assertEquals(0, view.getEmission(outside));
                //? if >=1.21.1
                assertEquals(0, virtual.getAuxLightManager(new ChunkPos(outside)).getLightAt(outside));
            }
            light.seed(local, 9);
            assertTrue(light.step(virtual, Long.MAX_VALUE));
            assertEquals(9, virtual.getBrightness(LightLayer.BLOCK, plot));
            assertEquals(0x123456, virtual.getBlockTint(plot, resolver));

            set(SubLevelMeshes.class, "block", mesh, solid);
            method(SubLevelMeshes.class, "setBlockPositions", SubLevelData.Block.class).invoke(mesh, solid);
            var quadType = Class.forName(SubLevelMeshes.class.getName() + "$Quad");
            var quadCtor = quadType.getDeclaredConstructor(BakedQuad.class, Direction.class);
            quadCtor.setAccessible(true);
            var quad = quad(0, 0);
            quad.getVertices()[0] = Float.floatToRawIntBits(.25f);
            method(SubLevelMeshes.class, "emitQuad", VirtualShapeLevel.class, quadType).invoke(mesh, virtual, quadCtor.newInstance(quad, null));
            var staging = (ByteBuffer) read(SubLevelMeshes.class, "staging", mesh);
            assertTrue(staging.position() > 0);
            assertEquals(4.25f, staging.getFloat(0));
            assertEquals(-3f, staging.getFloat(4));
            assertEquals(4f, staging.getFloat(8));

            float halfAngle = (float) Math.sqrt(.5);
            var child = new SubLevelData.SubContraption(4, -3, 8, 0, halfAngle, 0, halfAngle,
                    List.of(first), List.of(), List.of());
            var childView = new SubLevelMeshes.ShapeView(child);
            shapeStates(childView).put(first.pos(), chest);
            var childLocal = new BlockPos(2, -3, 4);
            var parentLocal = new BlockPos(8, -6, 5);
            light.seed(parentLocal, 12);
            virtual.attach(childView, light);
            assertSame(chest, virtual.getBlockState(childLocal));
            assertTrue(virtual.getBlockState(plot).isAir());
            assertEquals(12, virtual.getBrightness(LightLayer.BLOCK, childLocal));
            assertEquals(0x123456, virtual.getBlockTint(childLocal, resolver));
            assertEquals(List.of(local, parentLocal), samples);
        } finally { virtual.detach(); VirtualShapeLevel.clearCache(); }
    }

    private static <T> Registry<T> copyRegistry(HolderLookup.Provider lookup, ResourceKey<? extends Registry<T>> key) {
        var registry = new MappedRegistry<T>(key, com.mojang.serialization.Lifecycle.stable());
        lookup.lookupOrThrow(key).listElements().forEach(holder -> Registry.register(registry, holder.key(), holder.value()));
        return registry.freeze();
    }

    @SuppressWarnings("unchecked")
    private static it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<BlockState> shapeStates(SubLevelMeshes.ShapeView view) throws Exception {
        return (it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<BlockState>) read(SubLevelMeshes.ShapeView.class, "states", view);
    }

    @Test void createMissingCarriageAndBogeyFallBack() throws Exception {
        var entity = allocate(CarriageContraptionEntity.class);
        var sampled = new PoseTimeline.Sample(1, 1, 0, 0, 0, 0, 0, 0, 0);
        assertSame(sampled, CreateClient.pose(null, sampled, 0));
        assertNull(CreateClient.bogey(entity, 0, 0));
        var carriage = allocate(Carriage.class);
        carriage.bogeys = Couple.create(null, null);
        set(CarriageContraptionEntity.class, "carriage", entity, carriage);
        assertNull(CreateClient.bogey(entity, 0, 0));
        assertNull(CreateClient.bogey(entity, 1, 0));
    }

    @Test void trainIsolatesBogeyFactoryLinkageFailure() throws Exception {
        var entry = new BogeyModels.Entry(new BogeyModels.Key("test:linkage", "test:style", "test:size"),
                () -> { throw new NoSuchMethodError("test Create API change"); });
        var cache = method(TrainClient.class, "cacheBogey", BogeyModels.Entry.class);
        var asset = (BogeyMeshes) cache.invoke(null, entry);
        assertEquals("model-error", asset.failure());
        assertEquals(0L, TrainClient.diagnostics(0).get("bogeyGpuReservedBytes"));
    }

    @Test void sublevelDropsEntireBerTriangleWithNonFinitePositionOrUv() throws Exception {
        var id = UUID.randomUUID();
        var block = new SubLevelData.Block(0, 0, 0, Blocks.AIR.defaultBlockState());
        var mesh = new SubLevelMeshes(new SubLevelData.Shape(id, 1, 0, 0, 0, List.of(block)), false);
        set(SubLevelMeshes.class, "block", mesh, block);
        var good = new SubLevelBerCapture.Vertex(0, 0, 0, 0, 1, 0, 0, 0, -1, 0);
        var badPos = new SubLevelBerCapture.Vertex(Float.NaN, 0, 0, 0, 1, 0, 0, 0, -1, 0);
        var badUv = new SubLevelBerCapture.Vertex(0, 0, 0, 0, 1, 0, 0, Float.POSITIVE_INFINITY, -1, 0);
        set(SubLevelMeshes.class, "ber", mesh, List.of(good, badPos, good, good, good, badUv, good, good, good));
        var emit = method(SubLevelMeshes.class, "meshStep", VirtualShapeLevel.class);
        var staging = (ByteBuffer) read(SubLevelMeshes.class, "staging", mesh);
        for (int i = 0; i < 2; i++) {
            assertDoesNotThrow(() -> emit.invoke(mesh, (Object) null));
            assertEquals(0, staging.position(), "an invalid vertex must not leave part of a triangle");
        }
        emit.invoke(mesh, (Object) null);
        assertEquals(3 * me.cortex.voxy.client.core.rendering.objects.ObjectMesh.RICH_STRIDE, staging.position());
        mesh.close();
    }

    @Test void failedSublevelUploadCleansStagingAndReturnsGpuReservation() throws Exception {
        var id = UUID.randomUUID();
        var resource = subResource(id);
        var shape = new SubLevelData.Shape(id, 1, 0, 0, 0, List.of());
        var mesh = new SubLevelMeshes(shape, false);
        var staging = (ByteBuffer) read(SubLevelMeshes.class, "staging", mesh);
        staging.position(staging.capacity() - 1); // Force upload of invalid triangle count before any OpenGL call.
        set(resource.getClass(), "shape", resource, shape);
        set(resource.getClass(), "meshes", resource, mesh);
        set(resource.getClass(), "gpuBytes", resource, (long) SubLevelMeshes.MAX_BYTES);
        set(SubLevelClient.class, "gpu", null, (long) SubLevelMeshes.MAX_BYTES);

        var virtual = allocate(VirtualShapeLevel.class);
        set(VirtualShapeLevel.class, "client", virtual, new WeakReference<ClientLevel>(null));
        set(VirtualShapeLevel.class, "cached", null, virtual);
        var capture = method(SubLevelClient.class, "captureMesh", resource.getClass(), ClientLevel.class, AbstractRenderPipeline.class);
        assertDoesNotThrow(() -> capture.invoke(null, resource, null, null));
        assertEquals("mesh-error", mesh.failure());
        assertFalse(mesh.complete());
        assertNull(read(SubLevelMeshes.class, "staging", mesh));
        assertTrue(mesh.meshes().isEmpty());
        assertEquals("mesh-error", read(resource.getClass(), "failure", resource));
        assertEquals(0L, SubLevelClient.diagnostics(0).get("subLevelGpuBytes"));
    }

    private static void attachBuild(Object entry, Future<CreateTrackModels.Built> future) throws Exception {
        set(entry.getClass(), "future", entry, future);
        set(entry.getClass(), "cpuReserved", entry, 256L);
        set(entry.getClass(), "gpuReserved", entry, 128L);
    }

    private static Connection peer() {
        var peer = new Connection(PacketFlow.CLIENTBOUND) { @Override public boolean isConnected() { return true; } };
        ObjectClient.receive(peer, new ObjectPackets.Reset(EPOCH, DIMENSION, 0, 32));
        return peer;
    }

    private static boolean desynced() throws Exception { return (boolean) read(ObjectClient.class, "wireDesynced", null); }

    private static void assertWireCleared(int epoch) throws Exception {
        assertTrue(desynced());
        assertEquals(epoch, read(ObjectClient.class, "wireEpoch", null));
        assertTrue(((ArrayDeque<?>) read(ObjectClient.class, "controls", null)).isEmpty());
        assertTrue(((Set<?>) read(ObjectClient.class, "wireHandles", null)).isEmpty());
        for (String cache : List.of("trackControls", "wireTracks", "wireTrackChunks", "poses", "wireVehicles", "wireTrains", "trainPoses", "wireSubLevels", "subLevelPoses"))
            assertTrue(map(ObjectClient.class, cache).isEmpty(), cache);
    }

    private static void assertRecovery(Connection peer) throws Exception {
        assertWireCleared(EPOCH);
        ObjectClient.receive(peer, new ObjectPackets.Reset(EPOCH, DIMENSION, 0, 32));
        ObjectClient.receive(peer, new ObjectPackets.Removed(EPOCH, 1, 0));
        assertWireCleared(EPOCH);
        var reset = new ObjectPackets.Reset(EPOCH + 1, DIMENSION, 1, 32);
        ObjectClient.receive(peer, reset);
        assertFalse(desynced());
        var add = new TrainPackets.Added(EPOCH + 1, 1, trainPose(new CarriageData.CarriageKey(UUID.randomUUID(), 1), 1));
        ObjectClient.receive(peer, add);
        assertEquals(List.of(reset, add), new ArrayList<>((ArrayDeque<?>) read(ObjectClient.class, "controls", null)));
    }

    private static TrackData.Curve curve(ResourceLocation dimension, long first) {
        return new TrackData.Curve(new TrackData.CurveKey(dimension, first, first + 1), 1, ResourceLocation.tryParse("create:andesite"),
                Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, true, false, false, 0, 0, false);
    }
    private static TrackData.StraightChunk straight(ResourceLocation dimension) {
        return new TrackData.StraightChunk(new TrackData.ChunkKey(dimension, 4, 5), 1,
                List.of(new TrackData.Block(2048 << 8, Blocks.AIR.defaultBlockState())), 0);
    }
    private static CarriageData.Pose trainPose(CarriageData.CarriageKey key, long tick) {
        return new CarriageData.Pose(new CarriageData.Key(key, DIMENSION), tick, 0, 0, 0, 0, 0, 0,
                Integer.MIN_VALUE, Integer.MAX_VALUE, -1, null, 1);
    }

    private static Object trainResource(CarriageData.CarriageKey key) throws Exception {
        var resource = addResource(TrainClient.class, "ShapeKey", CarriageData.CarriageKey.class, key);
        set(resource.getClass(), "offer", resource, new TrainPackets.ShapeOffer(EPOCH, key, 1, 11, false, 4, 4, 1, 0));
        set(resource.getClass(), "requestId", resource, 11L);
        set(resource.getClass(), "requested", resource, true);
        set(resource.getClass(), "encoded", resource, new byte[4]);
        set(resource.getClass(), "reserved", resource, 108L);
        set(TrainClient.class, "reservation", null, 108L);
        return resource;
    }

    private static Object subResource(UUID id) throws Exception { return addResource(SubLevelClient.class, "Key", UUID.class, id); }

    private static Object addResource(Class<?> owner, String keyName, Class<?> idType, Object id) throws Exception {
        return addResource(owner, keyName, idType, id, 1);
    }
    private static Object addResource(Class<?> owner, String keyName, Class<?> idType, Object id, int version) throws Exception {
        var keyType = Class.forName(owner.getName() + "$" + keyName);
        var resourceType = Class.forName(owner.getName() + "$Resource");
        var keyCtor = keyType.getDeclaredConstructor(idType, int.class);
        keyCtor.setAccessible(true);
        var key = keyCtor.newInstance(id, version);
        var ctor = resourceType.getDeclaredConstructor(keyType);
        ctor.setAccessible(true);
        var resource = ctor.newInstance(key);
        map(owner, "resources").put(key, resource);
        return resource;
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> map(Class<?> type, String name) throws Exception {
        return (Map<Object, Object>) read(type, name, null);
    }
    private static <T> T allocate(Class<T> type) throws InstantiationException { return type.cast(allocator.allocateInstance(type)); }
    private static Method method(Class<?> owner, String name, Class<?>... parameters) throws Exception {
        var m = owner.getDeclaredMethod(name, parameters); m.setAccessible(true); return m;
    }
    private static Field field(Class<?> owner, String name) throws Exception {
        var f = owner.getDeclaredField(name); f.setAccessible(true); return f;
    }
    private static Object read(Class<?> owner, String name, Object receiver) throws Exception { return field(owner, name).get(receiver); }
    private static void set(Class<?> owner, String name, Object receiver, Object value) throws Exception { field(owner, name).set(receiver, value); }

    // Allocate only the storage needed by the capture loop, without creating a window or opening a save.
    private static final class SnapshotCache extends ClientChunkCache {
        SnapshotChunk chunk;
        LevelLightEngine light;
        SnapshotCache() { super(null, 0); }
        @Override public LevelChunk getChunk(int x, int z, ChunkStatus status, boolean load) { return chunk; }
        @Override public LevelLightEngine getLightEngine() { return light; }
    }
    private static final class SnapshotChunk extends LevelChunk {
        SnapshotChunk() { super(null, null); }
        @Override public int getMinSection() { return 0; }
        @Override public int getSectionsCount() { return 2; }
    }

    private static final class FrameViewport extends Viewport<FrameViewport> {
        FrameViewport() { super(null); }
        @Override public GlBuffer getRenderList() { return fail("no GPU render list in the frame test"); }
    }

    private static final class FrameTextures extends TextureManager {
        final Map<ResourceLocation, AbstractTexture> textures = new HashMap<>();
        int uploads;
        FrameTextures() { super(null); }
        @Override public void register(ResourceLocation location, AbstractTexture texture) {
            var previous = textures.put(location, texture);
            if (previous != null) previous.releaseId();
        }
        @Override public AbstractTexture getTexture(ResourceLocation location, AbstractTexture fallback) {
            return textures.getOrDefault(location, fallback);
        }
        @Override public AbstractTexture getTexture(ResourceLocation location) {
            var texture = new FrameTexture(100 + uploads++);
            register(location, texture);
            return texture;
        }
    }

    private static final class FrameTexture extends AbstractTexture {
        FrameTexture(int id) { this.id = id; }
        @Override public int getId() { return this.id; }
        @Override public void releaseId() { this.id = 0; }
        @Override public void load(ResourceManager resources) {}
    }

    @Test
    void objectClientFaultIsolationAndInboxBoundsProperty() throws Exception {
        dev.voxydistant.pbt.PropertyTestSupport.forAll("ObjectClient_FaultIsolationAndInboxBounds", 250, 0x87D04DDL, (rng, trial) -> {
            method(ObjectClient.class, "closeScene").invoke(null);
            method(ObjectClient.class, "clearWire").invoke(null);
            set(ObjectClient.class, "wireEpoch", null, 0);
            set(ObjectClient.class, "wireConnection", null, null);
            set(ObjectClient.class, "epoch", null, 0);

            int baseEpoch = 100 + trial * 4;
            var p = new Connection(PacketFlow.CLIENTBOUND) { @Override public boolean isConnected() { return true; } };
            ObjectClient.receive(p, new ObjectPackets.Reset(baseEpoch, DIMENSION, 0, 64));

            var sample = new PoseTimeline.Sample(1, 1, 0, 64, 0, 0, 0, 0, 0, 0f);
            boolean desyncExpected = false;
            int fault = rng.nextInt(5);

            var emptyArmor = new PlayerArmor(PlayerArmor.Piece.EMPTY, PlayerArmor.Piece.EMPTY, PlayerArmor.Piece.EMPTY, PlayerArmor.Piece.EMPTY);

            // Send valid player & minecart handles
            ObjectClient.receive(p, new ObjectPackets.PlayerAdded(baseEpoch, 1, UUID.randomUUID(), 10, 1, emptyArmor, sample));
            ObjectClient.receive(p, new ObjectPackets.VehicleAdded(baseEpoch, 2, UUID.randomUUID(), 11,
                    ObjectPackets.VehicleKind.MINECART, 0, sample, new ObjectPackets.VehicleVisual(0, 0, 0, 0, 0)));

            // Inject bounded normal traffic & stale epoch packets
            int staleEpoch = baseEpoch - 1;
            ObjectClient.receive(p, new ObjectPackets.Removed(staleEpoch, 1, 1));
            var ckey = new TrackData.CurveKey(OVERWORLD, 100 + trial, 101 + trial);
            ObjectClient.receive(p, new TrackPackets.Removed(baseEpoch, ckey, 1));
            ObjectClient.receive(p, new TrackPackets.Removed(baseEpoch, ckey, 2)); // coalesced on same key

            if (fault == 1) {
                // Wrong handle kind: Appearance packet targets a vehicle handle -> must desync cleanly
                ObjectClient.receive(p, new ObjectPackets.Appearance(baseEpoch, 2, 1, emptyArmor));
                desyncExpected = true;
            } else if (fault == 2) {
                // Wrong pose visual: Minecart handle receives null visual -> must desync cleanly
                ObjectClient.receive(p, new ObjectPackets.Poses(baseEpoch,
                        List.of(new ObjectPackets.Pose(2, sample, 0, null))));
                desyncExpected = true;
            } else if (fault == 3) {
                // Control inbox overflow > 1024 -> must desync & clear controls cleanly
                for (int i = 0; i < 1025; i++) {
                    ObjectClient.receive(p, new ObjectPackets.Removed(baseEpoch, 1000 + i, 1));
                }
                desyncExpected = true;
            } else if (fault == 4) {
                // Track inbox overflow > 2048 unique keys -> must desync cleanly
                for (int i = 0; i < 2050; i++) {
                    ObjectClient.receive(p, new TrackPackets.Removed(baseEpoch, new TrackData.CurveKey(OVERWORLD, i * 2L, i * 2L + 1), 1));
                }
                desyncExpected = true;
            }

            assertEquals(desyncExpected, (boolean) read(ObjectClient.class, "wireDesynced", null),
                    "Unexpected desync state for fault=" + fault);
            if (desyncExpected) {
                assertTrue(((ArrayDeque<?>) read(ObjectClient.class, "controls", null)).isEmpty());
                assertTrue(((Map<?, ?>) read(ObjectClient.class, "trackControls", null)).isEmpty());
                assertTrue(((Map<?, ?>) read(ObjectClient.class, "poses", null)).isEmpty());
                assertTrue(((Set<?>) read(ObjectClient.class, "wireHandles", null)).isEmpty());
                assertEquals(baseEpoch, (int) read(ObjectClient.class, "wireEpoch", null));
            }

            // Newer epoch Reset always clears prior desync and isolates subsequent state cleanly
            int recoveryEpoch = baseEpoch + 1;
            ObjectClient.receive(p, new ObjectPackets.Reset(recoveryEpoch, DIMENSION, 0, 64));
            assertFalse((boolean) read(ObjectClient.class, "wireDesynced", null));
            assertEquals(recoveryEpoch, (int) read(ObjectClient.class, "wireEpoch", null));
            // Old failed-epoch packets after recovery Reset must be ignored
            var controls = (ArrayDeque<?>) read(ObjectClient.class, "controls", null);
            assertEquals(1, controls.size());
            ObjectClient.receive(p, new ObjectPackets.Removed(baseEpoch, 1, 1));
            assertEquals(1, controls.size());
            assertInstanceOf(ObjectPackets.Reset.class, controls.peekFirst());
        });
    }

    @Test
    void sublevelStagingPoolReusesClearedBufferWithoutDoubleReturnAndReloadClearsPool() throws Exception {
        SubLevelMeshes.reload();
        try {
            var shape = new SubLevelData.Shape(UUID.randomUUID(), 1, 0, 0, 0, List.of());
            var m1 = new SubLevelMeshes(shape, false);
            var s1 = (ByteBuffer) read(SubLevelMeshes.class, "staging", m1);
            assertNotNull(s1);
            s1.putInt(0x13572468);
            assertTrue(s1.position() > 0);

            m1.close();
            assertNull(read(SubLevelMeshes.class, "staging", m1));
            assertSame(s1, read(SubLevelMeshes.class, "pooledStaging", null));
            assertEquals(0, s1.position());
            assertEquals(s1.capacity(), s1.limit());

            var m2 = new SubLevelMeshes(shape, false);
            assertNull(read(SubLevelMeshes.class, "pooledStaging", null));
            assertSame(s1, read(SubLevelMeshes.class, "staging", m2));
            assertEquals(0, ((ByteBuffer) read(SubLevelMeshes.class, "staging", m2)).position());

            // Second close on m1 must not touch the pool or reclaim m2's buffer.
            m1.close();
            assertNull(read(SubLevelMeshes.class, "pooledStaging", null));
            assertSame(s1, read(SubLevelMeshes.class, "staging", m2));

            // Third simultaneous mesh allocates a fresh buffer, and when both close only one stays pooled.
            var m3 = new SubLevelMeshes(shape, false);
            var s3 = (ByteBuffer) read(SubLevelMeshes.class, "staging", m3);
            assertNotSame(s1, s3);

            m2.close();
            assertSame(s1, read(SubLevelMeshes.class, "pooledStaging", null));
            m3.close();
            assertSame(s1, read(SubLevelMeshes.class, "pooledStaging", null));

            SubLevelMeshes.reload();
            assertNull(read(SubLevelMeshes.class, "pooledStaging", null));
        } finally {
            SubLevelMeshes.reload();
        }
    }

    @Test
    void tickCaptureThrottlesCatchupSpikesWithinTwentyFiveMilliseconds() throws Exception {
        var engine = allocate(WorldEngine.class);
        var level = allocate(ClientLevel.class);
        set(Level.class, "dimension", level, Level.OVERWORLD);
        var cache = allocate(SnapshotCache.class);
        cache.light = new LevelLightEngine(cache, false, false);
        set(ClientLevel.class, "chunkSource", level, cache);
        var chunk = allocate(SnapshotChunk.class);
        set(ChunkAccess.class, "chunkPos", chunk, new ChunkPos(11, 11));
        var blockStates = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        var biomes = new PalettedContainer<>(new IdMapper<Holder<Biome>>(), Holder.direct(allocate(Biome.class)), PalettedContainer.Strategy.SECTION_BIOMES);
        set(ChunkAccess.class, "sections", chunk, new LevelChunkSection[]{
                new LevelChunkSection(blockStates, biomes), new LevelChunkSection(blockStates, biomes)});
        cache.chunk = chunk;

        var sessionType = Class.forName(RemoteClient.class.getName() + "$Session");
        var session = allocate(sessionType);
        var captures = new LinkedHashMap<Long, Integer>();
        var sections = new LinkedHashSet<Long>();
        var snapshots = new ConcurrentHashMap<Long, ChunkSnapshot>();
        var memory = new AtomicLong();
        var worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>()) {
            @Override public void execute(Runnable task) { getQueue().add(task); }
        };
        var column = chunk.getPos().toLong();
        var ready = (Set<?>) read(RemoteClient.class, "lightReady", null);
        @SuppressWarnings("unchecked") var lightReady = (Set<Long>) ready;
        assertTrue(lightReady.add(column));
        try {
            set(sessionType, "engine", session, engine);
            set(sessionType, "level", session, level);
            set(sessionType, "snapshotLimit", session, 8 * ChunkSnapshot.RESERVED_BYTES);
            set(sessionType, "worker", session, worker);
            set(sessionType, "captures", session, captures);
            set(sessionType, "sectionCaptures", session, sections);
            set(sessionType, "captureRequested", session, ConcurrentHashMap.newKeySet());
            set(sessionType, "versions", session, new ConcurrentHashMap<>(Map.of(column, 1L)));
            set(sessionType, "latestSnapshots", session, snapshots);
            set(sessionType, "snapshotMemory", session, memory);
            set(sessionType, "memory", session, new AtomicLong());
            var tickCapture = method(RemoteClient.class, "tickCapture", sessionType, long.class);

            long t0 = 1_000_000_000L;
            // Empty queue does not arm cooldown; subsequent work arriving 1ms later still runs immediately.
            tickCapture.invoke(null, session, t0);
            assertEquals(0, worker.getQueue().size());

            sections.add(SectionPos.asLong(11, 0, 11));
            tickCapture.invoke(null, session, t0 + TimeUnit.MILLISECONDS.toNanos(1));
            assertEquals(1, worker.getQueue().size());

            // Within 25ms window (even with queued work), catch-up ticks do not stack additional captures.
            sections.add(SectionPos.asLong(11, 1, 11));
            tickCapture.invoke(null, session, t0 + TimeUnit.MILLISECONDS.toNanos(10));
            tickCapture.invoke(null, session, t0 + TimeUnit.MILLISECONDS.toNanos(25));
            assertEquals(1, worker.getQueue().size(), "catch-up ticks within 25ms must not accumulate captures");

            // At >= 25ms after t0 + 1ms, the next tick proceeds normally.
            tickCapture.invoke(null, session, t0 + TimeUnit.MILLISECONDS.toNanos(26));
            assertEquals(2, worker.getQueue().size());
        } finally {
            lightReady.remove(column);
            worker.shutdownNow();
        }
    }
}
