package dev.voxydistant.compat.mixin.create;

import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import dev.voxydistant.compat.create.TrackSources;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.List;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.trains.track.TrackBlockEntity", remap = false)
public abstract class TrackBlockSourceMixin {
    @Inject(method = "initialize", at = @At("RETURN"))
    private void voxyDistant$initialized(CallbackInfo ci) { TrackSources.blockChanged((TrackBlockEntity)(Object)this); }

    @Inject(method = "removeConnection", at = @At(value = "INVOKE", target = "Ljava/util/Map;remove(Ljava/lang/Object;)Ljava/lang/Object;"))
    private void voxyDistant$removeConnection(BlockPos other, CallbackInfo ci) {
        var track = (TrackBlockEntity)(Object)this;
        var removed = track.getConnections().get(other);
        if (removed != null) TrackSources.connectionsRemoved(track, List.of(removed));
    }

    @Inject(method = "removeInboundConnections", at = @At("HEAD"))
    private void voxyDistant$removeInboundConnections(boolean drop, CallbackInfo ci) {
        var track = (TrackBlockEntity)(Object)this;
        TrackSources.connectionsRemoved(track, track.getConnections().values());
    }

    @Inject(method = "addConnection", at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private void voxyDistant$replaceConnection(BezierConnection curve, CallbackInfo ci) {
        var track = (TrackBlockEntity)(Object)this;
        var replaced = track.getConnections().get(curve.getKey());
        if (replaced != null) TrackSources.connectionsRemoved(track, List.of(replaced));
    }
}
