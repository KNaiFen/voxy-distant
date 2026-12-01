package dev.voxydistant.client.objects;

import com.mojang.logging.LogUtils;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.platform.ModelDataAccess;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Captures a complete shape privately before it becomes eligible for rendering. */
final class SubLevelMeshes implements AutoCloseable {
    static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int CHUNK_FLOATS = 682 * 48;
    private static final Direction[] FACES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static final Set<BlockState> WARNED = new HashSet<>();

    static final class ShapeView implements BlockGetter {
        final SubLevelData.Shape shape;
        private final Long2ObjectOpenHashMap<BlockState> states;
        ShapeView(SubLevelData.Shape shape) {
            this.shape = shape;
            states = new Long2ObjectOpenHashMap<>(shape.blocks().size());
            states.defaultReturnValue(Blocks.AIR.defaultBlockState());
            for (var block : shape.blocks()) states.put(block.pos(), block.state());
        }
        public BlockState getBlockState(BlockPos pos) { return states.get(pos.asLong()); }
        public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        public int getMinBuildHeight() { return -2048; }
        public int getHeight() { return 4096; }
    }

    private static final class Geometry {
        final List<List<BakedQuad>> faces = new ArrayList<>(FACES.length);
        boolean full = true;
        Geometry() { for (int i = 0; i < FACES.length; i++) faces.add(new ArrayList<>()); }
    }

    private final ShapeView view;
    private final Map<BlockState, Geometry> geometry = new HashMap<>();
    private final List<ObjectMesh> meshes = new ArrayList<>();
    private final FloatArrayList vertices = new FloatArrayList(CHUNK_FLOATS);
    private final RandomSource random = RandomSource.create(42);
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos(), neighbor = new BlockPos.MutableBlockPos();
    private int classify, emit, face, classifiedQuads, bytes;
    private boolean complete, failed;
    private BlockState state;
    private Geometry pending;
    private BakedModel model;
    private Iterator<RenderType> layers;
    private RenderType layer;
    private Iterator<BakedQuad> quads;

    SubLevelMeshes(ShapeView view) { this.view = view; }

    void step() {
        long deadline = System.nanoTime() + 500_000;
        int work = 0;
        var blocks = view.shape.blocks();
        while (!failed && System.nanoTime() < deadline && vertices.size() < CHUNK_FLOATS) {
            if (pending != null) { classifyStep(); continue; }
            if (classify < blocks.size()) {
                if (work++ == 32) break;
                var candidate = blocks.get(classify++).state();
                if (candidate.getRenderShape() != RenderShape.MODEL || geometry.containsKey(candidate)) continue;
                state = candidate;
                pending = new Geometry();
                try {
                    model = Minecraft.getInstance().getBlockRenderer().getBlockModel(state);
                    random.setSeed(42);
                    layers = model.getRenderTypes(state, random, ModelDataAccess.EMPTY).iterator();
                } catch (RuntimeException e) { rejectState(e); }
                continue;
            }
            if (quads != null && quads.hasNext()) { emitQuad(quads.next()); continue; }
            if (state == null) {
                if (emit == blocks.size() || work++ == 32) break;
                var block = blocks.get(emit++);
                if (geometry.get(block.state()) == null) continue;
                state = block.state(); position.set(block.dx(), block.dy(), block.dz()); face = 0;
            }
            if (face == FACES.length) { state = null; quads = null; continue; }
            Direction side = FACES[face];
            var faceQuads = geometry.get(state).faces.get(face++);
            quads = null;
            if (faceQuads.isEmpty()) continue;
            if (side != null) {
                neighbor.set(position).move(side);
                Geometry adjacent = geometry.get(view.getBlockState(neighbor));
                if (adjacent != null && adjacent.full && !Block.shouldRenderFace(state, view, position, side, neighbor)) continue;
            }
            quads = faceQuads.iterator();
        }
        if (failed) { close(); return; }
        complete = pending == null && classify == blocks.size() && emit == blocks.size() && state == null;
        if (!vertices.isEmpty() && (vertices.size() == CHUNK_FLOATS || complete)) {
            var buffer = MemoryUtil.memAllocFloat(vertices.size());
            try {
                buffer.put(vertices.elements(), 0, vertices.size()).flip();
                meshes.add(new ObjectMesh(buffer)); bytes += vertices.size() * Float.BYTES;
            } finally { MemoryUtil.memFree(buffer); }
            vertices.clear();
        }
        if (complete) { geometry.clear(); vertices.trim(); }
    }

    private void classifyStep() {
        try {
            if (quads != null && quads.hasNext()) {
                var quad = quads.next();
                if (quad.isTinted()) pending.full = false;
                else if (++classifiedQuads > MAX_BYTES / (48 * Float.BYTES)) failed = true;
                else pending.faces.get(face - 1).add(quad);
            } else if (layer == null || face == FACES.length) {
                quads = null;
                if (!layers.hasNext()) {
                    if (pending.faces.stream().allMatch(List::isEmpty)) pending.full = false;
                    geometry.put(state, pending); finishState(); return;
                }
                layer = layers.next(); face = 0;
                if (layer != RenderType.solid() && layer != RenderType.cutout() && layer != RenderType.cutoutMipped()) {
                    pending.full = false; layer = null;
                }
            } else {
                random.setSeed(42);
                quads = model.getQuads(state, FACES[face++], random, ModelDataAccess.EMPTY, layer).iterator();
            }
        } catch (RuntimeException e) { rejectState(e); }
    }

    private void rejectState(RuntimeException e) {
        if (WARNED.add(state)) LogUtils.getLogger().warn("Could not capture sublevel block model {} with empty model data", state, e);
        for (var face : pending.faces) classifiedQuads -= face.size();
        geometry.put(state, null); finishState();
    }

    private void finishState() {
        state = null; pending = null; model = null; layers = null; layer = null; quads = null;
    }

    private void emitQuad(BakedQuad quad) {
        if (bytes + (vertices.size() + 48) * Float.BYTES > MAX_BYTES) { failed = true; return; }
        int[] data = quad.getVertices(); int stride = data.length / 4;
        for (int index : TRIANGLES) {
            int offset = index * stride;
            vertices.add(Float.intBitsToFloat(data[offset]) + position.getX());
            vertices.add(Float.intBitsToFloat(data[offset + 1]) + position.getY());
            vertices.add(Float.intBitsToFloat(data[offset + 2]) + position.getZ());
            int normal = data[offset + 7];
            vertices.add((byte) normal / 127f); vertices.add((byte) (normal >> 8) / 127f); vertices.add((byte) (normal >> 16) / 127f);
            vertices.add(Float.intBitsToFloat(data[offset + 4])); vertices.add(Float.intBitsToFloat(data[offset + 5]));
        }
    }

    List<ObjectMesh> meshes() { return meshes; }
    int bytes() { return bytes; }
    boolean complete() { return complete; }
    boolean failed() { return failed; }
    static void reload() { WARNED.clear(); }
    public void close() {
        for (var mesh : meshes) mesh.free();
        meshes.clear(); vertices.clear(); vertices.trim(); geometry.clear(); finishState(); bytes = 0;
    }
}
