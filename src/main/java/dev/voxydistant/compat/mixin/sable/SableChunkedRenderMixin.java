//? if >=1.21.1 {
package dev.voxydistant.compat.mixin.sable;

import dev.voxydistant.client.objects.SubLevelClient;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.sublevel.render.vanilla.VanillaChunkedSubLevelRenderData", remap = false)
public abstract class SableChunkedRenderMixin {
    @Inject(method = "renderChunkedSubLevel", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void distant$gate(RenderType layer, ShaderInstance shader, Matrix4f modelView, double x, double y, double z, CallbackInfo ci) {
        if (SubLevelClient.isVanillaRenderDataSuppressed(this, layer)) ci.cancel();
    }
}
//?}
