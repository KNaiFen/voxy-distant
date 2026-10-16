package dev.voxydistant.smoke;

import com.google.gson.JsonObject;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.IGetVoxyRenderSystem;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;
import java.util.ArrayList;
import java.util.List;

/** Acceptance-only fixed geometry, using the same public renderer entry as future object consumers. */
final class ObjectRenderProbe {
    private AbstractRenderPipeline pipeline;
    private ObjectMesh cube;

    void clear() {
        if (this.pipeline != null && !this.pipeline.isFreed()) this.pipeline.getObjectRenderer().setInstances(List.of());
        if (this.cube != null) this.cube.free();
        this.pipeline = null;
        this.cube = null;
    }

    void checkLifecycle() {
        var renderer = IGetVoxyRenderSystem.getNullable();
        if (this.pipeline != null && (renderer == null || renderer.getPipeline() != this.pipeline)) this.clear();
    }

    void describe(JsonObject state) {
        if (this.pipeline == null || this.pipeline.isFreed()) return;
        var objects = this.pipeline.getObjectRenderer();
        state.addProperty("object_source_depth_format", objects.sourceDepthFormat());
        state.addProperty("object_clip_depth_mode", objects.sourceClipDepthMode());
    }

    JsonObject apply(JsonObject request) {
        this.clear();
        var result = new JsonObject();
        var renderer = IGetVoxyRenderSystem.getNullable();
        if (renderer == null) throw new IllegalStateException("No Noxy renderer");
        if (!renderer.getPipeline().supportsObjects()) throw new IllegalStateException("Shader pack has no object material patch");
        this.pipeline = renderer.getPipeline();
        var items = request.getAsJsonArray("objects");
        if (!items.isEmpty()) this.cube = cube();
        var instances = new ArrayList<DistantObjectRenderer.Instance>();
        for (var element : items) {
            var object = element.getAsJsonObject();
            double x = object.get("x").getAsDouble(), y = object.get("y").getAsDouble(), z = object.get("z").getAsDouble();
            float size = object.get("size").getAsFloat();
            float yaw = object.has("yaw") ? object.get("yaw").getAsFloat() : 0;
            var colour = object.getAsJsonArray("colour");
            instances.add(new DistantObjectRenderer.Instance(this.cube, x, y, z,
                    new Matrix4f().rotateY((float)Math.toRadians(yaw)).scale(size),
                    new Vector4f(colour.get(0).getAsFloat(), colour.get(1).getAsFloat(), colour.get(2).getAsFloat(), 1),
                    0, 0, 1, 10000));
        }
        this.pipeline.getObjectRenderer().setInstances(List.copyOf(instances));
        result.addProperty("objects", instances.size());
        result.addProperty("pipeline", this.pipeline.getClass().getSimpleName());
        var level = net.minecraft.client.Minecraft.getInstance().level;
        result.addProperty("world_day_time", level.getDayTime());
        result.addProperty("world_rain", level.getRainLevel(1));
        result.addProperty("world_thunder", level.getThunderLevel(1));
        result.addProperty("world_daylight_cycle", level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DAYLIGHT));
        result.addProperty("world_weather_cycle", level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_WEATHER_CYCLE));
        if (net.minecraftforge.fml.ModList.get().isLoaded("super_resolution")) {
            try {
                var sr = Class.forName("io.homo.superresolution.common.SuperResolution");
                var config = Class.forName("io.homo.superresolution.common.config.SuperResolutionConfig");
                var sizes = Class.forName("io.homo.superresolution.common.minecraft.handler.RenderHandlerManager");
                var description = sr.getMethod("getAlgorithmDescription").invoke(null);
                result.addProperty("sr_algorithm", (String)description.getClass().getMethod("getCodeName").invoke(description));
                result.addProperty("sr_algorithm_class", sr.getMethod("getCurrentAlgorithm").invoke(null).getClass().getName());
                result.addProperty("sr_initialized", (Boolean)sr.getField("isRenderingInitialized").get(null));
                result.addProperty("sr_enabled", (Boolean)config.getMethod("isEnableUpscale").invoke(null));
                result.addProperty("sr_ratio", (Float)config.getMethod("getUpscaleRatio").invoke(null));
                result.addProperty("sr_render_scale", (Float)config.getMethod("getRenderScaleFactor").invoke(null));
                for (String dimension : List.of("RenderWidth", "RenderHeight", "ScreenWidth", "ScreenHeight"))
                    result.addProperty("sr_" + dimension, (Integer)sizes.getMethod("get" + dimension).invoke(null));
                var full = Class.forName("me.cortex.voxy.client.compat.sr.FullDepth");
                result.addProperty("sr_full_depth_available", (Boolean)full.getMethod("available").invoke(null));
                result.addProperty("sr_full_depth_active", (Boolean)full.getMethod("active").invoke(null));
                result.addProperty("sr_full_depth_near", (Float)full.getMethod("near").invoke(null));
                result.addProperty("sr_dispatch_near", (Float)Class.forName("io.homo.superresolution.common.minecraft.MinecraftUtils")
                        .getMethod("getCameraNear").invoke(null));
                var init = Class.forName("io.homo.superresolution.api.AbstractAlgorithm").getDeclaredField("initDesc");
                init.setAccessible(true);
                var actual = init.get(sr.getMethod("getCurrentAlgorithm").invoke(null));
                result.addProperty("sr_actual_init_depth_inverted", (Boolean)Class.forName("io.homo.superresolution.api.InitializationDescription")
                        .getMethod("isDepthInverted").invoke(actual));
                result.addProperty("noxy_view_width", renderer.getViewport().width);
                result.addProperty("noxy_view_height", renderer.getViewport().height);
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException("Cannot inspect Super Resolution acceptance state", exception);
            }
        }
        return result;
    }

    private static ObjectMesh cube() {
        var data = MemoryUtil.memAllocFloat(36 * 8);
        for (int axis = 0; axis < 3; axis++) for (int sign : new int[]{-1, 1}) {
            int[] corners = sign > 0 ? new int[]{0, 1, 2, 2, 1, 3} : new int[]{0, 2, 1, 2, 3, 1};
            for (int corner : corners) {
                float[] point = new float[3];
                point[axis] = sign * .5f;
                point[(axis + 1) % 3] = (corner & 1) - .5f;
                point[(axis + 2) % 3] = (corner >> 1) - .5f;
                data.put(point);
                for (int i = 0; i < 3; i++) data.put(i == axis ? sign : 0);
                data.put(corner & 1).put(corner >> 1);
            }
        }
        data.flip();
        try { return new ObjectMesh(data); } finally { MemoryUtil.memFree(data); }
    }
}
