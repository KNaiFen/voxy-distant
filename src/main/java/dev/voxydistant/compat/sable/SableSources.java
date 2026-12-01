package dev.voxydistant.compat.sable;

import com.mojang.logging.LogUtils;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Main-thread source of Sable poses and immutable copies of its plot sections. */
public final class SableSources {
    private static final int MAX_SECTIONS = 512;
    private static SableSources instance;
    private final SableBridge.Server bridge;
    private final MinecraftServer server;
    private final SableShapes shapes;
    private final Map<ServerLevel, Object> containers = new IdentityHashMap<>();
    private final Map<SubLevelData.Key, Source> sources = new LinkedHashMap<>();
    private final Map<SubLevelData.Key, SableStore.Generation> generations = new LinkedHashMap<>();
    private Future<List<SableStore.Header>> scan;
    private Capture capture;
    private long tick, budgetTick = -1, captureNanos;

    private static final class Source {
        Object live;
        SubLevelData.Pose pose;
        ClientSableView.Bounds bounds;
        int version;
        long dirtyRevision, versionRevision, lastDirtyTick, versionTick;
        UnavailableReason unavailable;
        Future<UnavailableReason> persisted;
    }

    private SableSources(MinecraftServer server, SableBridge.Server bridge) {
        this.bridge = bridge; this.server = server;
        var store = new SableStore(server.getWorldPath(LevelResource.ROOT).resolve("data/voxy-distant-sable"));
        shapes = new SableShapes(store);
        scan = shapes.scan();
    }
    public static void start(MinecraftServer server) {
        var bridge = SableBridge.server();
        if (bridge != null) {
            instance = new SableSources(server, bridge);
            instance.discover();
        }
    }
    public static boolean active() { return instance != null; }
    public static SableShapes shapes() { return instance == null ? null : instance.shapes; }
    public static void serverTick() { if (instance != null) instance.discover(); }

    public static void stop() {
        var current = instance;
        if (current == null) return;
        instance = null; // The container may notify removal again as its level closes.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2000);
        for (var level : current.server.getAllLevels()) {
            var container = current.bridge.container(level);
            if (container == null) continue;
            for (var subLevel : current.bridge.all(container)) if (!current.bridge.removed(subLevel))
                current.sleep(key(level, current.bridge.id(subLevel)), subLevel, deadline);
        }
        if (!current.shapes.stop(deadline)) LogUtils.getLogger().warn("Sable LOD store did not drain within 2000 ms");
    }

    public static void blockChanged(ServerLevel level, int chunkX, int chunkZ) {
        var active = instance;
        if (active == null) return;
        Object container = active.containers.get(level);
        if (container == null) return;
        Object subLevel = active.bridge.changedSubLevel(container, chunkX, chunkZ);
        if (subLevel == null) return;
        var source = active.sources.get(key(level, active.bridge.id(subLevel)));
        if (source != null && source.live == subLevel) {
            source.dirtyRevision++;
            source.lastDirtyTick = active.server.getTickCount();
        }
    }

    private static SubLevelData.Key key(ServerLevel level, java.util.UUID id) {
        return new SubLevelData.Key(id, level.dimension().location().toString());
    }

    private void discover() {
        tick = server.getTickCount();
        if (scan != null && scan.isDone()) {
            try {
                for (var header : SableShapes.result(scan)) {
                    var pose = header.pose();
                    if (generations.containsKey(pose.key())) continue; // A removal won the race with startup IO.
                    var source = new Source(); source.version = pose.shapeVersion(); source.pose = atTick(pose, tick);
                    sources.put(pose.key(), source);
                    generations.put(pose.key(), new SableStore.Generation(source.version));
                }
            } catch (IllegalStateException e) { LogUtils.getLogger().warn("Could not scan the Sable LOD store", e); }
            scan = null;
        }
        for (var level : server.getAllLevels()) {
            Object container = bridge.container(level);
            if (container == null) continue;
            if (containers.put(level, container) != container)
                bridge.observe(container, (subLevel, unload) -> {
                    if (instance == this) onRemoved(key(level, bridge.id(subLevel)), subLevel, unload);
                });
            if (scan != null) continue;
            for (Object subLevel : bridge.all(container)) if (!bridge.removed(subLevel)) sample(key(level, bridge.id(subLevel)), subLevel, false);
        }
        for (var source : sources.values()) {
            if (source.persisted != null && source.persisted.isDone()) {
                source.unavailable = SableShapes.result(source.persisted); source.persisted = null;
            }
            if (source.live == null && source.pose != null) source.pose = atTick(source.pose, tick);
        }
    }

    private Source sample(SubLevelData.Key key, Object subLevel, boolean force) {
        var bounds = bridge.plotBounds(bridge.plot(subLevel));
        if (!bounds.nonempty()) return null;
        var source = sources.computeIfAbsent(key, ignored -> new Source());
        boolean newInstance = source.live != subLevel;
        if (!bounds.equals(source.bounds)) { source.dirtyRevision++; source.lastDirtyTick = tick; }
        if (newInstance || source.dirtyRevision != source.versionRevision
                && (force || tick - source.lastDirtyTick >= 10 || tick - source.versionTick >= 20)) {
            source.version = Math.toIntExact(generations.computeIfAbsent(key, ignored -> new SableStore.Generation()).advance());
            source.versionRevision = source.dirtyRevision; source.versionTick = tick;
            source.unavailable = null; source.persisted = null;
        }
        source.live = subLevel; source.bounds = bounds;
        source.pose = bridge.pose(subLevel, key, tick, source.version, false, bounds);
        return source;
    }

    private void onRemoved(SubLevelData.Key key, Object subLevel, boolean unload) {
        if (unload) { sleep(key, subLevel, 0); return; }
        sources.remove(key);
        var guard = generations.computeIfAbsent(key, ignored -> new SableStore.Generation());
        shapes.delete(key, guard, guard.advance());
    }

    private void sleep(SubLevelData.Key key, Object subLevel, long stopDeadline) {
        tick = server.getTickCount();
        var source = sample(key, subLevel, true);
        if (source == null) return;
        var p = source.pose;
        source.pose = new SubLevelData.Pose(key, tick, p.x(), p.y(), p.z(), p.qx(), p.qy(), p.qz(), p.qw(), p.rx(), p.ry(), p.rz(), p.boundingRadius(), p.shapeVersion(), true);
        source.live = null;
        var shape = new SableShapes.Key(key, source.version);
        SableShapes.Snapshot snapshot = null;
        if (!shapes.contains(shape) && source.unavailable == null) {
            boolean canCapture = stopDeadline == 0 ? shapes.canPersistSnapshot()
                    : System.nanoTime() < stopDeadline && shapes.awaitSnapshotRoom(stopDeadline, tick);
            if (!canCapture) source.unavailable = UnavailableReason.CAPTURE_LIMIT;
            else {
                var finalCapture = capture != null && capture.key.equals(shape) && capture.live == subLevel
                        && capture.revision == source.dirtyRevision ? capture : new Capture(shape, subLevel, source);
                if (finalCapture == capture) capture = null;
                // This is the last occasion to copy remaining sections before Sable destroys the plot.
                if (!captureStep(finalCapture, stopDeadline) || finalCapture.tooLarge) source.unavailable = UnavailableReason.CAPTURE_LIMIT;
                else snapshot = finalCapture.snapshot();
            }
        }
        var guard = generations.get(key);
        if (source.unavailable == null) {
            source.persisted = shapes.persist(source.pose, snapshot, guard, guard.current());
        } else {
            shapes.delete(key, guard, guard.current());
        }
    }

    private static SubLevelData.Pose atTick(SubLevelData.Pose p, long tick) {
        return new SubLevelData.Pose(p.key(), tick, p.x(), p.y(), p.z(), p.qx(), p.qy(), p.qz(), p.qw(), p.rx(), p.ry(), p.rz(),
                p.boundingRadius(), p.shapeVersion(), p.dormant());
    }

    public static Collection<SubLevelData.Pose> poses() {
        var active = instance;
        if (active == null) return List.of();
        var result = new ArrayList<SubLevelData.Pose>(active.sources.size());
        for (var source : active.sources.values()) if (source.pose != null) result.add(source.pose);
        return result;
    }

    public static UnavailableReason unavailable(SableShapes.Key key) {
        var source = instance.sources.get(key.object());
        if (source == null || source.version != key.version()) return UnavailableReason.MISSING;
        return source.unavailable;
    }

    public static void demand(Set<SableShapes.Key> wanted) {
        var active = instance;
        if (active != null) active.capture(wanted);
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
            if (source.dirtyRevision != source.versionRevision || capture != null && !capture.key.equals(key)) continue;
            if (capture == null) capture = new Capture(key, source.live, source);
            if (!captureStep(capture, 0)) break;
            if (capture.tooLarge) source.unavailable = UnavailableReason.CAPTURE_LIMIT;
            else shapes.encode(key, capture.snapshot(), tick);
            capture = null;
            break;
        }
    }

    private boolean captureStep(Capture work, long stopDeadline) {
        long start = System.nanoTime();
        if (stopDeadline != 0) return work.step(stopDeadline);
        if (budgetTick != tick) { budgetTick = tick; captureNanos = 0; }
        boolean finished = work.step(start + Math.max(0, 500_000 - captureNanos));
        captureNanos += System.nanoTime() - start;
        return finished;
    }

    private final class Capture {
        private final SableShapes.Key key;
        private final Object live;
        private final long revision;
        private final int x, y, z;
        private final java.util.Iterator<?> holders;
        private final List<SableShapes.SectionCopy> sections = new ArrayList<>();
        private LevelChunk chunk;
        private int index;
        private boolean tooLarge;

        Capture(SableShapes.Key key, Object live, Source source) {
            this.key = key; this.live = live; revision = source.dirtyRevision;
            var b = source.bounds;
            x = SubLevelData.midpoint(b.minX(), b.maxX()); y = SubLevelData.midpoint(b.minY(), b.maxY()); z = SubLevelData.midpoint(b.minZ(), b.maxZ());
            holders = List.copyOf(bridge.holders(bridge.plot(live))).iterator();
        }
        boolean step(long deadline) {
            while (System.nanoTime() < deadline) {
                if (chunk == null || index == chunk.getSectionsCount()) {
                    if (!holders.hasNext()) return true;
                    chunk = bridge.chunk(holders.next()); index = 0;
                }
                var section = chunk.getSections()[index++];
                if (section.hasOnlyAir()) continue;
                if (sections.size() == MAX_SECTIONS) { tooLarge = true; return true; }
                sections.add(new SableShapes.SectionCopy(chunk.getPos().getMinBlockX(), (chunk.getMinSection() + index - 1) << 4,
                        chunk.getPos().getMinBlockZ(), section.getStates().copy()));
            }
            return false;
        }
        SableShapes.Snapshot snapshot() { return new SableShapes.Snapshot(x, y, z, List.copyOf(sections)); }
    }
}
