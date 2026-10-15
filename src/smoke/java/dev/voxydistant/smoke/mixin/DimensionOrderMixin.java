package dev.voxydistant.smoke.mixin;

import dev.voxydistant.network.Protocol;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records actual outgoing handshake order in disposable dimension tests. */
@Mixin(value=Protocol.class,remap=false)
public final class DimensionOrderMixin {
    @Inject(method="send",at=@At("HEAD"))
    private static void order(ServerPlayer player,Object message,CallbackInfo ci){
        if(Boolean.getBoolean("voxyDistant.performanceProbe")){
            String kind=message.getClass().getSimpleName();
            if(kind.equals("RevisionReply"))dev.voxydistant.smoke.PerformanceProbe.revisions.increment();
            if(message instanceof Protocol.Hello)dev.voxydistant.smoke.PerformanceProbe.hellos.increment();
            if(message instanceof Protocol.Dirty)dev.voxydistant.smoke.PerformanceProbe.dirty.increment();
        }
        if(!Boolean.getBoolean("voxyDistant.dimensionOrder"))return;
        if(message instanceof Protocol.Hello hello)System.out.println("DISTANT_WIRE_ORDER kind=Hello actual="+player.level().dimension().location()+" message="+hello.dimension());
        else if(message instanceof Protocol.Dirty dirty&&dirty.vanilla())System.out.println("DISTANT_WIRE_ORDER kind=Dirty actual="+player.level().dimension().location()+" message="+dirty.dimension()+" x="+dirty.x()+" z="+dirty.z()+" version="+dirty.version());
    }
}
