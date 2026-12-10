package dev.voxydistant.server.objects;

import dev.voxydistant.objects.VetturaRoadData.ChunkKey;
import dev.voxydistant.objects.VetturaRoadPackets.ChunkAdded;
import dev.voxydistant.server.RemoteServer;
import java.util.*;

/** The active set is stable across ticks; a full cache never evicts another active request. */
final class VetturaRoadSources {
    static final int MAX_CHUNKS = 512, MAX_BYTES = 16 << 20;
    private final SortedMap<UUID, List<ChunkKey>> demands = new TreeMap<>();
    private final LinkedHashMap<ChunkKey, ChunkAdded> ready = new LinkedHashMap<>(16, .75f, true);
    private final Map<ChunkKey, Long> revisions = new HashMap<>();
    private final Set<ChunkKey> unavailable = new HashSet<>(), capacityBlocked = new HashSet<>();
    private Set<ChunkKey> active = Set.of();
    private final ArrayDeque<ChunkKey> readOrder = new ArrayDeque<>();
    private long revision;
    private int bytes;
    private ChunkKey pending;

    void begin() { demands.clear(); }
    void demand(UUID observer, List<ChunkKey> keys) { demands.put(observer, keys); }
    static Set<ChunkKey> select(Collection<List<ChunkKey>> demands, int limit) {
        var selected = new LinkedHashSet<ChunkKey>();
        for (int rank = 0; rank < limit && selected.size() < limit; rank++) {
            boolean any = false;
            for (var keys : demands) if (rank < keys.size()) {
                any = true; selected.add(keys.get(rank));
                if (selected.size() == limit) break;
            }
            if (!any) break;
        }
        return selected;
    }
    void tick(VetturaRoadServer server) {
        updateActive(select(demands.values(), MAX_CHUNKS));
        if (pending != null) return;
        int attempts = 0;
        for (int checked = readOrder.size(); checked > 0 && attempts < 8; checked--) {
            var key = readOrder.removeFirst();
            if (ready.containsKey(key) || unavailable.contains(key) || capacityBlocked.contains(key)) { readOrder.addLast(key); continue; }
            attempts++;
            long version = revisions.computeIfAbsent(key, ignored -> ++revision);
            var admission = RemoteServer.readRoadChunk(key, version, result -> {
                pending = null;
                if (result == null) return;
                if (!result.available()) { if (active.contains(key)) unavailable.add(key); return; }
                if (!result.hasRoad()) { server.absent(key); return; }
                if (active.contains(key)) store(key, result.packet());
            });
            if (admission == RemoteServer.TrackReadAdmission.BUSY) { readOrder.addFirst(key); return; }
            readOrder.addLast(key);
            if (admission == RemoteServer.TrackReadAdmission.UNAVAILABLE) unavailable.add(key);
            if (admission == RemoteServer.TrackReadAdmission.ACCEPTED) { pending = key; return; }
        }
    }
    void updateActive(Set<ChunkKey> selected) {
        if (!selected.equals(active)) {
            capacityBlocked.clear();
            readOrder.removeIf(key -> !selected.contains(key));
            for (var key : selected) if (!active.contains(key)) readOrder.addLast(key);
            active = selected;
        }
        unavailable.retainAll(active);
        revisions.keySet().removeIf(key -> !ready.containsKey(key) && !active.contains(key) && !key.equals(pending));
    }
    boolean store(ChunkKey key, ChunkAdded packet) {
        int size = packet.payload().length;
        while (bytes + size > MAX_BYTES || ready.size() >= MAX_CHUNKS) {
            var victim = ready.keySet().stream().filter(candidate -> !active.contains(candidate)).findFirst().orElse(null);
            if (victim == null) { capacityBlocked.add(key); return false; }
            bytes -= ready.remove(victim).payload().length;
        }
        ready.put(key, packet); bytes += size;
        return true;
    }
    void invalidate(ChunkKey key) {
        var old = ready.remove(key);
        if (old != null) { bytes -= old.payload().length; capacityBlocked.clear(); }
        else capacityBlocked.remove(key);
        unavailable.remove(key);
        if (active.contains(key) || key.equals(pending)) revisions.put(key, ++revision);
    }
    boolean current(ChunkKey key, long version) { return Objects.equals(revisions.get(key), version); }
    void saved(ChunkKey key) { unavailable.remove(key); }
    ChunkAdded get(ChunkKey key) { return active.contains(key) ? ready.get(key) : null; }
}
