package dev.voxydistant.compat.mixin;

import dev.voxydistant.server.objects.ObjectServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.RelativeMovement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Set;

/** Vanilla vehicle command teleports do not pass through a player connection. */
@Mixin(Entity.class)
public class VehicleTeleportMixin {
    @Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FF)Z", at = @At("RETURN"))
    private void voxyDistant$vehicleTeleport(ServerLevel level, double x, double y, double z,
                                           Set<RelativeMovement> relative, float yaw, float pitch,
                                           CallbackInfoReturnable<Boolean> ci) {
        if (ci.getReturnValue()) ObjectServer.teleportedVehicle((Entity)(Object)this);
    }
}
