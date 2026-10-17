package dev.voxydistant.smoke.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value=dev.voxydistant.server.RemoteServer.class,remap=false)
public class SenderClockMixin {
    @Redirect(method="tryObjectSend(Lnet/minecraft/server/level/ServerPlayer;IILdev/voxydistant/server/ObjectSendArbiter$Lane;Z)Z",at=@At(value="INVOKE",target="Ljava/lang/System;nanoTime()J"))
    private static long clock(){return dev.voxydistant.smoke.SenderFairnessCheck.active?dev.voxydistant.smoke.SenderFairnessCheck.now:System.nanoTime();}
}
