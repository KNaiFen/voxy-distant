package dev.voxydistant.smoke.mixin;

import dev.voxydistant.smoke.TrackPerformanceProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

public final class TrackPerformanceMixin {
    @Mixin(value = dev.voxydistant.compat.create.TrackSources.class, remap = false)
    public static class Owner {
        @Unique private static long trackPerf$wall, trackPerf$cpu;
        @Inject(method = "afterRailTick", at = @At("HEAD")) private static void head(CallbackInfo ci) { trackPerf$wall = TrackPerformanceProbe.wallStart(); trackPerf$cpu = TrackPerformanceProbe.cpuStart(trackPerf$wall); }
        @Inject(method = "afterRailTick", at = @At("RETURN")) private static void tail(CallbackInfo ci) { TrackPerformanceProbe.end(0, trackPerf$wall, trackPerf$cpu); }
    }
    @Mixin(targets = "dev.voxydistant.server.objects.TrackServer", remap = false)
    public static class Observer {
        @Unique private static long trackPerf$wall, trackPerf$cpu;
        @Inject(method = "tick", at = @At("HEAD")) private static void head(CallbackInfo ci) { trackPerf$wall = TrackPerformanceProbe.wallStart(); trackPerf$cpu = TrackPerformanceProbe.cpuStart(trackPerf$wall); }
        @Inject(method = "tick", at = @At("RETURN")) private static void tail(CallbackInfo ci) { TrackPerformanceProbe.end(1, trackPerf$wall, trackPerf$cpu); }
    }
    @Mixin(value = dev.voxydistant.server.RemoteServer.class, remap = false)
    public static class Read {
        @Unique private long trackPerf$wall, trackPerf$cpu;
        @Inject(method = "processTrackQuery", at = @At("HEAD")) private void head(CallbackInfo ci) { trackPerf$wall = TrackPerformanceProbe.wallStart(); trackPerf$cpu = TrackPerformanceProbe.cpuStart(trackPerf$wall); }
        @Inject(method = "processTrackQuery", at = @At("RETURN")) private void tail(CallbackInfo ci) { TrackPerformanceProbe.end(2, trackPerf$wall, trackPerf$cpu); }
        @Inject(method = "readTrackChunk", at = @At("HEAD"), cancellable = true)
        private static void stub(dev.voxydistant.objects.create.TrackData.ChunkKey key, java.util.function.Consumer<dev.voxydistant.server.RemoteServer.TrackRead> done, CallbackInfoReturnable<dev.voxydistant.server.RemoteServer.TrackReadAdmission> ci) {
            if (!dev.voxydistant.smoke.TrackReadStub.active) return;
            dev.voxydistant.smoke.TrackReadStub.key = key; dev.voxydistant.smoke.TrackReadStub.callback = done; dev.voxydistant.smoke.TrackReadStub.reads++;
            ci.setReturnValue(dev.voxydistant.server.RemoteServer.TrackReadAdmission.ACCEPTED);
        }
    }
    @Mixin(targets = "dev.voxydistant.server.StraightTrackReader", remap = false)
    public static class Decode {
        @Unique private static long trackPerf$wall, trackPerf$cpu;
        @Inject(method = "read", at = @At("HEAD")) private static void head(CallbackInfoReturnable<?> ci) { trackPerf$wall = TrackPerformanceProbe.wallStart(); trackPerf$cpu = TrackPerformanceProbe.cpuStart(trackPerf$wall); }
        @Inject(method = "read", at = @At("RETURN")) private static void tail(CallbackInfoReturnable<?> ci) { TrackPerformanceProbe.end(3, trackPerf$wall, trackPerf$cpu); }
    }
}
