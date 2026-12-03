package dev.voxydistant.compat.create;

import com.mojang.logging.LogUtils;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.engine_room.flywheel.impl.visualization.VisualManagerImpl;
import dev.engine_room.flywheel.impl.visualization.storage.BlockEntityStorage;
import dev.voxydistant.objects.create.TrackData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Exact near renderer ownership for the pinned Flywheel 1.0.5/Create 6.0.8 pair. */
public final class CreateTrackOwnership {
    private static boolean flywheelFailed;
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
        if (!flywheelFailed) {
            try {
                var owned = flywheelOwns(level, primary);
                if (owned != null) return owned;
            } catch (RuntimeException | LinkageError e) {
                flywheelFailed = true;
                LogUtils.getLogger().warn("Could not query Flywheel track visuals; using the block entity renderer", e);
            }
        }
        var renderer = minecraft.getBlockEntityRenderDispatcher().getRenderer(block);
        return renderer != null && renderer.shouldRender(block, camera);
    }

    private static Boolean flywheelOwns(ClientLevel level, BlockPos primary) {
        if (!VisualizationManager.supportsVisualization(level)) return null;
        var manager = VisualizationManager.get(level);
        return manager != null && manager.blockEntities() instanceof VisualManagerImpl<?, ?> visuals
                && visuals.getStorage() instanceof BlockEntityStorage storage && storage.visualAtPos(primary.asLong()) != null;
    }
}
