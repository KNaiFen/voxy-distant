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
        if (!(entity instanceof CarriageContraptionEntity carriage)) return sampled;
        var previous = carriage.getPrevAnchorVec();
        var anchor = carriage.getAnchorVec();
        if (previous == null || anchor == null) return sampled;
        var position = previous.lerp(anchor, partial).add(.5, 0, .5);
        float yaw = -carriage.getViewYRot(partial);
        return new PoseTimeline.Sample(sampled.sequence(), sampled.tick(), position.x, position.y, position.z, yaw, yaw, carriage.getViewXRot(partial), sampled.flags());
    }
    public record BogeyFrame(float yaw, float pitch, float wheelRadians) {}
    public static BogeyFrame bogey(Entity entity, int index, float partial) {
        if (!(entity instanceof CarriageContraptionEntity carriageEntity)) return null;
        var carriage = carriageEntity.getCarriage();
        if (carriage == null) return null;
        var target = index == 0 ? carriage.leadingBogey() : carriage.trailingBogey();
        if (!(target instanceof BogeyAccessor bogey)) return null;
        var yaw = bogey.voxyDistant$yaw();
        var pitch = bogey.voxyDistant$pitch();
        var wheelAngle = bogey.voxyDistant$wheelAngle();
        if (yaw == null || pitch == null || wheelAngle == null) return null;
        return new BogeyFrame(yaw.getValue(partial), pitch.getValue(partial), (float)Math.toRadians(wheelAngle.getValue(partial)));
    }
}
