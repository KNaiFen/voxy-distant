package dev.voxydistant.smoke.mixin;
import dev.voxydistant.smoke.PerformanceProbe;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ServerGamePacketListenerImpl.class)
public final class PerformancePacketsMixin {
    @Inject(method="send(Lnet/minecraft/network/protocol/Packet;)V",at=@At("HEAD"))
    private void packet(Packet<?> packet,CallbackInfo ci){if(Boolean.getBoolean("voxyDistant.performanceProbe")&&packet instanceof ClientboundLevelChunkWithLightPacket)PerformanceProbe.fullChunks.increment();}
}
