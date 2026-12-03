package dev.voxydistant.client.objects;

import com.mojang.logging.LogUtils;
import dev.voxydistant.DebugLog;
import dev.voxydistant.compat.VoxyBridge;
import dev.voxydistant.compat.sable.ClientSableView;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.compat.sable.SableHandoff;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.QuaternionPoseTimeline;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.Function;

/** Client-owner scene, credited shape reception and Sable's shared vanilla draw gate. */
public final class SubLevelClient {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static final long RECEIVE_LIMIT = 64L << 20, GPU_LIMIT = 64L << 20;
    private static final Vector4f WHITE = new Vector4f(1);
    private static final Map<Integer, Vehicle> vehicles = new LinkedHashMap<>();
    private static final Map<Key, Resource> resources = new LinkedHashMap<>();
    private static final List<Resource> retired = new ArrayList<>(2);
    private static final Set<UUID> stage = new HashSet<>();
    private static final SableHandoff.Draws draws = new SableHandoff.Draws();
    private static long nextHistory = 1L << 52, nextRequest, reserved, gpu;
    private static int epoch, visible, vanilla;
    private static boolean handoffWarning;
    private SubLevelClient() {}

    private record Key(UUID id, int version) {
        static Key of(SubLevelData.Pose pose) { return new Key(pose.key().id(), pose.shapeVersion()); }
    }
    private static final class Vehicle {
        final long activeTick;
        final QuaternionPoseTimeline timeline = new QuaternionPoseTimeline();
        final SableHandoff.Ownership owner = new SableHandoff.Ownership(SubLevelClient::history);
        final Matrix4f root = new Matrix4f();
        long arrival;
        Vehicle(SubLevelData.Pose pose, long arrival) { activeTick = pose.tick(); timeline.add(pose); this.arrival = arrival; }
    }
    private static final class Resource {
        final Key key;
        long request, expected, receiveBytes, gpuBytes;
        SubLevelPackets.ShapeOffer offer;
        byte[] encoded;
        int offset;
        Future<SubLevelData.Shape> decode;
        SubLevelData.Shape shape;
        SubLevelMeshes meshes;
        String failure;
        Resource(Key key) { this.key = key; }
    }

    private static long history() { long key = nextHistory; nextHistory += 1024; return key; }
    static void reset(int value) { close(); epoch = value; }
    static void add(SubLevelPackets.Added add, long localTick) { vehicles.put(add.handle(), new Vehicle(add.pose(), localTick)); }
    static boolean pose(SubLevelPackets.PoseItem item, long localTick) {
        var vehicle = vehicles.get(item.handle());
        if (vehicle == null) return false;
        var previous = vehicle.timeline.latest();
        var update = vehicle.timeline.add(item.pose());
        if (update == QuaternionPoseTimeline.Update.OLD) return false;
        if (update == QuaternionPoseTimeline.Update.JUMP || previous.shapeVersion() != item.pose().shapeVersion()) vehicle.owner.reset();
        vehicle.arrival = localTick;
        return true;
    }
    static void remove(int handle) { vehicles.remove(handle); }
    static void resetHistory() { for (var vehicle : vehicles.values()) vehicle.owner.reset(); }

    static void offer(SubLevelPackets.ShapeOffer offer) {
        var resource = resources.get(new Key(offer.id(), offer.version()));
        if (resource == null || resource.request != offer.requestId() || resource.offer != null) return;
        resource.expected = 2L * offer.rawBytes() + offer.encodedBytes() + Math.min(SubLevelShapeCodec.MAX_BLOCKS, offer.rawBytes() / 4) * 96L;
        boolean accept = reserved + resource.expected <= RECEIVE_LIMIT;
        ObjectProtocol.sendToServer(new SubLevelPackets.ShapeCredit(epoch, offer.id(), offer.version(), offer.requestId(), accept));
        if (!accept) { resource.request = 0; if (resource.expected > RECEIVE_LIMIT) resource.failure = "receive-budget"; return; }
        resource.offer = offer; resource.receiveBytes = resource.expected; reserved += resource.receiveBytes;
        resource.encoded = new byte[offer.encodedBytes()];
    }

    static void unavailable(SubLevelPackets.ShapeUnavailable packet) {
        var resource = resources.get(new Key(packet.id(), packet.version()));
        if (resource == null || resource.request != packet.requestId()) return;
        resource.request = 0; resource.failure = packet.reason().name();
        if (resource.decode == null) { resource.encoded = null; reserved -= resource.receiveBytes; resource.receiveBytes = 0; }
    }

    static void chunk(SubLevelPackets.ShapeChunk chunk) {
        var resource = resources.get(new Key(chunk.id(), chunk.version()));
        if (resource == null || resource.request != chunk.requestId() || resource.offer == null
                || resource.failure != null || resource.decode != null || resource.shape != null) return;
        if (resource.encoded == null || chunk.offset() != resource.offset || chunk.bytes().length > resource.encoded.length - resource.offset) {
            DebugLog.warnObject(LOG, "Discarded out-of-order sublevel shape for {} in epoch {}", resource.key, epoch);
            resource.failure = "fragment-order";
            resource.encoded = null; resource.request = 0;
            reserved -= resource.receiveBytes; resource.receiveBytes = 0;
            var connection = Minecraft.getInstance().getConnection();
            if (connection != null && connection.getConnection().isConnected())
                ObjectProtocol.sendToServer(new SubLevelPackets.ShapeCredit(epoch, chunk.id(), chunk.version(), chunk.requestId(), false));
            return;
        }
        System.arraycopy(chunk.bytes(), 0, resource.encoded, resource.offset, chunk.bytes().length);
        resource.offset += chunk.bytes().length;
    }

    static void tick(boolean enabled) {
        if (!enabled) { clearResources(); clearDraws(); return; }
        var required = new LinkedHashSet<Key>();
        for (var vehicle : vehicles.values()) {
            var pose = vehicle.timeline.latest();
            if (pose.shapeVersion() != 0) required.add(Key.of(pose));
        }
        for (var it = resources.values().iterator(); it.hasNext();) {
            var resource = it.next();
            if (!required.contains(resource.key)) { release(resource); it.remove(); }
        }
        int pending = retired.size();
        for (var resource : resources.values()) {
            if (resource.decode == null && resource.encoded != null && resource.offset == resource.encoded.length) {
                var offer = resource.offer;
                var payload = new ColumnCodec.Encoded(offer.compressed(), offer.rawBytes(), resource.encoded);
                resource.decode = ObjectJobs.submit(() -> SubLevelShapeCodec.decode(offer.id(), offer.version(), payload, offer.blocks()));
            }
            if (resource.decode != null && resource.decode.isDone()) {
                resource.shape = decoded(resource); resource.decode = null; resource.encoded = null;
                long retained = resource.shape == null ? 0 : resource.offer.rawBytes() + 96L * (resource.shape.blocks().size()
                        + resource.shape.contraptions().stream().mapToInt(part -> part.blocks().size()).sum());
                reserved -= resource.receiveBytes - retained; resource.receiveBytes = retained;
            }
            if (resource.request != 0 && resource.shape == null && resource.failure == null) pending++;
        }
        for (var key : required) {
            if (pending >= 2) break;
            var resource = resources.computeIfAbsent(key, Resource::new);
            if (resource.request != 0 || resource.failure != null || reserved + (resource.expected == 0 ? 32L << 20 : resource.expected) > RECEIVE_LIMIT) continue;
            resource.request = nextRequest = Math.incrementExact(nextRequest);
            ObjectProtocol.sendToServer(new SubLevelPackets.ShapeRequest(epoch, key.id(), key.version(), resource.request));
            pending++;
        }
    }

    private static SubLevelData.Shape decoded(Resource resource) {
        try { return resource.decode.get(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            DebugLog.warnObject(LOG, "Sublevel decode interrupted for {}", resource.key, e);
        } catch (ExecutionException | RuntimeException e) {
            DebugLog.warnObject(LOG, "Sublevel decode failed for {}", resource.key, e instanceof ExecutionException ? e.getCause() : e);
        }
        resource.failure = "decode";
        return null;
    }
    static void drainRetired() {
        for (var it = retired.iterator(); it.hasNext();) {
            var resource = it.next();
            if (resource.decode.isDone()) { decoded(resource); reserved -= resource.receiveBytes; it.remove(); }
        }
    }

    static boolean render(AbstractRenderPipeline pipeline, Viewport<?> view, double displayTick, long localTick, List<DistantObjectRenderer.Instance> output, boolean allowCapture) {
        return render(pipeline, view, displayTick, localTick, output, allowCapture, SableBridge::client);
    }

    static boolean render(AbstractRenderPipeline pipeline, Viewport<?> view, double displayTick, long localTick, List<DistantObjectRenderer.Instance> output,
                          boolean allowCapture, Function<Object, ClientSableView> client) {
        if (vehicles.isEmpty()) return false;
        var mc = Minecraft.getInstance();
        ClientSableView sable;
        try { sable = client.apply(mc.level); }
        catch (RuntimeException | LinkageError e) { handoffFailed(e); return false; }
        if (sable == null) { clearDraws(); return false; }
        boolean captured = false;
        if (allowCapture) for (var resource : resources.values()) {
            if (resource.shape == null || resource.failure != null) continue;
            if (resource.meshes == null ? gpu + SubLevelMeshes.MAX_BYTES > GPU_LIMIT : resource.meshes.complete()) continue;
            captureMesh(resource, mc.level, pipeline); captured = true;
            break;
        }

        double depthFar = mc.gameRenderer.getDepthFar();
        int atlas = mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId();
        var anchor = new Vector3d();
        var rotation = new Quaternionf();
        int initialSize = output.size();
        for (var vehicle : vehicles.values()) {
            var current = vehicle.timeline.latest();
            if (displayTick < vehicle.activeTick || localTick - vehicle.arrival > (current.dormant() ? 400 : 100)) continue;
            var pose = vehicle.timeline.sample(current.dormant() ? Math.min(displayTick, current.tick()) : displayTick);
            UUID id = current.key().id();
            double x = pose.x() - view.cameraX, y = pose.y() - view.cameraY, z = pose.z() - view.cameraZ;
            SableHandoff.Owner owner;
            try { owner = SableHandoff.inspect(sable, id, x*x + y*y + z*z, depthFar); }
            catch (RuntimeException | LinkageError e) {
                handoffFailed(e);
                output.subList(initialSize, output.size()).clear();
                return captured;
            }
            if (SableBridge.clientFailed()) {
                clearDraws();
                output.subList(initialSize, output.size()).clear();
                return captured;
            }
            vehicle.owner.update(owner.vanilla());
            if (owner.vanilla()) { vanilla++; continue; }
            var resource = resources.get(Key.of(current));
            if (resource == null || resource.meshes == null || !resource.meshes.complete() || resource.meshes.meshes().isEmpty()) continue;
            if (!view.frustum.testSphere((float) x, (float) y, (float) z, Math.max(pose.boundingRadius(), current.boundingRadius()))) continue;
            var shape = resource.shape;
            SubLevelData.anchorWorld(pose.x(), pose.y(), pose.z(), pose.qx(), pose.qy(), pose.qz(), pose.qw(), pose.rx(), pose.ry(), pose.rz(),
                    shape.originX(), shape.originY(), shape.originZ(), anchor);
            vehicle.root.identity().rotate(rotation.set(pose.qx(), pose.qy(), pose.qz(), pose.qw()).normalize());
            int before = output.size(), part = 0;
            for (var mesh : resource.meshes.meshes())
                output.add(new DistantObjectRenderer.Instance(mesh, anchor.x, anchor.y, anchor.z, vehicle.root, WHITE, atlas, 0, 1, 10000, vehicle.owner.history() + part++));
            var decision = owner.decide(output.size() > before);
            if (decision.lodRendered()) visible++;
            if (decision.suppressVanilla()) stage.add(id);
        }
        return captured;
    }

    private static void captureMesh(Resource resource, ClientLevel level, AbstractRenderPipeline pipeline) {
        try {
            if (resource.meshes == null) {
                resource.meshes = new SubLevelMeshes(resource.shape, level.dimensionType().hasSkyLight());
                resource.gpuBytes = SubLevelMeshes.MAX_BYTES; gpu += resource.gpuBytes;
            }
            resource.meshes.step(VirtualShapeLevel.of(level), pipeline);
            resource.failure = resource.meshes.failure();
            if (resource.meshes.complete() || resource.failure != null) {
                int bytes = resource.meshes.bytes(); gpu -= resource.gpuBytes - bytes; resource.gpuBytes = bytes;
            }
        } catch (RuntimeException | LinkageError e) {
            DebugLog.warnObject(LOG, "Sublevel mesh failed for {}", resource.key, e);
            if (resource.meshes != null) resource.meshes.close();
            resource.failure = "mesh-error";
            gpu -= resource.gpuBytes; resource.gpuBytes = 0;
        }
    }

    static void beginFrame() { stage.clear(); visible = vanilla = 0; }
    static void submitted(long tick) { draws.publish(stage, tick); }
    static void clearDraws() { beginFrame(); draws.clear(); }
    public static boolean isVanillaRenderDataSuppressed(Object renderData, RenderType layer) {
        return isVanillaRenderDataSuppressed(renderData, layer, SableBridge::renderDataId);
    }

    static boolean isVanillaRenderDataSuppressed(Object renderData, RenderType layer, Function<Object, UUID> resolveId) {
        return (layer == RenderType.solid() || layer == RenderType.cutout() || layer == RenderType.cutoutMipped())
                && isVanillaRenderDataSuppressed(renderData, resolveId);
    }

    public static boolean isVanillaRenderDataSuppressed(Object renderData) {
        return isVanillaRenderDataSuppressed(renderData, SableBridge::renderDataId);
    }

    private static boolean isVanillaRenderDataSuppressed(Object renderData, Function<Object, UUID> resolveId) {
        if (draws.empty()) return false;
        try {
            long tick = ObjectClient.localTick();
            if (!VoxyBridge.enabled() || !draws.fresh(tick)) { draws.clear(); return false; }
            var id = resolveId.apply(renderData);
            if (SableBridge.clientFailed()) { clearDraws(); return false; }
            return draws.contains(id, tick);
        } catch (RuntimeException | LinkageError e) {
            handoffFailed(e);
            return false;
        }
    }

    private static void handoffFailed(Throwable e) {
        clearDraws();
        if (!handoffWarning) {
            handoffWarning = true;
            LOG.warn("Sable LOD render handoff failed", e);
        }
    }

    static void reload() {
        clearDraws(); SubLevelMeshes.reload(); resetHistory();
        for (var resource : resources.values()) if (resource.meshes != null) {
            resource.meshes.close(); resource.meshes = null; resource.failure = null; resource.gpuBytes = 0;
        }
        gpu = 0;
    }
    private static void release(Resource resource) {
        var connection = Minecraft.getInstance().getConnection();
        if (epoch != 0 && resource.request != 0 && resource.shape == null && connection != null && connection.getConnection().isConnected())
            ObjectProtocol.sendToServer(new SubLevelPackets.ShapeCredit(epoch, resource.key.id(), resource.key.version(), resource.request, false));
        if (resource.meshes != null) resource.meshes.close();
        gpu -= resource.gpuBytes;
        if (resource.decode == null) reserved -= resource.receiveBytes;
        else retired.add(resource);
    }
    private static void clearResources() { for (var resource : resources.values()) release(resource); resources.clear(); }
    static void close() { clearDraws(); epoch = 0; clearResources(); vehicles.clear(); VirtualShapeLevel.clearCache(); }
    static Map<String, Object> diagnostics(long tick) {
        int dormant = 0, stale = 0;
        for (var vehicle : vehicles.values()) {
            boolean sleeping = vehicle.timeline.latest().dormant();
            if (sleeping) dormant++;
            if (tick - vehicle.arrival > (sleeping ? 400 : 100)) stale++;
        }
        return Map.of("subLevels", vehicles.size(), "visibleSubLevels", visible, "vanillaSubLevels", vanilla, "dormantSubLevels", dormant,
                "staleSubLevels", stale, "subLevelReceiveBytes", reserved, "subLevelGpuBytes", gpu,
                "subLevelFailed", resources.values().stream().filter(resource -> resource.failure != null).count());
    }
}
