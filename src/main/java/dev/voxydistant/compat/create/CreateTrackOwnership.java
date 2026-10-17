package dev.voxydistant.compat.create;

import com.simibubi.create.content.trains.track.TrackBlockEntity;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.engine_room.flywheel.impl.visualization.VisualManagerImpl;
import dev.engine_room.flywheel.impl.visualization.storage.BlockEntityStorage;
import dev.voxydistant.objects.create.TrackData;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Exact near renderer ownership for the pinned Flywheel 1.0.5/Create 6.0.8 pair. */
public final class CreateTrackOwnership {
    private CreateTrackOwnership() {}
    public static boolean near(TrackData.Curve curve, Vec3 camera) {
        var minecraft = Minecraft.getInstance(); var level = minecraft.level;
        if (level == null) return false;
        var primary = BlockPos.of(curve.firstIsPrimary() ? curve.key().first() : curve.key().second());
        var other = BlockPos.of(curve.firstIsPrimary() ? curve.key().second() : curve.key().first());
        if (!level.hasChunk(primary.getX() >> 4, primary.getZ() >> 4)) return false;
        if (!(level.getBlockEntity(primary) instanceof TrackBlockEntity block) || block.isRemoved()) return false;
        var connection = block.getConnections().get(other);
        if (connection == null || !connection.isPrimary()) return false;
        if (VisualizationManager.supportsVisualization(level)) {
            var manager = VisualizationManager.get(level);
            return manager != null && manager.blockEntities() instanceof VisualManagerImpl<?, ?> visuals
                    && visuals.getStorage() instanceof BlockEntityStorage storage && storage.visualAtPos(primary.asLong()) != null;
        }
        var renderer = minecraft.getBlockEntityRenderDispatcher().getRenderer(block);
        return renderer != null && renderer.shouldRender(block, camera);
    }
}
