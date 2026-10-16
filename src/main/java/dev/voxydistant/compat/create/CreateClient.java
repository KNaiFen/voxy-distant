package dev.voxydistant.compat.create;

import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import net.minecraft.world.entity.Entity;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.compat.mixin.create.BogeyAccessor;

/** Optional client-only rendering readiness beyond the entity dispatcher's frustum test. */
public final class CreateClient {
    private CreateClient() {}
    public static boolean ready(Entity entity) {
        return entity instanceof CarriageContraptionEntity carriage && carriage.validForRender && !carriage.firstPositionUpdate;
    }
    public static PoseTimeline.Sample pose(Entity entity, PoseTimeline.Sample sampled, float partial) {
        var carriage = (CarriageContraptionEntity)entity;
        var position = carriage.getPrevAnchorVec().lerp(carriage.getAnchorVec(), partial).add(.5, 0, .5);
        float yaw = -carriage.getViewYRot(partial);
        return new PoseTimeline.Sample(sampled.sequence(), sampled.tick(), position.x, position.y, position.z, yaw, yaw, carriage.getViewXRot(partial), sampled.flags());
    }
    public record BogeyFrame(float yaw, float pitch, float wheelRadians) {}
    public static BogeyFrame bogey(Entity entity, int index, float partial) {
        var carriage = ((CarriageContraptionEntity)entity).getCarriage();
        var bogey = (BogeyAccessor)(index == 0 ? carriage.leadingBogey() : carriage.trailingBogey());
        return new BogeyFrame(bogey.voxyDistant$yaw().getValue(partial), bogey.voxyDistant$pitch().getValue(partial),
                (float)Math.toRadians(bogey.voxyDistant$wheelAngle().getValue(partial)));
    }
}
