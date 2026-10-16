package dev.voxydistant.compat.mixin.create;

import dev.voxydistant.compat.create.CreateSources;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "de.mrjulsen.ctt.CreateThreadedTrains", remap = false)
public abstract class ThreadedTrainsMixin {
    @Inject(method = "postTick", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/Future;get()Ljava/lang/Object;", shift = At.Shift.AFTER))
    private static void voxyDistant$afterJoin(MinecraftServer server, CallbackInfo ci) { CreateSources.afterRailTick(server); }
}
