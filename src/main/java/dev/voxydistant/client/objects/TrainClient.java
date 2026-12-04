package dev.voxydistant.client.objects;

import dev.voxydistant.DebugLog;
import dev.voxydistant.compat.create.CreateClient;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.objects.TrainPackets;
import dev.voxydistant.objects.TrainShapeCodec;
import dev.voxydistant.objects.create.CarriageData;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.api.client.BogeyModels;
import dev.voxydistant.api.client.BogeyModel;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import java.util.*;
import java.util.concurrent.*;

/** The train part of the object scene. Network offers/chunks arrive through ObjectClient's bounded inbox. */
final class TrainClient {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final long RECEIVE_LIMIT = 64L << 20, GPU_LIMIT = 64L << 20;
    private static final long BOGEY_GPU_LIMIT = 16L << 20;
    private static final Vector4f WHITE = new Vector4f(1);
    private static final boolean CREATE = dev.voxydistant.platform.Platform.isLoaded("create");
    private static boolean createWarning;
    private record ShapeKey(CarriageData.CarriageKey key, int version) {}
    private static final class Train {
        CarriageData.Pose state;
        final PoseTimeline poses = new PoseTimeline();
        final PoseTimeline[] bogeyAngles = {new PoseTimeline(), new PoseTimeline()};
        final double[] wheelPhase = new double[2];
        final BogeyModels.Entry[] models = new BogeyModels.Entry[2];
        PoseTimeline.Sample lastDraw;
        PoseTimeline.Sample anchor;
        final Matrix4f root = new Matrix4f();
        final Vector3f passengerPosition = new Vector3f();
        final BogeyDraw[] bogeyDraws = new BogeyDraw[2];
        boolean vanillaChild, drawable, realtime;
        final long activeTick;
        long history, arrival;
        boolean vanilla;
        ShapeKey selected;
        Train(CarriageData.Pose pose, long tick) { this.state = pose; this.activeTick = pose.tick(); this.arrival = tick; this.poses.add(sample(pose)); this.history = reserveHistory(); this.bogeys(pose); }
        ShapeKey target() {
            return state.shapeVersion() == 0 ? null : new ShapeKey(state.key().carriage(), state.shapeVersion());
        }
        Resource selectShape() {
            var target = target();
            var next = ShapeVersions.select(resources, target, selected, Resource::ready, Resource::hasGeometry);
            if (!Objects.equals(selected, next)) { selected = next; history = reserveHistory(); lastDraw = null; }
            // A complete empty carriage can still render the separate animated bogeys.
            var resource = resources.get(selected != null ? selected : target);
            return resource != null && resource.ready() ? resource : null;
        }
        void bogeys(CarriageData.Pose pose) {
            for (int i = 0; i < pose.bogeys().size(); i++) {
                var bogey = pose.bogeys().get(i);
                this.models[i] = BogeyModels.find(bogey.type(), bogey.style(), bogey.size());
                this.bogeyAngles[i].add(new PoseTimeline.Sample(pose.tick(), pose.tick(), 0, 0, 0, bogey.yaw(), 0, bogey.pitch(), 0));
            }
        }
    }
    private static final class BogeyDraw {
        final BogeyMeshes asset;
        final Matrix4f root = new Matrix4f();
        final BogeyModel.Pose workspace;
        final Matrix4fc[][] palettes;
        final float[][] uvOffsets;
        BogeyDraw(BogeyMeshes asset) {
            this.asset = asset; workspace = asset.model.createPose();
            palettes = new Matrix4fc[asset.meshes().size()][];
            uvOffsets = new float[palettes.length][];
        }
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
        boolean ready() { return meshes != null && meshes.complete() && failure == null; }
        boolean hasGeometry() { return !meshes.meshes().isEmpty(); }
    }
    private static final Map<Integer, Train> trains = new LinkedHashMap<>();
    private static final Map<ShapeKey, Resource> resources = new LinkedHashMap<>();
    private static final ArrayList<Resource> retiredDecodes = new ArrayList<>(2);
    private static final Map<BogeyModels.Entry, BogeyMeshes> bogeyMeshes = new LinkedHashMap<>();
    private static long bogeyReservation;
    private static int epoch, visible, vanilla, visibleBogeys, unsupportedBogeys, fallbackBogeys;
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
        if (!train.state.key().equals(update.pose().key())) {
            DebugLog.warnObject(LOG, "Discarded train pose changing identity for handle {} in epoch {}", update.handle(), epoch);
            return;
        }
        var previous = train.poses.latest(); var pose = sample(update.pose());
        if (!train.poses.add(pose)) return;
        if (bogeysChanged(train.state, update.pose())) {
            for (var angles : train.bogeyAngles) angles.reset();
            Arrays.fill(train.wheelPhase, 0); train.lastDraw = null; train.history = reserveHistory();
        }
        train.bogeys(update.pose());
        double dx = pose.x() - previous.x(), dy = pose.y() - previous.y(), dz = pose.z() - previous.z();
        if (dx*dx + dy*dy + dz*dz > 256 || (train.state.shapeVersion() != 0 && update.pose().shapeVersion() == 0)
                || train.state.initialYaw() != update.pose().initialYaw()
                || train.state.cutoffMin() != update.pose().cutoffMin() || train.state.cutoffMax() != update.pose().cutoffMax()
                || train.state.entityId() != update.pose().entityId() || !Objects.equals(train.state.entityUuid(), update.pose().entityUuid())) { train.history = reserveHistory(); train.lastDraw = null; }
        train.state = update.pose(); train.arrival = tick;
        if (train.state.shapeVersion() == 0) train.selected = null;
    }
    static void remove(int handle) { trains.remove(handle); }
    static boolean contains(int handle) { return trains.containsKey(handle); }
    static int size() { return trains.size(); }
    static int visible() { return visible; }
    static int vanilla() { return vanilla; }
    static List<Map<String, Object>> parents() {
        var parents = new ArrayList<Map<String, Object>>(trains.size());
        for (var entry : trains.entrySet()) {
            var train = entry.getValue();
            parents.add(Map.of("handle", entry.getKey(), "key", train.state.key().toString(), "entityId", train.state.entityId(),
                    "realtime", train.realtime, "drawable", train.drawable, "shapeVersion", train.state.shapeVersion()));
        }
        return parents;
    }
    static void beginFrame() { for (var train : trains.values()) { train.vanillaChild = false; train.drawable = false; train.anchor = null; } }
    static void need(int handle, boolean vanillaChild) {
        var train = trains.get(handle);
        if (train != null) train.vanillaChild |= vanillaChild;
    }
    static long parentHistory(int handle) { return trains.get(handle).history; }
    static PoseTimeline.Sample passenger(int handle, PoseTimeline.Sample local) {
        var train = trains.get(handle);
        if (train == null || !train.drawable || train.anchor == null) return null;
        var position = train.root.transformPosition((float)local.x(), (float)local.y(), (float)local.z(), train.passengerPosition);
        return new PoseTimeline.Sample(local.sequence(), local.tick(), train.anchor.x() + position.x, train.anchor.y() + position.y + local.worldYOffset(), train.anchor.z() + position.z,
                local.bodyYaw() + train.anchor.bodyYaw(), local.headYaw() + train.anchor.bodyYaw(), local.pitch(), local.flags());
    }
    static void resetHistory() { for (var train : trains.values()) { train.history = reserveHistory(); train.lastDraw = null; } }
    private static boolean bogeysChanged(CarriageData.Pose old, CarriageData.Pose next) {
        if (old.bogeySpacing() != next.bogeySpacing() || old.bogeys().size() != next.bogeys().size()) return true;
        for (int i = 0; i < old.bogeys().size(); i++) {
            var a = old.bogeys().get(i); var b = next.bogeys().get(i);
            if (!a.type().equals(b.type()) || !a.style().equals(b.style()) || !a.size().equals(b.size()) || a.upsideDown() != b.upsideDown() || a.wheelRadius() != b.wheelRadius()) return true;
        }
        return false;
    }

    static void offer(TrainPackets.ShapeOffer offer) {
        var resource = resources.get(new ShapeKey(offer.key(), offer.version()));
        if (resource == null || !resource.requested || resource.requestId != offer.requestId() || resource.offer != null) return;
        long bytes = 2L * offer.rawBytes() + offer.encodedBytes() + offer.blocks() * 96L;
        resource.expectedBytes = bytes;
        if (bytes <= RECEIVE_LIMIT && reservation + bytes > RECEIVE_LIMIT) reclaimReceive(bytes, targets());
        boolean accept = reservation + bytes <= RECEIVE_LIMIT;
        ObjectProtocol.sendToServer(new TrainPackets.ShapeCredit(epoch, offer.key(), offer.version(), offer.requestId(), accept));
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
        if (resource == null || resource.requestId != chunk.requestId() || resource.offer == null
                || resource.failure != null || resource.decode != null || resource.shape != null) return;
        if (resource.encoded == null || chunk.offset() != resource.offset || chunk.bytes().length > resource.encoded.length - resource.offset) {
            DebugLog.warnObject(LOG, "Discarded out-of-order train shape for {} in epoch {}", resource.key, epoch);
            resource.failure = "fragment-order";
            resource.encoded = null; resource.requested = false;
            reservation -= resource.reserved; resource.reserved = 0;
            var connection = Minecraft.getInstance().getConnection();
            if (connection != null && connection.getConnection().isConnected())
                ObjectProtocol.sendToServer(new TrainPackets.ShapeCredit(epoch, chunk.key(), chunk.version(), chunk.requestId(), false));
            return;
        }
        System.arraycopy(chunk.bytes(), 0, resource.encoded, resource.offset, chunk.bytes().length); resource.offset += chunk.bytes().length;
    }

    static void tick(boolean enabled) {
        drainRetired();
        if (!enabled) {
            for (var train : trains.values()) train.selected = null;
            clearResources(); clearBogeyMeshes(); visible = vanilla = visibleBogeys = unsupportedBogeys = fallbackBogeys = 0; return;
        }
        var usedBogeys = new HashSet<BogeyModels.Entry>();
        for (var train : trains.values()) for (int i = 0; i < train.state.bogeys().size(); i++) usedBogeys.add(train.models[i]);
        for (var iterator = bogeyMeshes.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            if (!usedBogeys.contains(entry.getKey())) {
                var asset = entry.getValue();
                bogeyReservation -= asset.complete() || asset.failure() != null ? asset.bytes() : BogeyMeshes.MAX_BYTES;
                asset.close(); iterator.remove();
            }
        }
        var targets = targets();
        var used = new HashSet<>(targets);
        for (var train : trains.values()) if (train.selected != null) used.add(train.selected);
        for (var iterator = resources.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            if (!used.contains(entry.getKey())) { release(entry.getValue(), false); iterator.remove(); }
        }
        int pending = retiredDecodes.size();
        for (var resource : resources.values()) {
            if (resource.decode == null && resource.encoded != null && resource.offset == resource.encoded.length) {
                var offer = resource.offer;
                var payload = new ColumnCodec.Encoded(offer.compressed(), offer.rawBytes(), resource.encoded);
                resource.decode = ObjectJobs.submit(() -> new TrainMeshes.ShapeView(TrainShapeCodec.decode(resource.key.key, resource.key.version, payload, offer.blocks(), offer.unsupportedDataBlocks())));
            }
            if (resource.decode != null && resource.decode.isDone()) {
                resource.shape = decoded(resource);
                resource.decode = null; resource.encoded = null;
                long retained = resource.shape == null ? 0 : resource.offer.blocks() * 96L;
                reservation -= resource.reserved - retained; resource.reserved = retained;
            }
            if (resource.requested && resource.shape == null && resource.failure == null) pending++;
        }
        for (var key : targets) {
            if (pending >= 2) break;
            var resource = resources.computeIfAbsent(key, Resource::new);
            if (resource.requested || resource.failure != null) continue;
            long bytes = resource.expectedBytes == 0 ? 32L << 20 : resource.expectedBytes;
            if (reservation + bytes > RECEIVE_LIMIT) reclaimReceive(bytes, targets);
            if (reservation + bytes > RECEIVE_LIMIT) continue;
            resource.requestId = nextRequestId = Math.incrementExact(nextRequestId);
            ObjectProtocol.sendToServer(new TrainPackets.ShapeRequest(epoch, key.key, key.version, resource.requestId));
            resource.requested = true; pending++;
        }
    }
    private static Set<ShapeKey> targets() {
        var targets = new LinkedHashSet<ShapeKey>();
        for (var train : trains.values()) {
            var target = train.target();
            if (target != null) targets.add(target);
        }
        return targets;
    }
    private static void reclaimReceive(long bytes, Set<ShapeKey> targets) {
        ShapeVersions.reclaim(resources, targets, reservation + bytes - RECEIVE_LIMIT,
                resource -> resource.ready() ? resource.reserved : 0, resource -> release(resource, false));
    }
    static void drainRetired() {
        for (var iterator = retiredDecodes.iterator(); iterator.hasNext();) {
            var resource = iterator.next();
            if (!resource.decode.isDone()) continue;
            iterator.remove(); reservation -= resource.reserved;
            decoded(resource);
        }
    }

    private static TrainMeshes.ShapeView decoded(Resource resource) {
        try { return resource.decode.get(); } // Caller has checked completion; never waits for worker progress.
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            DebugLog.warnObject(LOG, "Train decode interrupted for {}", resource.key, e);
        } catch (ExecutionException | RuntimeException e) {
            DebugLog.warnObject(LOG, "Train decode failed for {}", resource.key, e instanceof ExecutionException ? e.getCause() : e);
        }
        resource.failure = "decode";
        resource.requested = false;
        return null;
    }

    static boolean render(Viewport<?> view, ObjectFrustum frustum, double displayTick, long localTick, List<DistantObjectRenderer.Instance> output, boolean allowCapture) {
        visible = vanilla = visibleBogeys = unsupportedBogeys = fallbackBogeys = 0;
        if (trains.isEmpty()) return false;
        boolean captured = false;
        var candidate = allowCapture ? captureCandidate() : null;
        if (candidate != null) {
            var resource = candidate;
            try {
                if (resource.meshes == null) {
                    resource.meshes = new TrainMeshes(resource.shape);
                    resource.gpuReserved = TrainMeshes.MAX_BYTES; gpuReservation += resource.gpuReserved;
                }
                resource.meshes.step(); resource.failure = resource.meshes.failure();
                if (resource.meshes.complete() || resource.failure != null) {
                    long retained = resource.meshes.bytes();
                    gpuReservation -= resource.gpuReserved - retained; resource.gpuReserved = retained;
                }
            } catch (RuntimeException | LinkageError e) {
                DebugLog.warnObject(LOG, "Train mesh failed for {}", resource.key, e);
                if (resource.meshes != null) resource.meshes.close();
                resource.failure = "mesh-error";
                gpuReservation -= resource.gpuReserved; resource.gpuReserved = 0;
            }
            captured = true;
        }
        var mc = Minecraft.getInstance(); var camera = mc.gameRenderer.getMainCamera().getPosition();
        int atlas = mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId();
        for (var train : trains.values()) {
            var resource = train.selectShape();
            if (displayTick < train.activeTick || localTick - train.arrival > 100) continue;
            var entity = train.state.entityId() < 0 ? null : mc.level.getEntity(train.state.entityId());
            boolean tracked = false;
            if (CREATE && entity != null && entity.getUUID().equals(train.state.entityUuid())) {
                try { tracked = CreateClient.ready(entity); }
                catch (RuntimeException | LinkageError e) { warnCreate(e); }
            }
            boolean owned = tracked
                    && (mc.getEntityRenderDispatcher().shouldRender(entity, mc.levelRenderer.getFrustum(), camera.x, camera.y, camera.z) || entity.hasIndirectPassenger(mc.player))
                    && (mc.level.isOutsideBuildHeight(entity.blockPosition().getY()) || mc.levelRenderer.isSectionCompiled(entity.blockPosition()));
            boolean realtime = tracked && (owned || train.vanillaChild);
            if (train.realtime != realtime) { train.realtime = realtime; train.history = reserveHistory(); train.lastDraw = null; }
            if (!tracked && train.vanillaChild) continue;
            var pose = train.poses.sample(displayTick);
            if (realtime) {
                try { pose = CreateClient.pose(entity, pose, mc.getTimer().getGameTimeDeltaPartialTick(false)); }
                catch (RuntimeException | LinkageError e) { warnCreate(e); }
            }
            train.anchor = pose;
            train.root.translation(0, .5f, 0).rotateY((float)Math.toRadians(-pose.bodyYaw()))
                    .rotateZ((float)Math.toRadians(pose.pitch())).rotateY((float)Math.toRadians(train.state.initialYaw())).translate(-.5f, -.5f, -.5f);
            if (owned) { train.drawable = true; train.vanilla = true; train.lastDraw = null; vanilla++; continue; }
            if (train.vanilla) { train.vanilla = false; train.history = reserveHistory(); }
            if (resource == null) continue;
            // Portal clipping needs per-block geometry ranges; never draw a full duplicated carriage in both dimensions.
            if (train.state.cutoffMin() != Integer.MIN_VALUE || train.state.cutoffMax() != Integer.MAX_VALUE) continue;
            train.drawable = true;
            if (train.lastDraw != null) {
                double dx = pose.x() - train.lastDraw.x(), dy = pose.y() - train.lastDraw.y(), dz = pose.z() - train.lastDraw.z();
                double moved = Math.sqrt(dx*dx + dy*dy + dz*dz);
                // Match Create's signed local -X travel convention; phase is a distant visual approximation.
                double yaw = Math.toRadians(pose.bodyYaw());
                double signed = dx * Math.cos(yaw) + dz * Math.sin(yaw) > 0 ? -moved : moved;
                if (moved < 16) for (int i = 0; i < train.state.bogeys().size(); i++)
                    train.wheelPhase[i] -= signed / train.state.bogeys().get(i).wheelRadius();
            }
            train.lastDraw = pose;
            float x = (float)(pose.x() - view.cameraX), y = (float)(pose.y() - view.cameraY), z = (float)(pose.z() - view.cameraZ);
            float radius = resource.meshes.radius();
            for (int i = 0; i < train.state.bogeys().size(); i++) if (train.models[i] != null) {
                var asset = bogeyMeshes.get(train.models[i]);
                if (asset == null || asset.failure() == null)
                    radius = Math.max(radius, (i == 0 ? 0 : train.state.bogeySpacing()) + (asset == null ? 16 : asset.radius) + 2);
            }
            if (!frustum.sphere(x, y, z, radius)) continue;
            var root = train.root;
            int before = output.size();
            int part = 0;
            for (var mesh : resource.meshes.meshes()) output.add(new DistantObjectRenderer.Instance(mesh, pose.x(), pose.y(), pose.z(), root, WHITE, atlas, 0, 1, 10000, train.history + part++));
            for (int i = 0; i < train.state.bogeys().size(); i++) {
                var bogey = train.state.bogeys().get(i); var entry = train.models[i];
                if (entry == null) { unsupportedBogeys++; continue; }
                var asset = bogeyMeshes.get(entry);
                boolean created = false;
                if (asset == null) {
                    if (!allowCapture || captured || bogeyReservation + BogeyMeshes.MAX_BYTES > BOGEY_GPU_LIMIT) continue;
                    asset = cacheBogey(entry);
                    created = true;
                }
                if (!asset.complete() && asset.failure() == null && allowCapture && !captured) {
                    try { asset.step(); }
                    catch (RuntimeException | LinkageError e) {
                        DebugLog.warnObject(LOG, "Bogey capture failed for {}", asset.key, e);
                        asset.fail("mesh-error");
                    }
                    captured = true;
                    if (asset.complete() || asset.failure() != null) bogeyReservation -= BogeyMeshes.MAX_BYTES - asset.bytes();
                }
                captured |= created;
                if (!asset.complete()) continue;
                if (!bogey.orientationValid()) fallbackBogeys++;
                var angles = train.bogeyAngles[i].sample(displayTick);
                float bogeyYaw = angles.bodyYaw(), bogeyPitch = angles.pitch();
                double phase = train.wheelPhase[i];
                if (realtime) {
                    try {
                        var actual = CreateClient.bogey(entity, i, mc.getTimer().getGameTimeDeltaPartialTick(false));
                        if (actual != null) {
                            bogeyYaw = actual.yaw(); bogeyPitch = actual.pitch(); phase = actual.wheelRadians();
                        }
                    } catch (RuntimeException | LinkageError e) { warnCreate(e); }
                }
                float yaw = (float)Math.toRadians(90 - pose.bodyYaw()), pitch = (float)Math.toRadians(pose.pitch());
                try {
                    var draw = train.bogeyDraws[i];
                    if (draw == null || draw.asset != asset) train.bogeyDraws[i] = draw = new BogeyDraw(asset);
                    var transform = draw.root.rotationY(yaw).rotateX(-pitch).rotateY((float)Math.PI).translate(0, 0, i == 0 ? 0 : -train.state.bogeySpacing())
                            .rotateY(-(float)Math.PI).rotateX(pitch).rotateY(-yaw).rotateY((float)Math.toRadians(bogeyYaw)).rotateX((float)Math.toRadians(bogeyPitch))
                            .translate(0, .5f, 0).rotateZ(bogey.upsideDown() ? (float)Math.PI : 0).translate(0, bogey.upsideDown() != train.state.bogeys().get(0).upsideDown() ? 2 : 0, 0)
                            .translate(0, -1.5f - 1 / 128f, 0); // BogeyStyle.render's shared local origin, after the upside-down transform.
                    var animation = asset.model.pose(phase, draw.workspace); int chunk = 0;
                    if (animation.transforms().length != asset.parts || animation.uvOffsets() != null && animation.uvOffsets().length != asset.parts * 2)
                        throw new IllegalArgumentException("Bogey animation palette does not match its model");
                    for (var matrix : animation.transforms()) if (!matrix.isFinite())
                        throw new IllegalArgumentException("Non-finite bogey animation transform");
                    if (animation.uvOffsets() != null) for (float uv : animation.uvOffsets()) if (!Float.isFinite(uv))
                        throw new IllegalArgumentException("Non-finite bogey animation UV");
                    for (var mesh : asset.meshes()) {
                        int first = mesh.firstPart(), count = mesh.mesh().parts;
                        var palette = animation.transforms();
                        var offsets = animation.uvOffsets();
                        if (first != 0 || count != palette.length) {
                            if (draw.palettes[chunk] == null) draw.palettes[chunk] = new Matrix4fc[count];
                            System.arraycopy(palette, first, draw.palettes[chunk], 0, count);
                            palette = draw.palettes[chunk];
                        }
                        if (offsets != null && (first != 0 || count * 2 != offsets.length)) {
                            if (draw.uvOffsets[chunk] == null) draw.uvOffsets[chunk] = new float[count * 2];
                            System.arraycopy(offsets, first * 2, draw.uvOffsets[chunk], 0, count * 2);
                            offsets = draw.uvOffsets[chunk];
                        }
                        output.add(new DistantObjectRenderer.Instance(mesh.mesh(), pose.x(), pose.y(), pose.z(), transform, WHITE, atlas, 0, 1, 10000,
                                train.history + 512 + i * 32 + chunk++, palette, offsets));
                    }
                    visibleBogeys++;
                } catch (RuntimeException | LinkageError e) {
                    DebugLog.warnObject(LOG, "Bogey animation failed for {}", asset.key, e);
                    var failed = asset;
                    // Another carriage may already have queued draws using this shared mesh.
                    output.removeIf(instance -> failed.meshes().stream().anyMatch(mesh -> mesh.mesh() == instance.mesh()));
                    bogeyReservation -= asset.bytes();
                    asset.fail("pose-error");
                }
            }
            if (output.size() != before) visible++;
        }
        return captured;
    }
    private static Resource captureCandidate() {
        Resource waiting = null;
        for (var resource : resources.values()) {
            if (resource.shape == null || resource.failure != null || resource.ready()) continue;
            if (resource.meshes != null || gpuReservation + TrainMeshes.MAX_BYTES <= GPU_LIMIT) return resource;
            if (waiting == null) waiting = resource;
        }
        if (waiting == null) return null;
        // This runs before any carriage queues an instance in this frame.
        ShapeVersions.reclaim(resources, targets(), gpuReservation + TrainMeshes.MAX_BYTES - GPU_LIMIT,
                resource -> resource.ready() ? resource.gpuReserved : 0, resource -> release(resource, true));
        return gpuReservation + TrainMeshes.MAX_BYTES <= GPU_LIMIT ? waiting : null;
    }
    private static void warnCreate(Throwable e) {
        if (!createWarning) {
            createWarning = true;
            LOG.warn("Create train rendering data is unavailable; using the network pose", e);
        }
    }

    private static BogeyMeshes cacheBogey(BogeyModels.Entry entry) {
        BogeyMeshes asset;
        try { asset = new BogeyMeshes(entry); }
        catch (RuntimeException | LinkageError e) {
            DebugLog.warnObject(LOG, "Bogey factory failed for {}", entry.key(), e);
            asset = BogeyMeshes.failed(entry.key(), "model-error");
        }
        bogeyMeshes.put(entry, asset);
        if (!asset.complete() && asset.failure() == null) bogeyReservation += BogeyMeshes.MAX_BYTES;
        return asset;
    }
    static void reload() {
        for (var train : trains.values()) train.selected = null;
        for (var resource : resources.values()) {
            if (resource.meshes != null) { resource.meshes.close(); resource.meshes = null; resource.failure = null; }
            gpuReservation -= resource.gpuReserved; resource.gpuReserved = 0;
        }
        clearBogeyMeshes(); resetHistory();
    }
    private static void release(Resource resource, boolean beforeDraw) {
        var connection = Minecraft.getInstance().getConnection();
        if (epoch != 0 && resource.requested && resource.shape == null && connection != null && connection.getConnection().isConnected())
            ObjectProtocol.sendToServer(new TrainPackets.ShapeCredit(epoch, resource.key.key, resource.key.version, resource.requestId, false));
        if (resource.meshes != null) {
            long bytes = resource.gpuReserved;
            ObjectClient.releaseShapeMeshes(resource.meshes.meshes(), beforeDraw, () -> gpuReservation -= bytes);
            resource.meshes.close();
        }
        if (resource.decode != null) retiredDecodes.add(resource);
        else reservation -= resource.reserved;
    }
    private static void clearResources() { for (var resource : resources.values()) release(resource, false); resources.clear(); }
    private static void clearBogeyMeshes() { for (var asset : bogeyMeshes.values()) asset.close(); bogeyMeshes.clear(); bogeyReservation = 0; }
    static void close() { epoch = 0; clearResources(); clearBogeyMeshes(); trains.clear(); visible = vanilla = visibleBogeys = 0; }
    static Map<String, Object> diagnostics(long localTick) {
        var out = new LinkedHashMap<String, Object>();
        out.put("trains", trains.size()); out.put("visibleTrains", visible); out.put("vanillaTrains", vanilla);
        int waitingOffer = 0, receiving = 0, decoding = 0, failed = 0, clipped = 0, stale = 0, noShape = 0;
        long receivedBytes = 0, expectedBytes = 0;
        for (var train : trains.values()) {
            if (train.state.cutoffMin() != Integer.MIN_VALUE || train.state.cutoffMax() != Integer.MAX_VALUE) clipped++;
            if (localTick - train.arrival > 100) stale++;
            if (train.state.shapeVersion() == 0) noShape++;
        }
        for (var resource : resources.values()) {
            if (resource.failure != null) failed++;
            else if (resource.requested && resource.offer == null) waitingOffer++;
            else if (resource.encoded != null && resource.offset < resource.encoded.length) receiving++;
            else if (resource.shape == null && resource.offer != null) decoding++;
            receivedBytes += resource.offset;
            if (resource.offer != null) expectedBytes += resource.offer.encodedBytes();
        }
        out.put("trainWaitingOffers", waitingOffer); out.put("trainReceiving", receiving); out.put("trainDecoding", decoding);
        out.put("trainFailed", failed); out.put("trainPortalClipped", clipped);
        out.put("trainStalePoses", stale); out.put("trainWithoutShape", noShape);
        out.put("trainReceivedBytes", receivedBytes); out.put("trainExpectedBytes", expectedBytes);
        out.put("visibleBogeys", visibleBogeys); out.put("unsupportedBogeys", unsupportedBogeys); out.put("fallbackBogeys", fallbackBogeys);
        int bogeyBytes = 0;
        var assets = new ArrayList<Map<String, Object>>();
        for (var asset : bogeyMeshes.values()) {
            bogeyBytes += asset.bytes();
            if (asset.failure() != null) out.put("bogeyFailure", asset.failure());
            out.put("bogeyCaptureNanos", asset.stepNanos()); out.put("bogeyMaxItemNanos", asset.maxItemNanos());
            assets.add(Map.of("type", asset.key.type(), "style", asset.key.style(), "size", asset.key.size(), "parts", asset.parts,
                    "state", asset.failure() != null ? asset.failure() : asset.complete() ? "ready" : "capturing", "bytes", asset.bytes()));
        }
        out.put("bogeyAssets", assets); out.put("bogeyGpuReservedBytes", bogeyReservation);
        out.put("bogeyMeshBytes", bogeyBytes);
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
