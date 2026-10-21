package dev.voxydistant.smoke.mixin;

import dev.voxydistant.smoke.ObjectPerformanceProbe;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICViewport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Installed-package acceptance hooks, confined to the optional smoke mod. */
public final class RenderAcceptanceMixin {
    @Mixin(net.minecraft.client.renderer.GameRenderer.class)
    public static class Frame {
        @Inject(method="render(FJZ)V", at=@At("HEAD"))
        private void head(float partial, long time, boolean tick, CallbackInfo ci) { ObjectPerformanceProbe.acceptanceFrameHead(); }
        @Inject(method="render(FJZ)V", at=@At("RETURN"))
        private void tail(float partial, long time, boolean tick, CallbackInfo ci) { ObjectPerformanceProbe.acceptanceFrameTail(partial); }
    }
    @Mixin(value=me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICSectionRenderer.class, remap=false)
    public static class Terrain {
        @Inject(method="renderOpaque(Lme/cortex/voxy/client/core/rendering/section/backend/mdic/MDICViewport;)V", at=@At("HEAD"))
        private void opaque(MDICViewport view, CallbackInfo ci) { ObjectPerformanceProbe.acceptanceStage(0, view); }
        @Inject(method="renderTranslucent(Lme/cortex/voxy/client/core/rendering/section/backend/mdic/MDICViewport;)V", at=@At("RETURN"))
        private void translucent(MDICViewport view, CallbackInfo ci) { ObjectPerformanceProbe.acceptanceExistingCpu(false);ObjectPerformanceProbe.acceptanceStage(1, view); }
        @Inject(method="renderTranslucent(Lme/cortex/voxy/client/core/rendering/section/backend/mdic/MDICViewport;)V",at=@At("HEAD"))
        private void translucentHead(MDICViewport view,CallbackInfo ci){ObjectPerformanceProbe.acceptanceTranslucentStart();ObjectPerformanceProbe.acceptanceExistingCpu(true);}
    }
    @Mixin(targets="me.cortex.voxy.client.core.beacon.SeenBeacons",remap=false)
    @org.spongepowered.asm.mixin.Pseudo
    public static class BeaconOwners {
        @Inject(method={"capture","begin"},at=@At("HEAD"))
        private static void head(CallbackInfo ci){ObjectPerformanceProbe.acceptanceFeature(true);}
        @Inject(method={"capture","begin"},at=@At("RETURN"))
        private static void tail(CallbackInfo ci){ObjectPerformanceProbe.acceptanceFeature(false);}
    }
    @Mixin(value=me.cortex.voxy.client.core.AbstractRenderPipeline.class, remap=false)
    public static class Pipeline {
        @Inject(method="runPipeline", at=@At("RETURN"))
        private void finish(Viewport<?> view, int framebuffer, int width, int height, CallbackInfo ci) { ObjectPerformanceProbe.acceptanceStage(2, view); }
    }
    @Mixin(value=me.cortex.voxy.client.core.NormalRenderPipeline.class,remap=false)
    public static class Beacon {
        @org.spongepowered.asm.mixin.Unique private boolean smoke$beaconLate;
        @Inject(method="finish",at=@At("HEAD"))
        private void copyHead(Viewport<?> view,int framebuffer,int width,int height,CallbackInfo ci){
            if(!smoke$beaconLate)ObjectPerformanceProbe.acceptanceLocalFirst();
        }
        @Inject(method="finish",at=@At("RETURN"))
        private void copyTail(Viewport<?> view,int framebuffer,int width,int height,CallbackInfo ci){
            if(!smoke$beaconLate)ObjectPerformanceProbe.acceptanceLocal(1);
        }
        @Inject(method="finish",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/GL43C;glCopyImageSubData(IIIIIIIIIIIIIII)V",shift=At.Shift.BEFORE))
        private void snapshotHead(Viewport<?> view,int framebuffer,int width,int height,CallbackInfo ci){ObjectPerformanceProbe.acceptanceFeature(true);}
        @Inject(method="finish",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/GL43C;glCopyImageSubData(IIIIIIIIIIIIIII)V",shift=At.Shift.AFTER))
        private void snapshotTail(Viewport<?> view,int framebuffer,int width,int height,CallbackInfo ci){ObjectPerformanceProbe.acceptanceFeature(false);}
        @Inject(method="renderBeaconsAfterBlockEntities",at=@At("HEAD"),require=0)
        private void lateHead(Viewport<?> view,float partial,CallbackInfo ci){smoke$beaconLate=true;ObjectPerformanceProbe.acceptanceLocal(2);ObjectPerformanceProbe.acceptanceLateCpu(true);}
        @Inject(method="renderBeaconsAfterBlockEntities",at=@At("RETURN"),require=0)
        private void lateTail(Viewport<?> view,float partial,CallbackInfo ci){ObjectPerformanceProbe.acceptanceLateCpu(false);ObjectPerformanceProbe.acceptanceLocal(3);smoke$beaconLate=false;}
        @Inject(method="finish",at=@At("HEAD"))
        private void existingHead(Viewport<?> view,int framebuffer,int width,int height,CallbackInfo ci){if(smoke$beaconLate)ObjectPerformanceProbe.acceptanceExistingCpu(true);}
        @Inject(method="finish",at=@At("RETURN"))
        private void existingTail(Viewport<?> view,int framebuffer,int width,int height,CallbackInfo ci){if(smoke$beaconLate)ObjectPerformanceProbe.acceptanceExistingCpu(false);}
    }
    @Mixin(value=me.cortex.voxy.client.core.gl.shader.Shader.Builder.class, remap=false)
    public static class Compile {
        @Inject(method="compileToProgram", at=@At("HEAD"))
        private void head(CallbackInfoReturnable<Integer> ci) { ObjectPerformanceProbe.acceptanceCompileStart(); }
        @Inject(method="createShader", at=@At("HEAD"))
        private static void source(me.cortex.voxy.client.core.gl.shader.ShaderType type, String source, CallbackInfoReturnable<Integer> ci) {
            ObjectPerformanceProbe.acceptanceSource(type.gl, source);
        }
        @Inject(method="compileToProgram", at=@At("RETURN"))
        private void linked(CallbackInfoReturnable<Integer> ci) { ObjectPerformanceProbe.acceptanceLinked(ci.getReturnValueI()); }
    }
}
