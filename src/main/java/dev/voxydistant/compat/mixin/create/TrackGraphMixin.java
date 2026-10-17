package dev.voxydistant.compat.mixin.create;

import com.simibubi.create.content.trains.graph.TrackGraph;
import dev.voxydistant.compat.create.TrackSources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.trains.graph.TrackGraph", remap = false)
public abstract class TrackGraphMixin {
    @Inject(method = {"addNode", "disconnectNodes", "transfer"}, at = @At("HEAD"))
    private void voxyDistant$changed(CallbackInfo ci) { TrackSources.changed((TrackGraph)(Object)this); }
    @Inject(method = "transferAll", at = @At("HEAD"))
    private void voxyDistant$transferred(TrackGraph target, CallbackInfo ci) {
        TrackSources.changed((TrackGraph)(Object)this); TrackSources.changed(target);
    }
    @Inject(method = {"removeNode", "putConnection"}, at = @At("HEAD"))
    private void voxyDistant$changedResult(CallbackInfoReturnable<Boolean> cir) { TrackSources.changed((TrackGraph)(Object)this); }
}
