package dev.voxydistant.client.objects;

import dev.voxydistant.DebugLog;
import dev.voxydistant.objects.create.CarriageData;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import dev.voxydistant.api.client.BogeyModels;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import dev.voxydistant.platform.ModelDataAccess;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Owner-thread bounded block-model capture. Each uploaded chunk stays private until the shape completes. */
final class TrainMeshes implements AutoCloseable {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int CHUNK_FLOATS = 682 * 48; // Whole quads, strictly below 128 KiB per upload.
    private static final Direction[] FACES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
    private static final int[] TRIANGLE = {0, 1, 2, 0, 2, 3};
    /** Created by the decode worker; only immutable states and positions cross to the model owner. */
    static final class ShapeView implements BlockGetter {
        final CarriageData.Shape shape;
        private final Long2ObjectOpenHashMap<BlockState> states;
        ShapeView(CarriageData.Shape shape) {
            this.shape = shape;
            this.states = new Long2ObjectOpenHashMap<>(shape.blocks().size());
            for (var block : shape.blocks()) if (stateOnly(block)) this.states.put(block.pos(), block.state());
            this.states.defaultReturnValue(Blocks.AIR.defaultBlockState());
        }
        public BlockState getBlockState(BlockPos pos) { return this.states.get(pos.asLong()); }
        public FluidState getFluidState(BlockPos pos) { return this.getBlockState(pos).getFluidState(); }
        public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        public int getMinBuildHeight() { return -2048; }
        public int getHeight() { return 4096; }
    }
    private final ShapeView shape;
    private final List<ObjectMesh> meshes = new ArrayList<>();
    private final FloatArrayList vertices = new FloatArrayList(CHUNK_FLOATS);
    private final Vector3f normal = new Vector3f();
    private final RandomSource random = RandomSource.create(42);
    // Reuse owner-evaluated support for state-only models; data-dependent blocks never enter this path.
    private Map<BlockState, Boolean> supported = new HashMap<>();
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos(), neighbor = new BlockPos.MutableBlockPos();
    private int cursor, bytes, unsupported, culledFaces;
    private boolean complete;
    private String failure;
    private float radius;
    private long lastStepNanos, maxItemNanos, totalStepNanos, steps;
    private int lastUploadBytes;
    private BakedModel model;
    private BlockState state;
    private Iterator<RenderType> layers;
    private RenderType layer;
    private Iterator<BakedQuad> quads;
    private int faceCursor;

    TrainMeshes(ShapeView shape) {
        this.shape = shape;
    }

    private static boolean stateOnly(CarriageData.Block block) {
        if (!block.requiresData()) return true;
        // The patch declares only blocks whose static top is independent of style NBT.
        return BogeyModels.stateOnlyTop(block.state().getBlock());
    }

    void step() {
        if (this.complete || this.failure != null) return;
        try { this.captureStep(); }
        catch (RuntimeException e) {
            DebugLog.warnObject(LOG, "Train block model capture or upload failed for {}", this.shape.shape.key(), e);
            this.failure = "mesh-error";
            this.close();
        }
    }

    private void captureStep() {
        this.steps++; this.lastUploadBytes = 0;
        long started = System.nanoTime(), deadline = started + 500_000;
        int work = 0;
        while (System.nanoTime() < deadline && this.vertices.size() < CHUNK_FLOATS) {
            long item = System.nanoTime();
            if (this.model == null) {
                if (this.cursor == this.shape.shape.blocks().size() || work++ == 32) break;
                var block = this.shape.shape.blocks().get(this.cursor++);
                if (!stateOnly(block)) { this.unsupported++; continue; }
                this.state = block.state();
                if (this.state.getRenderShape() != RenderShape.MODEL) {
                    if (this.state.getRenderShape() != RenderShape.INVISIBLE) this.unsupported++;
                    continue;
                }
                this.model = Minecraft.getInstance().getModelManager().getBlockModelShaper().getBlockModel(this.state);
                Boolean supported = this.supported.get(this.state);
                if (supported == null) {
                    supported = true; this.random.setSeed(42);
                    for (var candidate : this.model.getRenderTypes(this.state, this.random, ModelDataAccess.EMPTY)) {
                        if (candidate != RenderType.solid() && candidate != RenderType.cutout() && candidate != RenderType.cutoutMipped()) { supported = false; break; }
                        for (var face : FACES) {
                            this.random.setSeed(42);
                            for (var quad : this.model.getQuads(this.state, face, this.random, ModelDataAccess.EMPTY, candidate))
                                if (quad.isTinted()) { supported = false; break; }
                            if (!supported) break;
                        }
                        if (!supported) break;
                    }
                    this.supported.put(this.state, supported);
                }
                if (!supported) {
                    this.unsupported++; this.model = null;
                    this.maxItemNanos = Math.max(this.maxItemNanos, System.nanoTime() - item);
                    continue;
                }
                int x = BlockPos.getX(block.pos()), y = BlockPos.getY(block.pos()), z = BlockPos.getZ(block.pos());
                this.position.set(x, y, z);
                this.radius = Math.max(this.radius, (float)Math.sqrt((double)x*x + (double)y*y + (double)z*z) + 2);
                this.random.setSeed(42);
                this.layers = this.model.getRenderTypes(this.state, this.random, ModelDataAccess.EMPTY).iterator();
                this.layer = null; this.quads = null;
            } else if (this.quads != null && this.quads.hasNext()) {
                if (this.bytes + (this.vertices.size() + 48) * Float.BYTES > MAX_BYTES) { this.failure = "mesh-budget"; break; }
                var quad = this.quads.next();
                int[] data = quad.getVertices(); int stride = data.length / 4;
                Direction direction = quad.getDirection();
                for (int index : TRIANGLE) {
                    int offset = index * stride;
                    this.vertices.add(Float.intBitsToFloat(data[offset]) + this.position.getX());
                    this.vertices.add(Float.intBitsToFloat(data[offset + 1]) + this.position.getY());
                    this.vertices.add(Float.intBitsToFloat(data[offset + 2]) + this.position.getZ());
                    MeshNormals.unpack(data[offset + 7], direction, this.normal);
                    this.vertices.add(this.normal.x); this.vertices.add(this.normal.y); this.vertices.add(this.normal.z);
                    this.vertices.add(Float.intBitsToFloat(data[offset + 4])); this.vertices.add(Float.intBitsToFloat(data[offset + 5]));
                }
            } else if (this.layer == null || this.faceCursor == FACES.length) {
                if (!this.layers.hasNext()) { this.model = null; this.layers = null; this.quads = null; }
                else { this.layer = this.layers.next(); this.faceCursor = 0; }
            } else {
                var face = FACES[this.faceCursor++];
                boolean draw = true;
                if (face != null) {
                    this.neighbor.set(this.position).move(face);
                    // Unknown/omitted materials can leave a hidden face, never a gap in supported geometry.
                    draw = !Boolean.TRUE.equals(this.supported.get(this.shape.getBlockState(this.neighbor)))
                            || Block.shouldRenderFace(this.state, this.shape, this.position, face, this.neighbor);
                }
                if (draw) {
                    this.random.setSeed(42);
                    this.quads = this.model.getQuads(this.state, face, this.random, ModelDataAccess.EMPTY, this.layer).iterator();
                } else {
                    this.culledFaces++; this.quads = null;
                }
            }
            this.maxItemNanos = Math.max(this.maxItemNanos, System.nanoTime() - item);
        }
        boolean finished = this.model == null && this.cursor == this.shape.shape.blocks().size();
        if (this.failure == null && (!this.vertices.isEmpty() && (this.vertices.size() == CHUNK_FLOATS || finished))) {
            for (int i = 0; i < this.vertices.size(); i++) if (!Float.isFinite(this.vertices.getFloat(i)))
                throw new IllegalArgumentException("Non-finite train mesh vertex");
            var buffer = MemoryUtil.memAllocFloat(this.vertices.size());
            try {
                buffer.put(this.vertices.elements(), 0, this.vertices.size()).flip();
                this.meshes.add(new ObjectMesh(buffer)); this.lastUploadBytes = this.vertices.size() * Float.BYTES; this.bytes += this.lastUploadBytes;
            } finally { MemoryUtil.memFree(buffer); }
            this.vertices.clear();
        }
        this.complete = this.failure == null && finished;
        if (this.complete) { this.vertices.trim(); this.supported = null; }
        this.lastStepNanos = System.nanoTime() - started;
        this.totalStepNanos += this.lastStepNanos;
        if (this.failure != null) this.close();
    }
    boolean complete() { return this.complete; }
    String failure() { return this.failure; }
    int bytes() { return this.bytes; }
    int unsupported() { return this.unsupported; }
    int culledFaces() { return this.culledFaces; }
    float radius() { return this.radius; }
    List<ObjectMesh> meshes() { return this.meshes; }
    long lastStepNanos() { return this.lastStepNanos; }
    long maxItemNanos() { return this.maxItemNanos; }
    long steps() { return this.steps; }
    long totalStepNanos() { return this.totalStepNanos; }
    int lastUploadBytes() { return this.lastUploadBytes; }
    public void close() {
        for (var mesh : this.meshes) mesh.free();
        this.meshes.clear(); this.vertices.clear(); this.vertices.trim(); this.supported = null;
        this.model = null; this.layers = null; this.quads = null; this.bytes = 0;
    }
}
