package dev.voxydistant.compat.mixin;

import dev.voxydistant.server.objects.ObjectServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.RelativeMovement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.Set;

/** Includes short teleports and connection corrections that Forge's attempt events do not cover. */
@Mixin(ServerGamePacketListenerImpl.class)
public class PlayerTeleportMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "teleport(DDDFFLjava/util/Set;)V", at = @At("TAIL"))
    private void voxyDistant$teleported(double x, double y, double z, float yaw, float pitch,
                                      Set<RelativeMovement> relative, CallbackInfo ci) {
        ObjectServer.teleported(this.player);
    }
}
