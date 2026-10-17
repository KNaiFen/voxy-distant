package dev.voxydistant.compat.mixin.create;

import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.Create;
import dev.voxydistant.compat.create.TrackSources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.trains.GlobalRailwayManager", remap = false)
public abstract class RailwayGraphsMixin {
    @Inject(method = "putGraph", at = @At("RETURN"))
    private void voxyDistant$changed(TrackGraph graph, CallbackInfo ci) { if ((Object)this == Create.RAILWAYS) TrackSources.changed(graph); }
    @Inject(method = "removeGraph", at = @At("RETURN"))
    private void voxyDistant$removed(TrackGraph graph, CallbackInfo ci) { if ((Object)this == Create.RAILWAYS) TrackSources.removed(graph); }
}
