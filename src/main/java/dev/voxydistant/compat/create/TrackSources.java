package dev.voxydistant.compat.create;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.objects.create.TrackData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import java.util.*;

/** Incremental graph directory, read only after the railway worker has joined. */
public final class TrackSources {
    private static final int WORK_PER_TICK = 256, MAX_CURVES = 32768;
    private static final Set<TrackGraph> dirty = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Map<UUID, Scan> scans = new LinkedHashMap<>();
    private static final Map<UUID, Map<TrackData.CurveKey, TrackData.Curve>> graphs = new HashMap<>();
    private static final Map<TrackData.CurveKey, TrackData.Curve> overrides = new HashMap<>();
    private static final Map<TrackData.CurveKey, TrackData.Curve> directory = new LinkedHashMap<>();
    private static final Map<TrackData.CurveKey, UUID> owners = new HashMap<>();
    private static final Map<TrackData.CurveKey, AABB> bounds = new HashMap<>();
    private static final Map<TrackData.CurveKey, TrackData.Curve> pendingOverrides = new LinkedHashMap<>();
    private static final Map<TrackData.CurveKey, AABB> overrideBounds = new HashMap<>();
    private static final Map<TrackData.ChunkKey, Map<Long, net.minecraft.nbt.CompoundTag>> blockAppearances = new HashMap<>();
    private static final Map<UUID, Set<TrackData.ChunkKey>> graphChunks = new HashMap<>();
    private static Set<TrackData.ChunkKey> candidates = Set.of();
    private static MinecraftServer server;
    private static boolean seeded;
    private static long version, generation, maxNanos;
    private static int work, skipped, staged;
    private static int cursor;
    private static final class Scan {
        final TrackGraph graph;
        final Iterator<TrackNodeLocation> nodes;
        Iterator<TrackEdge> edges = Collections.emptyIterator();
        ResourceLocation dimension;
        final Map<TrackData.CurveKey, TrackData.Curve> values = new LinkedHashMap<>();
        final Map<TrackData.CurveKey, AABB> boxes = new HashMap<>();
        final Set<TrackData.ChunkKey> chunks = new HashSet<>();
        Iterator<TrackData.ChunkKey> line = Collections.emptyIterator();
        Scan(TrackGraph graph) { this.graph = graph; this.nodes = graph.getNodes().iterator(); }
    }
    private TrackSources() {}
    public static synchronized void changed(TrackGraph graph) {
        if (server == null || Create.RAILWAYS.trackNetworks.get(graph.id) != graph) return;
        dirty.add(graph);
    }
    public static synchronized void removed(TrackGraph graph) { if (server != null) dirty.add(graph); }
    public static synchronized void start(MinecraftServer active) { stop(); server = active; }
    public static synchronized void stop() {
        server = null; seeded = false; dirty.clear(); scans.clear(); graphs.clear(); overrides.clear();
        directory.clear(); owners.clear(); bounds.clear(); overrideBounds.clear(); pendingOverrides.clear(); blockAppearances.clear(); graphChunks.clear(); candidates = Set.of(); version = generation = maxNanos = 0; work = skipped = staged = cursor = 0;
    }
    /** Owner notifications preserve changes that Steam 'n' Rails does not write back into its graph. */
    public static void blockChanged(TrackBlockEntity block) {
        if (block.getLevel() == null || block.getLevel().isClientSide || server == null) return;
        var chunk = new TrackData.ChunkKey(block.getLevel().dimension().location(), block.getBlockPos().getX() >> 4, block.getBlockPos().getZ() >> 4);
        var plotFilter = SableBridge.plotFilter(block.getLevel());
        if (plotFilter.test(chunk.x(), chunk.z())) return;
        if (dev.voxydistant.server.objects.StraightTrackSources.tracked(chunk)) {
            var saved = block.saveWithoutMetadata(block.getLevel().registryAccess()); var appearance = new net.minecraft.nbt.CompoundTag();
            for (var name : List.of("Smoothing", "Casing", "Alternate")) if (saved.contains(name)) appearance.put(name, saved.get(name).copy());
            var previous = blockAppearances.computeIfAbsent(chunk, ignored -> new HashMap<>()).put(block.getBlockPos().asLong(), appearance);
            if (!appearance.equals(previous)) dev.voxydistant.server.objects.StraightTrackSources.invalidate(chunk);
        }
        var dimension = block.getLevel().dimension().location();
        for (var curve : block.getConnections().values()) {
            if (!curve.isPrimary() || touchesPlot(curve, plotFilter)) continue;
            var value = copy(dimension, curve);
            if (value != null && (overrideBounds.size() < MAX_CURVES || overrideBounds.containsKey(value.key()))) {
                pendingOverrides.put(value.key(), value); overrideBounds.put(value.key(), curve.getBounds());
            }
        }
    }
    public static void connectionsRemoved(TrackBlockEntity block, Collection<BezierConnection> connections) {
        var level = block.getLevel();
        if (level == null || level.isClientSide || server == null) return;
        var dimension = level.dimension().location();
        for (var connection : connections) {
            long a = connection.bePositions.getFirst().asLong(), b = connection.bePositions.getSecond().asLong();
            connectionRemoved(dimension, a, b);
        }
    }
    static void connectionRemoved(ResourceLocation dimension, long a, long b) {
        var key = new TrackData.CurveKey(dimension, Math.min(a, b), Math.max(a, b));
        pendingOverrides.remove(key);
        overrides.remove(key);
        overrideBounds.remove(key);
        var owner = owners.get(key);
        if (owner != null) {
            var graph = Create.RAILWAYS.trackNetworks.get(owner);
            if (graph != null) changed(graph);
        }
        for (var scan : scans.values()) if (scan.values.containsKey(key)) changed(scan.graph);
    }
    public static void afterRailTick(MinecraftServer active) {
        if (active != server) return;
        long started = System.nanoTime(); work = 0;
        blockAppearances.keySet().removeIf(key -> !dev.voxydistant.server.objects.StraightTrackSources.tracked(key));
        if (!seeded) {
            for (var graph : Create.RAILWAYS.trackNetworks.values()) changed(graph);
            seeded = true;
        }
        Set<TrackGraph> changes;
        synchronized (TrackSources.class) { changes = Set.copyOf(dirty); dirty.clear(); }
        for (var changed : changes) {
            var graph = changed;
            var current = Create.RAILWAYS.trackNetworks.get(graph.id);
            if (current != null && current != graph) graph = current;
            var previous = scans.remove(graph.id); if (previous != null) staged -= previous.values.size();
            if (Create.RAILWAYS.trackNetworks.get(graph.id) != graph) {
                publish(graph.id, Map.of(), Map.of()); graphs.remove(graph.id); graphChunks.remove(graph.id); refreshCandidates();
            } else scans.put(graph.id, new Scan(graph));
        }
        for (var iterator = pendingOverrides.values().iterator(); iterator.hasNext() && work < WORK_PER_TICK;) {
            var value = iterator.next(); iterator.remove(); work++;
            if (!overrides.containsKey(value.key()) && overrides.size() == MAX_CURVES) { skipped++; continue; }
            overrides.put(value.key(), value);
            if (owners.containsKey(value.key())) put(value, overrideBounds.get(value.key()));
        }
        var activeScans = new ArrayList<>(scans.values());
        var plotFilters = new HashMap<ResourceLocation, SableBridge.ChunkPredicate>();
        java.util.function.Function<ResourceLocation, SableBridge.ChunkPredicate> loadPlotFilter =
                dimension -> SableBridge.plotFilter(active.getLevel(ResourceKey.create(Registries.DIMENSION, dimension)));
        int first = activeScans.isEmpty() ? 0 : Math.floorMod(cursor++, activeScans.size());
        for (int offset = 0; offset < activeScans.size() && work < WORK_PER_TICK; offset++) {
            var scan = activeScans.get((first + offset) % activeScans.size());
            while (work < WORK_PER_TICK && (work == 0 || System.nanoTime() - started < 500_000)) {
                work++;
                if (scan.line.hasNext()) {
                    if (scan.chunks.size() < 65536) {
                        var chunk = scan.line.next();
                        var plotFilter = plotFilters.computeIfAbsent(chunk.dimension(), loadPlotFilter);
                        if (!plotFilter.test(chunk.x(), chunk.z())) scan.chunks.add(chunk);
                    } else { skipped++; scan.line = Collections.emptyIterator(); }
                } else if (scan.edges.hasNext()) {
                    var edge = scan.edges.next();
                    if (!edge.isTurn() && !edge.isInterDimensional()) {
                        var from = edge.getPosition(scan.graph, 0); var to = edge.getPosition(scan.graph, 1);
                        if (from.x < to.x || from.x == to.x && (from.z < to.z || from.z == to.z && from.y < to.y))
                            scan.line = crossedChunks(scan.dimension, from, to);
                    }
                    if (edge.isTurn() && !edge.isInterDimensional() && edge.getTurn().isPrimary()) {
                        var curve = edge.getTurn();
                        var plotFilter = plotFilters.computeIfAbsent(scan.dimension, loadPlotFilter);
                        if (touchesPlot(curve, plotFilter)) continue;
                        var value = copy(scan.dimension, curve);
                        if (value != null) {
                            if (scan.values.containsKey(value.key())) scan.values.put(value.key(), value);
                            else if (staged < MAX_CURVES) { scan.values.put(value.key(), value); staged++; }
                            else skipped++;
                            if (scan.values.containsKey(value.key())) scan.boxes.put(value.key(), curve.getBounds());
                        }
                    }
                } else if (scan.nodes.hasNext()) {
                    var location = scan.nodes.next(); scan.dimension = location.getDimension().location();
                    scan.edges = scan.graph.getConnectionsFrom(scan.graph.locateNode(location)).values().iterator();
                } else {
                    publish(scan.graph.id, scan.values, scan.boxes); graphChunks.put(scan.graph.id, Set.copyOf(scan.chunks)); refreshCandidates();
                    staged -= scan.values.size(); scans.remove(scan.graph.id); break;
                }
            }
            if (System.nanoTime() - started >= 500_000) break;
        }
        maxNanos = Math.max(maxNanos, System.nanoTime() - started);
    }
    private static void publish(UUID graph, Map<TrackData.CurveKey, TrackData.Curve> values, Map<TrackData.CurveKey, AABB> boxes) {
        var old = graphs.getOrDefault(graph, Map.of());
        for (var key : old.keySet()) if (!values.containsKey(key) && graph.equals(owners.get(key))) {
            // A graph can lose a curve before its new owner finishes scanning.
            owners.remove(key); directory.remove(key); bounds.remove(key); generation++;
        }
        var accepted = new LinkedHashMap<TrackData.CurveKey, TrackData.Curve>();
        for (var value : values.values()) {
            if (!directory.containsKey(value.key()) && directory.size() == MAX_CURVES) { skipped++; continue; }
            owners.put(value.key(), graph); put(overrides.getOrDefault(value.key(), value), overrideBounds.getOrDefault(value.key(), boxes.get(value.key())));
            accepted.put(value.key(), value);
        }
        graphs.put(graph, accepted);
    }
    private static void put(TrackData.Curve value, AABB box) {
        var old = directory.get(value.key());
        if (old != null && withVersion(value, old.version()).equals(old)) return;
        directory.put(value.key(), withVersion(value, ++version)); generation++;
        bounds.put(value.key(), box);
    }
    private static TrackData.Curve withVersion(TrackData.Curve c, long value) {
        return new TrackData.Curve(c.key(), value, c.material(), c.start1(), c.start2(), c.axis1(), c.axis2(), c.normal1(), c.normal2(),
                c.firstIsPrimary(), c.girder(), c.hasSmoothing(), c.smoothing1(), c.smoothing2(), c.unsupportedCasing());
    }
    private static boolean touchesPlot(BezierConnection curve, SableBridge.ChunkPredicate plotFilter) {
        var first = curve.bePositions.getFirst();
        var second = curve.bePositions.getSecond();
        return plotFilter.test(first.getX() >> 4, first.getZ() >> 4) || plotFilter.test(second.getX() >> 4, second.getZ() >> 4);
    }
    private static TrackData.Curve copy(ResourceLocation dimension, BezierConnection c) {
        long a = c.bePositions.getFirst().asLong(), b = c.bePositions.getSecond().asLong();
        boolean swap = a > b;
        var first = swap ? c.bePositions.getSecond() : c.bePositions.getFirst();
        var second = swap ? c.bePositions.getFirst() : c.bePositions.getSecond();
        var s1 = c.starts.get(!swap); var s2 = c.starts.get(swap);
        var a1 = c.axes.get(!swap); var a2 = c.axes.get(swap); var n1 = c.normals.get(!swap); var n2 = c.normals.get(swap);
        if (a == b || s1.distanceToSqr(s2) > 512.0 * 512 || s1.distanceToSqr(net.minecraft.world.phys.Vec3.atLowerCornerOf(first)) > 16
                || s2.distanceToSqr(net.minecraft.world.phys.Vec3.atLowerCornerOf(second)) > 16
                || !unit(a1) || !unit(a2) || !unit(n1) || !unit(n2)) { skipped++; return null; }
        boolean smooth = c.smoothing != null;
        int smoothing1 = smooth ? c.smoothing.get(!swap) : 0, smoothing2 = smooth ? c.smoothing.get(swap) : 0;
        if (smoothing1 < -64 || smoothing1 > 64 || smoothing2 < -64 || smoothing2 > 64) { skipped++; return null; }
        return new TrackData.Curve(new TrackData.CurveKey(dimension, Math.min(a, b), Math.max(a, b)), 0, c.getMaterial().id,
                s1, s2, a1, a2, n1, n2, c.isPrimary() != swap, c.hasGirder, smooth,
                smoothing1, smoothing2, c.write(BlockPos.ZERO).contains("Casing"));
    }
    private static boolean unit(net.minecraft.world.phys.Vec3 v) { double length = v.lengthSqr(); return length >= .25 && length <= 2.25; }
    /** The owner thread borrows this read-only view; all values are immutable. */
    public static Collection<TrackData.Curve> values() { return Collections.unmodifiableCollection(directory.values()); }
    public static TrackData.Curve get(TrackData.CurveKey key) { return directory.get(key); }
    public static double distanceToSqr(TrackData.CurveKey key, Vec3 point) {
        var box = bounds.get(key);
        double dx = Math.max(box.minX - point.x, Math.max(0, point.x - box.maxX));
        double dy = Math.max(box.minY - point.y, Math.max(0, point.y - box.maxY));
        double dz = Math.max(box.minZ - point.z, Math.max(0, point.z - box.maxZ));
        return dx * dx + dy * dy + dz * dz;
    }
    public static long generation() { return generation; }
    public static Set<TrackData.ChunkKey> candidates() { return candidates; }
    private static void refreshCandidates() {
        var result = new HashSet<TrackData.ChunkKey>();
        for (var chunks : graphChunks.values()) for (var chunk : chunks) if (result.size() < 65536) result.add(chunk);
        candidates = Set.copyOf(result); generation++;
    }
    private static Iterator<TrackData.ChunkKey> crossedChunks(ResourceLocation dimension, Vec3 from, Vec3 to) {
        return new Iterator<>() {
            int x = (int)Math.floor(from.x / 16), z = (int)Math.floor(from.z / 16), remaining = 4096;
            final int endX = (int)Math.floor(to.x / 16), endZ = (int)Math.floor(to.z / 16);
            final int stepX = Integer.compare(endX, x), stepZ = Integer.compare(endZ, z);
            final double dx = to.x - from.x, dz = to.z - from.z;
            double tX = stepX == 0 ? Double.POSITIVE_INFINITY : ((x + (stepX > 0 ? 1 : 0)) * 16 - from.x) / dx;
            double tZ = stepZ == 0 ? Double.POSITIVE_INFINITY : ((z + (stepZ > 0 ? 1 : 0)) * 16 - from.z) / dz;
            final double dX = stepX == 0 ? Double.POSITIVE_INFINITY : 16 / Math.abs(dx), dZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 16 / Math.abs(dz);
            public boolean hasNext() { return remaining > 0; }
            public TrackData.ChunkKey next() {
                if (!hasNext()) throw new NoSuchElementException();
                var result = new TrackData.ChunkKey(dimension, x, z); remaining--;
                if (x == endX && z == endZ) remaining = 0;
                else if (tX < tZ) { x += stepX; tX += dX; } else if (tZ < tX) { z += stepZ; tZ += dZ; }
                else { x += stepX; z += stepZ; tX += dX; tZ += dZ; }
                return result;
            }
        };
    }
    public static Map<String, Object> diagnostics() {
        return Map.of("curves", directory.size(), "pendingGraphs", scans.size(), "work", work, "skipped", skipped,
                "generation", generation, "maxNanos", maxNanos, "overrides", overrides.size());
    }
}
