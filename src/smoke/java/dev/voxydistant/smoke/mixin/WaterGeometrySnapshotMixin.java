package dev.voxydistant.smoke.mixin;
import dev.voxydistant.smoke.WaterGeometrySnapshot;
import me.cortex.voxy.client.core.rendering.section.backend.mdic.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value=MDICSectionRenderer.class,remap=false)
public class WaterGeometrySnapshotMixin {
    @Inject(method="renderTranslucent(Lme/cortex/voxy/client/core/rendering/section/backend/mdic/MDICViewport;)V",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/ARBIndirectParameters;glMultiDrawElementsIndirectCountARB(IIJJII)V"))
    private void before(MDICViewport viewport,CallbackInfo ci){WaterGeometrySnapshot.before(viewport);}
    @Inject(method="renderTranslucent(Lme/cortex/voxy/client/core/rendering/section/backend/mdic/MDICViewport;)V",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/ARBIndirectParameters;glMultiDrawElementsIndirectCountARB(IIJJII)V",shift=At.Shift.AFTER))
    private void after(MDICViewport viewport,CallbackInfo ci){WaterGeometrySnapshot.after(viewport);}
}
