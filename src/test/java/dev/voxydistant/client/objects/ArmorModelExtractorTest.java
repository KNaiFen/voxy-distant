package dev.voxydistant.client.objects;

import dev.voxydistant.pbt.PropertyTestSupport;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.voxydistant.client.objects.ArmorModelExtractor.Geometry;
import dev.voxydistant.client.objects.ArmorModelExtractor.QuadCollector;
import dev.voxydistant.client.objects.ArmorModelExtractor.Rejected;
import dev.voxydistant.client.objects.PlayerMeshes.Part;
import dev.voxydistant.compat.mixin.ModelPartAccessor;
import dev.voxydistant.objects.PlayerArmor.Slot;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ArmorModelExtractorTest {
    private static final String[] PART_NAMES = {"head", "body", "right_arm", "left_arm", "right_leg", "left_leg", "hat"};

    @Test void slotRootsKeepAsymmetricPartsMirroredFacesAndHatMapping() {
        var fixture = new Fixture();
        var head = fixture.part(List.of(cube(false, Direction.EAST)), Map.of());
        var hat = fixture.part(List.of(cube(true, Direction.EAST)), Map.of());
        hat.x = 16;
        var right = fixture.part(List.of(cube(false, Direction.EAST)), Map.of());
        right.x = -1; right.y = 2;
        var left = fixture.part(List.of(cube(true, Direction.EAST)), Map.of());
        left.x = 5; left.y = 6;
        var all = fixture.part(List.of(cube(false, Direction.EAST)), Map.of());
        var model = new HumanoidModel<>(fixture.root(Map.of("head", head, "hat", hat, "body", all,
                "right_arm", right, "left_arm", left, "right_leg", all, "left_leg", all)));

        var helmet = fixture.extract(model, Slot.HEAD).vertices();
        assertEquals(12 * 9, helmet.length);
        assertEquals(0, helmet[8]);
        assertEquals(0, helmet[6 * 9 + 8]);
        assertEquals(.5f, helmet[0], 1e-6);
        assertEquals(1f, helmet[6 * 9], 1e-6);
        assertEquals(1f, helmet[3], 1e-6);
        assertEquals(-1f, helmet[6 * 9 + 3], 1e-6);

        var chest = fixture.extract(model, Slot.CHEST).vertices();
        assertEquals(18 * 9, chest.length);
        assertEquals(Part.BODY.ordinal(), chest[8]);
        assertEquals(Part.RIGHT_ARM.ordinal(), chest[6 * 9 + 8]);
        assertEquals(Part.LEFT_ARM.ordinal(), chest[12 * 9 + 8]);
        assertEquals(.75f, chest[6 * 9], 1e-6);
        assertEquals(.5f, chest[12 * 9 + 1], 1e-6);
        var boots = fixture.extract(model, Slot.FEET).vertices();
        assertEquals(Part.RIGHT_LEG.ordinal(), boots[8]);
        assertEquals(Part.LEFT_LEG.ordinal(), boots[6 * 9 + 8]);
        assertEquals(Part.BODY.ordinal(), fixture.extract(model, Slot.LEGS).vertices()[8]);
    }

    @Test void rootAndChildTransformsPreserveSkipDrawButPruneInvisibleSubtrees() {
        var fixture = new Fixture();
        var child = fixture.part(List.of(cube(false, Direction.EAST)), Map.of());
        child.y = 16;
        var hidden = fixture.part(List.of(new CustomCube()), Map.of("also_hidden", child));
        hidden.visible = false;
        var head = fixture.part(List.of(new CustomCube()), Map.of("child", child, "hidden", hidden));
        head.skipDraw = true;
        head.x = 16;
        head.zRot = (float) Math.PI / 2;
        head.xScale = 2;
        var model = new HumanoidModel<>(fixture.root(Map.of("head", head)));
        var result = fixture.extract(model, Slot.HEAD);
        assertEquals(6 * 9, result.vertices().length);
        assertEquals(0f, result.vertices()[0], 1e-6);
        assertEquals(1, result.vertices()[1], 1e-6);
        assertEquals(1, result.vertices()[4], 1e-6);
        assertTrue(result.radius() >= 2.5f);
        head.visible = false;
        assertNull(fixture.extract(model, Slot.HEAD));
    }

    @Test void malformedTrianglesAreDroppedWithoutShiftingLaterQuads() {
        var out = new QuadCollector();
        for (float invalid : new float[]{Float.NaN, Float.POSITIVE_INFINITY, -8.001f}) {
            vertex(out, 0, 0, 0, 0);
            vertex(out, invalid, 0, 0, 0);
            vertex(out, 1, 1, 0, 0);
            vertex(out, 0, 1, 0, 0); // The second triangle is still valid.
        }
        for (float invalid : new float[]{Float.NaN, Float.NEGATIVE_INFINITY}) {
            vertex(out, 0, 0, invalid, 0);
            vertex(out, 1, 0, 0, 0);
            vertex(out, 1, 1, 0, 0);
            vertex(out, 0, 1, 0, 0);
        }
        for (int i = 0; i < 4; i++) vertex(out, 0, 0, 0, 0);
        quad(out, 5);
        var geometry = out.finish();
        assertEquals(15 * 9, geometry.vertices().length);
        assertEquals(5, geometry.vertices()[9 * 9]);
        for (int i = 0; i < geometry.vertices().length; i += 9) {
            assertEquals(0f, geometry.vertices()[i + 3]);
            assertEquals(0f, geometry.vertices()[i + 4]);
            assertEquals(1f, geometry.vertices()[i + 5]);
        }
        assertEquals((float) Math.sqrt(37) + 1.5f, geometry.radius(), 1e-6);
    }

    @Test void randomizedGeometryBoundariesNeverEmitInvalidVerticesOrNormals() {
        PropertyTestSupport.forAll("ArmorModelExtractor_QuadBoundaryInputs", 250, 0xBA372D4L, (rng, trial) -> {
            var out = new QuadCollector();
            int quads = rng.nextInt(1, 20);
            for (int q = 0; q < quads; q++) {
                if (rng.nextInt(4) == 0) {
                    float invalid = switch (rng.nextInt(6)) {
                        case 0 -> Float.NaN;
                        case 1 -> Float.POSITIVE_INFINITY;
                        case 2 -> Float.NEGATIVE_INFINITY;
                        case 3 -> ArmorModelExtractor.MAX_COORDINATE + 0.001f;
                        case 4 -> -ArmorModelExtractor.MAX_COORDINATE - 0.001f;
                        default -> rng.nextFloat(-ArmorModelExtractor.MAX_COORDINATE, ArmorModelExtractor.MAX_COORDINATE);
                    };
                    vertex(out, invalid, 0, 0, Float.NaN);
                    vertex(out, 1, 0, 0, Float.NaN);
                    vertex(out, 1, 1, 0, Float.NaN);
                    vertex(out, 0, 1, 0, Float.NaN);
                } else {
                    float x = rng.nextFloat(-7.5f, 6.5f), y = rng.nextFloat(-7.5f, 6.5f), size = rng.nextFloat(.01f, 1f);
                    quadAt(out, x, y, rng.nextFloat(-8f, 8f), size);
                }
            }
            Geometry geometry = out.finish();
            if (geometry == null) return;
            float[] vertices = geometry.vertices();
            assertEquals(0, vertices.length % (3 * 9));
            assertTrue(vertices.length <= ArmorModelExtractor.MAX_TRIANGLES * 3 * 9);
            assertTrue(Float.isFinite(geometry.radius()) && geometry.radius() <= ArmorModelExtractor.MAX_ENVELOPE);
            for (int i = 0; i < vertices.length; i += 9) {
                assertTrue(Float.isFinite(vertices[i]) && Math.abs(vertices[i]) <= ArmorModelExtractor.MAX_COORDINATE);
                assertTrue(Float.isFinite(vertices[i + 1]) && Math.abs(vertices[i + 1]) <= ArmorModelExtractor.MAX_COORDINATE);
                assertTrue(Float.isFinite(vertices[i + 2]) && Math.abs(vertices[i + 2]) <= ArmorModelExtractor.MAX_COORDINATE);
                assertTrue(Float.isFinite(vertices[i + 6]) && Float.isFinite(vertices[i + 7]));
                assertTrue(MeshNormals.isUsable(vertices[i + 3], vertices[i + 4], vertices[i + 5]));
            }
        });
    }

    @Test void inputBudgetAndIncompleteQuadsFailBeforeUpload() {
        var out = new QuadCollector();
        for (int i = 0; i < ArmorModelExtractor.MAX_TRIANGLES / 2; i++) quad(out, 0);
        assertEquals(8190 * 9, out.finish().vertices().length);
        assertThrows(Rejected.class, () -> quad(out, 0));
        var incomplete = new QuadCollector();
        assertNull(incomplete.finish());
        for (int i = 0; i < 4; i++) vertex(incomplete, 0, 0, 0, 0);
        assertNull(incomplete.finish());
        vertex(incomplete, 0, 0, 0, 0);
        assertThrows(Rejected.class, incomplete::finish);
    }

    @Test void customRenderAndCubeMethodsAreRejectedWithoutInvocation() {
        var fixture = new Fixture();
        var custom = new CustomModel(fixture.root(Map.of()));
        assertThrows(Rejected.class, () -> ArmorModelExtractor.requireHumanoid(custom));
        assertEquals(0, custom.calls);
        var cube = new CustomCube();
        var head = fixture.part(List.of(cube), Map.of());
        var plain = new HumanoidModel<>(fixture.root(Map.of("head", head)));
        assertSame(plain, ArmorModelExtractor.requireHumanoid(plain));
        assertThrows(Rejected.class, () -> fixture.extract(plain, Slot.HEAD));
        assertEquals(0, cube.calls);
    }

    @Test void partNestingIsBoundedEvenWhenNoCubesAreDrawn() {
        var fixture = new Fixture();
        var head = fixture.part(List.of(), Map.of());
        for (int i = 0; i < 17; i++) head = fixture.part(List.of(), Map.of("child", head));
        var model = new HumanoidModel<>(fixture.root(Map.of("head", head)));
        assertThrows(Rejected.class, () -> fixture.extract(model, Slot.HEAD));
    }

    @Test void animationOverridesDoNotChangeStaticModelEligibility() {
        var fixture = new Fixture();
        var model = new HumanoidModel<LivingEntity>(fixture.root(Map.of())) {
            @Override public void setupAnim(LivingEntity entity, float swing, float amount, float age, float yaw, float pitch) {
                fail("static capture must not animate the model");
            }
            @Override public void copyPropertiesTo(HumanoidModel<LivingEntity> target) {
                fail("static capture must not copy the model's animation properties");
            }
        };
        assertSame(model, ArmorModelExtractor.requireHumanoid(model));
    }

    @Test void directHeadPartOverrideIsRejectedWithoutInvocation() {
        var fixture = new Fixture();
        var model = new HumanoidModel<LivingEntity>(fixture.root(Map.of())) {
            @Override protected Iterable<ModelPart> headParts() { return fail("must not enumerate custom head parts"); }
        };
        assertEquals("custom humanoid part list", assertThrows(Rejected.class,
                () -> ArmorModelExtractor.requireHumanoid(model)).getMessage());
    }

    @Test void inheritedCovariantBodyPartOverrideIsRejectedWithoutInvocation() {
        var fixture = new Fixture();
        var model = new BodyPartsModel(fixture.root(Map.of())) {};
        assertEquals("custom humanoid part list", assertThrows(Rejected.class,
                () -> ArmorModelExtractor.requireHumanoid(model)).getMessage());
    }

    @Test void translucentDefaultRenderTypeDoesNotGateStaticArmorCapture() throws IOException {
        var fixture = new Fixture();
        var head = fixture.part(List.of(cube(false, Direction.EAST)), Map.of());
        var model = new HumanoidModel<LivingEntity>(fixture.root(Map.of("head", head)), RenderType::entityTranslucent) {};
        var texture = ResourceLocation.tryParse("mod:helmet");
        assertSame(RenderType.entityTranslucent(texture), model.renderType(texture));
        assertNotNull(fixture.extract(ArmorModelExtractor.requireHumanoid(model), Slot.HEAD));

        // Check the actual resolver without starting mod hooks, mixins, or OpenGL in this test JVM.
        var armor = new ClassNode();
        try (var bytes = ArmorModels.class.getResourceAsStream("ArmorModels.class")) {
            new ClassReader(bytes).accept(armor, 0);
        }
        for (var method : armor.methods) for (var instruction : method.instructions) {
            if (instruction instanceof MethodInsnNode call)
                assertNotEquals("renderType", call.name, "static armor capture must not query the model's render type");
        }
    }

    @Test void geometryCacheSharesIdenticalShapesAndRetiresOnlyAfterTheNextSubmission() {
        var freed = new ArrayList<String>();
        var evicted = new ArrayList<ArmorModels.ShapeKey>();
        var cache = new ArmorModels.MeshCache<ArmorModels.ShapeKey, String>(2, 100, freed::add, evicted::add);
        var item = ResourceLocation.tryParse("mod:helmet");
        var a = new ArmorModels.ShapeKey(Slot.HEAD, item, new Geometry(new float[]{1}, 2));
        var duplicate = new ArmorModels.ShapeKey(Slot.HEAD, item, new Geometry(new float[]{1}, 2));
        var b = new ArmorModels.ShapeKey(Slot.HEAD, item, new Geometry(new float[]{2}, 2));
        var c = new ArmorModels.ShapeKey(Slot.HEAD, item, new Geometry(new float[]{3}, 2));
        var first = cache.retain(a, 10, () -> "a");
        cache.retain(b, 10, () -> "b");
        assertSame(first, cache.retain(duplicate, 10, () -> fail("Identical geometry must not be uploaded twice")));
        cache.retain(c, 10, () -> "c");
        assertEquals(List.of(b), evicted);
        assertEquals(List.of(), freed);
        cache.submitted();
        assertEquals(List.of(), freed);
        cache.submitted();
        assertEquals(List.of("b"), freed);
        cache.close();
        assertEquals(List.of("b", "a", "c"), freed);
    }

    @Test void retiredBytesCountAgainstBudgetAndCloseReleasesBothGenerations() {
        var freed = new ArrayList<String>();
        var cache = new ArmorModels.MeshCache<String, String>(2, 10, freed::add, key -> {});
        cache.retain("a", 6, () -> "a");
        assertNull(cache.retain("b", 6, () -> fail("Retired allocation still occupies the GPU budget")));
        cache.submitted();
        assertNull(cache.retain("b", 6, () -> fail("Previous frame can still reference the mesh")));
        cache.submitted();
        assertEquals("b", cache.retain("b", 6, () -> "b").mesh());
        cache.retain("c", 2, () -> "c");
        cache.retain("d", 2, () -> "d");
        cache.submitted();
        assertNull(cache.retain("e", 9, () -> fail("Both live and retired bytes are counted")));
        cache.close();
        assertEquals(Set.of("a", "b", "c", "d"), Set.copyOf(freed));
        assertEquals(4, freed.size());
        assertNotNull(cache.retain("e", 10, () -> "e"));
        cache.close();
        assertEquals(5, freed.size());
    }

    private static ModelPart.Cube cube(boolean mirror, Direction face) {
        return new ModelPart.Cube(0, 0, 0, 0, 0, 8, 4, 2, 0, 0, 0, mirror, 64, 32, EnumSet.of(face));
    }

    private static void vertex(QuadCollector out, float x, float y, float u, float nx) {
        out.vertex(x, y, 0, u, 0, nx, 0, 0);
    }

    private static void quad(QuadCollector out, float x) {
        vertex(out, x, 0, 0, Float.NaN);
        vertex(out, x + 1, 0, 0, Float.NaN);
        vertex(out, x + 1, 1, 0, Float.NaN);
        vertex(out, x, 1, 0, Float.NaN);
    }

    private static void quadAt(QuadCollector out, float x, float y, float z, float size) {
        out.vertex(x, y, z, 0, 0, 0, 0, 1);
        out.vertex(x + size, y, z, 0, 0, 0, 0, 1);
        out.vertex(x + size, y + size, z, 0, 0, 0, 0, 1);
        out.vertex(x, y + size, z, 0, 0, 0, 0, 1);
    }

    private record PartData(List<ModelPart.Cube> voxyDistant$cubes, Map<String, ModelPart> voxyDistant$children) implements ModelPartAccessor {}

    private static final class Fixture {
        private final Map<ModelPart, ModelPartAccessor> access = new IdentityHashMap<>();

        ModelPart part(List<ModelPart.Cube> cubes, Map<String, ModelPart> children) {
            var part = new ModelPart(cubes, children);
            access.put(part, new PartData(cubes, children));
            return part;
        }

        ModelPart root(Map<String, ModelPart> parts) {
            var children = new java.util.HashMap<>(parts);
            for (String name : PART_NAMES) children.computeIfAbsent(name, key -> part(List.of(), Map.of()));
            return part(List.of(), children);
        }

        Geometry extract(HumanoidModel<?> model, Slot slot) {
            return ArmorModelExtractor.extract(model, slot, access::get);
        }
    }

    private static class BodyPartsModel extends HumanoidModel<LivingEntity> {
        BodyPartsModel(ModelPart root) { super(root); }
        @Override protected List<ModelPart> bodyParts() { return fail("must not enumerate custom body parts"); }
    }

    private static final class CustomModel extends HumanoidModel<LivingEntity> {
        int calls;
        CustomModel(ModelPart root) { super(root); }
//? if >=1.21.1 {
        @Override public void renderToBuffer(PoseStack pose, VertexConsumer consumer, int light, int overlay, int color) { calls++; }
//?} else {
/*        @Override public void renderToBuffer(PoseStack pose, VertexConsumer consumer, int light, int overlay, float r, float g, float b, float a) { calls++; }
*///?}
    }

    private static final class CustomCube extends ModelPart.Cube {
        int calls;
        CustomCube() { super(0, 0, 0, 0, 0, 8, 4, 2, 0, 0, 0, false, 64, 32, EnumSet.of(Direction.EAST)); }
//? if >=1.21.1 {
        @Override public void compile(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, int color) { calls++; }
//?} else {
/*        @Override public void compile(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, float r, float g, float b, float a) { calls++; }
*///?}
    }
}
