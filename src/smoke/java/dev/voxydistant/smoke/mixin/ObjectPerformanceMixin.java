package dev.voxydistant.smoke.mixin;

import dev.voxydistant.smoke.ObjectPerformanceProbe;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.List;

public final class ObjectPerformanceMixin {
    /** Standalone server timing deliberately has no reference to the client/GL probe. */
    @Mixin(value = dev.voxydistant.server.objects.ObjectServer.class, remap = false)
    public static class Server {
        @Unique private static final boolean objectPerf$enabled = Boolean.getBoolean("voxyDistant.objectPerf");
        @Unique private static final long[] objectPerf$samples = new long[objectPerf$enabled ? 131072 : 0];
        @Unique private static int objectPerf$size, objectPerf$dropped, objectPerf$pollTicks;
        @Unique private static long objectPerf$start, objectPerf$windowStart;
        @Unique private static String objectPerf$command = "";
        @Unique private static boolean objectPerf$recording;
        @Inject(method = "tick", at = @At("HEAD")) private void head(CallbackInfo ci) {
            if (!objectPerf$enabled) return;
            if (++objectPerf$pollTicks % 10 == 0) objectPerf$poll();
            objectPerf$start = objectPerf$recording ? System.nanoTime() : 0;
        }
        @Inject(method = "tick", at = @At("RETURN")) private void tail(CallbackInfo ci) {
            if (objectPerf$start == 0) return;
            long elapsed = System.nanoTime() - objectPerf$start;
            if (objectPerf$size < objectPerf$samples.length) objectPerf$samples[objectPerf$size++] = elapsed;
            else objectPerf$dropped++;
        }
        @Unique private static void objectPerf$poll() {
            var output = java.nio.file.Path.of(System.getProperty("voxyDistant.benchmarkOutput", ".logs"));
            var command = output.resolve("object-server-perf-command.json");
            if (!java.nio.file.Files.exists(command)) return;
            try {
                var request = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(command)).getAsJsonObject();
                String id = request.get("id").getAsString();
                if (id.equals(objectPerf$command)) return;
                objectPerf$command = id;
                String action = request.get("action").getAsString();
                var result = new com.google.gson.JsonObject(); result.addProperty("id", id); result.addProperty("action", action);
                if (action.equals("start")) {
                    objectPerf$size = objectPerf$dropped = 0; objectPerf$windowStart = System.nanoTime(); objectPerf$recording = true;
                } else if (action.equals("stop")) {
                    objectPerf$recording = false;
                    long[] sorted = java.util.Arrays.copyOf(objectPerf$samples, objectPerf$size); java.util.Arrays.sort(sorted);
                    result.addProperty("samples", objectPerf$size); result.addProperty("dropped", objectPerf$dropped);
                    result.addProperty("duration_seconds", (System.nanoTime() - objectPerf$windowStart) / 1e9);
                    result.addProperty("observers", dev.voxydistant.server.objects.ObjectServer.observers());
                    result.addProperty("scope", "ObjectServer.tick elapsed wall CPU time; real connected observers, not synthetic server players");
                    if (objectPerf$size > 0) {
                        result.addProperty("p50_ms", sorted[(objectPerf$size - 1) / 2] / 1e6);
                        result.addProperty("p95_ms", sorted[(int)Math.ceil(objectPerf$size * .95) - 1] / 1e6);
                        result.addProperty("p99_ms", sorted[(int)Math.ceil(objectPerf$size * .99) - 1] / 1e6);
                        result.addProperty("max_ms", sorted[objectPerf$size - 1] / 1e6);
                    }
                } else throw new IllegalArgumentException("Unknown server performance command");
                var target = output.resolve("object-server-perf-result.json");
                var temporary = output.resolve("object-server-perf-result.json.tmp");
                java.nio.file.Files.createDirectories(output); java.nio.file.Files.writeString(temporary, result.toString());
                java.nio.file.Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        }
    }
    @Mixin(value = dev.voxydistant.client.objects.ObjectClient.class, remap = false)
    public static class Client {
        @Unique private static long objectPerf$tick, objectPerf$render;
        @Inject(method = "tick", at = @At("HEAD")) private static void tickHead(CallbackInfo ci) {
            ObjectPerformanceProbe.tickHead(); objectPerf$tick = ObjectPerformanceProbe.start();
        }
        @Inject(method = "tick", at = @At("RETURN")) private static void tickTail(CallbackInfo ci) { ObjectPerformanceProbe.tickEnd(objectPerf$tick); }
        @Inject(method = "render", at = @At("HEAD")) private static void renderHead(me.cortex.voxy.client.core.AbstractRenderPipeline pipeline, me.cortex.voxy.client.core.rendering.Viewport<?> view, CallbackInfo ci) {
            ObjectPerformanceProbe.trackProjection[0]=view.projection.m00();ObjectPerformanceProbe.trackProjection[1]=view.projection.m11();
            ObjectPerformanceProbe.trackProjection[2]=view.width;ObjectPerformanceProbe.trackProjection[3]=view.height;
            objectPerf$render = ObjectPerformanceProbe.start();
        }
        @Inject(method = "render", at = @At("RETURN")) private static void renderTail(me.cortex.voxy.client.core.AbstractRenderPipeline pipeline, me.cortex.voxy.client.core.rendering.Viewport<?> view, CallbackInfo ci) { ObjectPerformanceProbe.clientEnd(objectPerf$render);dev.voxydistant.smoke.TrackTargetProbe.sample(view); }
    }
    @Mixin(value = DistantObjectRenderer.class, remap = false)
    public static class Renderer {
        @Shadow private List<DistantObjectRenderer.Instance> instances;
        @Unique private long objectPerf$start;
        @Inject(method = "render", at = @At("HEAD")) private void renderHead(CallbackInfo ci) { this.objectPerf$start = ObjectPerformanceProbe.rendererStart(this.instances); }
        @Inject(method = "render", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL45C;glDrawArrays(III)V"))
        private void draw(CallbackInfo ci) { ObjectPerformanceProbe.firstDraw(); }
        @Inject(method = "render", at = @At("RETURN")) private void renderTail(CallbackInfo ci) { ObjectPerformanceProbe.rendererEnd(this.objectPerf$start); }
        @Inject(method = "free", at = @At("HEAD")) private void free(CallbackInfo ci) { ObjectPerformanceProbe.release(); }
    }
}
