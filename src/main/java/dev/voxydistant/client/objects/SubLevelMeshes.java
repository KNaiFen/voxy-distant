package dev.voxydistant.client.objects;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import dev.voxydistant.DebugLog;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.platform.ModelDataAccess;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
//? if >=1.21.1 {
import net.neoforged.neoforge.client.model.data.ModelData;
//?} else {
/*import net.minecraftforge.client.model.data.ModelData;
*///?}
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds meshes privately in slices; captured block entities only live while a part is baking. */
final class SubLevelMeshes implements ShapeClientSupport.MeshSet {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int STRIDE = ObjectMesh.RICH_STRIDE, CHUNK_BYTES = 496 * 6 * STRIDE;
    private static final Direction[] FACES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static final Set<Class<?>> FAILED_BERS = new HashSet<>(), OVERSIZED_BERS = new HashSet<>(), WARNED_ENTITIES = new HashSet<>();
    private static final Set<BlockState> WARNED_MODELS = new HashSet<>();
    private static ByteBuffer pooledStaging;
    private enum Phase { STATES, EMITTERS, ENTITIES, TAGS, LIGHT_SEEDS, CHILD_SEEDS, LIGHTING, MESH }

    static final class ShapeView {
        final List<SubLevelData.Block> blocks;
        final List<SubLevelData.LightEmitter> emitters;
        final List<SubLevelData.BlockEntityTag> tags;
        final Long2ObjectOpenHashMap<BlockEntity> entities = new Long2ObjectOpenHashMap<>();
        final Long2ByteOpenHashMap emission = new Long2ByteOpenHashMap();
        final BlockPos origin;
        final Quaternionf rotation;
        final Vector3f translation;
        private final Long2ObjectOpenHashMap<BlockState> states = new Long2ObjectOpenHashMap<>();
        private final Vector3f scratch = new Vector3f();

        ShapeView(SubLevelData.Shape shape) {
            blocks = shape.blocks(); emitters = shape.emitters(); tags = shape.blockEntities();
            origin = new BlockPos(shape.originX(), shape.originY(), shape.originZ());
            rotation = null; translation = null;
        }
        ShapeView(SubLevelData.SubContraption part) {
            blocks = part.blocks(); emitters = part.emitters(); tags = part.blockEntities();
            origin = BlockPos.ZERO;
            rotation = rotation(part); translation = new Vector3f(part.tx(), part.ty(), part.tz());
        }
        // Check the shape's stored offset bounds before packing a logical position.
        private long localKey(BlockPos pos) {
            long x = (long) pos.getX() - origin.getX(), y = (long) pos.getY() - origin.getY(), z = (long) pos.getZ() - origin.getZ();
            if (x < -4096 || x > 4096 || y < -2047 || y > 2047 || z < -4096 || z > 4096) return Long.MIN_VALUE;
            return BlockPos.asLong((int) x, (int) y, (int) z);
        }
        BlockState getBlockState(BlockPos pos) { return states.getOrDefault(localKey(pos), Blocks.AIR.defaultBlockState()); }
        BlockEntity getBlockEntity(BlockPos pos) { return entities.get(localKey(pos)); }
        int getEmission(BlockPos pos) { return emission.get(localKey(pos)); }
        BlockPos parentPos(BlockPos pos) {
            if (rotation == null) return pos.subtract(origin);
            rotation.transform(scratch.set(pos.getX() + .5f, pos.getY() + .5f, pos.getZ() + .5f)).add(translation);
            return BlockPos.containing(scratch.x, scratch.y, scratch.z);
        }
    }

    private record Quad(BakedQuad model, Direction side) {}
    private final List<SubLevelData.SubContraption> parts;
    private final Map<BlockState, List<Quad>> geometry = new HashMap<>();
    private final List<ObjectMesh> meshes = new ArrayList<>();
    private ByteBuffer staging;
    private final RandomSource random = RandomSource.create(42);
    private final BlockPos.MutableBlockPos localPos = new BlockPos.MutableBlockPos(), logicalPos = new BlockPos.MutableBlockPos(), adjPos = new BlockPos.MutableBlockPos();
    private final Vector3f vertex = new Vector3f(), normal = new Vector3f();
    private ShapeView view;
    private SubLevelLighting lighting;
    private Phase phase = Phase.STATES;
    private int index, partIndex, seedPart, seedIndex, bytes, cachedQuads;
    private Quaternionf seedRotation;
    private boolean complete;
    private boolean missingStatic, emittedStatic;
    private double radiusSquared;
    private String failure;

    private SubLevelData.Block block;
    private BakedModel model;
    private ModelData data;
    private Iterator<RenderType> layers;
    private RenderType layer;
    private int face;
    private Iterator<BakedQuad> quads;
    private List<Quad> building;
    private boolean cacheable, supportedLayer;
    private Iterator<Quad> drawing;
    private List<SubLevelBerCapture.Vertex> ber;
    private int berIndex, material, emission;
    private boolean checkBer;

    SubLevelMeshes(SubLevelData.Shape shape, boolean hasSky) {
        view = new ShapeView(shape); parts = shape.contraptions(); lighting = new SubLevelLighting(hasSky, view.origin);
        staging = takeStaging();
    }

    private static ByteBuffer takeStaging() {
        var buffer = pooledStaging;
        if (buffer != null) {
            pooledStaging = null;
            return buffer.clear();
        }
        return ByteBuffer.allocate(CHUNK_BYTES).order(ByteOrder.nativeOrder());
    }

    private ByteBuffer ensureStaging() {
        if (staging == null) staging = takeStaging();
        return staging;
    }

    private void returnStaging() {
        var buffer = staging;
        if (buffer != null) {
            staging = null;
            buffer.clear();
            if (pooledStaging == null) pooledStaging = buffer;
        }
    }

    void step(VirtualShapeLevel level, AbstractRenderPipeline pipeline) {
        if (complete || failure != null) return;
        try { captureStep(level, pipeline); }
        catch (RuntimeException | LinkageError e) {
            DebugLog.warnObject(LOG, "Sublevel capture or mesh upload failed", e);
            failure = "mesh-error";
            close();
        }
    }

    private void captureStep(VirtualShapeLevel level, AbstractRenderPipeline pipeline) {
        var staging = ensureStaging();
        long deadline = System.nanoTime() + 500_000;
        level.attach(view, lighting);
        try {
            while (failure == null && !complete && staging.remaining() >= 6 * STRIDE && System.nanoTime() < deadline) {
                switch (phase) {
                    case STATES -> {
                        if (index == view.blocks.size()) { advance(Phase.EMITTERS); continue; }
                        var item = view.blocks.get(index++);
                        view.states.put(item.pos(), item.state());
                    }
                    case EMITTERS -> {
                        if (index == view.emitters.size()) { advance(Phase.ENTITIES); continue; }
                        var item = view.emitters.get(index++);
                        view.emission.put(item.pos(), (byte) Math.max(item.emission(), view.emission.get(item.pos())));
                        if (view.rotation == null) lighting.seed(BlockPos.of(item.pos()), item.emission());
                    }
                    case ENTITIES -> {
                        if (index == view.blocks.size() || view.entities.size() == SubLevelShapeCodec.MAX_BLOCK_ENTITIES) { advance(Phase.TAGS); continue; }
                        var item = view.blocks.get(index++);
                        if (item.state().getBlock() instanceof EntityBlock factory) createEntity(level, item, factory);
                    }
                    case TAGS -> {
                        if (index == view.tags.size()) { advance(Phase.LIGHT_SEEDS); continue; }
                        var tag = view.tags.get(index++);
                        var entity = view.entities.get(tag.pos());
                        if (entity != null) restoreTag(level, entity, tag);
                    }
                    case LIGHT_SEEDS -> {
                        if (index == view.blocks.size()) { advance(view.rotation == null ? Phase.CHILD_SEEDS : Phase.MESH); continue; }
                        var item = view.blocks.get(index++);
                        setBlockPositions(item);
                        int dynamic = offlineEmission(level, item.state());
                        if (dynamic > view.emission.get(item.pos())) view.emission.put(item.pos(), (byte) dynamic);
                        if (view.rotation == null) { lighting.addBlock(localPos); lighting.seed(localPos, dynamic); }
                    }
                    case CHILD_SEEDS -> {
                        if (seedPart == parts.size()) { advance(Phase.LIGHTING); continue; }
                        var part = parts.get(seedPart);
                        if (seedIndex == part.emitters().size()) { seedPart++; seedIndex = 0; seedRotation = null; continue; }
                        if (seedRotation == null) seedRotation = rotation(part);
                        var item = part.emitters().get(seedIndex++);
                        seedRotation.transform(vertex.set(item.dx() + .5f, item.dy() + .5f, item.dz() + .5f)).add(part.tx(), part.ty(), part.tz());
                        lighting.seed(BlockPos.containing(vertex.x, vertex.y, vertex.z), item.emission());
                    }
                    case LIGHTING -> { if (lighting.step(level, deadline)) advance(Phase.MESH); }
                    case MESH -> {
                        if (block != null) meshStep(level);
                        else if (index < view.blocks.size()) beginBlock(level, pipeline, view.blocks.get(index++));
                        else if (partIndex < parts.size()) {
                            view = new ShapeView(parts.get(partIndex++));
                            level.attach(view, lighting);
                            advance(Phase.STATES);
                        } else complete = true;
                    }
                }
            }
        } finally { level.detach(); }
        if (failure != null) { close(); return; }
        if (staging.position() != 0 && (staging.remaining() < 6 * STRIDE || complete)) upload();
        if (complete) clearCapture();
    }

    private void advance(Phase next) { phase = next; index = 0; }
    private static Quaternionf rotation(SubLevelData.SubContraption part) { return new Quaternionf(part.qx(), part.qy(), part.qz(), part.qw()); }

    private void createEntity(VirtualShapeLevel level, SubLevelData.Block block, EntityBlock factory) {
        try {
            var entity = factory.newBlockEntity(view.origin.offset(block.dx(), block.dy(), block.dz()), block.state());
            if (entity != null) { entity.setLevel(level); view.entities.put(block.pos(), entity); }
        } catch (RuntimeException | LinkageError e) {
            if (block.state().getRenderShape() == RenderShape.MODEL) missStatic();
            if (WARNED_ENTITIES.add(factory.getClass())) LogUtils.getLogger().warn("Could not create offline block entity for {}", block.state(), e);
        }
    }

    private void restoreTag(VirtualShapeLevel level, BlockEntity entity, SubLevelData.BlockEntityTag tag) {
        try {
            //? if >=1.21.1 {
            entity.handleUpdateTag(tag.tag().copy(), level.registryAccess());
            //?} else {
            /*entity.handleUpdateTag(tag.tag().copy());
            *///?}
        } catch (RuntimeException | LinkageError e) {
            if (entity.getBlockState().getRenderShape() == RenderShape.MODEL) missStatic();
            if (WARNED_ENTITIES.add(entity.getClass())) LogUtils.getLogger().warn("Could not restore offline block entity {}", entity.getType(), e);
        }
    }

    private void setBlockPositions(SubLevelData.Block item) {
        localPos.set(item.dx(), item.dy(), item.dz());
        logicalPos.setWithOffset(view.origin, localPos);
    }

    private void beginBlock(VirtualShapeLevel level, AbstractRenderPipeline pipeline, SubLevelData.Block item) {
        block = item; setBlockPositions(item);
        var state = item.state();
        emission = view.emission.get(item.pos());
        material = pipeline == null ? 0 : pipeline.blockMaterialId(state);
        var entity = view.entities.get(item.pos());
        checkBer = entity != null;
        var fluid = state.getFluidState();
        if (!fluid.isEmpty() && isStaticLayer(ItemBlockRenderTypes.getRenderLayer(fluid))) missStatic();
        if (state.getRenderShape() != RenderShape.MODEL) return;
        try {
            model = Minecraft.getInstance().getBlockRenderer().getBlockModel(state);
            ModelData initial = ModelDataAccess.EMPTY;
            if (entity != null) {
                try { initial = entity.getModelData(); }
                catch (RuntimeException | LinkageError e) { missStatic(); warnModel(state, e); }
            }
            try { data = model.getModelData(level, logicalPos, state, initial); }
            catch (RuntimeException | LinkageError e) { missStatic(); warnModel(state, e); data = initial; }
            cacheable = entity == null && data == ModelDataAccess.EMPTY;
            var cached = cacheable ? geometry.get(state) : null;
            if (cached != null) drawing = cached.iterator();
            else {
                building = new ArrayList<>();
                supportedLayer = false;
                random.setSeed(state.getSeed(logicalPos));
                layers = model.getRenderTypes(state, random, data).iterator();
            }
        } catch (RuntimeException | LinkageError e) { rejectModel(e); }
    }

    private int offlineEmission(VirtualShapeLevel level, BlockState state) {
        try { return state.getLightEmission(level, logicalPos); }
        catch (RuntimeException | LinkageError e) {
            warnModel(state, e);
            return state.getLightEmission();
        }
    }

    static ModelData safeBeModelData(BlockEntity entity) {
        try { return entity.getModelData(); }
        catch (RuntimeException | LinkageError e) {
            if (WARNED_ENTITIES.add(entity.getClass())) LogUtils.getLogger().warn("Could not query offline model data for {}", entity.getType(), e);
            return ModelDataAccess.EMPTY;
        }
    }

    private void meshStep(VirtualShapeLevel level) {
        try {
            if (building != null) { collectQuad(); return; }
            if (drawing != null) {
                if (drawing.hasNext()) { emitQuad(level, drawing.next()); return; }
                drawing = null;
            }
        } catch (RuntimeException | LinkageError e) { rejectModel(e); }
        if (checkBer) {
            checkBer = false;
            captureBer(view.entities.get(block.pos()));
        } else if (ber != null && berIndex < ber.size()) {
            if (!reserve(3)) return;
            int first = berIndex, start = staging.position();
            berIndex += 3;
            for (int i = 0; i < 3; i++) {
                var v = ber.get(first + i);
                int light = view.rotation == null ? lighting.sample(localPos, null, emission) : transformedLight(v.x(), v.y(), v.z());
                if (!put(v.x(), v.y(), v.z(), v.nx(), v.ny(), v.nz(), v.u(), v.v(), v.color(),
                        Math.max(light & 15, v.blockLight()) | (light & 240))) { staging.position(start); break; }
            }
        } else { block = null; ber = null; }
    }

    private static void warnModel(BlockState state, Throwable error) {
        if (WARNED_MODELS.add(state)) LogUtils.getLogger().warn("Could not query offline sublevel block {}", state, error);
    }

    private void rejectModel(Throwable error) {
        warnModel(block.state(), error);
        missStatic();
        building = null; drawing = null; model = null; data = null; layers = null; layer = null; quads = null;
    }

    private void missStatic() { if (view.rotation == null) missingStatic = true; }

    static boolean isStaticLayer(RenderType layer) {
        return layer == RenderType.solid() || layer == RenderType.cutout() || layer == RenderType.cutoutMipped();
    }

    private void collectQuad() {
        if (quads != null && quads.hasNext()) {
            if (building.size() == MAX_BYTES / (6 * STRIDE)) { failure = "mesh-budget"; return; }
            building.add(new Quad(quads.next(), FACES[face - 1]));
        } else if (layer != null && face < FACES.length) {
            random.setSeed(block.state().getSeed(logicalPos));
            quads = model.getQuads(block.state(), FACES[face++], random, data, layer).iterator();
        } else if (layers.hasNext()) {
            layer = layers.next(); face = 0; quads = null;
            if (isStaticLayer(layer)) supportedLayer = true;
            else layer = null;
        } else {
            if (supportedLayer && building.isEmpty()) missStatic();
            if (cacheable && cachedQuads + building.size() <= MAX_BYTES / (6 * STRIDE)) {
                geometry.put(block.state(), building); cachedQuads += building.size();
            }
            drawing = building.iterator();
            building = null; model = null; data = null; layers = null; layer = null; quads = null;
        }
    }

    private void emitQuad(VirtualShapeLevel level, Quad draw) {
        var quad = draw.model();
        Direction side = draw.side();
        var state = block.state();
        if (side != null) {
            var adj = adjPos.setWithOffset(logicalPos, side);
            var adjacent = view.getBlockState(adj);
            if (adjacent.canOcclude() && adjacent.getRenderShape() == RenderShape.MODEL && view.getBlockEntity(adj) == null
                    && !Block.shouldRenderFace(state, level, logicalPos, side, adj)) return;
        }
        int tint = quad.isTinted() ? Minecraft.getInstance().getBlockColors().getColor(state, level, logicalPos, quad.getTintIndex()) : -1;
        if (!reserve(6)) return;
        int[] packed = quad.getVertices();
        int stride = packed.length / 4;
        Direction direction = quad.getDirection();
        int light = view.rotation == null ? lighting.sample(localPos, side, emission) : 0;
        int start = staging.position();
        try {
            for (int index : TRIANGLES) {
                int p = index * stride, n = packed[p + 7], color = packed[p + 3];
                vertex.set(Float.intBitsToFloat(packed[p]) + localPos.getX(), Float.intBitsToFloat(packed[p + 1]) + localPos.getY(),
                        Float.intBitsToFloat(packed[p + 2]) + localPos.getZ());
                MeshNormals.unpack(n, direction, normal);
                if (view.rotation != null) {
                    view.rotation.transform(vertex).add(view.translation);
                    view.rotation.transform(normal).normalize();
                    light = transformedLight(vertex.x, vertex.y, vertex.z);
                }
                int r = (color & 255) * (tint >> 16 & 255) / 255;
                int g = (color >> 8 & 255) * (tint >> 8 & 255) / 255;
                int b = (color >> 16 & 255) * (tint & 255) / 255;
                if (!put(vertex.x, vertex.y, vertex.z, normal.x, normal.y, normal.z,
                        Float.intBitsToFloat(packed[p + 4]), Float.intBitsToFloat(packed[p + 5]), r << 24 | g << 16 | b << 8 | color >>> 24, light)) {
                    staging.position(start);
                    missStatic();
                    return;
                }
            }
        } catch (RuntimeException | LinkageError e) { staging.position(start); throw e; }
        if (view.rotation == null) emittedStatic = true;
    }

    private void captureBer(BlockEntity entity) {
        Class<?> rendererType = null;
        try {
            if (FAILED_BERS.contains(entity.getClass())) return;
            var renderer = Minecraft.getInstance().getBlockEntityRenderDispatcher().getRenderer(entity);
            if (renderer == null || FAILED_BERS.contains(renderer.getClass())) return;
            rendererType = renderer.getClass();
            var pose = new PoseStack();
            if (view.rotation != null) {
                pose.translate(view.translation.x, view.translation.y, view.translation.z);
                pose.mulPose(view.rotation);
            }
            pose.translate(localPos.getX(), localPos.getY(), localPos.getZ());
            int light = lighting.sample(view.rotation == null ? localPos : view.parentPos(logicalPos), null, emission);
            var capture = new SubLevelBerCapture();
            renderer.render(entity, 0, pose, capture, LightTexture.pack(light & 15, light >> 4), OverlayTexture.NO_OVERLAY);
            ber = capture.finish(); berIndex = 0;
        } catch (SubLevelBerCapture.LimitException e) {
            if (OVERSIZED_BERS.add(rendererType)) LogUtils.getLogger().warn("Skipped oversized offline block entity renderer {}", rendererType);
        } catch (RuntimeException | LinkageError e) {
            var failedType = rendererType == null ? entity.getClass() : rendererType;
            if (FAILED_BERS.add(failedType)) LogUtils.getLogger().warn("Could not capture offline block entity renderer for {}", failedType, e);
        }
    }

    private int transformedLight(float x, float y, float z) {
        int bx = Mth.floor(x), by = Mth.floor(y), bz = Mth.floor(z);
        return Math.max(emission, lighting.brightness(LightLayer.BLOCK, bx, by, bz)) | (lighting.brightness(LightLayer.SKY, bx, by, bz) << 4);
    }

    private boolean reserve(int count) {
        if (bytes + staging.position() + count * STRIDE > MAX_BYTES) { failure = "mesh-budget"; return false; }
        return true;
    }

    private boolean put(float x, float y, float z, float nx, float ny, float nz, float u, float v, int color, int light) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !Float.isFinite(u) || !Float.isFinite(v)) {
            DebugLog.warnObject(LOG, "Discarded non-finite sublevel geometry for {}", block.state());
            return false;
        }
        if (!MeshNormals.isUsable(nx, ny, nz)) { nx = 0f; ny = 1f; nz = 0f; }
        radiusSquared = Math.max(radiusSquared, (double) x * x + (double) y * y + (double) z * z);
        staging.putFloat(x).putFloat(y).putFloat(z).putFloat(nx).putFloat(ny).putFloat(nz).putFloat(u).putFloat(v);
        staging.put((byte) (color >> 24)).put((byte) (color >> 16)).put((byte) (color >> 8)).put((byte) color);
        staging.put((byte) SubLevelLighting.unorm(light & 15)).put((byte) SubLevelLighting.unorm(light >> 4)).putShort((short) 0).putInt(material);
        return true;
    }

    private void upload() {
        staging.flip();
        int size = staging.remaining();
        var buffer = MemoryUtil.memAlloc(size).order(ByteOrder.nativeOrder());
        try { meshes.add(ObjectMesh.createRich(buffer.put(staging).flip())); bytes += size; }
        finally { MemoryUtil.memFree(buffer); }
        staging.clear();
    }

    @Override public List<ObjectMesh> meshes() { return meshes; }
    @Override public int bytes() { return bytes; }
    @Override public boolean complete() { return complete; }
    boolean coversStaticLayers() { return emittedStatic && !missingStatic; }
    double radius() { return Math.sqrt(radiusSquared); }
    @Override public String failure() { return failure; }
    static void reload() { WARNED_MODELS.clear(); WARNED_ENTITIES.clear(); FAILED_BERS.clear(); OVERSIZED_BERS.clear(); pooledStaging = null; }
    private void clearCapture() {
        view = null; lighting = null; returnStaging(); geometry.clear(); block = null;
        building = null; drawing = null; model = null; data = null; layers = null; layer = null; quads = null; ber = null;
    }
    @Override public void close() {
        for (var mesh : meshes) mesh.free();
        meshes.clear(); clearCapture(); bytes = 0; complete = false;
    }
}
