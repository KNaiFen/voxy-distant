package dev.voxydistant.smoke.mixin;

import dev.voxydistant.smoke.PreparationOverlapProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

public final class PreparationOverlapMixin {
    @Mixin(net.minecraft.client.renderer.GameRenderer.class)
    public static class Frame {
        @Inject(method="render(FJZ)V",at=@At("HEAD")) private void head(CallbackInfo ci){PreparationOverlapProbe.frameHead();}
        @Inject(method="render(FJZ)V",at=@At("RETURN")) private void tail(CallbackInfo ci){PreparationOverlapProbe.frameTail();}
    }
    @Mixin(targets={"dev.voxydistant.client.objects.TrainMeshes","dev.voxydistant.compat.create.CreateTrackModels$Capture"},remap=false)
    public static class Capture {
        @Inject(method="step",at=@At("HEAD")) private void head(CallbackInfo ci){PreparationOverlapProbe.begin(0);}
        @Inject(method="step",at=@At("RETURN")) private void tail(CallbackInfo ci){PreparationOverlapProbe.end(0);}
    }
    @Mixin(targets="dev.voxydistant.client.objects.TrackClient",remap=false)
    public static class Upload {
        @Inject(method="render",at=@At(value="INVOKE",target="Lorg/lwjgl/system/MemoryUtil;memAllocFloat(I)Ljava/nio/FloatBuffer;")) private static void head(CallbackInfoReturnable<Boolean> ci){PreparationOverlapProbe.begin(0);}
        @Inject(method="render",at=@At(value="INVOKE",target="Lorg/lwjgl/system/MemoryUtil;memFree(Ljava/nio/Buffer;)V",shift=At.Shift.AFTER)) private static void tail(CallbackInfoReturnable<Boolean> ci){PreparationOverlapProbe.end(0);}
    }
    @Mixin(value=me.cortex.voxy.client.core.model.ModelFactory.class,remap=false)
    public static class Model {
        @Unique private boolean overlap$uploading;
        @org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final private java.util.concurrent.ConcurrentLinkedDeque<?> uploadResults;
        @Inject(method="processUploads",at=@At("HEAD")) private void head(CallbackInfoReturnable<Boolean> ci){overlap$uploading=false;if(PreparationOverlapProbe.ENABLED)PreparationOverlapProbe.queued(2,uploadResults.isEmpty()?0:1);}
        @Inject(method="processUploads",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/GL11;glPixelStorei(II)V",ordinal=0))
        private void upload(CallbackInfoReturnable<Boolean> ci){overlap$uploading=true;PreparationOverlapProbe.begin(2);}
        @Inject(method="processUploads",at=@At("RETURN")) private void tail(CallbackInfoReturnable<Boolean> ci){if(overlap$uploading)PreparationOverlapProbe.end(2);}
    }
    @Mixin(value=me.cortex.voxy.client.core.rendering.hierachical.AsyncNodeManager.class,remap=false)
    public static class Terrain {
        @Unique private long overlap$start;
        @Unique private boolean overlap$published;
        @Inject(method="tick",at=@At("HEAD")) private void head(CallbackInfo ci){if(PreparationOverlapProbe.ENABLED){overlap$start=System.nanoTime();overlap$published=false;PreparationOverlapProbe.queued(1,dev.voxydistant.smoke.LodMetrics.field(this,"results")==null?0:1);}}
        @Inject(method="tick",at=@At(value="INVOKE",target="Lme/cortex/voxy/client/core/rendering/section/geometry/BasicSectionGeometryData;setSectionCount(I)V"))
        private void publish(CallbackInfo ci){overlap$published=true;}
        @Inject(method="tick",at=@At("RETURN")) private void tail(CallbackInfo ci){if(PreparationOverlapProbe.ENABLED&&overlap$published)PreparationOverlapProbe.terrain(System.nanoTime()-overlap$start);}
    }
}
