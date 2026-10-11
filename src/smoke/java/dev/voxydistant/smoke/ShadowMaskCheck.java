package dev.voxydistant.smoke;

import java.lang.reflect.Field;
import java.nio.IntBuffer;
import java.util.Arrays;
import me.cortex.voxy.client.core.IGetVoxyRenderSystem;
import me.cortex.voxy.client.core.IrisVoxyRenderPipeline;
import me.cortex.voxy.client.core.rendering.shadow.LodShadowRenderer;
import me.cortex.voxy.client.mixin.sodium.AccessorRenderSectionManager;
import me.cortex.voxy.client.mixin.sodium.AccessorSodiumWorldRenderer;
import net.minecraft.client.Minecraft;
import me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer;
import static org.lwjgl.opengl.GL45C.*;

/** Read-only comparison of the currently published shadow mask with accepted near sections. */
final class ShadowMaskCheck {
    private static Field field(String name) throws ReflectiveOperationException {
        var field = LodShadowRenderer.class.getDeclaredField(name); field.setAccessible(true); return field;
    }

    static void run() throws ReflectiveOperationException {
        var mc = Minecraft.getInstance();
        var system = IGetVoxyRenderSystem.getNullable();
        var pipeline = (IrisVoxyRenderPipeline)LodMetrics.field(system, "pipeline");
        var shadows = pipeline.getShadows();
        long revision = field("builtRevision").getLong(shadows);
        if (revision != system.chunkBoundRenderer.getSectionRevision()) throw new AssertionError("Wait for an up-to-date shadow mask before checking");
        int width = field("builtWidth").getInt(shadows), minX = field("builtMinX").getInt(shadows), minZ = field("builtMinZ").getInt(shadows);
        int height = mc.level.getSectionsCount(), minY = mc.level.getMinSection(), words = (height + 31) / 32;
        int[] expected = new int[width * width * words];
        var manager = ((AccessorSodiumWorldRenderer)SodiumWorldRenderer.instance()).getRenderSectionManager();
        for (var section : ((AccessorRenderSectionManager)manager).getSections().values()) {
            if (!section.isBuilt() || section.isDisposed()) continue;
            int x = section.getChunkX() - minX, y = section.getChunkY() - minY, z = section.getChunkZ() - minZ;
            if (x < 0 || x >= width || y < 0 || y >= height || z < 0 || z >= width) continue;
            expected[(x + z * width) * words + (y >> 5)] |= 1 << (y & 31);
        }
        var bits = (IntBuffer)field("builtBits").get(shadows);
        int[] actual = new int[expected.length]; bits.get(0, actual);
        if (!Arrays.equals(expected, actual)) throw new AssertionError("Cached shadow mask differs from live accepted sections");
        var buffer = (me.cortex.voxy.client.core.gl.GlBuffer)field("builtMask").get(shadows);
        glGetNamedBufferSubData(buffer.id, 0, actual);
        if (!Arrays.equals(expected, actual)) throw new AssertionError("Uploaded shadow mask differs from accepted sections");
        System.out.println("SHADOW_MASK_PASS revision=" + revision + " words=" + expected.length + " origin=" + minX + "," + minZ);
    }
}
