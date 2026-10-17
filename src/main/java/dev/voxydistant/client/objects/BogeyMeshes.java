package dev.voxydistant.client.objects;

import dev.voxydistant.compat.create.CreateBogeyModels;
import dev.voxydistant.objects.create.CarriageData;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;
import java.util.Iterator;
import java.util.ArrayList;
import java.util.List;
import net.minecraftforge.fml.ModList;

/** Standard and Railways wide-default palettes, captured incrementally on the resource owner. */
final class BogeyMeshes implements AutoCloseable {
    private static final int MAX_BYTES = 1024 * 1024, CHUNK_FLOATS = 606 * 54;
    private static final boolean RAILWAYS = ModList.get().isLoaded("railways");
    private static final Direction[] FACES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
    private static final int[] TRIANGLE = {0, 1, 2, 0, 2, 3};
    private final int kind;
    private FloatArrayList vertices = new FloatArrayList();
    private final RandomSource random = RandomSource.create(42);
    private Iterator<BakedQuad> quads;
    private Iterator<RenderType> layers;
    private RenderType layer;
    private int part, face;
    private final List<ObjectMesh> meshes = new ArrayList<>();
    private boolean complete;
    private String failure;
    private int bytes;
    private long stepNanos, maxItemNanos;
    private float[] beltUv;

    BogeyMeshes(int kind) { this.kind = kind; }
    static int kind(CarriageData.Bogey bogey) {
        if (RAILWAYS && "railways:wide_default".equals(bogey.style())) {
            if ("railways:wide_doubleaxle_bogey".equals(bogey.type()) && "create:small".equals(bogey.size())) return 2;
            if ("railways:wide_scotch_bogey".equals(bogey.type()) && "create:large".equals(bogey.size())) return 3;
        }
        if (!"create:standard".equals(bogey.style())) return -1;
        if ("create:small_bogey".equals(bogey.type()) && "create:small".equals(bogey.size())) return 0;
        if ("create:large_bogey".equals(bogey.type()) && "create:large".equals(bogey.size())) return 1;
        return -1;
    }
    void step() {
        if (this.complete || this.failure != null) return;
        int beltPart = CreateBogeyModels.beltPart(this.kind);
        if (beltPart >= 0 && this.beltUv == null) this.beltUv = CreateBogeyModels.beltUv();
        long start = System.nanoTime(), deadline = start + 500_000;
        while (this.part < CreateBogeyModels.parts(this.kind) && this.vertices.size() < CHUNK_FLOATS && System.nanoTime() < deadline) {
            long item = System.nanoTime();
            if (this.quads != null && this.quads.hasNext()) {
                if (this.bytes + (this.vertices.size() + 54) * Float.BYTES > MAX_BYTES) { this.failure = "bogey-mesh-budget"; this.close(); break; }
                int[] data = this.quads.next().getVertices(); int stride = data.length / 4;
                for (int vertex : TRIANGLE) {
                    int offset = vertex * stride;
                    this.vertices.add(Float.intBitsToFloat(data[offset])); this.vertices.add(Float.intBitsToFloat(data[offset + 1])); this.vertices.add(Float.intBitsToFloat(data[offset + 2]));
                    int normal = data[offset + 7];
                    this.vertices.add((byte)normal / 127f); this.vertices.add((byte)(normal >> 8) / 127f); this.vertices.add((byte)(normal >> 16) / 127f);
                    float u = Float.intBitsToFloat(data[offset + 4]), v = Float.intBitsToFloat(data[offset + 5]);
                    if (this.part == beltPart) {
                        if (this.kind == 3) { u = CreateBogeyModels.beltU(u); v = CreateBogeyModels.beltV(v); }
                        else { u += this.beltUv[0]; v += this.beltUv[1]; }
                    }
                    this.vertices.add(u); this.vertices.add(v); this.vertices.add(this.part);
                }
            } else if (this.layers == null) {
                this.random.setSeed(42);
                this.layers = CreateBogeyModels.model(this.kind, this.part).getRenderTypes(CreateBogeyModels.state(this.kind, this.part), this.random, CreateBogeyModels.data()).iterator();
                this.layer = null;
            } else if (this.layer == null || this.face == FACES.length) {
                if (this.layers.hasNext()) { this.layer = this.layers.next(); this.face = 0; }
                else { this.part++; this.layers = null; this.quads = null; }
            } else {
                this.random.setSeed(42);
                this.quads = CreateBogeyModels.model(this.kind, this.part).getQuads(CreateBogeyModels.state(this.kind, this.part), FACES[this.face++], this.random, CreateBogeyModels.data(), this.layer).iterator();
            }
            this.maxItemNanos = Math.max(this.maxItemNanos, System.nanoTime() - item);
        }
        boolean finished = this.part == CreateBogeyModels.parts(this.kind);
        if (this.failure == null && !this.vertices.isEmpty() && (this.vertices.size() == CHUNK_FLOATS || finished)) {
            var buffer = MemoryUtil.memAllocFloat(this.vertices.size());
            try {
                buffer.put(this.vertices.elements(), 0, this.vertices.size()).flip();
                this.meshes.add(new ObjectMesh(buffer, CreateBogeyModels.parts(this.kind), 3));
                this.bytes += this.vertices.size() * Float.BYTES;
            } finally { MemoryUtil.memFree(buffer); }
            this.vertices.clear();
        }
        this.complete = this.failure == null && finished;
        if (this.complete) this.vertices = null;
        this.stepNanos = System.nanoTime() - start;
    }
    boolean complete() { return this.complete; }
    List<ObjectMesh> meshes() { return this.meshes; }
    String failure() { return this.failure; }
    int bytes() { return this.bytes; }
    long stepNanos() { return this.stepNanos; }
    long maxItemNanos() { return this.maxItemNanos; }
    float[] uvOffsets(double radians) {
        int beltPart = CreateBogeyModels.beltPart(this.kind);
        if (beltPart < 0) return null;
        var offsets = new float[CreateBogeyModels.parts(this.kind) * 2];
        double scroll = .0054541538 * Math.toDegrees(radians);
        offsets[beltPart * 2 + 1] = (float)(scroll - Math.floor(scroll)) * this.beltUv[2];
        return offsets;
    }
    static Matrix4fc[] parts(boolean large, float radians) {
        var parts = new Matrix4fc[CreateBogeyModels.parts(large)];
        for (int i = 0; i < 2; i++) parts[i] = new Matrix4f().translation(-.5f, .25f, -i).translate(.5f, .5f, .5f).rotateZ(radians).translate(-.5f, -.5f, -.5f);
        if (!large) {
            parts[2] = new Matrix4f().scaling(.9980469f);
            parts[3] = new Matrix4f().translation(0, .75f, 1).rotateX(radians);
            parts[4] = new Matrix4f().translation(0, .75f, -1).rotateX(radians);
        } else {
            for (int i = 0; i < 2; i++) parts[2 + i] = new Matrix4f().translation(-.5f, .25f, .5f - 2*i).translate(.5f, .5f, .5f).rotateX(radians).translate(-.5f, -.5f, -.5f);
            parts[4] = new Matrix4f().scaling(.9980469f); parts[5] = parts[4];
            parts[6] = new Matrix4f().translation(0, 0, .25f * (float)Math.sin(radians));
            parts[7] = new Matrix4f().translation(0, 1, 0).rotateX(radians);
            parts[8] = new Matrix4f().translation(0, 1, 0).rotateX(radians).translate(0, .25f, 0).rotateX(-radians);
        }
        return parts;
    }
    static Matrix4fc[] parts(int kind, float radians) {
        if (kind < 2) return parts(kind == 1, radians);
        var parts = new Matrix4fc[CreateBogeyModels.parts(kind)];
        for (int i = 0; i < 2; i++) parts[i] = new Matrix4f().translation(-.5f, kind == 2 ? .375f : .25f, kind == 2 ? .5f - 2*i : -i)
                .translate(.5f, .5f, .5f).rotateX((float)Math.PI / 2).rotateY(radians).translate(-.5f, -.5f, -.5f);
        if (kind == 2) {
            parts[2] = new Matrix4f().translation(0, .3125f, 0);
            parts[3] = new Matrix4f().translation(0, .875f, -1.5f).rotateX(radians);
            parts[4] = new Matrix4f().translation(0, .875f, 1.5f).rotateX(radians);
        } else {
            for (int side = 0; side < 2; side++) for (int axle = 0; axle < 2; axle++)
                parts[2 + side + axle*2] = new Matrix4f().translation(-1 + axle, .25f, .625f - 2.25f*side)
                        .translate(.5f, .5f, .5f).rotateZ(-(float)Math.PI / 2).rotateY(radians).translate(-.5f, -.5f, -.5f);
            parts[6] = new Matrix4f(); parts[7] = new Matrix4f();
            parts[8] = new Matrix4f().translation(0, 1, .25f * (float)Math.sin(radians));
            parts[9] = new Matrix4f().translation(0, 1, 0).rotateX(radians);
            parts[10] = new Matrix4f().translation(0, 1, 0).rotateX(radians).translate(0, .25f, 0).rotateX(-radians);
        }
        return parts;
    }
    public void close() { for (var mesh : this.meshes) mesh.free(); this.meshes.clear(); this.vertices = null; this.quads = null; this.layers = null; this.bytes = 0; }
}
