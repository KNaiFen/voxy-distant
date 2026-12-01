package dev.voxydistant.server.objects;

import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.objects.TrackPackets;
import dev.voxydistant.server.RemoteServer;
import java.util.*;

/** Owner-thread bounded directory of real track block states. */
public final class StraightTrackSources {
    private static final LinkedHashMap<TrackData.ChunkKey, TrackData.StraightChunk> ready = new LinkedHashMap<>(16, .75f, true);
    private static final Set<TrackData.ChunkKey> unavailable = new HashSet<>();
    private static final Set<TrackData.ChunkKey> capacityBlocked = new HashSet<>();
    private static final Map<TrackData.ChunkKey, Integer> sizes = new HashMap<>();
    private static final Map<TrackData.ChunkKey, Long> revisions = new HashMap<>();
    private static final SortedMap<UUID, List<TrackData.ChunkKey>> demands = new TreeMap<>();
    private static Set<TrackData.ChunkKey> active = Set.of();
    private static final ArrayDeque<TrackData.ChunkKey> readOrder = new ArrayDeque<>();
    private static TrackData.ChunkKey pending;
    private static long epoch, generation, invalidations, evicted, rejected;
    private static long revision;
    private static int blocks;
    private StraightTrackSources() {}
    static void begin() { demands.clear(); }
    static void demand(UUID observer, List<TrackData.ChunkKey> keys) { demands.put(observer, keys); }
    static void tick() {
        // Stable rank-by-rank admission gives each observer its nearest columns without tick-order churn.
        var selected = new LinkedHashSet<TrackData.ChunkKey>();
        for (int rank = 0; rank < 128 && selected.size() < 256; rank++) {
            boolean any = false;
            for (var keys : demands.values()) if (rank < keys.size()) {
                any = true; selected.add(keys.get(rank));
                if (selected.size() == 256) break;
            }
            if (!any) break;
        }
        if (!selected.equals(active)) {
            capacityBlocked.clear();
            readOrder.removeIf(key -> !selected.contains(key));
            for (var key : selected) if (!active.contains(key)) readOrder.addLast(key);
            active = selected;
        }
        unavailable.retainAll(active);
        revisions.keySet().removeIf(key -> !ready.containsKey(key) && !active.contains(key) && !key.equals(pending));
        if (pending != null) return;
        // Stable cache admission and fair read attempts are separate: a large disk read may not fit
        // while a later live snapshot does. Keep our position across ticks and demand changes.
        int attempts = 0;
        for (int checked = readOrder.size(); checked > 0 && attempts < 8; checked--) {
            var key = readOrder.removeFirst();
            if (ready.containsKey(key) || unavailable.contains(key) || capacityBlocked.contains(key)) { readOrder.addLast(key); continue; }
            attempts++;
            long requestEpoch = epoch;
            var admission = RemoteServer.readTrackChunk(key, result -> {
                if (requestEpoch != epoch) return;
                pending = null;
                if (!active.contains(key) || result == null) return;
                if (!result.available()) { unavailable.add(key); return; }
                var value = result.chunk();
                while (blocks + value.blocks().size() > 32768 || ready.size() >= 256) {
                    var victim = ready.keySet().stream().filter(candidate -> !active.contains(candidate)).findFirst().orElse(null);
                    if (victim == null) { rejected++; capacityBlocked.add(key); return; }
                    blocks -= ready.remove(victim).blocks().size(); sizes.remove(victim); evicted++;
                }
                ready.put(key, value); sizes.put(key, TrackPackets.straightBytes(value)); blocks += value.blocks().size(); generation++;
            });
            if (admission == RemoteServer.TrackReadAdmission.BUSY) { readOrder.addFirst(key); return; }
            readOrder.addLast(key);
            if (admission == RemoteServer.TrackReadAdmission.UNAVAILABLE) { unavailable.add(key); continue; }
            if (admission == RemoteServer.TrackReadAdmission.ACCEPTED) { pending = key; return; }
        }
    }
    public static void invalidate(TrackData.ChunkKey key) {
        if (!ready.containsKey(key) && !unavailable.contains(key) && !active.contains(key) && !key.equals(pending)) return;
        var old = ready.remove(key);
        if (old != null) { blocks -= old.blocks().size(); capacityBlocked.clear(); }
        else capacityBlocked.remove(key);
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
        epoch++; ready.clear(); sizes.clear(); revisions.clear(); unavailable.clear(); capacityBlocked.clear(); demands.clear(); active = Set.of(); readOrder.clear(); pending = null; blocks = 0; generation++;
    }
    public static Map<String, Object> diagnostics() {
        return Map.of("chunks", ready.size(), "blocks", blocks, "demand", active.size(), "reading", pending != null,
                "unavailable", unavailable.size(), "capacityBlocked", capacityBlocked.size(), "invalidations", invalidations, "evicted", evicted, "rejected", rejected);
    }
}
