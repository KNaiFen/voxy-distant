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
}
//?}
