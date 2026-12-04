package dev.voxydistant.compat.sable;

import net.minecraft.world.phys.AABB;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class SableHandoffTest {
    private static final UUID ID = UUID.randomUUID();
    private static final double FAR = 128;
    private static final class Tracked implements ClientSableView.Tracked {
        ClientSableView.Bounds bounds = new ClientSableView.Bounds(20_742_144, 64, -32, 20_742_160, 64, -32);
        AABB rendered;
        boolean firstCompiled = true, secondCompiled, finalized = true, renderData = true, removed;
        public boolean removed() { return removed; }
        public boolean finalized() { return finalized; }
        public boolean hasRenderData() { return renderData; }
        public ClientSableView.Bounds bounds() { return bounds; }
        public AABB renderBounds() { return rendered; }
        public boolean compiled(int x, int y, int z) {
            assertEquals(4, y); assertEquals(-2, z);
            int first = 20_742_144 >> 4;
            assertTrue(x == first || x == first + 1);
            return x == first ? firstCompiled : secondCompiled;
        }
    }

    private static SableHandoff.Decision decide(ClientSableView view, double distance, boolean submitted) {
        return SableHandoff.inspect(view, ID, distance * distance, FAR).decide(submitted, true, null, 0, 0, 0);
    }

    @Test void chunkedABUseWholeLodOnlyWhenSubmittedUntilBothSectionsCompile() {
        var tracked = new Tracked();
        ClientSableView view = id -> tracked;
        var draws = new SableHandoff.Draws();
        var ready = decide(view, 24, true);
        assertTrue(ready.lodRendered()); assertTrue(ready.suppressVanilla());
        draws.publish(Set.of(ID), 81);
        assertTrue(draws.contains(ID, 81));
        var missing = decide(view, 24, false);
        assertFalse(missing.lodRendered()); assertFalse(missing.suppressVanilla());
        draws.publish(Set.of(), 81);
        assertFalse(draws.contains(ID, 81));
        tracked.secondCompiled = true;
        var owned = decide(view, 24, true);
        assertFalse(owned.lodRendered()); assertFalse(owned.suppressVanilla());
    }

    @Test void singleBlockNearFarPlaneUsesLodWithoutDrawingBothOwners() {
        var tracked = new Tracked();
        tracked.bounds = new ClientSableView.Bounds(20_742_144, 64, -32, 20_742_144, 64, -32);
        ClientSableView view = id -> tracked;
        var outer = decide(view, FAR - 4, true);
        assertTrue(outer.lodRendered()); assertTrue(outer.suppressVanilla());
        assertTrue(decide(view, FAR - 8, true).suppressVanilla());
        var inner = decide(view, FAR - 16, true);
        assertFalse(inner.lodRendered()); assertFalse(inner.suppressVanilla());
    }

    @Test void trackingAndReadinessChangeOwnershipAndInvalidateHistory() {
        var tracked = new Tracked(); tracked.secondCompiled = true;
        var histories = new AtomicLong(1L << 52);
        var ownership = new SableHandoff.Ownership(() -> histories.getAndAdd(1024));
        long initial = ownership.history();
        ownership.update(SableHandoff.inspect(id -> tracked, ID, 16, FAR).vanilla());
        long vanilla = ownership.history();
        assertEquals(initial + 1024, vanilla);
        ownership.update(SableHandoff.inspect(id -> null, ID, 16, FAR).vanilla());
        assertEquals(vanilla + 1024, ownership.history());
        var untracked = decide(id -> null, 4, true);
        assertTrue(untracked.lodRendered()); assertFalse(untracked.suppressVanilla());
        tracked.finalized = false;
        assertTrue(decide(id -> tracked, 4, true).suppressVanilla());
        tracked.finalized = true; tracked.renderData = false;
        assertFalse(decide(id -> tracked, 4, true).suppressVanilla());
        tracked.renderData = true; tracked.removed = true;
        assertTrue(decide(id -> tracked, 4, true).lodRendered());
        tracked.removed = false;
        tracked.bounds = new ClientSableView.Bounds(2, 2, 2, 1, 1, 1);
        assertTrue(decide(id -> tracked, 4, true).lodRendered());
        long before = ownership.history(); ownership.reset();
        assertEquals(before + 1024, ownership.history());
    }

    @Test void partialProxyPreservesCompiledNativeLayersButDrawsPastTheNativeProjection() {
        var tracked = new Tracked();
        var projection = new FrustumIntersection(new Matrix4f().perspective(1f, 1f, 1f, 128f), false);
        var owner = SableHandoff.inspect(id -> tracked, ID, 128 * 128, FAR);
        tracked.rendered = new AABB(-2, -2, -130, 2, 2, -126);
        assertEquals(new SableHandoff.Decision(false, false), owner.decide(true, false, projection, 0, 0, 0));
        assertEquals(new SableHandoff.Decision(true, true), owner.decide(true, true, projection, 0, 0, 0));
        tracked.rendered = tracked.rendered.move(0, 0, -32);
        assertEquals(new SableHandoff.Decision(true, false), owner.decide(true, false, projection, 0, 0, 0));
        tracked.rendered = null;
        tracked.firstCompiled = false;
        assertEquals(new SableHandoff.Decision(true, false), owner.decide(true, false, projection, 0, 0, 0));
        tracked.renderData = false;
        assertEquals(new SableHandoff.Decision(true, false),
                SableHandoff.inspect(id -> tracked, ID, 128 * 128, FAR).decide(true, false, projection, 0, 0, 0));
    }

    @Test void suppressionExpiresAfterOneTickAndClearsImmediately() {
        var draws = new SableHandoff.Draws();
        assertTrue(draws.empty());
        draws.publish(Set.of(ID), 12);
        assertTrue(draws.contains(ID, 12)); assertTrue(draws.contains(ID, 13));
        assertFalse(draws.contains(UUID.randomUUID(), 12)); assertFalse(draws.contains(ID, 14));
        draws.clear();
        assertTrue(draws.empty()); assertFalse(draws.contains(ID, 12));
    }

    @Test void missingSableClassesDisableTheActualReflectionBinding() {
        assertNull(SableBridge.server(false));
        assertNull(SableBridge.server(true));
        assertNull(SableBridge.server(true));
    }
}
