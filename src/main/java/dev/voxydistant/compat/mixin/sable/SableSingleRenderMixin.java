//? if >=1.21.1 {
package dev.voxydistant.compat.mixin.sable;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.voxydistant.client.objects.SubLevelClient;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.sublevel.render.vanilla.VanillaSingleSubLevelRenderData", remap = false)
public abstract class SableSingleRenderMixin {
    @Inject(method = "renderSingleBlock", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void distant$gate(RenderType layer, VertexConsumer consumer, Matrix4f modelView, double x, double y, double z, CallbackInfo ci) {
        if (SubLevelClient.isVanillaRenderDataSuppressed(this, layer)) ci.cancel();
    }
}
//?}
