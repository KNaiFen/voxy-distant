package dev.voxydistant.compat.sable;

import net.minecraft.world.phys.AABB;

import java.util.UUID;

/** The vanilla renderer's current state for a tracked sublevel. */
public interface ClientSableView {
    record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public boolean nonempty() { return minX <= maxX && minY <= maxY && minZ <= maxZ; }
    }
    interface Tracked {
        boolean removed();
        boolean finalized();
        boolean hasRenderData();
        Bounds bounds();
        boolean compiled(int x, int y, int z);
        default AABB renderBounds() { return null; }
        default boolean canSuppressStaticLayers() { return true; }
    }
    Tracked tracked(UUID id);
}
