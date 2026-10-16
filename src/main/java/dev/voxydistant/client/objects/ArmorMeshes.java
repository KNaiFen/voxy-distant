package dev.voxydistant.client.objects;

import dev.voxydistant.objects.PlayerArmor.Slot;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import org.lwjgl.system.MemoryUtil;
import java.nio.FloatBuffer;

/** Render-thread owned vanilla 64x32 armor meshes, independent of material and skin model. */
public final class ArmorMeshes implements AutoCloseable {
    private final ObjectMesh[][] meshes = new ObjectMesh[Slot.values().length][PlayerMeshes.Part.values().length];

    public static boolean visible(Slot slot, PlayerMeshes.Part part) {
        return switch (slot) {
            case HEAD -> part == PlayerMeshes.Part.HEAD;
            case CHEST -> part == PlayerMeshes.Part.BODY || part == PlayerMeshes.Part.RIGHT_ARM || part == PlayerMeshes.Part.LEFT_ARM;
            case LEGS -> part == PlayerMeshes.Part.BODY || part == PlayerMeshes.Part.RIGHT_LEG || part == PlayerMeshes.Part.LEFT_LEG;
            case FEET -> part == PlayerMeshes.Part.RIGHT_LEG || part == PlayerMeshes.Part.LEFT_LEG;
        };
    }

    /** Same local coordinates/pivots as PlayerMeshes; slim armor arms remain four pixels wide. */
    public ObjectMesh mesh(Slot slot, PlayerMeshes.Part part) {
        if (!visible(slot, part)) throw new IllegalArgumentException("Part is not visible in armor slot");
        int layer = slot.ordinal(), index = part.ordinal();
        if (this.meshes[layer][index] != null) return this.meshes[layer][index];
        FloatBuffer data = MemoryUtil.memAllocFloat((part == PlayerMeshes.Part.HEAD ? 2 : 1) * 36 * 8);
        try {
            float outer = slot == Slot.LEGS ? .5f : 1f;
            switch (part) {
                case HEAD -> {
                    box(data, 0, 0, -4, -8, -4, 8, 8, 8, outer, false);
                    // Vanilla enables hat too; its region is transparent in the default textures.
                    box(data, 32, 0, -4, -8, -4, 8, 8, 8, outer + .5f, false);
                }
                case BODY -> box(data, 16, 16, -4, 0, -2, 8, 12, 4, outer, false);
                case RIGHT_ARM -> box(data, 40, 16, -3, -2, -2, 4, 12, 4, outer, false);
                case LEFT_ARM -> box(data, 40, 16, -1, -2, -2, 4, 12, 4, outer, true);
                case RIGHT_LEG -> box(data, 0, 16, -2, 0, -2, 4, 12, 4, outer - .1f, false);
                case LEFT_LEG -> box(data, 0, 16, -2, 0, -2, 4, 12, 4, outer - .1f, true);
            }
            data.flip();
            return this.meshes[layer][index] = new ObjectMesh(data);
        } finally { MemoryUtil.memFree(data); }
    }

    /** ModelPart.Cube mirror swaps X endpoints, reverses each face and negates its X normal. */
    private static void box(FloatBuffer data, int u, int v, float x, float y, float z,
                            int width, int height, int depth, float outer, boolean mirror) {
        float x0 = (x - outer) / 16, x1 = (x + width + outer) / 16;
        float y0 = (y - outer) / 16, y1 = (y + height + outer) / 16;
        float z0 = (z - outer) / 16, z1 = (z + depth + outer) / 16;
        if (mirror) { float swap = x0; x0 = x1; x1 = swap; }
        float[][] corners = {{x0,y0,z0},{x1,y0,z0},{x1,y1,z0},{x0,y1,z0},
                {x0,y0,z1},{x1,y0,z1},{x1,y1,z1},{x0,y1,z1}};
        int[][] faces = {{5,4,0,1},{2,3,7,6},{0,4,7,3},{1,0,3,2},{5,1,2,6},{4,5,6,7}};
        int[][] normals = {{0,-1,0},{0,1,0},{-1,0,0},{0,0,-1},{1,0,0},{0,0,1}};
        int a = u + depth, b = a + width, c = b + width, d = b + depth, e = d + width;
        int top = v + depth, bottom = top + height;
        int[][] rectangles = {{a,v,b,top},{b,top,c,v},{u,top,a,bottom},
                {a,top,b,bottom},{b,top,d,bottom},{d,top,e,bottom}};
        for (int face = 0; face < 6; face++) {
            int[] r = rectangles[face];
            for (int vertex : new int[]{0,1,2,0,2,3}) {
                int source = mirror ? 3 - vertex : vertex;
                float[] point = corners[faces[face][source]];
                data.put(point).put(normals[face][0] * (mirror ? -1 : 1)).put(normals[face][1]).put(normals[face][2]);
                data.put((source == 0 || source == 3 ? r[2] : r[0]) / 64f);
                data.put((source < 2 ? r[1] : r[3]) / 32f);
            }
        }
    }

    @Override public void close() {
        for (ObjectMesh[] layer : this.meshes) for (int i = 0; i < layer.length; i++) {
            if (layer[i] != null) { layer[i].free(); layer[i] = null; }
        }
    }
}
