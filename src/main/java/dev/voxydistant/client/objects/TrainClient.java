package dev.voxydistant.client.objects;

import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.objects.TrainPackets;
import dev.voxydistant.objects.TrainShapeCodec;
import dev.voxydistant.objects.create.CarriageData;
import dev.voxydistant.data.ColumnCodec;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraftforge.fml.ModList;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import java.util.*;
import java.util.concurrent.*;

/** The train part of the object scene. Network offers/chunks arrive through ObjectClient's bounded inbox. */
final class TrainClient {
    private static final long RECEIVE_LIMIT = 64L << 20, GPU_LIMIT = 64L << 20;
    private static final Vector4f WHITE = new Vector4f(1);
    private static final boolean CREATE = ModList.get().isLoaded("create");
    private record ShapeKey(CarriageData.CarriageKey key, int version) {}
    private static final class Train {
        CarriageData.Pose state;
        final PoseTimeline poses = new PoseTimeline();
        final long activeTick;
        long history, arrival;
        boolean vanilla;
        Train(CarriageData.Pose pose, long tick) { this.state = pose; this.activeTick = pose.tick(); this.arrival = tick; this.poses.add(sample(pose)); this.history = reserveHistory(); }
    }
    private static final class Resource {
        final ShapeKey key;
        boolean requested;
        long requestId;
        TrainPackets.ShapeOffer offer;
        byte[] encoded;
        int offset;
        long reserved, expectedBytes;
        Future<TrainMeshes.ShapeView> decode;
        TrainMeshes.ShapeView shape;
        TrainMeshes meshes;
        String failure;
        long gpuReserved;
        Resource(ShapeKey key) { this.key = key; }
    }
    private static final Map<Integer, Train> trains = new LinkedHashMap<>();
    private static final Map<ShapeKey, Resource> resources = new LinkedHashMap<>();
    private static final ArrayList<Resource> retiredDecodes = new ArrayList<>(2);
    private static ThreadPoolExecutor worker;
    private static int epoch, visible, vanilla;
    private static long reservation, gpuReservation, nextRequestId, historyKey = 1L << 48;
    private TrainClient() {}
    private static long reserveHistory() { historyKey += 1024; return historyKey; }
    private static PoseTimeline.Sample sample(CarriageData.Pose pose) {
        return new PoseTimeline.Sample(pose.tick(), pose.tick(), pose.x(), pose.y(), pose.z(), pose.yaw(), pose.yaw(), pose.pitch(), 0);
    }
    static void reset(int nextEpoch) { close(); epoch = nextEpoch; }
    static void add(TrainPackets.Added add, long tick) { trains.put(add.handle(), new Train(add.pose(), tick)); }
    static void pose(TrainPackets.PoseItem update, long tick) {
        var train = trains.get(update.handle());
        if (train == null) return;
        if (!train.state.key().equals(update.pose().key()) || train.state.entityId() != update.pose().entityId()
                || !Objects.equals(train.state.entityUuid(), update.pose().entityUuid()))
            throw new IllegalArgumentException("Train pose changed its identity");
        var previous = train.poses.latest(); var pose = sample(update.pose());
        if (!train.poses.add(pose)) return;
        double dx = pose.x() - previous.x(), dy = pose.y() - previous.y(), dz = pose.z() - previous.z();
        if (dx*dx + dy*dy + dz*dz > 256 || train.state.shapeVersion() != update.pose().shapeVersion()) train.history = reserveHistory();
        train.state = update.pose(); train.arrival = tick;
    }
    static void remove(int handle) { trains.remove(handle); }
    static boolean contains(int handle) { return trains.containsKey(handle); }
    static int size() { return trains.size(); }
    static int visible() { return visible; }
    static int vanilla() { return vanilla; }
    static void resetHistory() { for (var train : trains.values()) train.history = reserveHistory(); }

    static void offer(TrainPackets.ShapeOffer offer) {
        var resource = resources.get(new ShapeKey(offer.key(), offer.version()));
        if (resource == null || !resource.requested || resource.requestId != offer.requestId() || resource.offer != null) return;
        long bytes = 2L * offer.rawBytes() + offer.encodedBytes() + offer.blocks() * 96L;
        resource.expectedBytes = bytes;
        boolean accept = reservation + bytes <= RECEIVE_LIMIT;
        ObjectProtocol.CHANNEL.sendToServer(new TrainPackets.ShapeCredit(epoch, offer.key(), offer.version(), offer.requestId(), accept));
        if (!accept) { resource.requested = false; if (bytes > RECEIVE_LIMIT) resource.failure = "receive-budget"; return; }
        resource.offer = offer; resource.reserved = bytes; reservation += bytes;
        resource.encoded = new byte[offer.encodedBytes()];
    }
    static void unavailable(TrainPackets.ShapeUnavailable unavailable) {
        var resource = resources.get(new ShapeKey(unavailable.key(), unavailable.version()));
        if (resource != null && resource.requestId == unavailable.requestId()) { resource.failure = unavailable.reason().name(); resource.requested = false; }
    }
    static void chunk(TrainPackets.ShapeChunk chunk) {
        var resource = resources.get(new ShapeKey(chunk.key(), chunk.version()));
        if (resource == null || resource.requestId != chunk.requestId() || resource.offer == null) return;
        if (resource.encoded == null || chunk.offset() != resource.offset || resource.offset + chunk.bytes().length > resource.encoded.length)
            throw new IllegalArgumentException("Train shape fragment is out of order");
        System.arraycopy(chunk.bytes(), 0, resource.encoded, resource.offset, chunk.bytes().length); resource.offset += chunk.bytes().length;
        if (resource.offset != resource.encoded.length) return;
        if (worker == null) worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2), r -> {
            var thread = new Thread(r, "Voxy Distant objects"); thread.setDaemon(true); thread.setPriority(Thread.MIN_PRIORITY); return thread;
        });
        var offer = resource.offer;
        var payload = new ColumnCodec.Encoded(offer.compressed(), offer.rawBytes(), resource.encoded);
        resource.decode = worker.submit(() -> new TrainMeshes.ShapeView(TrainShapeCodec.decode(resource.key.key, resource.key.version, payload, offer.blocks(), offer.unsupportedDataBlocks())));
    }

    static void tick(boolean enabled) {
        drainRetired();
        if (!enabled) { clearResources(); return; }
        var used = new HashSet<ShapeKey>();
        for (var train : trains.values()) if (train.state.shapeVersion() > 0)
            used.add(new ShapeKey(train.state.key().carriage(), train.state.shapeVersion()));
        for (var iterator = resources.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            if (!used.contains(entry.getKey())) { release(entry.getValue()); iterator.remove(); }
        }
        int pending = retiredDecodes.size();
        for (var resource : resources.values()) {
            if (resource.decode != null && resource.decode.isDone()) {
                resource.shape = decoded(resource);
                resource.decode = null; resource.encoded = null;
                long retained = resource.offer.blocks() * 96L;
                reservation -= resource.reserved - retained; resource.reserved = retained;
            }
            if (resource.requested && resource.shape == null) pending++;
        }
        for (var key : used) {
            var resource = resources.computeIfAbsent(key, Resource::new);
            if (pending >= 2) break;
            if (resource.requested || resource.failure != null || reservation + (resource.expectedBytes == 0 ? 32L << 20 : resource.expectedBytes) > RECEIVE_LIMIT) continue;
            resource.requestId = nextRequestId = Math.incrementExact(nextRequestId);
            ObjectProtocol.CHANNEL.sendToServer(new TrainPackets.ShapeRequest(epoch, key.key, key.version, resource.requestId));
            resource.requested = true; pending++;
        }
    }
    static void drainRetired() {
        for (var iterator = retiredDecodes.iterator(); iterator.hasNext();) {
            var resource = iterator.next();
            if (!resource.decode.isDone()) continue;
            decoded(resource); reservation -= resource.reserved; iterator.remove();
        }
    }

    private static TrainMeshes.ShapeView decoded(Resource resource) {
        try { return resource.decode.get(); } // Caller has checked completion; never waits for worker progress.
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Object decode interrupted", e); }
        catch (ExecutionException e) { throw new IllegalStateException("Object decode failed", e.getCause()); }
    }

    static void render(Viewport<?> view, double displayTick, long localTick, List<DistantObjectRenderer.Instance> output) {
        visible = vanilla = 0;
        if (trains.isEmpty()) return;
        for (var resource : resources.values()) if (resource.shape != null && resource.failure == null) {
            if (resource.meshes == null) {
                if (gpuReservation + TrainMeshes.MAX_BYTES > GPU_LIMIT) continue;
                resource.gpuReserved = TrainMeshes.MAX_BYTES; gpuReservation += resource.gpuReserved;
                resource.meshes = new TrainMeshes(resource.shape);
            }
            if (!resource.meshes.complete()) {
                resource.meshes.step(); resource.failure = resource.meshes.failure();
                if (resource.meshes.complete() || resource.failure != null) {
                    long retained = resource.meshes.bytes();
                    gpuReservation -= resource.gpuReserved - retained; resource.gpuReserved = retained;
                }
                break; // One owner-model capture/upload job per frame, shared across all carriages.
            }
        }
        var mc = Minecraft.getInstance(); var camera = mc.gameRenderer.getMainCamera().getPosition();
        int atlas = mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId();
        for (var train : trains.values()) {
            if (displayTick < train.activeTick || localTick - train.arrival > 100) continue;
            var entity = train.state.entityId() < 0 ? null : mc.level.getEntity(train.state.entityId());
            boolean owned = entity != null && entity.getUUID().equals(train.state.entityUuid()) && CREATE
                    && dev.voxydistant.compat.create.CreateClient.ready(entity)
                    && mc.getEntityRenderDispatcher().shouldRender(entity, mc.levelRenderer.getFrustum(), camera.x, camera.y, camera.z)
                    && (mc.level.isOutsideBuildHeight(entity.blockPosition().getY()) || mc.levelRenderer.isChunkCompiled(entity.blockPosition()));
            if (owned) { train.vanilla = true; vanilla++; continue; }
            if (train.vanilla) { train.vanilla = false; train.history = reserveHistory(); }
            var resource = resources.get(new ShapeKey(train.state.key().carriage(), train.state.shapeVersion()));
            if (resource == null || resource.meshes == null || !resource.meshes.complete() || resource.meshes.meshes().isEmpty() || resource.failure != null) continue;
            // Portal clipping needs per-block geometry ranges; never draw a full duplicated carriage in both dimensions.
            if (train.state.cutoffMin() != Integer.MIN_VALUE || train.state.cutoffMax() != Integer.MAX_VALUE) continue;
            var pose = train.poses.sample(displayTick);
            float x = (float)(pose.x() - view.cameraX), y = (float)(pose.y() - view.cameraY), z = (float)(pose.z() - view.cameraZ);
            float radius = resource.meshes.radius();
            if (!view.frustum.testSphere(x, y, z, radius)) continue;
            var root = new Matrix4f().translation(0, .5f, 0).rotateY((float)Math.toRadians(pose.bodyYaw()))
                    .rotateZ((float)Math.toRadians(pose.pitch())).rotateY((float)Math.toRadians(train.state.initialYaw())).translate(-.5f, -.5f, -.5f);
            int part = 0;
            for (var mesh : resource.meshes.meshes()) output.add(new DistantObjectRenderer.Instance(mesh, pose.x(), pose.y(), pose.z(), root, WHITE, atlas, 0, 1, 10000, train.history + part++));
            visible++;
        }
    }
    static void reload() {
        for (var resource : resources.values()) {
            if (resource.meshes != null) { resource.meshes.close(); resource.meshes = null; resource.failure = null; }
            gpuReservation -= resource.gpuReserved; resource.gpuReserved = 0;
        }
        for (var train : trains.values()) train.history = reserveHistory();
    }
    private static void release(Resource resource) {
        var connection = Minecraft.getInstance().getConnection();
        if (epoch != 0 && resource.requested && resource.shape == null && connection != null && connection.getConnection().isConnected())
            ObjectProtocol.CHANNEL.sendToServer(new TrainPackets.ShapeCredit(epoch, resource.key.key, resource.key.version, resource.requestId, false));
        if (resource.meshes != null) resource.meshes.close();
        gpuReservation -= resource.gpuReserved;
        if (resource.decode != null) retiredDecodes.add(resource);
        else reservation -= resource.reserved;
    }
    private static void clearResources() { for (var resource : resources.values()) release(resource); resources.clear(); }
    static void close() { epoch = 0; clearResources(); trains.clear(); visible = vanilla = 0; }
    static Map<String, Object> diagnostics() {
        var out = new LinkedHashMap<String, Object>();
        out.put("trains", trains.size()); out.put("visibleTrains", visible); out.put("vanillaTrains", vanilla);
        out.put("trainReservedBytes", reservation); out.put("trainResources", resources.size());
        out.put("trainGpuReservedBytes", gpuReservation);
        int meshBytes = 0, unsupported = 0, culledFaces = 0, ready = 0, lastUpload = 0;
        long capture = 0, maxItem = 0, steps = 0, totalCapture = 0;
        for (var resource : resources.values()) {
            if (resource.meshes != null) {
                meshBytes += resource.meshes.bytes(); unsupported += resource.meshes.unsupported(); culledFaces += resource.meshes.culledFaces();
                if (resource.meshes.complete()) ready++;
                capture = Math.max(capture, resource.meshes.lastStepNanos()); maxItem = Math.max(maxItem, resource.meshes.maxItemNanos());
                steps += resource.meshes.steps(); totalCapture += resource.meshes.totalStepNanos(); lastUpload = Math.max(lastUpload, resource.meshes.lastUploadBytes());
            }
            if (resource.failure != null) out.put("trainFailure", resource.failure);
        }
        out.put("trainMeshBytes", meshBytes); out.put("trainUnsupported", unsupported); out.put("trainCulledFaces", culledFaces);
        out.put("trainReadyShapes", ready); out.put("trainCaptureNanos", capture); out.put("trainMaxItemNanos", maxItem);
        out.put("trainCaptureSteps", steps); out.put("trainCaptureTotalNanos", totalCapture); out.put("trainLastUploadBytes", lastUpload);
        return out;
    }
}
