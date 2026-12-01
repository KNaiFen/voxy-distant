package dev.voxydistant.client.objects;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.voxydistant.compat.sable.SableVisualTags;
import dev.voxydistant.objects.sable.SubLevelData;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.nbt.CompoundTag;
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
        //? if >=1.21.1 {
        consumer.addVertex(x, 0, 0).setNormal(1, 0, 0).setUv(.25f, .75f).setColor(1, 2, 3, 4).setUv2(240, 0);
        //?} else {
        /*consumer.vertex(x, 0, 0).normal(1, 0, 0).uv(.25f, .75f).color(1, 2, 3, 4).uv2(240, 0).endVertex();
        *///?}
    }
}
