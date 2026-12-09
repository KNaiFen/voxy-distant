package dev.voxydistant.client.objects;

import it.unimi.dsi.fastutil.floats.FloatArrayList;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import org.lwjgl.system.MemoryUtil;

/** Off-heap float vertex upload helpers shared across object mesh builders. */
final class ObjectMeshUpload {
    private ObjectMeshUpload() {}

    static ObjectMesh upload(FloatArrayList vertices, int parts, float radius, String nonFiniteError) {
        if (nonFiniteError != null) {
            for (int i = 0; i < vertices.size(); i++) {
                if (!Float.isFinite(vertices.getFloat(i))) throw new IllegalArgumentException(nonFiniteError);
            }
        }
        var buffer = MemoryUtil.memAllocFloat(vertices.size());
        try {
            buffer.put(vertices.elements(), 0, vertices.size()).flip();
            return parts > 0 ? new ObjectMesh(buffer, parts, radius) : new ObjectMesh(buffer);
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    static ObjectMesh upload(float[] vertices, int parts, float radius, String nonFiniteError) {
        if (nonFiniteError != null) {
            for (float value : vertices) {
                if (!Float.isFinite(value)) throw new IllegalArgumentException(nonFiniteError);
            }
        }
        var buffer = MemoryUtil.memAllocFloat(vertices.length);
        try {
            buffer.put(vertices).flip();
            return parts > 0 ? new ObjectMesh(buffer, parts, radius) : new ObjectMesh(buffer);
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }
}
