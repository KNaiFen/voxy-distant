package dev.voxydistant.compat.mixin;

import dev.voxydistant.server.RemoteServer;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

//? if >=1.21.1 {
@Mixin(net.minecraft.server.network.ServerCommonPacketListenerImpl.class)
//?} else {
/*@Mixin(ServerGamePacketListenerImpl.class)
*///?}
public abstract class VanillaSendMixin {
    //? if 1.20.1 {
    /*@Shadow public ServerPlayer player;
    *///?}
    @Inject(method="send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V",at=@At("HEAD"))
    private void distant$stamp(Packet<?> packet,PacketSendListener listener,CallbackInfo ci){
        //? if >=1.21.1 {
        if (!((Object)this instanceof ServerGamePacketListenerImpl game)) return;
        ServerPlayer player = game.player;
        //?}
        distant$stampPacket(player,packet);
    }

    @Unique
    private static void distant$stampPacket(ServerPlayer player,Packet<?> packet){
        if(packet instanceof BundlePacket<?> bundle){
            for(Packet<?> sub:bundle.subPackets())distant$stampPacket(player,sub);
        }else if(packet instanceof ClientboundLevelChunkWithLightPacket p)RemoteServer.vanillaChunkSent(player,p.getX(),p.getZ());
        else if(packet instanceof ClientboundBlockUpdatePacket p)RemoteServer.vanillaSent(player,p.getPos().getX()>>4,p.getPos().getZ()>>4);
        else if(packet instanceof ClientboundSectionBlocksUpdatePacket p){
            var pos=((SectionPacketAccessor)p).distant$position();RemoteServer.vanillaSent(player,pos.x(),pos.z());
        }else if(packet instanceof ClientboundLightUpdatePacket p)RemoteServer.vanillaChunkSent(player,p.getX(),p.getZ());
    }
}
