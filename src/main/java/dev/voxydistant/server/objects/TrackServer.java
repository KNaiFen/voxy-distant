package dev.voxydistant.server.objects;

import dev.voxydistant.compat.create.TrackSources;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.TrackPackets;
import dev.voxydistant.objects.create.TrackData;
import net.minecraft.server.level.ServerPlayer;
import java.util.*;

/** Static curves have their own capacity and never consume entity handles. */
final class TrackServer {
    private record Ranked<T>(T item, double distance) {}
    interface Sender { boolean send(Object message, int bytes, boolean permitted); }
    static final class View {
        final Map<TrackData.CurveKey, Long> known = new LinkedHashMap<>();
        final Map<TrackData.ChunkKey, Long> chunks = new LinkedHashMap<>();
        boolean enabled;
        int radius, capacity, chunkCapacity;
        long generation = -1;
        int selectionX, selectionY, selectionZ, lastRadius, lastCapacity, lastChunkCapacity;
        boolean lastEnabled;
        List<TrackData.Curve> desired = List.of();
        Map<TrackData.CurveKey, TrackData.Curve> desiredByKey = Map.of();
        List<TrackData.ChunkKey> desiredChunks = List.of();
        Set<TrackData.ChunkKey> desiredChunkSet = Set.of();
        void reset() { known.clear(); chunks.clear(); desired = List.of(); desiredByKey = Map.of(); desiredChunks = List.of(); desiredChunkSet = Set.of(); enabled = false; generation = -1; }
    }
    private TrackServer() {}
    static void subscribe(View view, TrackPackets.Subscription message) {
        view.enabled = message.enabled(); view.radius = message.radius(); view.capacity = message.maxCurves(); view.generation = -1;
        view.chunkCapacity = message.maxChunks();
    }
    static void tick(View view, ServerPlayer player, int epoch, boolean create, Sender sender) {
        boolean enabled = create && view.enabled && DistantConfig.SERVER_TRACKS.get();
        int radius = Math.min(view.radius, DistantConfig.SERVER_TRACK_RADIUS.get());
        int capacity = Math.min(view.capacity, DistantConfig.SERVER_TRACK_LIMIT.get());
        int chunkCapacity = Math.min(view.chunkCapacity, DistantConfig.SERVER_TRACK_CHUNK_LIMIT.get());
        long generation = create ? TrackSources.generation() : 0;
        int x = player.blockPosition().getX() >> 4, y = player.blockPosition().getY() >> 4, z = player.blockPosition().getZ() >> 4;
        if (view.generation != generation || x != view.selectionX || y != view.selectionY || z != view.selectionZ
                || enabled != view.lastEnabled || radius != view.lastRadius || capacity != view.lastCapacity || chunkCapacity != view.lastChunkCapacity) {
            var selected = new ArrayList<Ranked<TrackData.Curve>>();
            var chunks = new ArrayList<Ranked<TrackData.ChunkKey>>();
            if (enabled) {
                var dimension = player.level().dimension().location();
                double limit = (double)radius * radius;
                var position = player.position();
                for (var curve : TrackSources.values()) if (curve.key().dimension().equals(dimension)) {
                    double distance = TrackSources.distanceToSqr(curve.key(), position);
                    if (distance <= limit) selected.add(new Ranked<>(curve, distance));
                }
                selected.sort(Comparator.comparingDouble(Ranked::distance));
                if (selected.size() > capacity) selected.subList(capacity, selected.size()).clear();
                for (var key : TrackSources.candidates()) if (key.dimension().equals(dimension)) {
                    double distance = chunkDistance(key, player);
                    if (distance <= limit) chunks.add(new Ranked<>(key, distance));
                }
                chunks.sort(Comparator.comparingDouble(Ranked::distance));
                if (chunks.size() > chunkCapacity) chunks.subList(chunkCapacity, chunks.size()).clear();
            }
            view.desired = selected.stream().map(Ranked::item).toList(); view.generation = generation;
            var desiredByKey = new HashMap<TrackData.CurveKey, TrackData.Curve>();
            for (var curve : view.desired) desiredByKey.put(curve.key(), curve);
            view.desiredByKey = Map.copyOf(desiredByKey);
            view.desiredChunks = chunks.stream().map(Ranked::item).toList();
            view.desiredChunkSet = Set.copyOf(view.desiredChunks);
            view.selectionX = x; view.selectionY = y; view.selectionZ = z;
            view.lastEnabled = enabled; view.lastRadius = radius; view.lastCapacity = capacity;
            view.lastChunkCapacity = chunkCapacity;
        }
        StraightTrackSources.demand(player.getUUID(), view.desiredChunks);
        for (var iterator = view.known.entrySet().iterator(); iterator.hasNext();) {
            var item = iterator.next();
            if (view.desiredByKey.containsKey(item.getKey())) continue;
            if (!sender.send(new TrackPackets.Removed(epoch, item.getKey(), item.getValue()), TrackPackets.removedBytes(item.getKey()), true)) return;
            iterator.remove();
        }
        for (var curve : view.desired) {
            if (Objects.equals(view.known.get(curve.key()), curve.version())) continue;
            if (!sender.send(new TrackPackets.Added(epoch, curve), TrackPackets.addedBytes(curve), true)) return;
            view.known.put(curve.key(), curve.version());
        }
        for (var iterator = view.chunks.entrySet().iterator(); iterator.hasNext();) {
            var item = iterator.next();
            if (view.desiredChunkSet.contains(item.getKey()) && StraightTrackSources.get(item.getKey()) != null) continue;
            if (!sender.send(new TrackPackets.StraightRemoved(epoch, item.getKey(), item.getValue()), 96, true)) return;
            iterator.remove();
        }
        boolean sent = false;
        for (var key : view.desiredChunks) {
            var chunk = StraightTrackSources.get(key);
            if (chunk == null || Objects.equals(view.chunks.get(key), chunk.version())) continue;
            if (!sender.send(new TrackPackets.StraightAdded(epoch, chunk), StraightTrackSources.bytes(key), !sent)) return;
            view.chunks.put(key, chunk.version()); sent = true;
        }
    }
    private static double chunkDistance(TrackData.ChunkKey key, ServerPlayer player) {
        double dx = Math.max(key.x() * 16.0 - player.getX(), Math.max(0, player.getX() - (key.x() * 16.0 + 16)));
        double dz = Math.max(key.z() * 16.0 - player.getZ(), Math.max(0, player.getZ() - (key.z() * 16.0 + 16)));
        return dx * dx + dz * dz;
    }
}
