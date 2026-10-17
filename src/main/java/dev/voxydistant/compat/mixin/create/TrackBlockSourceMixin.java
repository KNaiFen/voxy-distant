package dev.voxydistant.compat.mixin.create;

import com.simibubi.create.content.trains.track.TrackBlockEntity;
import dev.voxydistant.compat.create.TrackSources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.trains.track.TrackBlockEntity", remap = false)
public abstract class TrackBlockSourceMixin {
    @Inject(method = "initialize", at = @At("RETURN"))
    private void voxyDistant$initialized(CallbackInfo ci) { TrackSources.blockChanged((TrackBlockEntity)(Object)this); }
}
