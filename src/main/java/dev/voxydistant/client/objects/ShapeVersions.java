package dev.voxydistant.client.objects;

import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

/** An object keeps its last usable mesh until its latest target finishes, even if the new mesh is empty. */
final class ShapeVersions {
    private ShapeVersions() {}

    static <K, R> K select(Map<K, R> resources, K target, K previous, Predicate<R> ready, Predicate<R> hasGeometry) {
        if (target == null) return null;
        R next = resources.get(target);
        if (next != null && ready.test(next)) return hasGeometry.test(next) ? target : null;
        R old = resources.get(previous);
        return old != null && ready.test(old) && hasGeometry.test(old) ? previous : null;
    }

    static <K, R> void reclaim(Map<K, R> resources, Set<K> targets, long deficit, ToLongFunction<R> bytes, Consumer<R> release) {
        for (var it = resources.entrySet().iterator(); deficit > 0 && it.hasNext();) {
            var item = it.next();
            if (targets.contains(item.getKey())) continue;
            long saved = bytes.applyAsLong(item.getValue());
            if (saved <= 0) continue;
            release.accept(item.getValue());
            it.remove();
            deficit -= saved;
        }
    }
}
