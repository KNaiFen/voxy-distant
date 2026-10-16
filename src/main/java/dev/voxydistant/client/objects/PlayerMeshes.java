package dev.voxydistant.client.objects;

import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import org.lwjgl.system.MemoryUtil;
import java.nio.FloatBuffer;

/**
 * Render-thread owned 64x64 player skin meshes, including cutout outer layers.
 * Positions are blocks in vanilla model coordinates: +Y down, front at -Z.
 * Each mesh is local to its vanilla part pivot; pivots below are in pixels.
 * One mesh contains six part-local regions; its transform palette supplies the pivots and rotations.
 * Left/right refer to the player's own limbs. Modern 64x64 limbs are not mirrored.
 */
public final class PlayerMeshes implements AutoCloseable {
    public enum Part {
        HEAD(0, 0), BODY(0, 0), RIGHT_ARM(-5, 2), LEFT_ARM(5, 2),
        RIGHT_LEG(-1.9f, 12), LEFT_LEG(1.9f, 12);

        public final float pivotX;
        private final float pivotY;
        Part(float x, float y) { this.pivotX = x; this.pivotY = y; }
        public float pivotY(boolean slim) {
            return slim && (this == RIGHT_ARM || this == LEFT_ARM) ? 2.5f : this.pivotY;
        }
    }

    private static final Part[] PARTS = Part.values();
    private final ObjectMesh[] meshes = new ObjectMesh[2];

    /** At most two meshes, each drawn once per player; call and close on the render thread. */
    public ObjectMesh mesh(boolean slim) {
        int model = slim ? 1 : 0;
        if (this.meshes[model] != null) return this.meshes[model];
        FloatBuffer data = MemoryUtil.memAllocFloat(6 * 2 * 36 * 9);
        try {
            for (var part : PARTS) switch (part) {
                case HEAD -> {
                    box(data, 0, 0, -4, -8, -4, 8, 8, 8, 0, part);
                    box(data, 32, 0, -4, -8, -4, 8, 8, 8, .5f, part);
                }
                case BODY -> {
                    box(data, 16, 16, -4, 0, -2, 8, 12, 4, 0, part);
                    box(data, 16, 32, -4, 0, -2, 8, 12, 4, .25f, part);
                }
                case RIGHT_ARM -> {
                    int width = slim ? 3 : 4, x = slim ? -2 : -3;
                    box(data, 40, 16, x, -2, -2, width, 12, 4, 0, part);
                    box(data, 40, 32, x, -2, -2, width, 12, 4, .25f, part);
                }
                case LEFT_ARM -> {
                    int width = slim ? 3 : 4;
                    box(data, 32, 48, -1, -2, -2, width, 12, 4, 0, part);
                    box(data, 48, 48, -1, -2, -2, width, 12, 4, .25f, part);
                }
                case RIGHT_LEG -> {
                    box(data, 0, 16, -2, 0, -2, 4, 12, 4, 0, part);
                    box(data, 0, 32, -2, 0, -2, 4, 12, 4, .25f, part);
                }
                case LEFT_LEG -> {
                    box(data, 16, 48, -2, 0, -2, 4, 12, 4, 0, part);
                    box(data, 0, 48, -2, 0, -2, 4, 12, 4, .25f, part);
                }
            }
            data.flip();
            return this.meshes[model] = new ObjectMesh(data, PARTS.length, 2);
        } finally { MemoryUtil.memFree(data); }
    }

    /** Vanilla ModelPart.Cube face orientation and unfolded UV rectangles. */
    private static void box(FloatBuffer data, int u, int v, float x, float y, float z,
                            int width, int height, int depth, float outer, Part part) {
        float x0 = (x - outer) / 16, x1 = (x + width + outer) / 16;
        float y0 = (y - outer) / 16, y1 = (y + height + outer) / 16;
        float z0 = (z - outer) / 16, z1 = (z + depth + outer) / 16;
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
                float[] point = corners[faces[face][vertex]];
                data.put(point).put(normals[face][0]).put(normals[face][1]).put(normals[face][2]);
                data.put((vertex == 0 || vertex == 3 ? r[2] : r[0]) / 64f);
                data.put((vertex < 2 ? r[1] : r[3]) / 64f);
                data.put(part.ordinal());
            }
        }
    }

    @Override public void close() {
        for (int i = 0; i < this.meshes.length; i++) {
            if (this.meshes[i] != null) { this.meshes[i].free(); this.meshes[i] = null; }
        }
    }
}
