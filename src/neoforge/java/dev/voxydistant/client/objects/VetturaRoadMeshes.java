package dev.voxydistant.client.objects;

import dev.voxydistant.objects.VetturaRoadBlocks;
import dev.voxydistant.objects.VetturaRoadData.ChunkKey;
import dev.voxydistant.objects.VetturaRoadData.Entry;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.EntityBlock;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Vector3f;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.List;

/** One active capture, with every native model call and quad emitted as a resumable unit. */
final class VetturaRoadMeshes {
    private enum Stage { RESTORE, BIND, MESH }
    private static final int STRIDE = ObjectMesh.RICH_STRIDE;
    private final ChunkKey key;
    private final List<Entry> entries;
    private final ByteBuffer staging;
    private final RandomSource random = RandomSource.create();
    private final Vector3f normal = new Vector3f();
    private Stage stage = Stage.RESTORE;
    private RoadVirtualLevel level;
    private int cursor, sectionY;
    private Entry entry;
    private BlockPos pos;
    private Iterator<BakedQuad> quads;
    private Iterator<RenderType> layers;
    private BakedModel model;
    private ModelData data;
    private int material;
    private double radiusSquared;

    VetturaRoadMeshes(ChunkKey key, List<Entry> entries, ClientLevel level, ByteBuffer staging) {
        this.key = key; this.entries = entries; this.level = new RoadVirtualLevel(level); this.staging = staging.clear();
        sectionY = entries.getFirst().y() >> 4;
    }
    int sectionY() { return sectionY; }
    double radius() { return Math.sqrt(radiusSquared); }
    boolean finished() { return level == null; }

    /** Returns true when this section has bytes ready to upload, including mid-section buffer flushes. */
    boolean step(AbstractRenderPipeline pipeline, long deadline) {
        while (System.nanoTime() < deadline) {
            if (stage != Stage.MESH && cursor == entries.size()) {
                stage = stage == Stage.RESTORE ? Stage.BIND : Stage.MESH;
                cursor = 0;
            }
            if (stage == Stage.MESH && (quads == null || !quads.hasNext())) {
                if (layers != null && layers.hasNext()) {
                    var layer = layers.next();
                    if (SubLevelMeshes.isStaticLayer(layer)) {
                        random.setSeed(entry.state().getSeed(pos));
                        quads = model.getQuads(entry.state(), null, random, data, layer).iterator();
                    }
                    continue;
                }
                if (cursor == entries.size() || entries.get(cursor).y() >> 4 != sectionY) return true;
                entry = entries.get(cursor++);
                pos = entry.pos(key);
                var state = entry.state();
                var mc = Minecraft.getInstance();
                model = mc.getBlockRenderer().getBlockModel(state);
                data = model.getModelData(level, pos, state, level.getModelData(pos));
                material = pipeline.blockMaterialId(state);
                random.setSeed(state.getSeed(pos));
                layers = model.getRenderTypes(state, random, data).iterator();
                quads = null;
            } else if (stage == Stage.MESH) {
                if (staging.remaining() < 6 * STRIDE) return true;
                emit(quads.next());
            } else {
                var item = entries.get(cursor++);
                var p = item.pos(key);
                if (stage == Stage.RESTORE) {
                    var state = item.state();
                    if (!VetturaRoadBlocks.isRoadBlock(state) || item.marking() != VetturaRoadBlocks.isMarking(state))
                        throw new IllegalArgumentException("Vettura road state does not match its entry");
                    var entity = ((EntityBlock)state.getBlock()).newBlockEntity(p, state);
                    entity.handleUpdateTag(item.tag(), level.registryAccess());
                    level.put(p, state, entity, item.below());
                } else level.getBlockEntity(p).setLevel(level);
            }
        }
        return false;
    }

    /** Releases all temporary block entities when the final section is built. */
    boolean advance() {
        staging.clear();
        if (hasMoreInSection(quads != null && quads.hasNext(), layers != null && layers.hasNext(),
                cursor < entries.size() && entries.get(cursor).y() >> 4 == sectionY)) return false;
        if (cursor == entries.size()) level = null;
        else sectionY = entries.get(cursor).y() >> 4;
        quads = null; layers = null; model = null; data = null; entry = null; pos = null; radiusSquared = 0;
        return true;
    }

    static boolean hasMoreInSection(boolean moreQuads, boolean moreLayers, boolean moreEntriesInSection) {
        return moreQuads || moreLayers || moreEntriesInSection;
    }

    static boolean hasArea(int[] vertices, int stride, int a, int b, int c) {
        a *= stride; b *= stride; c *= stride;
        double x = Float.intBitsToFloat(vertices[a]), y = Float.intBitsToFloat(vertices[a + 1]), z = Float.intBitsToFloat(vertices[a + 2]);
        double ux = Float.intBitsToFloat(vertices[b]) - x, uy = Float.intBitsToFloat(vertices[b + 1]) - y, uz = Float.intBitsToFloat(vertices[b + 2]) - z;
        double vx = Float.intBitsToFloat(vertices[c]) - x, vy = Float.intBitsToFloat(vertices[c + 1]) - y, vz = Float.intBitsToFloat(vertices[c + 2]) - z;
        double nx = uy*vz - uz*vy, ny = uz*vx - ux*vz, nz = ux*vy - uy*vx;
        double squared = nx*nx + ny*ny + nz*nz;
        return Double.isFinite(squared) && squared > 0;
    }

    private void emit(BakedQuad quad) {
        var packed = quad.getVertices();
        int stride = packed.length / 4;
        boolean first = hasArea(packed, stride, 0, 1, 2), second = hasArea(packed, stride, 0, 2, 3);
        if (!first && !second) return;
        int tint = quad.isTinted() ? Minecraft.getInstance().getBlockColors().getColor(entry.state(), level, pos, quad.getTintIndex()) : -1;
        if (first) {
            put(quad, stride, 0, tint); put(quad, stride, 1, tint); put(quad, stride, 2, tint);
        }
        if (second) {
            put(quad, stride, 0, tint); put(quad, stride, 2, tint); put(quad, stride, 3, tint);
        }
    }
    private void put(BakedQuad quad, int stride, int index, int tint) {
        var p = quad.getVertices();
        int i = index * stride, color = p[i + 3];
        float x = Float.intBitsToFloat(p[i]) + (pos.getX() & 15) - 8;
        float y = Float.intBitsToFloat(p[i + 1]) + (pos.getY() & 15) - 8;
        float z = Float.intBitsToFloat(p[i + 2]) + (pos.getZ() & 15) - 8;
        float u = Float.intBitsToFloat(p[i + 4]), v = Float.intBitsToFloat(p[i + 5]);
        MeshNormals.unpack(p[i + 7], quad.getDirection(), normal);
        radiusSquared = Math.max(radiusSquared, (double)x*x + (double)y*y + (double)z*z);
        staging.putFloat(x).putFloat(y).putFloat(z).putFloat(normal.x).putFloat(normal.y).putFloat(normal.z).putFloat(u).putFloat(v);
        staging.put((byte)((color & 255) * (tint >> 16 & 255) / 255));
        staging.put((byte)((color >> 8 & 255) * (tint >> 8 & 255) / 255));
        staging.put((byte)((color >> 16 & 255) * (tint & 255) / 255)).put((byte)(color >>> 24));
        staging.put((byte)SubLevelLighting.unorm(entry.light() & 15)).put((byte)SubLevelLighting.unorm(entry.light() >> 4));
        staging.putShort((short)0).putInt(material);
    }
}
