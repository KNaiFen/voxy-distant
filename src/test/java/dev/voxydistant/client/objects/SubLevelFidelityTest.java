package dev.voxydistant.client.objects;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.voxydistant.compat.sable.SableVisualTags;
import dev.voxydistant.objects.sable.SubLevelData;
import net.minecraft.client.renderer.RenderType;
//? if >=1.21.1
import net.minecraft.client.renderer.Sheets;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SubLevelFidelityTest {
    @BeforeAll static void bootstrap() throws Exception { SubLevelLightingTest.bootstrap(); }

    @Test void rigidTransformMatchesCenteredRotationAndTiltPivot() {
        var anchor = new Vector3d(20000000.25, 8, -90);
        var origin = new Vector3d(20000000, 9, -91);
        var rotation = new Quaterniond().rotationY(Math.PI / 2);
        var local = new Vector3d(2.5, .5, .5);
        var center = new Vector3d(.5);
        var standard = rotation.transform(new Vector3d(local).sub(center)).add(center).add(anchor).sub(origin);
        var t = SubLevelData.contraptionTranslation(anchor, rotation, null, new Vector3f()).sub(origin);
        near(standard, rotation.transform(new Vector3d(local)).add(t));
        near(new Vector3d(.75, -.5, -.5), standard);
        var pivot = new Vector3f(.75f, 0, 0);
        near(t, SubLevelData.contraptionTranslation(anchor, rotation, new Quaternionf(), pivot).sub(origin));
        var tilt = new Quaternionf().rotationZ((float) Math.PI / 2);
        var combined = new Quaterniond(tilt).mul(rotation);
        var centeredSpin = rotation.transform(new Vector3d(local).sub(center));
        var tilted = new Quaterniond(tilt).transform(centeredSpin.add(pivot.x, pivot.y, pivot.z))
                .sub(pivot.x, pivot.y, pivot.z).add(center).add(anchor).sub(origin);
        near(tilted, combined.transform(new Vector3d(local)).add(SubLevelData.contraptionTranslation(anchor, combined, tilt, pivot).sub(origin)));
    }

    @Test void buffersQuadsAndTrianglesIndependentlyAndCommitsLateAttributes() {
        var capture = new SubLevelBerCapture(type -> true);
        var quads = capture.getBuffer(type(VertexFormat.Mode.QUADS));
        var triangles = capture.getBuffer(type(VertexFormat.Mode.TRIANGLES));
        for (int i = 0; i < 4; i++) {
            writeVertex(quads, i);
            if (i < 3) writeVertex(triangles, i + 10);
        }
        var vertices = capture.finish();
        assertEquals(List.of(0f, 1f, 2f, 0f, 2f, 3f, 10f, 11f, 12f), vertices.stream().map(SubLevelBerCapture.Vertex::x).toList());
        for (var vertex : vertices) {
            assertEquals(1, vertex.nx());
            assertEquals(.25f, vertex.u());
            assertEquals(.75f, vertex.v());
            assertEquals(0x01020304, vertex.color());
            assertEquals(15, vertex.blockLight());
        }
    }

    @Test void sanitizesBerNormalsWithoutLosingOrReorderingVertices() {
        var capture = new SubLevelBerCapture(type -> true);
        var triangles = capture.getBuffer(type(VertexFormat.Mode.TRIANGLES));
        var east = new Vector3f(1, 0, 0);
        var north = new Vector3f(0, 0, -1);
        var up = new Vector3f(0, 1, 0);
        Vector3f[] normals = {east, new Vector3f(), new Vector3f(Float.NaN, 1, 0),
                new Vector3f(Float.POSITIVE_INFINITY, 0, 0), new Vector3f(0, 0, Float.NEGATIVE_INFINITY), north,
                new Vector3f(1e-7f, 0, 0), new Vector3f(Float.MAX_VALUE, 0, 0), new Vector3f(0, -2, 0)};
        for (int i = 0; i < normals.length; i++) {
            var normal = normals[i];
            writeVertex(triangles, i, normal.x, normal.y, normal.z);
        }
        var vertices = capture.finish();
        assertEquals(List.of(0f, 1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f), vertices.stream().map(SubLevelBerCapture.Vertex::x).toList());
        assertEquals(List.of(east, up, up, up, up, north, up, up, new Vector3f(0, -1, 0)),
                vertices.stream().map(v -> new Vector3f(v.nx(), v.ny(), v.nz())).toList());
    }

    @Test void packedNormalIgnoresHighByteAndUsesQuadDirectionForZero() {
        var normal = new Vector3f();
        MeshNormals.unpack(0xFF000000, Direction.EAST, normal);
        assertEquals(new Vector3f(1, 0, 0), normal);
        MeshNormals.unpack(0, null, normal);
        assertEquals(new Vector3f(0, 1, 0), normal);
        MeshNormals.unpack(0xFF810000, Direction.EAST, normal);
        assertEquals(new Vector3f(0, 0, -1), normal);
    }

    @Test void rejectsOverflowAndUsesReusableDiscardConsumerForUnsupportedLayers() {
        var capture = new SubLevelBerCapture();
        VertexConsumer discard = capture.getBuffer(RenderType.translucent());
        assertSame(discard, capture.getBuffer(type(VertexFormat.Mode.LINES)));
        for (int i = 0; i <= SubLevelBerCapture.MAX_VERTICES; i++) writeVertex(discard, i);
        assertTrue(capture.finish().isEmpty());
        var valid = new SubLevelBerCapture();
        var vertices = valid.getBuffer(RenderType.solid());
        for (int i = 0; i < SubLevelBerCapture.MAX_VERTICES; i++) writeVertex(vertices, i);
        assertEquals(SubLevelBerCapture.MAX_VERTICES / 4 * 6, valid.finish().size());
        var overflow = new SubLevelBerCapture();
        var oversized = overflow.getBuffer(RenderType.solid());
        assertThrows(IllegalStateException.class, () -> {
            for (int i = 0; i <= SubLevelBerCapture.MAX_VERTICES; i++) writeVertex(oversized, i);
            overflow.finish();
        });
    }

    @Test void capturesOnlyDefaultTranslucentBlockAtlasItemLayersWithoutGlint() {
        var atlas = InventoryMenu.BLOCK_ATLAS;
        var other = ResourceLocation.parse("minecraft:textures/item/test.png");
        var blockLayer = RenderType.entityTranslucentCull(atlas);
        var itemLayer = RenderType.itemEntityTranslucentCull(atlas);
        //? if >=1.21.1 {
        assertSame(blockLayer, Sheets.translucentCullBlockSheet());
        assertSame(itemLayer, Sheets.translucentItemSheet());
        //?}

        var capture = new SubLevelBerCapture();
        var discard = capture.getBuffer(RenderType.translucent());
        for (var layer : List.of(RenderType.entityTranslucent(atlas), RenderType.entityTranslucentCull(other),
                RenderType.itemEntityTranslucentCull(other), RenderType.entityCutout(other),
                RenderType.glint(), RenderType.entityGlint(), RenderType.lines())) {
            assertSame(discard, capture.getBuffer(layer), layer::toString);
        }
        var blockSheet = capture.getBuffer(blockLayer);
        var itemSheet = capture.getBuffer(itemLayer);
        var glint = capture.getBuffer(RenderType.glint());
        for (int i = 0; i < SubLevelBerCapture.MAX_VERTICES / 2; i++) {
            writeVertex(blockSheet, 1);
            writeVertex(itemSheet, 2);
            writeVertex(glint, 3);
        }
        var vertices = capture.finish();
        int perSheet = SubLevelBerCapture.MAX_VERTICES / 8 * 6;
        assertEquals(perSheet * 2, vertices.size());
        assertTrue(vertices.subList(0, perSheet).stream().allMatch(v -> v.x() == 1));
        assertTrue(vertices.subList(perSheet, vertices.size()).stream().allMatch(v -> v.x() == 2));
        assertThrows(SubLevelBerCapture.LimitException.class, () -> {
            writeVertex(itemSheet, 2);
            capture.finish();
        });
    }

    @Test void visualHashIgnoresKinematicsAndIncludesMaterialAndConnectionFlags() {
        var original = new CompoundTag();
        original.putDouble("Angle", 3);
        original.putDouble("PrevAngle", 2);
        original.putFloat("RotationSpeed", 12);
        var nested = new CompoundTag(); nested.putInt("Speed", 11); original.put("Mechanism", nested);
        original.putString("Material", "minecraft:stone");
        original.putBoolean("EnableCT", true);
        var update = original.copy();
        update.putDouble("Angle", 45); update.putDouble("PrevAngle", 43); update.putFloat("RotationSpeed", 20);
        update.getCompound("Mechanism").putInt("Speed", 12); update.putInt("LastTick", 9); update.putInt("TickCount", 20);
        int hash = SableVisualTags.hash(original);
        assertEquals(hash, SableVisualTags.hash(update));
        update.putString("Material", "minecraft:clay");
        assertNotEquals(hash, SableVisualTags.hash(update));
        update.putString("Material", "minecraft:stone");
        update.putBoolean("EnableCT", false);
        assertNotEquals(hash, SableVisualTags.hash(update));
    }

    private static void near(Vector3d a, Vector3d b) { assertTrue(a.distance(b) < 1e-6, a + " != " + b); }
    private static RenderType type(VertexFormat.Mode mode) {
        return new RenderType("sublevel_test", DefaultVertexFormat.NEW_ENTITY, mode, 256, false, false, () -> {}, () -> {}) {};
    }
    private static void writeVertex(VertexConsumer consumer, float x) {
        writeVertex(consumer, x, 1, 0, 0);
    }
    private static void writeVertex(VertexConsumer consumer, float x, float nx, float ny, float nz) {
        //? if >=1.21.1 {
        consumer.addVertex(x, 0, 0).setNormal(nx, ny, nz).setUv(.25f, .75f).setColor(1, 2, 3, 4).setUv2(240, 0);
        //?} else {
        /*consumer.vertex(x, 0, 0).normal(nx, ny, nz).uv(.25f, .75f).color(1, 2, 3, 4).uv2(240, 0).endVertex();
        *///?}
    }
}
