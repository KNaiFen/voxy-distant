package dev.voxydistant.compat.sable;

import com.mojang.logging.LogUtils;
import dev.voxydistant.compat.create.CreateSubLevelContraptions;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.platform.Platform;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import dev.voxydistant.objects.SubLevelPackets.UnavailableReason;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.server.objects.SableShapes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Main-thread source of Sable poses and immutable copies of its plot sections. */
public final class SableSources {
    private static final int MAX_SECTIONS = 512;
    private static final long DEMAND_NANOS = 500_000, UNLOAD_NANOS = 15_000_000, UNLOAD_TICK_NANOS = 30_000_000;
    private static SableSources instance;
    private static boolean warned;
    private final SableBridge.Server bridge;
    private final MinecraftServer server;
    private final SableShapes shapes;
    private final LongSupplier nanoClock;
    private final Map<ServerLevel, Object> containers = new IdentityHashMap<>();
    private final Map<SubLevelData.Key, Source> sources = new LinkedHashMap<>();
    private final Map<SubLevelData.Key, SableStore.Generation> generations = new LinkedHashMap<>();
    private record Warning(SubLevelData.Key key, int version, String reason) {}
    private final Set<Warning> unloadWarnings = new LinkedHashSet<>();
    private Future<List<SableStore.Header>> scan;
    private Capture capture;
    private long tick, budgetTick = -1, captureNanos;
    private long unloadBudgetTick = -1, unloadCaptureNanos;

    private static final class Source {
        Object live;
        ServerLevel level;
        List<?> parts = List.of();
        long fingerprint;
        final LongLinkedOpenHashSet pendingBeChecks = new LongLinkedOpenHashSet();
        Long2IntOpenHashMap capturedBeHashes = new Long2IntOpenHashMap();
        SubLevelData.Pose pose;
        ClientSableView.Bounds bounds;
        int version;
        long dirtyRevision, versionRevision, lastDirtyTick, versionTick, lastCaptureTick;
        UnavailableReason unavailable;
        String captureLimit;
        Future<SableShapes.PersistResult> persisted;
    }

    private SableSources(MinecraftServer server, SableBridge.Server bridge) {
        this(server, bridge, new SableShapes(new SableStore(server.getWorldPath(LevelResource.ROOT)
                .resolve("data/voxy-distant-sable"))), System::nanoTime);
    }

    SableSources(MinecraftServer server, SableBridge.Server bridge, SableShapes shapes, LongSupplier nanoClock) {
        this.bridge = bridge; this.server = server; this.shapes = shapes; this.nanoClock = nanoClock;
        scan = shapes.scan();
    }
    public static void start(MinecraftServer server) {
        try {
            var bridge = SableBridge.server();
            if (bridge == null) return;
            instance = new SableSources(server, bridge);
            serverTick();
        } catch (RuntimeException | LinkageError e) {
            warn("start", e);
        }
    }
    public static boolean active() { return instance != null; }
    public static SableShapes shapes() { return instance == null ? null : instance.shapes; }
    public static void serverTick() {
        var active = instance;
        if (active == null) return;
        try { active.discover(); }
        catch (RuntimeException | LinkageError e) { warn("discover", e); }
    }

    public static void stop(MinecraftServer server, boolean worldsClosed) {
        var current = instance;
        if (current == null || current.server != server) return;
        instance = null; // The container may notify removal again as its level closes.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2000);
        try {
            if (!worldsClosed) current.awaitScan(deadline, true);
            levels: for (var level : worldsClosed ? java.util.List.<ServerLevel>of() : current.server.getAllLevels()) {
                if (SableBridge.serverFailed()) break;
                var container = current.bridge.container(level);
                if (container == null) continue;
                for (var subLevel : current.bridge.all(container)) {
                    if (System.nanoTime() >= deadline || SableBridge.serverFailed()) break levels;
                    if (!current.bridge.removed(subLevel))
                        current.sleep(level, key(level, current.bridge.id(subLevel)), subLevel, deadline, true);
                }
            }
        } catch (RuntimeException | LinkageError e) {
            warn("save during shutdown", e);
        } finally {
            try {
                if (!current.shapes.stop(deadline)) LogUtils.getLogger().warn("Sable LOD store did not drain within 2000 ms");
                current.sources.forEach(current::finishPersistence);
            } catch (RuntimeException | LinkageError e) {
                LogUtils.getLogger().warn("Could not stop the Sable LOD store", e);
            }
        }
    }

    private static void warn(String operation, Throwable e) {
        if (!SableBridge.serverFailed() && !warned) {
            warned = true;
            LogUtils.getLogger().warn("Sable LOD could not {}", operation, e);
        }
    }

    public static void blockChanged(ServerLevel level, int chunkX, int chunkZ) {
        var active = instance;
        if (active == null || SableBridge.serverFailed()) return;
        try {
            var source = active.changedSource(level, chunkX, chunkZ);
            if (source != null) {
                source.dirtyRevision++;
                source.lastDirtyTick = active.server.getTickCount();
            }
        } catch (RuntimeException | LinkageError e) { warn("handle a block change", e); }
    }

    public static void blockEntityChanged(ServerLevel level, BlockPos pos) {
        var active = instance;
        if (active == null || SableBridge.serverFailed()) return;
        try {
            var source = active.changedSource(level, pos.getX() >> 4, pos.getZ() >> 4);
            if (source != null && source.pendingBeChecks.size() < 256) source.pendingBeChecks.add(pos.asLong());
        } catch (RuntimeException | LinkageError e) { warn("handle a block entity change", e); }
    }

    private Source changedSource(ServerLevel level, int chunkX, int chunkZ) {
        Object container = containers.get(level);
        if (container == null) return null;
        Object subLevel = bridge.changedSubLevel(container, chunkX, chunkZ);
        if (subLevel == null) return null;
        var source = sources.get(key(level, bridge.id(subLevel)));
        return source != null && source.live == subLevel ? source : null;
    }

    private static SubLevelData.Key key(ServerLevel level, java.util.UUID id) {
        return new SubLevelData.Key(id, level.dimension().location().toString());
    }

    private void mergeScan() {
        if (scan != null && scan.isDone()) {
            try {
                for (var header : SableShapes.result(scan)) {
                    var pose = header.pose();
                    if (generations.containsKey(pose.key())) continue; // A removal won the race with startup IO.
                    var source = new Source(); source.version = pose.shapeVersion(); source.pose = atTick(pose, tick);
                    sources.put(pose.key(), source);
                    generations.put(pose.key(), new SableStore.Generation(source.version));
                }
            } catch (IllegalStateException e) {
                LogUtils.getLogger().warn("Could not scan the Sable LOD store", e);
            }
            scan = null;
        }
    }

    private boolean awaitScan(long deadline, boolean stopping) {
        mergeScan();
        if (scan == null) return true;
        long remaining = deadline - (stopping ? System.nanoTime() : nanoClock.getAsLong());
        if (remaining <= 0) return false;
        try {
            scan.get(Math.max(1L, remaining), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.TimeoutException e) {
            return false;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException e) {
            // mergeScan() handles scan failures and clears the future.
        }
        mergeScan();
        return scan == null;
    }

    private void discover() {
        tick = server.getTickCount();
        mergeScan();
        if (!SableBridge.serverFailed()) {
            try { discoverLive(); }
            catch (RuntimeException | LinkageError e) { warn("discover live sublevels", e); }
        }
        for (var item : sources.entrySet()) {
            var source = item.getValue();
            finishPersistence(item.getKey(), source);
            if (source.live == null) source.pose = atTick(source.pose, tick);
        }
    }

    private void discoverLive() {
        boolean createLoaded = Platform.isLoaded("create");
        for (var level : server.getAllLevels()) {
            Object container = bridge.container(level);
            if (container == null) continue;
            if (containers.put(level, container) != container)
                bridge.observe(container, (subLevel, unload) -> onRemoved(level, subLevel, unload));
            if (scan != null) continue;
            for (Object subLevel : bridge.all(container)) {
                try { if (!bridge.removed(subLevel)) sample(level, key(level, bridge.id(subLevel)), subLevel, false, createLoaded); }
                catch (RuntimeException | LinkageError e) {
                    if (SableBridge.serverFailed()) return;
                    warn("sample a sublevel", e);
                }
            }
        }
    }

    private void finishPersistence(SubLevelData.Key key, Source source) {
        if (source.persisted == null || !source.persisted.isDone()) return;
        var shape = new SableShapes.Key(key, source.version);
        try {
            var result = SableShapes.result(source.persisted);
            switch (result.status()) {
                case WRITTEN -> source.unavailable = null;
                case STRUCTURAL_UNAVAILABLE -> {
                    source.unavailable = result.reason();
                    warnUnload(shape, result.detail(), "");
                }
                case WRITE_FAILED -> temporaryFailure(source, shape, UnavailableReason.MISSING, "write failed", result.detail());
                case QUEUE_REJECTED -> temporaryFailure(source, shape, UnavailableReason.CAPTURE_LIMIT, "queue rejected", result.detail());
            }
        } catch (IllegalStateException e) {
            temporaryFailure(source, shape, UnavailableReason.MISSING, "worker failed", e.toString());
        } finally { source.persisted = null; }
    }

    private Source sample(ServerLevel level, SubLevelData.Key key, Object subLevel, boolean force) {
        return sample(level, key, subLevel, force, Platform.isLoaded("create"));
    }

    private Source sample(ServerLevel level, SubLevelData.Key key, Object subLevel, boolean force, boolean createLoaded) {
        Object plot = bridge.plot(subLevel);
        var bounds = bridge.plotBounds(plot);
        if (!bounds.nonempty()) return null;
        return sample(level, key, subLevel, force, plot, bounds, createLoaded);
    }

    private Source sample(ServerLevel level, SubLevelData.Key key, Object subLevel, boolean force, Object plot, ClientSableView.Bounds bounds) {
        return sample(level, key, subLevel, force, plot, bounds, Platform.isLoaded("create"));
    }

    private Source sample(ServerLevel level, SubLevelData.Key key, Object subLevel, boolean force, Object plot, ClientSableView.Bounds bounds,
                          boolean createLoaded) {
        var source = sources.get(key);
        if (source == null) source = new Source();
        boolean newInstance = source.live != subLevel;
        if (newInstance) { source.pendingBeChecks.clear(); source.capturedBeHashes.clear(); }
        else if ((force || tick % 10 == 0) && (force || capture == null || capture.live != subLevel)) checkVisualTags(source);
        var pose = bridge.pose(subLevel, key, tick, source.version, false, bounds);
        if (pose == null) return null;
        float radius = pose.boundingRadius();
        var parts = source.parts;
        boolean moved = false;
        if (!bounds.equals(source.bounds)) { source.dirtyRevision++; source.lastDirtyTick = tick; }
        if (createLoaded && (newInstance || force || (tick & 3) == 0 || source.dirtyRevision != source.versionRevision)) {
            var sampled = CreateSubLevelContraptions.sample(level, bridge.contraptions(plot), bridge.plotChunkBounds(plot, bounds), pose);
            if (source.fingerprint != sampled.fingerprint()) {
                source.dirtyRevision++; source.lastDirtyTick = tick;
                source.fingerprint = sampled.fingerprint();
            }
            parts = sampled.parts(); radius = sampled.radius();
            moved = CreateSubLevelContraptions.moved(source.parts, parts);
        }
        boolean capturing = capture != null && capture.key.object().equals(key) && capture.live == subLevel
                && capture.revision == source.dirtyRevision && capture.key.version() == source.version;
        if (newInstance || advanceVersion(source.dirtyRevision != source.versionRevision, moved, capturing, force,
                tick - source.lastDirtyTick, tick - source.versionTick, tick - source.lastCaptureTick)) {
            source.version = Math.toIntExact(generations.computeIfAbsent(key, ignored -> new SableStore.Generation()).advance());
            source.versionRevision = source.dirtyRevision; source.versionTick = tick;
            source.parts = parts;
            source.unavailable = null; source.captureLimit = null; source.persisted = null;
        }
        source.live = subLevel; source.bounds = bounds; source.level = level;
        if (!newInstance && source.pose.shapeVersion() == source.version) radius = Math.max(radius, source.pose.boundingRadius());
        source.pose = radius == pose.boundingRadius() && source.version == pose.shapeVersion() ? pose
                : new SubLevelData.Pose(key, tick, pose.x(), pose.y(), pose.z(), pose.qx(), pose.qy(), pose.qz(), pose.qw(),
                        pose.rx(), pose.ry(), pose.rz(), radius, source.version, false);
        if (newInstance) sources.put(key, source);
        return source;
    }

    static boolean advanceVersion(boolean structural, boolean moved, boolean capturing, boolean force,
                                  long sinceDirty, long sinceVersion, long sinceCapture) {
        if (structural) return force || sinceDirty >= 10 || sinceVersion >= 20;
        // A moving part keeps its accepted transform throughout capture and gives the resulting version time to transfer.
        return moved && (force || !capturing && sinceVersion >= 10 && sinceCapture >= 10);
    }

    private void checkVisualTags(Source source) {
        var positions = source.pendingBeChecks.iterator();
        boolean changed = false;
        while (positions.hasNext()) {
            long packed = positions.nextLong();
            var pos = BlockPos.of(packed);
            var chunk = source.level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null) continue;
            var entity = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
            int hash = entity == null ? 0 : SableVisualTags.hash(SableVisualTags.updateTag(entity));
            if (hash != source.capturedBeHashes.get(packed)) {
                if (hash == 0) source.capturedBeHashes.remove(packed);
                else if (source.capturedBeHashes.size() < SubLevelShapeCodec.MAX_BLOCK_ENTITIES || source.capturedBeHashes.containsKey(packed))
                    source.capturedBeHashes.put(packed, hash);
                else continue;
                changed = true;
            }
        }
        source.pendingBeChecks.clear();
        if (changed) { source.dirtyRevision++; source.lastDirtyTick = tick; }
    }

    void onRemoved(ServerLevel level, Object subLevel, boolean unload) {
        if (instance != this || SableBridge.serverFailed()) return;
        long start = unload ? nanoClock.getAsLong() : 0;
        try {
            var key = key(level, bridge.id(subLevel));
            if (unload) {
                tick = server.getTickCount();
                if (unloadBudgetTick != tick) { unloadBudgetTick = tick; unloadCaptureNanos = 0; }
                long allowance = Math.max(0, Math.min(UNLOAD_NANOS, UNLOAD_TICK_NANOS - unloadCaptureNanos));
                try { sleep(level, key, subLevel, start + allowance, false); }
                finally { unloadCaptureNanos += nanoClock.getAsLong() - start; }
                return;
            }
            sources.remove(key);
            var guard = generations.computeIfAbsent(key, ignored -> new SableStore.Generation());
            shapes.delete(key, guard, guard.advance());
        } catch (RuntimeException | LinkageError e) { warn("handle sublevel removal", e); }
    }

    private void sleep(ServerLevel level, SubLevelData.Key key, Object subLevel, long deadline, boolean stopping) {
        tick = server.getTickCount();
        boolean scanMerged = awaitScan(deadline, stopping);
        var existing = sources.get(key);
        if (existing != null && existing.live != null && existing.live != subLevel) return;
        var source = existing;
        try {
            try {
                Object plot = bridge.plot(subLevel);
                var bounds = bridge.plotBounds(plot);
                if (!bounds.nonempty()) {
                    if (existing != null || generations.containsKey(key) || scan != null) {
                        var guard = generations.computeIfAbsent(key, ignored -> new SableStore.Generation());
                        shapes.deleteIfCurrent(key, guard, guard.advance());
                    }
                    sources.remove(key);
                    warnUnload(new SableShapes.Key(key, existing == null ? 0 : existing.version), "empty plot", "");
                    return;
                }
                if (!scanMerged && !generations.containsKey(key)) {
                    warnUnload(new SableShapes.Key(key, existing == null ? 0 : existing.version),
                            "startup scan pending", "skipped unload to preserve stored version");
                    return;
                }
                if (nanoClock.getAsLong() >= deadline) {
                    var shape = new SableShapes.Key(key, existing == null ? 0 : existing.version);
                    if (existing == null) warnUnload(shape, "capture budget exhausted", "before final sampling");
                    else temporaryFailure(existing, shape, UnavailableReason.CAPTURE_LIMIT, "capture budget exhausted", "before final sampling");
                    return;
                }
                source = sample(level, key, subLevel, true, plot, bounds);
            } catch (RuntimeException | LinkageError e) {
                warnUnload(new SableShapes.Key(key, existing == null ? 0 : existing.version), "final sample failed",
                        e.getCause() == null ? e.toString() : e.getCause().toString());
                return;
            }
            if (source == null) {
                warnUnload(new SableShapes.Key(key, existing == null ? 0 : existing.version), "final sample has no pose", "");
                return;
            }
            var shape = new SableShapes.Key(key, source.version);
            var guard = generations.get(key);
            long generation = guard.current();
            SableShapes.Snapshot snapshot = null;
            if (!shapes.contains(shape)) {
                if (source.captureLimit != null) {
                    shapes.deleteIfCurrent(key, guard, generation);
                    warnUnload(shape, source.captureLimit, "");
                    return;
                }
                if (nanoClock.getAsLong() >= deadline) {
                    temporaryFailure(source, shape, UnavailableReason.CAPTURE_LIMIT, "capture budget exhausted", "before copying sections");
                    return;
                }
                if (!stopping && !shapes.canPersistSnapshot()) {
                    temporaryFailure(source, shape, UnavailableReason.CAPTURE_LIMIT, "queue rejected", shapes.diagnostics().toString());
                    return;
                }
                Capture finalCapture;
                try {
                    finalCapture = capture != null && capture.key.equals(shape) && capture.live == subLevel
                            && capture.revision == source.dirtyRevision ? capture : new Capture(shape, subLevel, source);
                    // This is the last occasion to copy remaining sections before Sable destroys the plot.
                    if (!finalCapture.step(deadline)) {
                        temporaryFailure(source, shape, UnavailableReason.CAPTURE_LIMIT, "capture budget exhausted",
                                finalCapture.sections.size() + " sections copied");
                        return;
                    }
                } catch (RuntimeException | LinkageError e) {
                    temporaryFailure(source, shape, UnavailableReason.MISSING, "final capture failed", e.toString());
                    return;
                }
                if (finalCapture.limit != null) {
                    source.unavailable = UnavailableReason.CAPTURE_LIMIT;
                    shapes.deleteIfCurrent(key, guard, generation);
                    warnUnload(shape, finalCapture.limit, "");
                    return;
                }
                snapshot = finalCapture.snapshot();
                if (stopping && !shapes.awaitSnapshotRoom(snapshot, deadline)) {
                    temporaryFailure(source, shape, UnavailableReason.CAPTURE_LIMIT, "shutdown persistence deadline or queue limit", "");
                    return;
                }
            }
            source.persisted = shapes.persist(dormant(source.pose, tick), snapshot, guard, generation);
            finishPersistence(key, source);
        } finally {
            if (source == null) source = existing;
            if (source != null && source.live == subLevel) {
                source.live = null; source.level = null; source.parts = List.of();
                source.pendingBeChecks.clear(); source.capturedBeHashes.clear();
                source.pose = dormant(source.pose, tick);
            }
            if (capture != null && capture.live == subLevel) capture = null;
        }
    }

    private void temporaryFailure(Source source, SableShapes.Key key, UnavailableReason unavailable, String reason, String detail) {
        shapes.reapCompleted();
        source.unavailable = shapes.ready(key) == null ? unavailable : null;
        warnUnload(key, reason, detail);
    }

    private void warnUnload(SableShapes.Key key, String reason, String detail) {
        if (!unloadWarnings.add(new Warning(key.object(), key.version(), reason))) return;
        if (unloadWarnings.size() > 256) unloadWarnings.remove(unloadWarnings.iterator().next());
        LogUtils.getLogger().warn("Sable LOD unload {} {} v{}: {}{}", key.object().dimension(), key.object().id(), key.version(),
                reason, detail.isEmpty() ? "" : " (" + detail + ")");
    }

    private static SubLevelData.Pose dormant(SubLevelData.Pose p, long tick) {
        return new SubLevelData.Pose(p.key(), tick, p.x(), p.y(), p.z(), p.qx(), p.qy(), p.qz(), p.qw(), p.rx(), p.ry(), p.rz(),
                p.boundingRadius(), p.shapeVersion(), true);
    }

    private static SubLevelData.Pose atTick(SubLevelData.Pose p, long tick) {
        return new SubLevelData.Pose(p.key(), tick, p.x(), p.y(), p.z(), p.qx(), p.qy(), p.qz(), p.qw(), p.rx(), p.ry(), p.rz(),
                p.boundingRadius(), p.shapeVersion(), p.dormant());
    }

    public static Collection<SubLevelData.Pose> poses() {
        var active = instance;
        if (active == null) return List.of();
        boolean liveAvailable = !SableBridge.serverFailed();
        var result = new ArrayList<SubLevelData.Pose>(active.sources.size());
        for (var source : active.sources.values()) if (source.live == null || liveAvailable) result.add(source.pose);
        return result;
    }

    public static void copyPosesInto(Map<SubLevelData.Key, SubLevelData.Pose> target) {
        var active = instance;
        if (active == null) return;
        boolean liveAvailable = !SableBridge.serverFailed();
        for (var source : active.sources.values()) if (source.live == null || liveAvailable) target.put(source.pose.key(), source.pose);
    }

    public static UnavailableReason unavailable(SableShapes.Key key) {
        var active = instance;
        if (active == null) return UnavailableReason.MISSING;
        var source = active.sources.get(key.object());
        if (source == null || source.version != key.version() || source.live != null && SableBridge.serverFailed()) return UnavailableReason.MISSING;
        return source.unavailable;
    }

    public static void demand(Set<SableShapes.Key> wanted) {
        var active = instance;
        if (active == null) return;
        try { active.capture(wanted); }
        catch (RuntimeException | LinkageError e) {
            active.capture = null;
            warn("capture a sublevel", e);
        }
    }

    private void capture(Set<SableShapes.Key> wanted) {
        shapes.tick(wanted, tick);
        if (capture != null) {
            var source = sources.get(capture.key.object());
            if (!wanted.contains(capture.key) || source == null || source.version != capture.key.version() || source.live != capture.live
                    || source.dirtyRevision != capture.revision) capture = null;
        }
        for (var key : wanted) {
            if (!shapes.canSubmit(key, wanted)) continue;
            var source = sources.get(key.object());
            if (source == null || source.version != key.version() || source.unavailable != null || source.persisted != null) continue;
            if (source.live == null) { shapes.read(key, tick); continue; }
            if (SableBridge.serverFailed()) continue;
            if (source.dirtyRevision != source.versionRevision || capture != null && !capture.key.equals(key)) continue;
            if (capture == null) capture = new Capture(key, source.live, source);
            if (!captureStep(capture)) break;
            if (capture.limit != null) {
                source.captureLimit = capture.limit;
                source.unavailable = UnavailableReason.CAPTURE_LIMIT;
            }
            else {
                source.capturedBeHashes = capture.beHashes;
                shapes.encode(key, capture.snapshot(), tick);
                source.lastCaptureTick = tick;
            }
            capture = null;
            break;
        }
    }

    private boolean captureStep(Capture work) {
        long start = nanoClock.getAsLong();
        if (budgetTick != tick) { budgetTick = tick; captureNanos = 0; }
        boolean finished = work.step(start + Math.max(0, DEMAND_NANOS - captureNanos));
        captureNanos += nanoClock.getAsLong() - start;
        return finished;
    }

    private final class Capture {
        private final SableShapes.Key key;
        private final Object live;
        private final long revision;
        private final int x, y, z;
        private final java.util.Iterator<?> holders;
        private final List<SableShapes.SectionCopy> sections = new ArrayList<>();
        private final ClientSableView.Bounds bounds;
        private final Map<Long, SubLevelData.LightEmitter> emitters = new LinkedHashMap<>();
        private final List<SubLevelData.BlockEntityTag> tags = new ArrayList<>();
        private final Long2IntOpenHashMap beHashes = new Long2IntOpenHashMap();
        private final SubLevelShapeCodec.TagBudget tagBudget = new SubLevelShapeCodec.TagBudget();
        private final CreateSubLevelContraptions.Capture contraptions;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private LevelChunk chunk;
        private java.util.Iterator<BlockEntity> blockEntities;
        private SableShapes.SectionCopy lights;
        private int index, lightIndex;
        private String limit;

        Capture(SableShapes.Key key, Object live, Source source) {
            this.key = key; this.live = live; revision = source.dirtyRevision;
            bounds = source.bounds;
            x = SubLevelData.midpoint(bounds.minX(), bounds.maxX()); y = SubLevelData.midpoint(bounds.minY(), bounds.maxY());
            z = SubLevelData.midpoint(bounds.minZ(), bounds.maxZ());
            holders = List.copyOf(bridge.holders(bridge.plot(live))).iterator();
            contraptions = Platform.isLoaded("create") && !source.parts.isEmpty()
                    ? new CreateSubLevelContraptions.Capture(source.parts, x, y, z, tagBudget) : null;
        }
        boolean step(long deadline) {
            while (nanoClock.getAsLong() < deadline) {
                if (lights != null) {
                    int end = Math.min(4096, lightIndex + 64);
                    while (lightIndex < end) {
                        int i = lightIndex++, dx = i & 15, dy = i >> 8, dz = (i >> 4) & 15;
                        var state = lights.states().get(dx, dy, dz);
                        if (!state.isAir()) recordLight(state, pos.set(lights.x() + dx, lights.y() + dy, lights.z() + dz));
                    }
                    if (lightIndex == 4096) lights = null;
                    continue;
                }
                if (chunk == null || index == chunk.getSectionsCount()) {
                    if (blockEntities != null && blockEntities.hasNext()) {
                        var entity = blockEntities.next();
                        var at = entity.getBlockPos();
                        if (!inside(at)) continue;
                        var state = chunk.getBlockState(at);
                        if (state.isAir()) continue;
                        recordLight(state, at);
                        if (!tagBudget.full() || beHashes.size() < SubLevelShapeCodec.MAX_BLOCK_ENTITIES) {
                            var update = SableVisualTags.updateTag(entity);
                            if (beHashes.size() < SubLevelShapeCodec.MAX_BLOCK_ENTITIES && update != null && !update.isEmpty())
                                beHashes.put(at.asLong(), SableVisualTags.hash(update));
                            var tag = SableVisualTags.bounded(at.getX() - x, at.getY() - y, at.getZ() - z, update, tagBudget);
                            if (tag != null) tags.add(tag);
                        }
                        continue;
                    }
                    if (!holders.hasNext()) {
                        try { return contraptions == null || contraptions.step(deadline, nanoClock); }
                        catch (SubLevelShapeCodec.LimitException e) { limit = "contraption-limit (blocks or block coordinates)"; return true; }
                    }
                    chunk = bridge.chunk(holders.next()); index = 0;
                    if (chunk == null) continue;
                    blockEntities = List.copyOf(chunk.getBlockEntities().values()).iterator();
                }
                var section = chunk.getSections()[index++];
                if (section.hasOnlyAir()) continue;
                if (sections.size() == MAX_SECTIONS) { limit = "sections > " + MAX_SECTIONS; return true; }
                var copied = new SableShapes.SectionCopy(chunk.getPos().getMinBlockX(), (chunk.getMinSection() + index - 1) << 4,
                        chunk.getPos().getMinBlockZ(), section.getStates().copy());
                sections.add(copied);
                if (section.maybeHas(state -> state.getLightEmission() > 0)) { lights = copied; lightIndex = 0; }
            }
            return false;
        }
        private boolean inside(BlockPos p) {
            return p.getX() >= bounds.minX() && p.getX() <= bounds.maxX() && p.getY() >= bounds.minY() && p.getY() <= bounds.maxY()
                    && p.getZ() >= bounds.minZ() && p.getZ() <= bounds.maxZ() && Math.abs((long) p.getX() - x) <= 4096
                    && Math.abs((long) p.getY() - y) <= 2047 && Math.abs((long) p.getZ() - z) <= 4096;
        }
        private void recordLight(net.minecraft.world.level.block.state.BlockState state, BlockPos p) {
            if (!inside(p)) return;
            int emission = Math.max(0, Math.min(15, state.getLightEmission(chunk.getLevel(), p)));
            if (emission == 0) emitters.remove(p.asLong());
            else if (emitters.size() < SubLevelShapeCodec.MAX_BLOCKS || emitters.containsKey(p.asLong()))
                emitters.put(p.asLong(), new SubLevelData.LightEmitter(p.getX() - x, p.getY() - y, p.getZ() - z, emission));
        }
        SableShapes.Snapshot snapshot() {
            return new SableShapes.Snapshot(x, y, z, sections, List.copyOf(emitters.values()), tags,
                    contraptions == null ? List.of() : contraptions.result);
        }
    }
}
