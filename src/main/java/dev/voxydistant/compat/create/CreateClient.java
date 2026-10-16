package dev.voxydistant.compat.create;

import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import net.minecraft.world.entity.Entity;

/** Optional client-only rendering readiness beyond the entity dispatcher's frustum test. */
public final class CreateClient {
    private CreateClient() {}
    public static boolean ready(Entity entity) {
        return entity instanceof CarriageContraptionEntity carriage && carriage.validForRender && !carriage.firstPositionUpdate;
    }
}
