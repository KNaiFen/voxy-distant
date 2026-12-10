package dev.voxydistant.compat.mixin;

import dev.voxydistant.compat.sable.SableSources;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ServerChunkCache.class, priority = 900)
public abstract class ServerChunkCacheBlockChangeMixin {
    @Shadow @Final public ServerLevel level;

    //? if >=1.21.1 {
    @Inject(method = "blockChanged", at = @At("HEAD"), order = 900)
    //?} else {
    /*@Inject(method = "blockChanged", at = @At("HEAD"))
    *///?}
    private void voxyDistant$checkVisualTag(BlockPos pos, CallbackInfo ci) {
        SableSources.blockEntityChanged(level, pos);
        //? if >=1.21.1 {
        dev.voxydistant.server.objects.VetturaRoadServer.entityChanged(level, pos);
        //?}
    }
}
