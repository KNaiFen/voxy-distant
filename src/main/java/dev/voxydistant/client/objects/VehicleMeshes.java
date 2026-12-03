package dev.voxydistant.client.objects;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.voxydistant.objects.ObjectPackets.VehicleKind;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.*;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.vehicle.Boat;
import org.lwjgl.system.MemoryUtil;

/** Small vanilla model captures owned by the render thread; no entity or renderer simulation. */
final class VehicleMeshes implements AutoCloseable {
    record Asset(ObjectMesh mesh, ResourceLocation texture) {}
    private static final Boat.Type[] WOODS = Boat.Type.values();
    private final Asset[] assets = new Asset[WOODS.length * 2 + 1];
    private int capturedThisFrame;

    void beginFrame() { this.capturedThisFrame = 0; }

    Asset get(VehicleKind kind, int variant) {
        int index = kind == VehicleKind.MINECART ? WOODS.length * 2
                : variant + (kind == VehicleKind.CHEST_BOAT ? WOODS.length : 0);
        if (this.assets[index] != null) return this.assets[index];
        if (this.capturedThisFrame != 0) return null;
        this.capturedThisFrame++;
        var models = Minecraft.getInstance().getEntityModels();
        Model model;
        ResourceLocation texture;
        if (kind == VehicleKind.MINECART) {
            model = new MinecartModel<>(models.bakeLayer(ModelLayers.MINECART));
            texture = ResourceLocation.fromNamespaceAndPath("minecraft", "textures/entity/minecart.png");
        } else {
            var wood = WOODS[variant];
            boolean chest = kind == VehicleKind.CHEST_BOAT;
            var root = models.bakeLayer(chest ? ModelLayers.createChestBoatModelName(wood) : ModelLayers.createBoatModelName(wood));
            // Stationary paddles. Their animation and damage/bubble rocking are outside this first proxy.
            float paddleX = (float)(-Math.PI / 3 + (-Math.PI / 12 + Math.PI / 3) * .5);
            float paddleY = (float)(-Math.PI / 4 + Math.PI / 2 * ((Math.sin(1) + 1) / 2));
            ModelPart left = root.getChild("left_paddle"), right = root.getChild("right_paddle");
            left.xRot = right.xRot = paddleX; left.yRot = paddleY; right.yRot = (float)Math.PI - paddleY;
            model = wood == Boat.Type.BAMBOO ? (chest ? new ChestRaftModel(root) : new RaftModel(root))
                    : (chest ? new ChestBoatModel(root) : new BoatModel(root));
            texture = ResourceLocation.fromNamespaceAndPath("minecraft", "textures/entity/" + (chest ? "chest_boat/" : "boat/") + wood.getName() + ".png");
        }
        var capture = new Capture();
        // BoatModel.parts excludes waterPatch; it is a water mask, not opaque vehicle geometry.
        //? if >=1.21.1 {
        model.renderToBuffer(new PoseStack(), capture, 0xF000F0, OverlayTexture.NO_OVERLAY);
        //?} else {
        /*model.renderToBuffer(new PoseStack(), capture, 0xF000F0, OverlayTexture.NO_OVERLAY, 1, 1, 1, 1);
        *///?}
        var vertices = MemoryUtil.memAllocFloat(capture.triangles.size());
        try {
            vertices.put(capture.triangles.elements(), 0, capture.triangles.size()).flip();
            return this.assets[index] = new Asset(new ObjectMesh(vertices), texture);
        } finally { MemoryUtil.memFree(vertices); }
    }

    /** ModelPart emits quads; retain only position, normal and UV, and triangulate once. */
    private static final class Capture implements VertexConsumer {
        private static final int[] TRIANGLE = {0, 1, 2, 0, 2, 3};
        final FloatArrayList triangles = new FloatArrayList();
        final float[] quad = new float[32];
        int vertex;
        public VertexConsumer addVertex(float x, float y, float z) { int i = this.vertex * 8; this.quad[i] = (float)x; this.quad[i+1] = (float)y; this.quad[i+2] = (float)z; return this; }
        public VertexConsumer setNormal(float x, float y, float z) {
            if (!MeshNormals.isUsable(x, y, z)) { x = 0f; y = 1f; z = 0f; }
            int i = this.vertex * 8; this.quad[i+3] = x; this.quad[i+4] = y; this.quad[i+5] = z;
            //? if >=1.21.1
            endVertex(); // ModelPart's packed vertex call writes the normal last.
            return this;
        }
        public VertexConsumer setUv(float u, float v) { int i = this.vertex * 8; this.quad[i+6] = u; this.quad[i+7] = v; return this; }
        public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        public VertexConsumer setUv1(int u, int v) { return this; }
        public VertexConsumer setUv2(int u, int v) { return this; }
        //? if 1.20.1 {
        /*public void defaultColor(int r, int g, int b, int a) {}
        public void unsetDefaultColor() {}
        *///?}
        public void endVertex() {
            if (++this.vertex != 4) return;
            for (int i : TRIANGLE) this.triangles.addElements(this.triangles.size(), this.quad, i * 8, 8);
            this.vertex = 0;
        }
    }

    public void close() {
        for (int i = 0; i < this.assets.length; i++) {
            if (this.assets[i] != null) { this.assets[i].mesh.free(); this.assets[i] = null; }
        }
    }
}
