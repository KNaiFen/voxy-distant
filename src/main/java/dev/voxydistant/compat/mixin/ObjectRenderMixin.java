package dev.voxydistant.compat.mixin;

import dev.voxydistant.client.objects.ObjectClient;
import me.cortex.voxy.client.core.VoxyRenderSystem;
import me.cortex.voxy.client.core.rendering.Viewport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Uses the current camera/viewport, after vanilla prepares culling and before either owner draws. */
@Mixin(value = VoxyRenderSystem.class, remap = false)
public class ObjectRenderMixin {
    @Inject(method = "prepareOpaque", at = @At("HEAD"))
    private void voxyDistant$objects(Viewport<?> viewport, CallbackInfo ci) {
        if (viewport != null) ObjectClient.render(((VoxyRenderSystem)(Object)this).getPipeline(), viewport);
    }

    @Inject(method = "discardDeferredFrame", at = @At("HEAD"))
    private void voxyDistant$discardDeferred(CallbackInfo ci) {
        ObjectClient.discardDeferredFrame();
    }
}
