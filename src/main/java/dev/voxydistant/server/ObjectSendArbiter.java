package dev.voxydistant.server;

import dev.voxydistant.network.ByteBudget;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Server-owner metadata only. Callers select current packets and commit them only after admission. */
public final class ObjectSendArbiter {
    public enum Lane { TIMELY, TRACK, TRAIN, SUBLEVEL, ROAD }
    private static final int QUANTUM = 32768;
    private static final class Peer {
        final UUID id;
        final EnumMap<Lane, Request> requests = new EnumMap<>(Lane.class);
        double rate;
        boolean timelyBlocked;
        Peer(UUID id) { this.id = id; }
    }
    private static final class Request {
        final Peer peer;
        final Lane lane;
        int bytes, deficit;
        boolean seen, queued;
        Request(Peer peer, Lane lane) { this.peer = peer; this.lane = lane; }
    }
    private final Map<UUID, Peer> peers = new HashMap<>();
    private final ArrayDeque<Request> timely = new ArrayDeque<>(), bulk = new ArrayDeque<>();
    private Request owner;
    private double held;
    private long advanced;
    private boolean yieldToTimely;

    public void begin(UUID id) {
        var peer = peers.computeIfAbsent(id, Peer::new);
        peer.timelyBlocked = false;
        for (var request : peer.requests.values()) request.seen = false;
    }
    public void end(UUID id) {
        var peer = peers.get(id);
        if (peer != null) for (var request : peer.requests.values()) if (!request.seen || request.bytes == 0) {
            remove(request); request.deficit = 0;
        }
    }
    public void clear(UUID id) {
        var peer = peers.remove(id);
        if (peer != null) for (var request : peer.requests.values()) remove(request);
    }
    public void clear(UUID id, Lane lane) {
        var peer = peers.get(id);
        if (peer == null) return;
        var request = peer.requests.remove(lane);
        if (request != null) remove(request);
    }
    public Lane bulkLane(UUID id) { return owner != null && owner.peer.id.equals(id) ? owner.lane : null; }

    private void remove(Request request) {
        if (request.queued) (request.lane == Lane.TIMELY ? timely : bulk).remove(request);
        request.queued = false;
        request.bytes = 0;
        if (owner == request) { owner = null; held = 0; }
    }
    private void advance(long now, double shapeRate) {
        if (timely.isEmpty()) yieldToTimely = false;
        if (owner != null && owner.bytes != 0 && owner.deficit < owner.bytes) {
            bulk.remove(owner); bulk.addLast(owner); owner = null; held = 0;
        }
        if (owner == null && !yieldToTimely) {
            // Two rounds suffice for the supported <=64KiB packets; deficits survive partial quanta.
            for (int left = bulk.size() * 2; left > 0; left--) {
                var next = bulk.removeFirst();
                if (next.deficit < next.bytes) next.deficit = Math.min(65536, next.deficit + QUANTUM);
                bulk.addLast(next);
                if (next.deficit >= next.bytes) { owner = next; advanced = now; break; }
            }
        }
        if (owner != null) {
            double rate = yieldToTimely ? 0 : Math.min(shapeRate, owner.peer.rate * .25);
            held = Math.min(owner.bytes, held + Math.max(0, now - advanced) / 1e9 * rate);
            advanced = now;
        }
    }
    private boolean finishing() {
        if (owner == null || owner.bytes == 0 || yieldToTimely) return false;
        int timelyBytes = timely.isEmpty() ? 0 : Math.min(8192, timely.peekFirst().bytes);
        return held >= owner.bytes - timelyBytes;
    }
    private int available(UUID id, Request requester, ByteBudget total, ByteBudget personal) {
        int globalFloor = 0, personalFloor = 0;
        if (owner != null && owner != requester) {
            globalFloor = (int)Math.ceil(held);
            if (owner.peer.id.equals(id)) personalFloor = globalFloor;
        }
        var urgent = timely.peekFirst();
        if (!finishing() && urgent != null && urgent != requester) {
            globalFloor += urgent.bytes;
            if (urgent.peer.id.equals(id)) personalFloor += urgent.bytes;
        }
        return Math.max(0, Math.min(total.available() - globalFloor, personal.available() - personalFloor));
    }
    public int terrainAvailable(UUID id, ByteBudget total, ByteBudget personal, long now, double shapeRate) {
        advance(now, shapeRate);
        return available(id, null, total, personal);
    }
    public boolean trySend(UUID id, Lane lane, int bytes, double rate, ByteBudget total, ByteBudget personal,
                           ByteBudget share, long now, double shapeRate) {
        return trySend(id, lane, bytes, rate, total, personal, share, now, shapeRate, true);
    }
    public boolean trySend(UUID id, Lane lane, int bytes, double rate, ByteBudget total, ByteBudget personal,
                           ByteBudget share, long now, double shapeRate, boolean permitted) {
        var peer = peers.get(id);
        peer.rate = rate;
        var request = peer.requests.computeIfAbsent(lane, key -> new Request(peer, key));
        request.seen = true;
        if (lane == Lane.TIMELY && peer.timelyBlocked) return false;
        if (!request.queued) { (lane == Lane.TIMELY ? timely : bulk).addLast(request); request.queued = true; }
        request.bytes = bytes;
        if (owner == request) held = Math.min(held, bytes);
        advance(now, shapeRate);
        if (lane == Lane.TIMELY) {
            peer.timelyBlocked = true;
            if (timely.peekFirst() != request || finishing() || !permitted) return false;
        } else if (owner != request || request.deficit < bytes || yieldToTimely || !permitted) return false;
        if (bytes > share.available() || bytes > available(id, request, total, personal)) return false;
        total.spend(bytes); personal.spend(bytes); share.spend(bytes);
        if (lane == Lane.TIMELY) { peer.timelyBlocked = false; yieldToTimely = false; remove(request); }
        else {
            request.deficit -= bytes; request.bytes = 0; held = 0; advanced = now;
            yieldToTimely = !timely.isEmpty();
        }
        return true;
    }
    public Map<String, Object> diagnostics() {
        return Map.of("timelyWaiting", timely.size(), "bulkWaiting", bulk.size(), "bulkHeld", held,
                "bulkOwner", owner == null ? "none" : owner.peer.id + "/" + owner.lane);
    }
}
