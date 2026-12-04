package dev.voxydistant.client.objects;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.voxydistant.client.objects.PlayerMeshes.Part;
import dev.voxydistant.compat.mixin.ModelPartAccessor;
import dev.voxydistant.objects.PlayerArmor.Slot;
import net.minecraft.client.model.AgeableListModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Quaternionf;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Reads only vanilla cube geometry; never renders or animates a model. */
final class ArmorModelExtractor {
    static final int MAX_TRIANGLES = 2730;
    static final float MAX_COORDINATE = 8f;
    static final float MAX_ENVELOPE = (float) Math.sqrt(3 * MAX_COORDINATE * MAX_COORDINATE) + 1.5f;
    private static final int MAX_QUADS = MAX_TRIANGLES / 2;
    private static final int MAX_DEPTH = 16;
    private static final int STRIDE = 9;
    private static final Class<?>[] RENDER_PARAMETERS = {
            PoseStack.class, VertexConsumer.class, int.class, int.class,
//? if >=1.21.1 {
            int.class
//?} else {
/*            float.class, float.class, float.class, float.class
*///?}
    };
    // Find the name from the vanilla signature so the check also works under Forge's SRG names.
    private static final String RENDER_NAME = Arrays.stream(Model.class.getDeclaredMethods())
            .filter(m -> m.getReturnType() == void.class && Arrays.equals(m.getParameterTypes(), RENDER_PARAMETERS))
            .map(Method::getName).findFirst().orElseThrow();
    private static final Set<String> PART_LIST_NAMES = Arrays.stream(AgeableListModel.class.getDeclaredMethods())
            .filter(m -> Modifier.isAbstract(m.getModifiers()) && !Modifier.isStatic(m.getModifiers())
                    && m.getParameterCount() == 0 && m.getReturnType() == Iterable.class)
            .map(Method::getName).collect(Collectors.toUnmodifiableSet());

    static {
        if (PART_LIST_NAMES.size() != 2) throw new IllegalStateException("Expected two vanilla armor part lists");
    }

    record Geometry(float[] vertices, float radius) {
        int bytes() { return vertices.length * Float.BYTES; }
    }

    static final class Rejected extends IllegalArgumentException {
        Rejected(String reason) { super(reason); }
    }

    static HumanoidModel<?> requireHumanoid(Model model) {
        if (!(model instanceof HumanoidModel<?> humanoid)) throw new Rejected("not a humanoid model");
        try {
            var owner = model.getClass().getMethod(RENDER_NAME, RENDER_PARAMETERS).getDeclaringClass();
            if (owner != AgeableListModel.class && owner != HumanoidModel.class && owner != Model.class)
                throw new Rejected("custom render method");
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("Missing vanilla armor render signature", e);
        }
        for (Class<?> type = model.getClass(); type != HumanoidModel.class; type = type.getSuperclass()) {
            for (var method : type.getDeclaredMethods()) {
                if (PART_LIST_NAMES.contains(method.getName()) && method.getParameterCount() == 0
                        && !Modifier.isStatic(method.getModifiers()) && Iterable.class.isAssignableFrom(method.getReturnType()))
                    throw new Rejected("custom humanoid part list");
            }
        }
        return humanoid;
    }

    static Geometry extract(HumanoidModel<?> model, Slot slot, Function<ModelPart, ModelPartAccessor> access) {
        var collector = new QuadCollector();
        for (var part : Part.values()) {
            if (ArmorMeshes.visible(slot, part)) appendRoot(root(model, part), part, collector, access);
        }
        if (slot == Slot.HEAD) appendRoot(model.hat, Part.HEAD, collector, access);
        return collector.finish();
    }

    static ModelPart root(HumanoidModel<?> model, Part part) {
        return switch (part) {
            case HEAD -> model.head;
            case BODY -> model.body;
            case RIGHT_ARM -> model.rightArm;
            case LEFT_ARM -> model.leftArm;
            case RIGHT_LEG -> model.rightLeg;
            case LEFT_LEG -> model.leftLeg;
        };
    }

    private static void appendRoot(ModelPart root, Part part, QuadCollector out, Function<ModelPart, ModelPartAccessor> access) {
        var pose = new PoseStack();
        pose.translate((root.x - part.pivotX) / 16f, (root.y - part.pivotY(false)) / 16f, root.z / 16f);
        if (root.zRot != 0 || root.yRot != 0 || root.xRot != 0)
            pose.mulPose(new Quaternionf().rotationZYX(root.zRot, root.yRot, root.xRot));
        if (root.xScale != 1 || root.yScale != 1 || root.zScale != 1)
            pose.scale(root.xScale, root.yScale, root.zScale);
        out.part = part.ordinal();
        append(root, pose, out, 0, access);
    }

    private static void append(ModelPart part, PoseStack pose, QuadCollector out, int depth, Function<ModelPart, ModelPartAccessor> access) {
        if (!part.visible) return;
        if (depth > MAX_DEPTH) throw new Rejected("part nesting exceeds " + MAX_DEPTH);
        var data = access.apply(part);
        if (!part.skipDraw) {
            for (var cube : data.voxyDistant$cubes()) {
                if (cube.getClass() != ModelPart.Cube.class) throw new Rejected("custom cube");
//? if >=1.21.1 {
                cube.compile(pose.last(), out, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0xFFFFFFFF);
//?} else {
/*                cube.compile(pose.last(), out, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
*///?}
                if (out.corner != 0) throw new Rejected("incomplete quad");
            }
        }
        for (var child : data.voxyDistant$children().values()) {
            pose.pushPose();
            child.translateAndRotate(pose);
            append(child, pose, out, depth + 1, access);
            pose.popPose();
        }
    }

    static final class QuadCollector implements VertexConsumer {
        private final float[] quad = new float[4 * (STRIDE - 1)];
        private float[] data = new float[36 * STRIDE];
        private int part, corner, quads, size;
        private float radiusSq;

//? if >=1.21.1 {
        @Override public void addVertex(float x, float y, float z, int color, float u, float v,
//?} else {
/*        @Override public void vertex(float x, float y, float z, float r, float g, float b, float a, float u, float v,
*///?}
                                        int overlay, int light, float nx, float ny, float nz) {
            vertex(x, y, z, u, v, nx, ny, nz);
        }

        void vertex(float x, float y, float z, float u, float v, float nx, float ny, float nz) {
            if (corner == 0 && quads == MAX_QUADS) throw new Rejected("quad budget exceeded");
            int i = corner++ * 8;
            quad[i] = x; quad[i + 1] = y; quad[i + 2] = z;
            quad[i + 3] = nx; quad[i + 4] = ny; quad[i + 5] = nz;
            quad[i + 6] = u; quad[i + 7] = v;
            if (corner == 4) {
                triangle(0, 8, 16);
                triangle(0, 16, 24);
                corner = 0;
                quads++;
            }
        }

        private boolean valid(int i) {
            return Math.abs(quad[i]) <= MAX_COORDINATE && Math.abs(quad[i + 1]) <= MAX_COORDINATE
                    && Math.abs(quad[i + 2]) <= MAX_COORDINATE && Float.isFinite(quad[i + 6]) && Float.isFinite(quad[i + 7]);
        }

        private void triangle(int a, int b, int c) {
            if (!valid(a) || !valid(b) || !valid(c)) return;
            float bx = quad[b] - quad[a], by = quad[b + 1] - quad[a + 1], bz = quad[b + 2] - quad[a + 2];
            float cx = quad[c] - quad[a], cy = quad[c + 1] - quad[a + 1], cz = quad[c + 2] - quad[a + 2];
            float nx = by * cz - bz * cy, ny = bz * cx - bx * cz, nz = bx * cy - by * cx;
            if (!MeshNormals.isUsable(nx, ny, nz)) return;
            float inv = 1f / (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (size + 3 * STRIDE > data.length)
                data = Arrays.copyOf(data, Math.min(MAX_TRIANGLES * 3 * STRIDE, data.length * 2));
            emit(a, nx * inv, ny * inv, nz * inv);
            emit(b, nx * inv, ny * inv, nz * inv);
            emit(c, nx * inv, ny * inv, nz * inv);
        }

        private void emit(int i, float nx, float ny, float nz) {
            float x = quad[i], y = quad[i + 1], z = quad[i + 2];
            radiusSq = Math.max(radiusSq, x * x + y * y + z * z);
            float vx = quad[i + 3], vy = quad[i + 4], vz = quad[i + 5];
            if (MeshNormals.isUsable(vx, vy, vz)) {
                float inv = 1f / (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
                nx = vx * inv; ny = vy * inv; nz = vz * inv;
            }
            data[size++] = x; data[size++] = y; data[size++] = z;
            data[size++] = nx; data[size++] = ny; data[size++] = nz;
            data[size++] = quad[i + 6]; data[size++] = quad[i + 7]; data[size++] = part;
        }

        Geometry finish() {
            if (corner != 0) throw new Rejected("incomplete quad");
            return size == 0 ? null : new Geometry(Arrays.copyOf(data, size), Math.max(2f, (float) Math.sqrt(radiusSq) + 1.5f));
        }

        // The vanilla Cube writer must supply position, normal and UV together.
        @Override public VertexConsumer addVertex(float x, float y, float z) { throw new Rejected("partial vertex"); }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { throw new Rejected("partial vertex"); }
        @Override public VertexConsumer setUv(float u, float v) { throw new Rejected("partial vertex"); }
        @Override public VertexConsumer setUv1(int u, int v) { throw new Rejected("partial vertex"); }
        @Override public VertexConsumer setUv2(int u, int v) { throw new Rejected("partial vertex"); }
        @Override public VertexConsumer setNormal(float x, float y, float z) { throw new Rejected("partial vertex"); }
//? if 1.20.1 {
/*        @Override public void endVertex() { throw new Rejected("partial vertex"); }
        @Override public void defaultColor(int r, int g, int b, int a) { throw new Rejected("partial vertex"); }
        @Override public void unsetDefaultColor() { throw new Rejected("partial vertex"); }
*///?}
    }

    private ArmorModelExtractor() {}
}
