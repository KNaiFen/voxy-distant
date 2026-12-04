package dev.voxydistant.client.objects;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.voxydistant.compat.mixin.CompositeRenderTypeAccessor;
import dev.voxydistant.compat.mixin.RenderTypeStateAccessor;
import dev.voxydistant.compat.mixin.TextureStateAccessor;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.inventory.InventoryMenu;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

final class SubLevelBerCapture implements MultiBufferSource {
    static final int MAX_VERTICES = 4096;
    static final class LimitException extends IllegalStateException {
        LimitException() { super("Sublevel block entity vertex limit"); }
    }
    private static final int[] QUAD = {0, 1, 2, 0, 2, 3};
    private static final Consumer DISCARD = new Consumer(null, null);
    private final Map<RenderType, Consumer> layers = new LinkedHashMap<>();
    private final Predicate<RenderType> layerFilter;
    private int count;

    SubLevelBerCapture() { this(SubLevelBerCapture::isSupportedAtlasLayer); }
    SubLevelBerCapture(Predicate<RenderType> layerFilter) { this.layerFilter = layerFilter; }

    record Vertex(float x, float y, float z, float nx, float ny, float nz, float u, float v, int color, int blockLight) {}

    @Override public VertexConsumer getBuffer(RenderType type) {
        if (type.mode() != VertexFormat.Mode.QUADS && type.mode() != VertexFormat.Mode.TRIANGLES || !layerFilter.test(type)) return DISCARD;
        return layers.computeIfAbsent(type, ignored -> new Consumer(this, new ArrayList<>()));
    }

    private static boolean isSupportedAtlasLayer(RenderType type) {
        var atlas = InventoryMenu.BLOCK_ATLAS;
        // The default item sheets use these two cached translucent layers of the block atlas.
        if (type == RenderType.solid() || type == RenderType.cutout() || type == RenderType.cutoutMipped()
                || type == RenderType.entitySolid(atlas)
                || type == RenderType.entityCutout(atlas) || type == RenderType.entityCutoutNoCull(atlas)
                || type == RenderType.entityTranslucentCull(atlas) || type == RenderType.itemEntityTranslucentCull(atlas)) return true;
        if (!(type instanceof CompositeRenderTypeAccessor access)) return false;
        var state = (RenderTypeStateAccessor) (Object) access.voxyDistant$state();
        if (state.voxyDistant$transparencyState() != OpaqueState.NO_BLEND) return false;
        return ((TextureStateAccessor) state.voxyDistant$textureState()).voxyDistant$cutoutTexture().filter(atlas::equals).isPresent();
    }

    private abstract static class OpaqueState extends RenderStateShard {
        static final TransparencyStateShard NO_BLEND = NO_TRANSPARENCY;
        private OpaqueState() { super("voxy_distant", () -> {}, () -> {}); }
    }

    List<Vertex> finish() {
        var result = new ArrayList<Vertex>(count);
        for (var entry : layers.entrySet()) {
            var consumer = entry.getValue();
            consumer.commit();
            var vertices = consumer.vertices;
            int width = entry.getKey().mode() == VertexFormat.Mode.QUADS ? 4 : 3;
            for (int i = 0; i + width <= vertices.size(); i += width) {
                if (width == 4) for (int index : QUAD) result.add(vertices.get(i + index));
                else for (int index = 0; index < 3; index++) result.add(vertices.get(i + index));
            }
        }
        return result;
    }

    private static final class Consumer implements VertexConsumer {
        private final SubLevelBerCapture capture;
        private final List<Vertex> vertices;
        private boolean pending;
        private float x, y, z, nx, ny, nz, u, v;
        private int color, blockLight, defaultColor = -1;

        Consumer(SubLevelBerCapture capture, List<Vertex> vertices) { this.capture = capture; this.vertices = vertices; }

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            if (capture == null) return this;
            //? if >=1.21.1
            commit();
            this.x = (float) x; this.y = (float) y; this.z = (float) z;
            nx = nz = u = v = 0; ny = 1; color = defaultColor; blockLight = 0; pending = true;
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            if (capture != null) color = (r & 255) << 24 | (g & 255) << 16 | (b & 255) << 8 | (a & 255);
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) {
            if (capture != null) { this.u = u; this.v = v; }
            return this;
        }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) {
            if (capture != null) blockLight = Math.min(15, u >>> 4);
            return this;
        }
        @Override public VertexConsumer setNormal(float x, float y, float z) {
            if (capture != null) {
                if (MeshNormals.isUsable(x, y, z)) {
                    float invLen = 1f / (float) Math.sqrt(x * x + y * y + z * z);
                    nx = x * invLen; ny = y * invLen; nz = z * invLen;
                } else {
                    nx = 0f; ny = 1f; nz = 0f;
                }
            }
            return this;
        }
        //? if 1.20.1 {
        /*@Override public void endVertex() { commit(); }
        @Override public void defaultColor(int r, int g, int b, int a) { if (capture != null) defaultColor = (r & 255) << 24 | (g & 255) << 16 | (b & 255) << 8 | (a & 255); }
        @Override public void unsetDefaultColor() { if (capture != null) defaultColor = -1; }
        *///?}

        private void commit() {
            if (!pending) return;
            pending = false;
            if (++capture.count > MAX_VERTICES) throw new LimitException();
            vertices.add(new Vertex(x, y, z, nx, ny, nz, u, v, color, blockLight));
        }
    }
}
