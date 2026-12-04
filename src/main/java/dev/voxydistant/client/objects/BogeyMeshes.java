package dev.voxydistant.client.objects;

import dev.voxydistant.DebugLog;
import dev.voxydistant.api.client.BogeyModel;
import dev.voxydistant.api.client.BogeyModels;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;
import java.util.Iterator;
import java.util.ArrayList;
import java.util.List;

/** Shared bounded palette capture. Each draw has at most 16 parts, matching Noxy's public contract. */
final class BogeyMeshes implements AutoCloseable {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    static final int MAX_BYTES = 1024 * 1024, CHUNK_FLOATS = 606 * 54;
    private static final Direction[] FACES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
    private static final int[] TRIANGLE = {0, 1, 2, 0, 2, 3};
    final BogeyModel model;
    final BogeyModels.Key key;
    final int parts;
    final float radius;
    record Chunk(ObjectMesh mesh, int firstPart) {}
    private FloatArrayList vertices = new FloatArrayList();
    private final Vector3f normal = new Vector3f();
    private final RandomSource random = RandomSource.create(42);
    private Iterator<BakedQuad> quads;
    private Iterator<RenderType> layers;
    private RenderType layer;
    private int part, face, firstPart;
    private final List<Chunk> meshes = new ArrayList<>();
    private boolean complete;
    private boolean skippedLayer;
    private String failure;
    private int bytes;
    private long stepNanos, maxItemNanos;
    BogeyMeshes(BogeyModels.Entry entry) {
        this.key = entry.key(); this.model = entry.factory().get();
        this.parts = this.model.parts(); this.radius = this.model.radius();
        if (this.parts < 0 || this.parts > 64 || !Float.isFinite(this.radius) || this.radius <= 0 || this.radius > 16)
            throw new IllegalArgumentException("LOD bogey requires 0..64 parts and a radius in (0,16]: " + this.key);
        this.complete = this.parts == 0;
    }
    private BogeyMeshes(BogeyModels.Key key, String failure) {
        this.key = key; this.model = null; this.parts = 0; this.radius = 0;
        this.failure = failure; this.vertices = null;
    }
    static BogeyMeshes failed(BogeyModels.Key key, String reason) { return new BogeyMeshes(key, reason); }
    void fail(String reason) { this.failure = reason; this.complete = false; this.close(); }
    void step() {
        if (this.complete || this.failure != null) return;
        try { this.captureStep(); }
        catch (RuntimeException | LinkageError e) {
            DebugLog.warnObject(LOG, "Bogey model capture or upload failed for {}", this.key, e);
            this.fail("mesh-error");
        }
    }
    private void captureStep() {
        long start = System.nanoTime(), deadline = start + 500_000;
        while (this.part < Math.min(this.firstPart + 16, this.parts) && this.vertices.size() < CHUNK_FLOATS && System.nanoTime() < deadline) {
            long item = System.nanoTime();
            if (this.quads != null && this.quads.hasNext()) {
                if (this.bytes + (this.vertices.size() + 54) * Float.BYTES > MAX_BYTES) { this.fail("bogey-mesh-budget"); return; }
                var quad = this.quads.next();
                int[] data = quad.getVertices(); int stride = data.length / 4;
                Direction direction = quad.getDirection();
                for (int vertex : TRIANGLE) {
                    int offset = vertex * stride;
                    this.vertices.add(Float.intBitsToFloat(data[offset])); this.vertices.add(Float.intBitsToFloat(data[offset + 1])); this.vertices.add(Float.intBitsToFloat(data[offset + 2]));
                    MeshNormals.unpack(data[offset + 7], direction, this.normal);
                    this.vertices.add(this.normal.x); this.vertices.add(this.normal.y); this.vertices.add(this.normal.z);
                    float u = Float.intBitsToFloat(data[offset + 4]), v = Float.intBitsToFloat(data[offset + 5]);
                    this.vertices.add(this.model.u(this.part, u)); this.vertices.add(this.model.v(this.part, v)); this.vertices.add(this.part - this.firstPart);
                }
            } else if (this.layers == null) {
                this.random.setSeed(42);
                this.layers = this.model.model(this.part).getRenderTypes(this.model.state(this.part), this.random, this.model.data()).iterator();
                this.layer = null;
            } else if (this.layer == null || this.face == FACES.length) {
                if (this.layers.hasNext()) {
                    this.layer = this.layers.next(); this.face = 0; this.quads = null;
                    if (this.layer != RenderType.solid() && this.layer != RenderType.cutout() && this.layer != RenderType.cutoutMipped()) {
                        this.skippedLayer = true; this.layer = null;
                    }
                }
                else { this.part++; this.layers = null; this.quads = null; }
            } else {
                this.random.setSeed(42);
                this.quads = this.model.model(this.part).getQuads(this.model.state(this.part), FACES[this.face++], this.random, this.model.data(), this.layer).iterator();
            }
            this.maxItemNanos = Math.max(this.maxItemNanos, System.nanoTime() - item);
        }
        boolean groupFinished = this.part == Math.min(this.firstPart + 16, this.parts);
        boolean finished = this.part == this.parts;
        if (this.failure == null && !this.vertices.isEmpty() && (this.vertices.size() == CHUNK_FLOATS || groupFinished)) {
            for (int i = 0; i < this.vertices.size(); i++) if (!Float.isFinite(this.vertices.getFloat(i)))
                throw new IllegalArgumentException("Non-finite bogey mesh vertex");
            var buffer = MemoryUtil.memAllocFloat(this.vertices.size());
            try {
                buffer.put(this.vertices.elements(), 0, this.vertices.size()).flip();
                this.meshes.add(new Chunk(new ObjectMesh(buffer, Math.min(16, this.parts - this.firstPart), this.radius), this.firstPart));
                this.bytes += this.vertices.size() * Float.BYTES;
            } finally { MemoryUtil.memFree(buffer); }
            this.vertices.clear();
        }
        if (groupFinished) this.firstPart = this.part;
        if (finished && this.skippedLayer && this.meshes.isEmpty()) { this.fail("unsupported-bogey-layer"); return; }
        this.complete = this.failure == null && finished;
        if (this.complete) this.vertices = null;
        this.stepNanos = System.nanoTime() - start;
    }
    boolean complete() { return this.complete; }
    List<Chunk> meshes() { return this.meshes; }
    String failure() { return this.failure; }
    int bytes() { return this.bytes; }
    long stepNanos() { return this.stepNanos; }
    long maxItemNanos() { return this.maxItemNanos; }
    public void close() { for (var mesh : this.meshes) mesh.mesh().free(); this.meshes.clear(); this.vertices = null; this.quads = null; this.layers = null; this.bytes = 0; }
}
