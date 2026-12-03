package dev.voxydistant.compat.sable;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Static block ownership and the draw record shared by both vanilla rendering hooks. */
public final class SableHandoff {
    private SableHandoff() {}

    public static Owner inspect(ClientSableView view, UUID id, double distanceSquared, double depthFar) {
        var tracked = view.tracked(id);
        return new Owner(tracked != null, vanillaOwns(tracked, distanceSquared, depthFar));
    }

    private static boolean vanillaOwns(ClientSableView.Tracked tracked, double distanceSquared, double depthFar) {
        double threshold = Math.max(0, depthFar - 8);
        if (tracked == null || tracked.removed() || !tracked.finalized() || !tracked.hasRenderData()
                || !(distanceSquared < threshold * threshold)) return false;
        var bounds = tracked.bounds();
        if (bounds == null || !bounds.nonempty()) return false;
        for (int y = bounds.minY() >> 4; y <= bounds.maxY() >> 4; y++)
            for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++)
                for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++)
                    if (!tracked.compiled(x, y, z)) return false;
        return true;
    }

    public record Decision(boolean lodRendered, boolean suppressVanilla) {}
    public record Owner(boolean tracked, boolean vanilla) {
        public Decision decide(boolean meshSubmitted) {
            boolean lod = !vanilla && meshSubmitted;
            return new Decision(lod, lod && tracked);
        }
    }

    public static final class Ownership {
        private final LongSupplier next;
        private boolean owned;
        private long history;
        public Ownership(LongSupplier next) { this.next = next; reset(); }
        public void reset() { history = next.getAsLong(); }
        public long history() { return history; }
        public void update(boolean owner) {
            if (owned != owner) { owned = owner; reset(); }
        }
    }

    public static final class Draws {
        private final Set<UUID> suppressedVanilla = new HashSet<>();
        private long suppressedTick;
        public void publish(Set<UUID> ids, long tick) {
            suppressedVanilla.clear(); suppressedVanilla.addAll(ids); suppressedTick = tick;
        }
        public boolean empty() { return suppressedVanilla.isEmpty(); }
        public boolean contains(UUID id, long localTick) {
            return !suppressedVanilla.isEmpty() && localTick - suppressedTick <= 1 && suppressedVanilla.contains(id);
        }
        public boolean fresh(long localTick) { return !suppressedVanilla.isEmpty() && localTick - suppressedTick <= 1; }
        public void clear() { suppressedVanilla.clear(); }
    }
}
