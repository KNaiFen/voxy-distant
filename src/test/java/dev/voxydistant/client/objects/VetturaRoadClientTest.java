//? if >=1.21.1 {
package dev.voxydistant.client.objects;

import dev.voxydistant.objects.VetturaRoadData.ChunkKey;
import dev.voxydistant.objects.VetturaRoadPackets.ChunkAdded;
import dev.voxydistant.objects.VetturaRoadPackets.ChunkRemoved;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VetturaRoadClientTest {
    @Test void bakedTriangleDropsRepeatedFourthVertexButQuadKeepsBoth() {
        int one = Float.floatToIntBits(1);
        int[] vertices = {0,0,0, one,0,0, one,0,one, one,0,one};
        assertTrue(VetturaRoadMeshes.hasArea(vertices, 3, 0, 1, 2));
        assertFalse(VetturaRoadMeshes.hasArea(vertices, 3, 0, 2, 3));
        vertices[9] = 0;
        assertTrue(VetturaRoadMeshes.hasArea(vertices, 3, 0, 2, 3));
    }

    @Test void midSectionFlushWaitsUntilQuadsLayersAndEntriesInSectionFinish() {
        assertTrue(VetturaRoadMeshes.hasMoreInSection(true, false, false));
        assertTrue(VetturaRoadMeshes.hasMoreInSection(false, true, false));
        assertTrue(VetturaRoadMeshes.hasMoreInSection(false, false, true));
        assertFalse(VetturaRoadMeshes.hasMoreInSection(false, false, false));
    }

    @Test void equalVersionCanReenterAfterRemovalAndStaleRemovalDoesNotEraseIt() throws Exception {
        var key = new ChunkKey(ResourceLocation.parse("test:road"), 0, 0);
        var item = new ChunkAdded(1, key, 5, false, 3, new byte[3]);
        var field = VetturaRoadClient.class.getDeclaredField("columns");
        field.setAccessible(true);
        var columns = (java.util.Map<?, ?>)field.get(null);
        try {
            assertTrue(VetturaRoadClient.apply(item));
            var previous = columns.get(key);
            assertNotNull(previous);
            VetturaRoadClient.apply(new ChunkRemoved(1, key, 5));
            assertFalse(columns.containsKey(key));
            assertTrue(VetturaRoadClient.apply(item));
            assertNotSame(previous, columns.get(key));
            VetturaRoadClient.apply(new ChunkRemoved(1, key, 4));
            assertTrue(columns.containsKey(key));
        } finally { VetturaRoadClient.clearColumns(); }
    }

    @Test void singleColumnDecodeFailureStaysIsolatedToThatColumn() throws Exception {
        var badKey = new ChunkKey(ResourceLocation.parse("test:road"), 1, 0);
        var goodKey = new ChunkKey(ResourceLocation.parse("test:road"), 2, 0);
        var bad = new ChunkAdded(1, badKey, 5, false, 3, new byte[]{127, 127, 127});
        var good = new ChunkAdded(1, goodKey, 5, false, 3, new byte[3]);
        var columnsField = VetturaRoadClient.class.getDeclaredField("columns");
        columnsField.setAccessible(true);
        var columns = (java.util.Map<?, ?>)columnsField.get(null);
        var desyncedField = VetturaRoadClient.class.getDeclaredField("desynced");
        desyncedField.setAccessible(true);
        var decodingField = VetturaRoadClient.class.getDeclaredField("decoding");
        decodingField.setAccessible(true);
        var columnClass = Class.forName(VetturaRoadClient.class.getName() + "$Column");
        var failedFlag = columnClass.getDeclaredField("failed");
        failedFlag.setAccessible(true);
        var work = VetturaRoadClient.class.getDeclaredMethod("work", me.cortex.voxy.client.core.AbstractRenderPipeline.class, columnClass);
        work.setAccessible(true);
        try {
            assertTrue(VetturaRoadClient.apply(bad));
            assertTrue(VetturaRoadClient.apply(good));
            var badColumn = columns.get(badKey);
            assertTrue((boolean)work.invoke(null, null, badColumn));
            var future = (java.util.concurrent.CompletableFuture<?>)decodingField.get(null);
            assertNotNull(future);
            future.handle((ok, err) -> null).join();
            assertTrue((boolean)work.invoke(null, null, badColumn));
            assertTrue(failedFlag.getBoolean(badColumn));
            assertFalse(desyncedField.getBoolean(null));
            assertTrue(columns.containsKey(goodKey));
            assertFalse(failedFlag.getBoolean(columns.get(goodKey)));
            // A newer version of the failed column replaces it and clears the failure flag.
            assertTrue(VetturaRoadClient.apply(new ChunkAdded(1, badKey, 6, false, 3, new byte[3])));
            assertFalse(failedFlag.getBoolean(columns.get(badKey)));
        } finally {
            decodingField.set(null, null);
            desyncedField.setBoolean(null, false);
            VetturaRoadClient.clearColumns();
        }
    }
}
//?}
