package dev.voxydistant.smoke.mixin;

import dev.voxydistant.smoke.NoxyModelMetrics;
import me.cortex.voxy.client.core.model.ModelBakerySubsystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=ModelBakerySubsystem.class,remap=false)
public class ModelUploadMetricsMixin {
    @Unique private long optimization$start;
    @Inject(method="tick",at=@At("HEAD"))
    private void optimization$begin(long budget,CallbackInfo ci){if(NoxyModelMetrics.ENABLED)optimization$start=System.nanoTime();}
    @Inject(method="tick",at=@At("RETURN"))
    private void optimization$end(long budget,CallbackInfo ci){if(NoxyModelMetrics.ENABLED)NoxyModelMetrics.uploaded(System.nanoTime()-optimization$start);}

    @Mixin(targets="me.cortex.voxy.client.core.model.ModelFactory$ModelBakeResultUpload",remap=false)
    public static class Model {
        @Unique private long optimization$itemStart,optimization$textureNanos,optimization$textureCallMax;
        @Inject(method="upload(Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlTexture;)V",at=@At("HEAD"))
        private void optimization$begin(CallbackInfo ci){if(NoxyModelMetrics.ENABLED){optimization$itemStart=System.nanoTime();optimization$textureNanos=optimization$textureCallMax=0;}}
        @Redirect(method="upload(Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlTexture;)V",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/ARBDirectStateAccess;nglTextureSubImage2D(IIIIIIIIJ)V"))
        private void optimization$texture(int texture,int level,int x,int y,int width,int height,int format,int type,long pixels){
            long start=NoxyModelMetrics.ENABLED?System.nanoTime():0;
            org.lwjgl.opengl.ARBDirectStateAccess.nglTextureSubImage2D(texture,level,x,y,width,height,format,type,pixels);
            if(NoxyModelMetrics.ENABLED){long nanos=System.nanoTime()-start;optimization$textureNanos+=nanos;optimization$textureCallMax=Math.max(optimization$textureCallMax,nanos);}
        }
        @Inject(method="upload(Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlTexture;)V",at=@At("RETURN"))
        private void optimization$end(CallbackInfo ci){if(NoxyModelMetrics.ENABLED)NoxyModelMetrics.modelUploaded(System.nanoTime()-optimization$itemStart,optimization$textureNanos,optimization$textureCallMax);}
    }

    @Mixin(targets="me.cortex.voxy.client.core.model.ModelFactory$BiomeUploadResult",remap=false)
    public static class Biome {
        @Unique private long optimization$itemStart,optimization$scatterStart;
        @Inject(method="upload(Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlBuffer;)V",at=@At("HEAD"))
        private void optimization$begin(CallbackInfo ci){if(NoxyModelMetrics.ENABLED)optimization$itemStart=System.nanoTime();}
        @Inject(method="upload(Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlBuffer;)V",at=@At(value="INVOKE",target="Lme/cortex/voxy/common/util/MemoryBuffer;cpyTo(J)V",shift=At.Shift.AFTER))
        private void optimization$copied(CallbackInfo ci){if(NoxyModelMetrics.ENABLED)optimization$scatterStart=System.nanoTime();}
        @Inject(method="upload(Lme/cortex/voxy/client/core/gl/GlBuffer;Lme/cortex/voxy/client/core/gl/GlBuffer;)V",at=@At("RETURN"))
        private void optimization$end(CallbackInfo ci){if(NoxyModelMetrics.ENABLED){long end=System.nanoTime();NoxyModelMetrics.biomeUploaded(end-optimization$itemStart,optimization$scatterStart-optimization$itemStart,end-optimization$scatterStart);}}
    }
}
