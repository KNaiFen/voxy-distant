package dev.voxydistant.client.objects;

import dev.voxydistant.DebugLog;
import dev.voxydistant.compat.create.CreateTrackModels;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.TrackPackets;
import dev.voxydistant.objects.create.TrackData;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/** Curves and straight sections share resource lifetime, one worker, upload budget and renderer. */
final class TrackClient {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final long LIMIT = 64L << 20, JOB_BYTES = 16L << 20, TEMPLATE_RESERVE = 9L << 20;
    private static final boolean CREATE = dev.voxydistant.platform.Platform.isLoaded("create");
    private static final boolean PRESSURE_RESIDENCY = Boolean.getBoolean("voxyDistant.trackPressureResidency");
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final Vector4f WHITE = new Vector4f(1);
    private record SectionKey(TrackData.ChunkKey chunk, int y) {}
    private static final class Entry {
        final TrackData.Curve curve;
        final List<TrackData.Block> blocks;
        final Set<Object> templateKeys;
        final BlockPos origin;
        final List<ObjectMesh> meshes = new ArrayList<>();
        Future<CreateTrackModels.Built> future;
        CreateTrackModels.Built built;
        int uploaded, gpuBytes, knownGpuBytes, detailChunks, coarseBytes, waitingBytes;
        long cpuReserved, gpuReserved, history = reserveHistory();
        boolean ready, near, coarse;
        boolean sleeping, demanded;
        long lastDraw;
        final AABB sourceBounds;
        float radius;
        String failure;
        Entry(TrackData.Curve curve) {
            this.curve = curve; this.blocks = null; this.origin = BlockPos.of(curve.key().first());
            this.templateKeys = Set.of(curve.material());
            this.sourceBounds = PRESSURE_RESIDENCY ? CreateTrackModels.sourceBounds(curve) : null;
            if (curve.unsupportedCasing()) this.failure = "unsupported-track-casing";
        }
        Entry(SectionKey key, List<TrackData.Block> blocks) {
            this.curve = null; this.blocks = blocks; this.origin = new BlockPos(key.chunk.x() * 16, key.y * 16, key.chunk.z() * 16);
            var states = new LinkedHashSet<Object>(); for (var block : blocks) states.add(block.state());
            this.templateKeys = Set.copyOf(states);
            this.sourceBounds = PRESSURE_RESIDENCY ? new AABB(this.origin).expandTowards(16, 16, 16).inflate(2) : null;
        }
    }
    private static final Map<Object, Entry> entries = new LinkedHashMap<>();
    private static final Map<TrackData.ChunkKey, TrackData.StraightChunk> chunks = new LinkedHashMap<>();
    private static final Map<Object, CreateTrackModels.Capture> templates = new LinkedHashMap<>();
    private static final List<Entry> retired = new ArrayList<>(2);
    private static TrackPackets.Subscription subscription;
    private static int epoch, visible, vanilla, visibleSections, vanillaSections, visibleCoarse, uploads, waitingTemplates;
    private static boolean templatesDirty;
    private static Iterator<Entry> residencyCursor;
    private static final Entry[] reclaimCandidates = PRESSURE_RESIDENCY ? new Entry[8] : null;
    private static int reclaimCount;
    private static int slept, restored, residencyChecked;
    private static long cpuReserved, gpuReserved, history = 1L << 56, buildNanos, captureNanos, uploadNanos;
    private TrackClient() {}
    private static long reserveHistory() { history += 256; return history; }
    static void reset(int next) { close(); epoch = next; }
    static boolean enabled() { return subscription != null && subscription.enabled(); }
    static void add(TrackPackets.Added message) {
        var data = message.curve(); var previous = entries.get(data.key());
        if (previous != null && previous.curve.version() >= data.version()) return;
        if (previous != null) release(previous);
        entries.put(data.key(), new Entry(data)); templatesDirty = true; residencyCursor = null;
    }
    static void remove(TrackPackets.Removed message) {
        var entry = entries.get(message.key());
        if (entry != null && entry.curve.version() <= message.version()) { entries.remove(message.key()); release(entry); templatesDirty = true; residencyCursor = null; }
    }
    static void add(TrackPackets.StraightAdded message) {
        var data = message.chunk(); var previous = chunks.get(data.key());
        if (previous != null && previous.version() >= data.version()) return;
        removeChunk(data.key()); chunks.put(data.key(), data);
        var sections = new TreeMap<Integer, List<TrackData.Block>>();
        for (var block : data.blocks()) sections.computeIfAbsent(((block.packedLocal() >>> 8) - 2048) >> 4, ignored -> new ArrayList<>()).add(block);
        for (var section : sections.entrySet()) {
            var key = new SectionKey(data.key(), section.getKey()); entries.put(key, new Entry(key, List.copyOf(section.getValue())));
        }
        templatesDirty = true;
        residencyCursor = null;
    }
    static void remove(TrackPackets.StraightRemoved message) {
        var previous = chunks.get(message.key());
        if (previous != null && previous.version() <= message.version()) removeChunk(message.key());
    }
    private static void removeChunk(TrackData.ChunkKey key) {
        chunks.remove(key);
        for (var iterator = entries.entrySet().iterator(); iterator.hasNext();) {
            var item = iterator.next();
            if (item.getKey() instanceof SectionKey section && section.chunk.equals(key)) { release(item.getValue()); iterator.remove(); }
        }
        templatesDirty = true;
        residencyCursor = null;
    }
    static void drainRetired() {
        for (var iterator = retired.iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            if (!entry.future.isDone()) continue;
            result(entry);
            clearBuild(entry);
            iterator.remove();
        }
    }
    private static CreateTrackModels.Built result(Entry entry) {
        try { return entry.future.get(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            DebugLog.warnObject(LOG, "Track build interrupted at {}", entry.origin, e);
        } catch (ExecutionException | RuntimeException e) {
            DebugLog.warnObject(LOG, "Track build failed at {}", entry.origin, e instanceof ExecutionException ? e.getCause() : e);
        }
        entry.failure = "build";
        return null;
    }
    private static void finishBuild(Entry entry) {
        var built = result(entry);
        if (built == null) { clearBuild(entry); return; }
        if (built.bytes() > entry.gpuReserved) {
            DebugLog.warnObject(LOG, "Track at {} exceeds GPU reservation: {} > {}", entry.origin, built.bytes(), entry.gpuReserved);
            entry.failure = "gpu-budget";
            clearBuild(entry);
            return;
        }
        entry.future = null; entry.built = built;
        buildNanos = built.nanos(); entry.failure = built.failure(); entry.radius = built.radius();
        entry.detailChunks = built.detailChunks(); entry.coarseBytes = built.coarseBytes();
        entry.knownGpuBytes = built.bytes();
        cpuReserved -= entry.cpuReserved - built.bytes(); entry.cpuReserved = built.bytes();
        gpuReserved -= entry.gpuReserved - built.bytes(); entry.gpuReserved = built.bytes();
    }
    static void tick(boolean rendering) {
        drainRetired();
        int pending = retired.size();
        for (var entry : entries.values()) {
            if (entry.future != null && entry.future.isDone()) finishBuild(entry);
            if (entry.future != null) pending++;
        }
        if (epoch == 0) return;
        boolean enabled = CREATE && rendering && DistantConfig.TRACKS.get();
        var next = new TrackPackets.Subscription(epoch, enabled, DistantConfig.TRACK_RADIUS.get(), DistantConfig.TRACK_LIMIT.get(), DistantConfig.TRACK_CHUNK_LIMIT.get());
        // Keep metadata until ordered Removed arrives; a quick off/on need not trigger a server resend.
        if (subscription != null && subscription.enabled() && !enabled) reload();
        if (!next.equals(subscription)) { ObjectProtocol.sendToServer(next); subscription = next; }
        if (!enabled) { visible = vanilla = visibleSections = vanillaSections = 0; return; }
        if (templatesDirty) {
            var used = new HashSet<Object>(); for (var entry : entries.values()) used.addAll(entry.templateKeys);
            templates.keySet().retainAll(used); templatesDirty = false;
        }
        residencyChecked = 0;
        if (PRESSURE_RESIDENCY) for (var entry : entries.values()) entry.waitingBytes = 0;
        for (var entry : entries.values()) {
            if (pending >= 2) break;
            if (entry.ready || entry.built != null || entry.future != null || entry.failure != null || entry.sleeping && !entry.demanded) continue;
            int gpuBytes = entry.sleeping ? entry.knownGpuBytes : entry.curve != null ? CreateTrackModels.MAX_CURVE_BYTES : CreateTrackModels.MAX_BYTES;
            if (cpuReserved + JOB_BYTES > LIMIT - TEMPLATE_RESERVE) continue;
            if (!PRESSURE_RESIDENCY && gpuReserved + gpuBytes > LIMIT) continue;
            boolean ready = true;
            for (var key : entry.templateKeys) {
                var template = templates.get(key);
                if (template == null || !template.ready()) ready = false;
                if (template != null && template.failure() != null) entry.failure = template.failure();
            }
            if (!ready || entry.failure != null) continue;
            if (gpuReserved + gpuBytes > LIMIT) {
                if (PRESSURE_RESIDENCY) entry.waitingBytes = gpuBytes;
                continue;
            }
            Future<CreateTrackModels.Built> future;
            if (entry.curve != null) {
                var data = entry.curve; var models = templates.get(data.material()).models();
                future = ObjectJobs.submit(() -> CreateTrackModels.build(data, models));
            } else {
                var models = new HashMap<BlockState, float[]>();
                for (var key : entry.templateKeys) models.put((BlockState)key, templates.get(key).models()[0]);
                var blocks = entry.blocks; int sectionY = entry.origin.getY() >> 4;
                future = ObjectJobs.submit(() -> CreateTrackModels.buildStraight(blocks, sectionY, models));
            }
            if (future == null) break;
            if (entry.sleeping) restored++;
            entry.sleeping = false; entry.future = future; entry.cpuReserved = JOB_BYTES; entry.gpuReserved = gpuBytes;
            cpuReserved += entry.cpuReserved; gpuReserved += entry.gpuReserved; pending++;
        }
    }
    private static void reclaim(long required) {
        if (residencyCursor == null) { Arrays.fill(reclaimCandidates, null); reclaimCount = 0; }
        if (residencyCursor == null || !residencyCursor.hasNext()) residencyCursor = entries.values().iterator();
        long now = System.nanoTime(), available = LIMIT - gpuReserved;
        int count = 0;
        for (int index = 0; index < reclaimCount; index++) {
            var entry = reclaimCandidates[index]; reclaimCandidates[index] = null; residencyChecked++;
            if (!entry.ready || entry.near || entry.demanded || now - entry.lastDraw < 2_000_000_000L) continue;
            reclaimCandidates[count++] = entry; available += entry.gpuReserved;
        }
        while (available < required && residencyChecked < 8 && residencyCursor.hasNext()) {
            var entry = residencyCursor.next(); residencyChecked++;
            if (!entry.ready || entry.near || entry.demanded || now - entry.lastDraw < 2_000_000_000L) continue;
            boolean duplicate = false;
            for (int index = 0; index < count; index++) duplicate |= reclaimCandidates[index] == entry;
            if (duplicate) continue;
            if (count == 7) {
                int smallest = 0;
                for (int index = 1; index < count; index++) if (reclaimCandidates[index].gpuReserved < reclaimCandidates[smallest].gpuReserved) smallest = index;
                if (reclaimCandidates[smallest].gpuReserved >= entry.gpuReserved) continue;
                available -= reclaimCandidates[smallest].gpuReserved;
                reclaimCandidates[smallest] = entry;
            } else reclaimCandidates[count++] = entry;
            available += entry.gpuReserved;
        }
        reclaimCount = count;
        if (available < required) return;
        for (int index = 0; index < count; index++) {
            var entry = reclaimCandidates[index]; reclaimCandidates[index] = null;
            for (var mesh : entry.meshes) mesh.free(); entry.meshes.clear();
            gpuReserved -= entry.gpuReserved; entry.gpuReserved = entry.gpuBytes = 0;
            entry.ready = false; entry.sleeping = true; entry.uploaded = 0; slept++;
        }
        reclaimCount = 0;
    }
    static boolean render(Viewport<?> view, List<DistantObjectRenderer.Instance> output, boolean allowCapture) {
        visible = vanilla = visibleSections = vanillaSections = visibleCoarse = uploads = waitingTemplates = 0; captureNanos = uploadNanos = 0;
        if (!enabled() || entries.isEmpty()) return false;
        boolean captured = false;
        if (allowCapture) capture: for (var entry : entries.values()) if (entry.failure == null && !entry.ready) {
            for (var key : entry.templateKeys) {
                var template = templates.get(key);
                if (template == null) {
                    boolean curve = key instanceof ResourceLocation;
                    long count = templates.keySet().stream().filter(k -> (k instanceof ResourceLocation) == curve).count();
                    // Capacity is temporary: removed entries can release template slots next tick.
                    if (count >= (curve ? 16 : 64)) { waitingTemplates++; break; }
                    try { template = curve ? new CreateTrackModels.Capture((ResourceLocation)key) : new CreateTrackModels.Capture((BlockState)key); }
                    catch (RuntimeException | LinkageError e) {
                        DebugLog.warnObject(LOG, "Could not initialize track template for {}", key, e);
                        entry.failure = "template-error";
                        clearBuild(entry);
                        break;
                    }
                    templates.put(key, template);
                }
                if (!template.ready() && template.failure() == null) {
                    try { template.step(); }
                    catch (RuntimeException | LinkageError e) {
                        DebugLog.warnObject(LOG, "Track template failed for {}", key, e);
                        template.fail();
                    }
                    captureNanos = template.lastNanos(); captured = true; break capture;
                }
            }
        }
        if (allowCapture && !captured) for (var entry : entries.values()) {
            if (entry.built == null || entry.ready || entry.failure != null) continue;
            if (entry.uploaded == entry.built.chunks().size()) { entry.ready = true; entry.built = null; continue; }
            var data = entry.built.chunks().get(entry.uploaded); long start = System.nanoTime();
            captured = true;
            try {
                for (float value : data) if (!Float.isFinite(value)) throw new IllegalArgumentException("Non-finite track mesh vertex");
                var buffer = MemoryUtil.memAllocFloat(data.length);
                try { buffer.put(data).flip(); entry.meshes.add(new ObjectMesh(buffer)); }
                finally { MemoryUtil.memFree(buffer); }
            } catch (RuntimeException | LinkageError e) {
                DebugLog.warnObject(LOG, "Track mesh upload failed at {}", entry.origin, e);
                entry.failure = "mesh-upload";
                clearBuild(entry);
                break;
            }
            int bytes = data.length * Float.BYTES;
            entry.gpuBytes += bytes; entry.cpuReserved -= bytes; cpuReserved -= bytes;
            entry.built.chunks().set(entry.uploaded++, null); uploads = bytes; uploadNanos = System.nanoTime() - start;
            if (entry.uploaded == entry.built.chunks().size()) { entry.ready = true; entry.built = null; }
            break;
        }
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera().getPosition();
        var terrainCamera = new net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform(camera.x, camera.y, camera.z);
        float nearDistance = mc.options.getEffectiveRenderDistance() * 16.0f;
        // Match the terrain renderer's search radius and its non-shader fog culling.
        if (net.caffeinemc.mods.sodium.client.SodiumClientMod.options().performance.useFogOcclusion
                //? if >=1.21.1 {
                && !me.cortex.voxy.client.core.util.IrisUtil.irisShaderPackEnabled()
                //?} else {
                /*&& !org.embeddedt.embeddium.render.ShaderModBridge.areShadersEnabled()
                *///?}
                && net.minecraft.util.Mth.equal(com.mojang.blaze3d.systems.RenderSystem.getShaderFogColor()[3], 1.0f))
            nearDistance = Math.min(nearDistance, com.mojang.blaze3d.systems.RenderSystem.getShaderFogEnd() + .5f);
        int atlas = mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId();
        int waitingBytes = Integer.MAX_VALUE;
        for (var entry : entries.values()) {
            boolean near = entry.curve != null ? CreateTrackModels.near(entry.curve)
                    : mc.level.hasChunkAt(entry.origin) && mc.levelRenderer.isSectionCompiled(entry.origin)
                        && inNearRange(entry.origin, terrainCamera, nearDistance);
            if (PRESSURE_RESIDENCY) {
                var bounds = entry.sourceBounds;
                double nearestX = Math.max(bounds.minX-view.cameraX, Math.max(0, view.cameraX-bounds.maxX));
                double nearestY = Math.max(bounds.minY-view.cameraY, Math.max(0, view.cameraY-bounds.maxY));
                double nearestZ = Math.max(bounds.minZ-view.cameraZ, Math.max(0, view.cameraZ-bounds.maxZ));
                entry.demanded = !near && view.frustum.testAab((float)(bounds.minX-view.cameraX), (float)(bounds.minY-view.cameraY), (float)(bounds.minZ-view.cameraZ),
                        (float)(bounds.maxX-view.cameraX), (float)(bounds.maxY-view.cameraY), (float)(bounds.maxZ-view.cameraZ))
                        && nearestX*nearestX + nearestY*nearestY + nearestZ*nearestZ <= (double)subscription.radius()*subscription.radius();
                if (entry.demanded && entry.waitingBytes > 0) waitingBytes = Math.min(waitingBytes, entry.waitingBytes);
            }
            if (near) { entry.near = true; if (entry.curve != null) vanilla++; else vanillaSections++; continue; }
            if (entry.near) { entry.near = false; entry.history = reserveHistory(); }
            if (!entry.ready || entry.meshes.isEmpty()) continue;
            var origin = entry.origin;
            float dx = (float)(origin.getX() - view.cameraX), dy = (float)(origin.getY() - view.cameraY), dz = (float)(origin.getZ() - view.cameraZ);
            if (!view.frustum.testSphere(dx, dy, dz, entry.radius)) continue;
            if (PRESSURE_RESIDENCY) { entry.demanded = true; entry.lastDraw = System.nanoTime(); }
            // Nearest sphere depth bounds the projected size, including off-centre and long curves.
            double depth = -(view.modelView.m02() * dx + view.modelView.m12() * dy + view.modelView.m22() * dz + view.modelView.m32());
            double pixelsPerBlock = .5 * view.height * Math.abs(view.projection.m11()) / Math.max(1, depth - entry.radius);
            entry.coarse = DistantConfig.TRACK_SIMPLIFY.get() && entry.coarseBytes > 0 && pixelsPerBlock < (entry.coarse ? 1.2 : 1.0);
            int first = entry.coarse ? entry.detailChunks : 0, end = entry.coarse ? entry.meshes.size() : entry.detailChunks;
            for (int index = first; index < end; index++) output.add(new DistantObjectRenderer.Instance(entry.meshes.get(index), origin.getX(), origin.getY(), origin.getZ(), IDENTITY, WHITE, atlas, 0, 1, 10000, entry.history + index));
            if (entry.coarse) visibleCoarse++;
            if (entry.curve != null) visible++; else visibleSections++;
        }
        if (PRESSURE_RESIDENCY && waitingBytes != Integer.MAX_VALUE) reclaim(waitingBytes);
        return captured;
    }
    private static boolean inNearRange(BlockPos origin, net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform camera, float distance) {
        // A built section may still be cached outside the terrain renderer's draw distance.
        // Use its AABB, not its origin, and do not turn occlusion rejection into LOD ownership.
        float dx = sectionDistance(origin.getX() - camera.intX, camera.fracX);
        float dy = sectionDistance(origin.getY() - camera.intY, camera.fracY);
        float dz = sectionDistance(origin.getZ() - camera.intZ, camera.fracZ);
        //? if >=1.21.1 {
        return dx * dx + dz * dz < distance * distance && Math.abs(dy) < distance;
        //?} else {
        /*return org.embeddedt.embeddium.api.render.chunk.RenderSectionDistanceFilter.DEFAULT.isWithinDistance(dx, dy, dz, distance);
        *///?}
    }
    private static float sectionDistance(int min, float fraction) {
        //? if >=1.21.1 {
        int nearest = min > 1 ? min - 1 : min + 17 < 0 ? min + 17 : 0;
        //?} else {
        /*int nearest = min > 0 ? min : min + 16 < 0 ? min + 16 : 0;
        *///?}
        return nearest - fraction;
    }
    private static void release(Entry entry) {
        if (entry.future != null) retired.add(entry);
        else clearBuild(entry);
    }
    private static void clearBuild(Entry entry) {
        for (var mesh : entry.meshes) mesh.free(); entry.meshes.clear();
        cpuReserved -= entry.cpuReserved; gpuReserved -= entry.gpuReserved;
        entry.cpuReserved = entry.gpuReserved = 0;
        entry.gpuBytes = 0;
        entry.future = null; entry.built = null;
    }
    private static void clear() { for (var entry : entries.values()) release(entry); entries.clear(); chunks.clear(); templates.clear(); templatesDirty = false; residencyCursor = null; }
    static void close() { clear(); subscription = null; epoch = visible = vanilla = visibleSections = vanillaSections = 0; }
    static void reload() {
        residencyCursor = null;
        for (var item : entries.entrySet()) {
            var old = item.getValue(); release(old);
            item.setValue(old.curve != null ? new Entry(old.curve) : new Entry((SectionKey)item.getKey(), old.blocks));
        }
        templates.clear(); templatesDirty = false;
    }
    static Map<String, Object> diagnostics() {
        var out = new LinkedHashMap<String, Object>();
        out.put("trackCurves", entries.values().stream().filter(e -> e.curve != null).count()); out.put("visibleTracks", visible); out.put("vanillaTracks", vanilla);
        out.put("trackChunks", chunks.size()); out.put("visibleTrackSections", visibleSections); out.put("vanillaTrackSections", vanillaSections);
        out.put("trackBlocks", chunks.values().stream().mapToInt(c -> c.blocks().size()).sum()); out.put("trackUnsupportedBlocks", chunks.values().stream().mapToInt(TrackData.StraightChunk::unsupported).sum());
        out.put("trackCpuReserved", cpuReserved); out.put("trackGpuReserved", gpuReserved);
        if (PRESSURE_RESIDENCY) {
            out.put("trackSlept", slept); out.put("trackRestored", restored); out.put("trackResidencyChecked", residencyChecked);
            out.put("trackSleeping", entries.values().stream().filter(e -> e.sleeping).count());
        }
        out.put("trackMeshBytes", entries.values().stream().mapToInt(e -> e.gpuBytes).sum());
        out.put("trackReady", entries.values().stream().filter(e -> e.curve != null && e.ready).count());
        out.put("trackReadySections", entries.values().stream().filter(e -> e.curve == null && e.ready).count());
        out.put("visibleCoarseTracks", visibleCoarse); out.put("trackCoarseBytes", entries.values().stream().mapToInt(e -> e.coarseBytes).sum());
        out.put("trackTemplates", templates.size()); out.put("trackTemplateBytes", CREATE ? templates.values().stream().mapToInt(CreateTrackModels.Capture::bytes).sum() : 0);
        out.put("trackWaitingTemplates", waitingTemplates);
        out.put("trackMaxCaptureItemNanos", CREATE ? templates.values().stream().mapToLong(CreateTrackModels.Capture::maxItemNanos).max().orElse(0) : 0);
        out.put("trackBuildNanos", buildNanos); out.put("trackCaptureNanos", captureNanos); out.put("trackUploadNanos", uploadNanos); out.put("trackUploadBytes", uploads);
        for (var entry : entries.values()) if (entry.failure != null) { out.put("trackFailure", entry.failure); break; }
        return out;
    }
}
