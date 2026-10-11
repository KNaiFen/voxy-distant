package dev.voxydistant.smoke.mixin;

import dev.voxydistant.smoke.NoxyModelMetrics;
import me.cortex.voxy.client.core.model.ModelBakerySubsystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=ModelBakerySubsystem.class,remap=false)
public class ModelUploadMetricsMixin {
    @Unique private long optimization$start;
    @Inject(method="tick",at=@At("HEAD"))
    private void optimization$begin(long budget,CallbackInfo ci){if(NoxyModelMetrics.ENABLED)optimization$start=System.nanoTime();}
    @Inject(method="tick",at=@At("RETURN"))
    private void optimization$end(long budget,CallbackInfo ci){if(NoxyModelMetrics.ENABLED)NoxyModelMetrics.uploaded(System.nanoTime()-optimization$start);}
}
