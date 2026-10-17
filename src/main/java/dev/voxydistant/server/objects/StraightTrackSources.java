package dev.voxydistant.server.objects;

import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.objects.TrackPackets;
import dev.voxydistant.server.RemoteServer;
import java.util.*;

/** Owner-thread bounded directory of real track block states. */
public final class StraightTrackSources {
    private static final LinkedHashMap<TrackData.ChunkKey, TrackData.StraightChunk> ready = new LinkedHashMap<>(16, .75f, true);
    private static final Set<TrackData.ChunkKey> unavailable = new HashSet<>();
    private static final Map<TrackData.ChunkKey, Integer> sizes = new HashMap<>();
    private static final Map<TrackData.ChunkKey, Long> revisions = new HashMap<>();
    private static final Set<TrackData.ChunkKey> demands = new LinkedHashSet<>();
    private static Set<TrackData.ChunkKey> active = Set.of();
    private static TrackData.ChunkKey pending;
    private static long epoch, generation, invalidations, evicted, rejected;
    private static long revision;
    private static int blocks;
    private StraightTrackSources() {}
    static void begin() { demands.clear(); }
    static void demand(Collection<TrackData.ChunkKey> keys) { for (var key : keys) if (demands.size() < 256) demands.add(key); }
    static void tick() {
        active = Set.copyOf(demands); unavailable.retainAll(active);
        revisions.keySet().removeIf(key -> !ready.containsKey(key) && !active.contains(key) && !key.equals(pending));
        if (pending != null) return;
        for (var key : active) {
            if (ready.containsKey(key) || unavailable.contains(key)) continue;
            long requestEpoch = epoch;
            if (RemoteServer.readTrackChunk(key, result -> {
                if (requestEpoch != epoch) return;
                pending = null;
                if (!active.contains(key) || result == null) return;
                if (!result.available()) { unavailable.add(key); return; }
                var value = result.chunk();
                while (blocks + value.blocks().size() > 32768 || ready.size() >= 256) {
                    var victim = ready.keySet().stream().filter(candidate -> !active.contains(candidate)).findFirst().orElse(null);
                    if (victim == null) { rejected++; unavailable.add(key); return; }
                    blocks -= ready.remove(victim).blocks().size(); sizes.remove(victim); evicted++;
                }
                ready.put(key, value); sizes.put(key, TrackPackets.straightBytes(value)); blocks += value.blocks().size(); generation++;
            })) pending = key;
            return;
        }
    }
    public static void invalidate(TrackData.ChunkKey key) {
        if (!ready.containsKey(key) && !unavailable.contains(key) && !active.contains(key) && !key.equals(pending)) return;
        var old = ready.remove(key); if (old != null) blocks -= old.blocks().size();
        sizes.remove(key);
        revisions.put(key, ++revision);
        unavailable.remove(key); invalidations++; generation++;
    }
    public static long revision(TrackData.ChunkKey key) { return revisions.computeIfAbsent(key, ignored -> ++revision); }
    public static void saved(TrackData.ChunkKey key) { if (unavailable.contains(key)) invalidate(key); }
    public static boolean tracked(TrackData.ChunkKey key) { return ready.containsKey(key) || unavailable.contains(key) || active.contains(key) || key.equals(pending); }
    static TrackData.StraightChunk get(TrackData.ChunkKey key) { return ready.get(key); }
    static int bytes(TrackData.ChunkKey key) { return sizes.get(key); }
    static long generation() { return generation; }
    public static void reset() {
        epoch++; ready.clear(); sizes.clear(); revisions.clear(); unavailable.clear(); demands.clear(); active = Set.of(); pending = null; blocks = 0; generation++;
    }
    public static Map<String, Object> diagnostics() {
        return Map.of("chunks", ready.size(), "blocks", blocks, "demand", active.size(), "reading", pending != null,
                "unavailable", unavailable.size(), "invalidations", invalidations, "evicted", evicted, "rejected", rejected);
    }
}
