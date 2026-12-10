package dev.voxydistant.server.objects;

import com.mojang.logging.LogUtils;
import dev.voxydistant.compat.mixin.RoadChunkMapAccessor;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.VetturaRoadBlocks;
import dev.voxydistant.objects.VetturaRoadData.ChunkKey;
import dev.voxydistant.objects.VetturaRoadPackets;
import dev.voxydistant.objects.VetturaRoadProtocol;
import dev.voxydistant.platform.Platform;
import dev.voxydistant.server.ObjectSendArbiter;
import dev.voxydistant.server.RemoteServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class VetturaRoadServer {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static volatile VetturaRoadServer instance;
    private final MinecraftServer server;
    private final VetturaRoadIndex index = new VetturaRoadIndex();
    private final VetturaRoadSources sources = new VetturaRoadSources();
    private final Set<ChunkKey> dirty = new LinkedHashSet<>();
    private final Deque<Iterator<ChunkHolder>> startup = new ArrayDeque<>();
    private final Path indexFile;
    private final java.util.concurrent.ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "Voxy Distant road index");
        thread.setDaemon(true);
        return thread;
    });
    private final int radius = DistantConfig.VETTURA_SERVER_RADIUS.get(), limit = DistantConfig.VETTURA_SERVER_LIMIT.get();
    private volatile Map<ResourceLocation, long[]> pieceSeeds;
    private long lastQueuedSave;

    static final class View {
        final Map<ChunkKey, Long> known = new LinkedHashMap<>();
        boolean reset = true, refresh;
        VetturaRoadPackets.Subscription subscription;
        ResourceLocation dimension;
        int x, z;
        long generation = -1;
        List<ChunkKey> desired = List.of();
        Set<ChunkKey> selected = Set.of();
    }

    private VetturaRoadServer(MinecraftServer server) {
        this.server = server;
        var root = server.getWorldPath(LevelResource.ROOT);
        indexFile = root.resolve("data/voxy-distant-vettura/road-index.bin");
        try { merge(VetturaRoadIndex.load(indexFile)); }
        catch (IOException e) { LOG.warn("Could not read Vettura road index {}", indexFile, e); }
        lastQueuedSave = index.generation();
        var files = new HashMap<ResourceLocation, Path>();
        for (var level : server.getAllLevels()) {
            startup.add(((RoadChunkMapAccessor)level.getChunkSource().chunkMap).distant$loadedChunks().iterator());
            files.put(level.dimension().location(), DimensionType.getStorageFolder(level.dimension(), root).resolve("data/vettura_road_pieces.dat"));
        }
        io.execute(() -> {
            var seeded = new HashMap<ResourceLocation, long[]>();
            files.forEach((dimension, path) -> {
                try { seeded.put(dimension, VetturaRoadIndex.pieceCandidates(path)); }
                catch (IOException | RuntimeException e) { LOG.warn("Could not read Vettura road pieces {}", path, e); }
            });
            pieceSeeds = seeded;
        });
    }
    public static void start(MinecraftServer server) {
        if (Platform.isLoaded("vettura") && DistantConfig.VETTURA_SERVER_ENABLED.get()) instance = new VetturaRoadServer(server);
    }
    public static void stop(MinecraftServer server) {
        var self = instance;
        if (self == null || self.server != server) return;
        instance = null;
        // The sole file writer serializes periodic saves and the final snapshot.
        if (self.index.generation() != 0) self.queueSave();
        self.io.shutdown();
        boolean interrupted = false;
        try {
            while (!self.io.isTerminated()) try { self.io.awaitTermination(1, TimeUnit.SECONDS); }
            catch (InterruptedException e) { interrupted = true; }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private void queueSave() {
        var snapshot = index.snapshot();
        lastQueuedSave = index.generation();
        io.execute(() -> {
            try { VetturaRoadIndex.save(indexFile, snapshot); }
            catch (IOException e) { LOG.warn("Could not save Vettura road index {}", indexFile, e); }
        });
    }
    private ServerLevel level(ResourceLocation dimension) { return server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension)); }
    private void merge(Map<ResourceLocation, long[]> seeds) {
        seeds.forEach((dimension, positions) -> {
            var level = level(dimension);
            if (level != null) for (long pos : positions)
                if (!SableBridge.isPlotChunk(level, ChunkPos.getX(pos), ChunkPos.getZ(pos))) index.observe(dimension, pos, true);
        });
    }
    public static boolean active() { return instance != null; }
    static boolean hasChannel(ServerPlayer player) { return instance != null && VetturaRoadProtocol.hasClientChannel(player); }
    static void begin() {
        var self = instance;
        if (self == null) return;
        self.sources.begin();
        var seeds = self.pieceSeeds;
        if (seeds != null) { self.pieceSeeds = null; self.merge(seeds); }
        long deadline = System.nanoTime() + 500_000;
        while (!self.startup.isEmpty() && System.nanoTime() < deadline) {
            var holders = self.startup.getFirst();
            if (!holders.hasNext()) { self.startup.removeFirst(); continue; }
            if (holders.next().getChunkIfPresent(ChunkStatus.FULL) instanceof LevelChunk chunk)
                self.inspectStartup(chunk);
        }
        int ticks = self.server.getTickCount();
        if (ticks % 10 == 0) {
            long dirtyDeadline = System.nanoTime() + 500_000;
            var it = self.dirty.iterator();
            for (int n = 0; n < 16 && it.hasNext() && System.nanoTime() < dirtyDeadline; n++) {
                var key = it.next(); it.remove();
                var level = self.level(key.dimension());
                var chunk = level == null ? null : level.getChunkSource().getChunkNow(key.x(), key.z());
                if (chunk != null) self.inspect(level, chunk);
                else self.sources.invalidate(key);
            }
        }
        if (ticks % 1200 == 0 && self.index.generation() != self.lastQueuedSave) self.queueSave();
    }
    static void tick() {
        var self = instance;
        if (self != null) self.sources.tick(self);
    }
    public static void chunkLoaded(ServerLevel level, LevelChunk chunk) {
        var self = instance;
        if (self != null) self.inspect(level, chunk);
    }
    private void inspectStartup(LevelChunk chunk) {
        var level = (ServerLevel)chunk.getLevel();
        var pos = chunk.getPos();
        if (level.getChunkSource().getChunkNow(pos.x, pos.z) == chunk) inspect(level, chunk);
    }
    private void inspect(ServerLevel level, LevelChunk chunk) {
        var pos = chunk.getPos();
        if (SableBridge.isPlotChunk(level, pos.x, pos.z)) return;
        var dimension = level.dimension().location();
        boolean present = hasRoadBlock(chunk);
        boolean changed = index.observe(dimension, pos.toLong(), present);
        if (present || changed) sources.invalidate(new ChunkKey(dimension, pos.x, pos.z));
    }
    private static boolean hasRoadBlock(LevelChunk chunk) {
        for (var pos : chunk.getBlockEntitiesPos()) {
            if (VetturaRoadBlocks.isRoadBlock(chunk.getBlockState(pos))) return true;
        }
        return false;
    }
    public static void blockChanged(ServerLevel level, LevelChunk chunk, BlockPos pos, BlockState old, BlockState state) {
        var self = instance;
        if (self == null) return;
        var cp = chunk.getPos();
        var dimension = level.dimension().location();
        boolean placed = VetturaRoadBlocks.isRoadBlock(state);
        if ((placed || VetturaRoadBlocks.isRoadBlock(old)
                || self.index.positions(dimension).contains(cp.toLong()) && VetturaRoadBlocks.isMarking(chunk.getBlockState(pos.above())))
                && !SableBridge.isPlotChunk(level, cp.x, cp.z)) {
            if (placed) self.index.observe(dimension, cp.toLong(), true);
            self.dirty.add(new ChunkKey(dimension, cp.x, cp.z));
        }
    }
    public static void entityChanged(ServerLevel level, BlockPos pos) {
        var self = instance;
        if (self == null) return;
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        var chunk = level.getChunkSource().getChunkNow(x, z);
        if (chunk != null && VetturaRoadBlocks.isRoadBlock(chunk.getBlockState(pos)) && !SableBridge.isPlotChunk(level, x, z)) {
            var dimension = level.dimension().location();
            self.index.observe(dimension, ChunkPos.asLong(x, z), true);
            self.dirty.add(new ChunkKey(dimension, x, z));
        }
    }
    public static void imported(ServerLevel level, int x, int z) {
        var self = instance;
        if (self != null && level != null && !SableBridge.isPlotChunk(level, x, z))
            self.index.observe(level.dimension().location(), ChunkPos.asLong(x, z), true);
    }
    public static void saved(ServerLevel level, int x, int z) {
        var self = instance;
        if (self != null) self.sources.saved(new ChunkKey(level.dimension().location(), x, z));
    }
    public static boolean current(ChunkKey key, long version) {
        var self = instance;
        return self != null && !self.dirty.contains(key) && self.sources.current(key, version);
    }
    void absent(ChunkKey key) { index.observe(key.dimension(), key.pos(), false); }

    static boolean needsTeleportReset(View view, ServerPlayer player) {
        if (view.reset || view.known.isEmpty() || view.dimension == null) return false;
        var dimension = player.level().dimension().location();
        return isTeleportJump(view.dimension, view.x, view.z, dimension, player.chunkPosition().x, player.chunkPosition().z);
    }
    static boolean isTeleportJump(ResourceLocation previousDimension, int previousX, int previousZ,
                                  ResourceLocation currentDimension, int currentX, int currentZ) {
        return previousDimension != null && previousDimension.equals(currentDimension)
                && (Math.abs((long)currentX - previousX) > 32 || Math.abs((long)currentZ - previousZ) > 32);
    }
    static void resetView(View view) {
        view.known.clear();
        view.desired = List.of();
        view.selected = Set.of();
        view.subscription = null;
        view.dimension = null;
        view.generation = -1;
        view.refresh = false;
        view.reset = true;
    }

    public static void subscribe(ServerPlayer player, VetturaRoadPackets.Subscription message) {
        if (!hasChannel(player)) return;
        var observer = ObjectServer.roadObserver(player, message.epoch());
        if (observer == null || observer.roads.reset) return;
        var view = observer.roads;
        if (!message.enabled() && view.subscription != null && view.subscription.enabled()) view.refresh = true;
        view.subscription = message;
        view.generation = -1;
        RemoteServer.clearObjectSends(player, ObjectSendArbiter.Lane.ROAD);
    }
    static void send(View view, ServerPlayer player, int epoch, int bandwidth) {
        var self = instance;
        if (self == null || !VetturaRoadProtocol.hasClientChannel(player)) return;
        if (view.reset) {
            var reset = new VetturaRoadPackets.Reset(epoch, player.level().dimension().location().toString());
            if (!RemoteServer.tryRoadSend(player, VetturaRoadPackets.resetBytes(reset), bandwidth)) return;
            VetturaRoadProtocol.send(player, reset);
            view.reset = false;
            return;
        }
        var dimension = player.level().dimension().location();
        var pos = player.chunkPosition();
        long generation = self.index.generation();
        if (view.generation != generation || view.x != pos.x || view.z != pos.z || !dimension.equals(view.dimension)) {
            var subscription = view.subscription;
            view.desired = subscription == null || !subscription.enabled() ? List.of() : ranked(self.index, dimension, pos,
                    Math.min(self.radius, subscription.radius()), Math.min(self.limit, subscription.maxChunks()));
            view.selected = Set.copyOf(view.desired);
            view.dimension = dimension; view.x = pos.x; view.z = pos.z; view.generation = generation;
        }
        self.sources.demand(player.getUUID(), view.desired);
        for (var it = view.known.entrySet().iterator(); it.hasNext();) {
            var item = it.next();
            if (!view.refresh && view.selected.contains(item.getKey()) && self.sources.get(item.getKey()) != null) continue;
            if (!RemoteServer.tryRoadSend(player, VetturaRoadPackets.removedBytes(item.getKey()), bandwidth)) return;
            VetturaRoadProtocol.send(player, new VetturaRoadPackets.ChunkRemoved(epoch, item.getKey(), item.getValue()));
            it.remove();
            return;
        }
        view.refresh = false;
        for (var key : view.desired) {
            var chunk = self.sources.get(key);
            if (chunk == null || Objects.equals(view.known.get(key), chunk.version())) continue;
            if (!RemoteServer.tryRoadSend(player, VetturaRoadPackets.bytes(chunk), bandwidth)) return;
            VetturaRoadProtocol.send(player, new VetturaRoadPackets.ChunkAdded(epoch, key, chunk.version(), chunk.compressed(), chunk.rawLength(), chunk.payload()));
            view.known.put(key, chunk.version());
            return;
        }
    }
    static List<ChunkKey> ranked(VetturaRoadIndex index, ResourceLocation dimension, ChunkPos observer, int radius, int limit) {
        Comparator<ChunkKey> order = Comparator.comparingLong((ChunkKey key) -> distance(key, observer))
                .thenComparingInt(ChunkKey::x).thenComparingInt(ChunkKey::z);
        var queue = new PriorityQueue<ChunkKey>(limit, order.reversed());
        for (var it = index.positions(dimension).iterator(); it.hasNext();) {
            long pos = it.nextLong();
            var key = new ChunkKey(dimension, ChunkPos.getX(pos), ChunkPos.getZ(pos));
            if (distance(key, observer) > (long)radius * radius) continue;
            if (queue.size() == limit) {
                if (order.compare(key, queue.element()) >= 0) continue;
                queue.remove();
            }
            queue.add(key);
        }
        return queue.stream().sorted(order).toList();
    }
    private static long distance(ChunkKey key, ChunkPos observer) {
        long x = Math.max(0, 16L * Math.abs((long)key.x() - observer.x) - 8);
        long z = Math.max(0, 16L * Math.abs((long)key.z() - observer.z) - 8);
        return x*x + z*z;
    }
}
