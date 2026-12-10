package dev.voxydistant.client.objects;

import com.mojang.logging.LogUtils;
import dev.voxydistant.compat.VoxyBridge;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.VetturaRoadData;
import dev.voxydistant.objects.VetturaRoadData.ChunkKey;
import dev.voxydistant.objects.VetturaRoadData.Entry;
import dev.voxydistant.objects.VetturaRoadPackets.*;
import dev.voxydistant.objects.VetturaRoadProtocol;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class VetturaRoadClient {
    private static boolean loaded;
    private static final int CHUNKS = 512, RECEIVE_BYTES = 16 << 20, GPU_BYTES = 64 << 20, STAGING_BYTES = 1 << 20;
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static final Object LOCK = new Object();
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final Vector4f WHITE = new Vector4f(1);
    private static final Map<ChunkKey, Column> columns = new LinkedHashMap<>();
    private static final ArrayDeque<Object> inbox = new ArrayDeque<>();
    // Counts are not a coalescing map: Remove(v), Add(v) must be consumed in that order.
    private static final Map<ChunkKey, Integer> queued = new HashMap<>();
    private static Connection wire, connection;
    private static Reset reset;
    private static int wireEpoch, queuedBytes, epoch, retainedBytes, gpuBytes;
    private static boolean desynced;
    private static ClientLevel level;
    private static LocalPlayer player;
    private static String dimension;
    private static Subscription subscription;
    private record Decoded(int skipped, List<Entry> entries) {}
    private static Column target;
    private static CompletableFuture<Decoded> decoding;
    private static VetturaRoadMeshes capture;
    private static ByteBuffer staging;
    private static long nextHistory = 1L << 58, frame, failed, skipped;
    private static int visible;

    private static final class Column {
        final ChunkAdded packet;
        final Map<Integer, Section> sections = new LinkedHashMap<>();
        boolean empty, failed, counted;
        long retryAfter;
        Column(ChunkAdded packet) { this.packet = packet; }
    }
    private static final class Section {
        final BlockPos origin;
        final List<ObjectMesh> meshes = new ArrayList<>();
        boolean ready, near, wanted;
        int bytes;
        float radius;
        long lastDraw, history;
        Section(ChunkKey key, int y) { origin = new BlockPos(key.x() << 4, y << 4, key.z() << 4); }
    }

    private VetturaRoadClient() {}
    public static void initialize() { loaded = true; }

    public static void receive(Connection conn, Object message) {
        synchronized (LOCK) {
            if (message instanceof Reset value) {
                if (wire == conn && value.epoch() <= wireEpoch) return;
                clearInbox();
                wire = conn; reset = value; wireEpoch = value.epoch(); desynced = false;
                return;
            }
            boolean added = message instanceof ChunkAdded;
            int generation = added ? ((ChunkAdded)message).epoch() : ((ChunkRemoved)message).epoch();
            if (wire != conn || wireEpoch != generation || desynced) return;
            var key = added ? ((ChunkAdded)message).key() : ((ChunkRemoved)message).key();
            int size = added ? ((ChunkAdded)message).payload().length : 0;
            if (inbox.size() >= CHUNKS * 2 || queued.size() == CHUNKS && !queued.containsKey(key) || queuedBytes + size > RECEIVE_BYTES) {
                clearInbox(); desynced = true; return;
            }
            inbox.addLast(message); queued.merge(key, 1, Integer::sum); queuedBytes += size;
        }
    }
    private static void clearInbox() { inbox.clear(); queued.clear(); queuedBytes = 0; reset = null; }

    public static void tick() {
        if (!loaded) return;
        var mc = Minecraft.getInstance();
        var listener = mc.getConnection();
        var active = listener == null ? null : listener.getConnection();
        if (connection != active || level != mc.level || player != mc.player) {
            // A same-dimension reset can be applied just before vanilla swaps the player.
            boolean sameDimension = connection != null && connection == active && mc.level != null
                    && mc.level.dimension().location().toString().equals(dimension);
            int previousEpoch = epoch;
            String previousDimension = dimension;
            stop(connection == active);
            if (sameDimension) { epoch = previousEpoch; dimension = previousDimension; }
            connection = active; level = mc.level; player = mc.player;
            synchronized (LOCK) {
                if (wire != active && wire != null && !wire.isConnected()) {
                    clearInbox(); wire = null; wireEpoch = 0; desynced = false;
                }
            }
        }
        if (connection == null || level == null || player == null || !VetturaRoadProtocol.isRemotePresent(connection)) return;
        var currentDimension = level.dimension().location().toString();
        Reset accepted = null;
        var messages = new ArrayList<Object>();
        int overflow = 0;
        synchronized (LOCK) {
            if (wire != connection) return;
            if (desynced) {
                if (epoch != wireEpoch || subscription == null || subscription.enabled()) overflow = wireEpoch;
            } else {
                if (reset != null && !reset.dimension().equals(currentDimension)) return;
                if (reset != null) { accepted = reset; reset = null; }
                if (accepted != null || epoch == wireEpoch && currentDimension.equals(dimension)) {
                    for (int n = 0; n < 16 && !inbox.isEmpty(); n++) {
                        var message = inbox.removeFirst();
                        boolean add = message instanceof ChunkAdded;
                        var key = add ? ((ChunkAdded)message).key() : ((ChunkRemoved)message).key();
                        if (add) queuedBytes -= ((ChunkAdded)message).payload().length;
                        queued.compute(key, (ignored, count) -> count == 1 ? null : count - 1);
                        messages.add(message);
                    }
                }
            }
        }
        if (overflow != 0) { fail(overflow); return; }
        if (accepted != null) {
            stop(true); epoch = accepted.epoch(); dimension = accepted.dimension();
        }
        if (epoch == 0 || !currentDimension.equals(dimension)) return;
        synchronized (LOCK) { if (desynced || epoch != wireEpoch) return; }
        var next = new Subscription(epoch, DistantConfig.VETTURA_ROADS.get() && VoxyBridge.enabled(),
                DistantConfig.VETTURA_ROAD_RADIUS.get(), DistantConfig.VETTURA_ROAD_LIMIT.get());
        if (!next.equals(subscription)) {
            if (!next.enabled()) clearColumns();
            VetturaRoadProtocol.subscribe(connection, next); subscription = next;
        }
        if (!next.enabled()) return;
        for (var message : messages) {
            if (message instanceof ChunkAdded add) {
                if (!add.key().dimension().toString().equals(dimension)) continue;
                if (!apply(add)) { fail(epoch); return; }
            } else {
                apply((ChunkRemoved)message);
            }
        }
    }
    static boolean apply(ChunkAdded add) {
        var old = columns.get(add.key());
        if (old != null && add.version() < old.packet.version()) return true;
        if (old == null && columns.size() >= CHUNKS
                || retainedBytes - (old == null ? 0 : old.packet.payload().length) + add.payload().length > RECEIVE_BYTES) return false;
        remove(add.key()); columns.put(add.key(), new Column(add)); retainedBytes += add.payload().length;
        return true;
    }
    static void apply(ChunkRemoved remove) {
        var old = columns.get(remove.key());
        if (old != null && remove.version() >= old.packet.version()) remove(remove.key());
    }

    private static void fail(int epoch) {
        synchronized (LOCK) { if (wire == connection && wireEpoch == epoch) { clearInbox(); desynced = true; } }
        clearColumns(); failed++;
        VetturaRoadClient.epoch = epoch;
        subscription = new Subscription(epoch, false, 64, 1);
        VetturaRoadProtocol.subscribe(connection, subscription);
    }
    private static void stop(boolean currentConnection) {
        if (currentConnection && connection != null && connection.isConnected() && subscription != null && subscription.enabled())
            VetturaRoadProtocol.subscribe(connection, new Subscription(epoch, false, 64, 1));
        clearColumns(); epoch = 0; dimension = null; subscription = null;
    }
    static boolean active(Minecraft mc) {
        if (!loaded || subscription == null || !subscription.enabled() || level != mc.level || player != mc.player) return false;
        synchronized (LOCK) { return wire == connection && epoch == wireEpoch && !desynced; }
    }
    private static void remove(ChunkKey key) {
        var old = columns.remove(key);
        if (old == null) return;
        if (target == old) cancelCapture();
        retainedBytes -= old.packet.payload().length;
        old.sections.values().forEach(VetturaRoadClient::release);
    }
    static void clearColumns() {
        cancelCapture();
        columns.values().forEach(column -> column.sections.values().forEach(VetturaRoadClient::release));
        columns.clear(); retainedBytes = 0;
    }
    static void reload() {
        if (!loaded) return;
        cancelCapture();
        for (var column : columns.values()) {
            column.sections.values().forEach(VetturaRoadClient::release);
            column.failed = false; column.retryAfter = 0;
        }
    }
    private static void cancelCapture() {
        // Keep a running decode in its single slot until it has finished.
        target = null; capture = null;
    }
    private static void release(Section section) {
        int bytes = section.bytes;
        if (bytes != 0) ObjectClient.releaseShapeMeshes(section.meshes, false, () -> gpuBytes -= bytes);
        section.bytes = 0; section.radius = 0; section.ready = false;
    }

    static boolean render(AbstractRenderPipeline pipeline, Viewport<?> view, ObjectFrustum frustum,
                          List<DistantObjectRenderer.Instance> output, boolean allowCapture) {
        visible = 0; frame++;
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera().getPosition();
        var transform = new CameraTransform(camera.x, camera.y, camera.z);
        float nearDistance = TrackClient.nearDistance(mc);
        int atlas = mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).getId();
        double maxDistance = subscription == null ? Double.POSITIVE_INFINITY : subscription.radius() + 32.0;
        double maxDistanceSq = maxDistance * maxDistance;
        Column candidate = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (var column : columns.values()) {
            if (column.empty) continue;
            var key = column.packet.key();
            double x = (key.x() * 16.0 + 8) - view.cameraX, z = (key.z() * 16.0 + 8) - view.cameraZ;
            double distance = x*x + z*z;
            if (distance > maxDistanceSq) {
                for (var s : column.sections.values()) s.wanted = false;
                continue;
            }
            boolean needs = column.sections.isEmpty();
            for (var s : column.sections.values()) {
                var origin = s.origin;
                boolean near = TrackClient.inNearRange(origin, transform, nearDistance)
                        && level.hasChunkAt(origin) && mc.levelRenderer.isSectionCompiled(origin);
                float y = (float)(origin.getY() + 8 - view.cameraY);
                boolean inView = frustum.sphere((float)x, y, (float)z, s.ready ? s.radius : 32f);
                if (s.near && !near) s.history = nextHistory += 8192;
                s.near = near; s.wanted = inView && !near;
                if (!s.ready) { needs |= s.wanted; continue; }
                if (!s.wanted || s.meshes.isEmpty()) continue;
                s.lastDraw = frame; visible++;
                for (int i = 0; i < s.meshes.size(); i++)
                    output.add(new DistantObjectRenderer.Instance(s.meshes.get(i), origin.getX() + 8, origin.getY() + 8, origin.getZ() + 8,
                            IDENTITY, WHITE, atlas, 0, 1, 10000, s.history + i));
            }
            if (needs && !column.failed && frame >= column.retryAfter && distance < nearest) { nearest = distance; candidate = column; }
        }
        return allowCapture && work(pipeline, candidate);
    }
    private static boolean work(AbstractRenderPipeline pipeline, Column candidate) {
        long deadline = System.nanoTime() + 500_000;
        if (decoding != null && !decoding.isDone()) return false;
        try {
            if (decoding != null) {
                var complete = decoding; decoding = null;
                if (target != null) {
                    var result = complete.join();
                    if (!target.counted) { skipped += result.skipped(); target.counted = true; }
                    var entries = result.entries();
                    if (entries.isEmpty()) { target.empty = true; target = null; return true; }
                    var key = target.packet.key();
                    for (var entry : entries) target.sections.computeIfAbsent(entry.y() >> 4, y -> new Section(key, y));
                    if (staging == null) staging = ByteBuffer.allocateDirect(STAGING_BYTES).order(ByteOrder.nativeOrder());
                    capture = new VetturaRoadMeshes(key, entries, level, staging);
                }
            }
            if (target == null) {
                if (candidate == null) return false;
                target = candidate;
                var packet = target.packet;
                decoding = CompletableFuture.supplyAsync(() -> {
                    var chunk = VetturaRoadData.decode(packet);
                    return new Decoded(chunk.skipped(), chunk.entries().stream().sorted(Comparator.comparingInt(Entry::packedLocal)).toList());
                });
                return true;
            }
            if (!capture.step(pipeline, deadline)) return true;
            var section = target.sections.get(capture.sectionY());
            if (!section.ready && staging.position() != 0) {
                int bytes = staging.position();
                if (gpuBytes + bytes > GPU_BYTES) {
                    if (!reclaim(bytes)) {
                        // Drop the partial section before waiting so it cannot pin the remaining budget.
                        release(section);
                        target.retryAfter = frame + 30;
                        cancelCapture();
                    }
                    return true;
                }
                gpuBytes += bytes;
                try { section.meshes.add(ObjectMesh.createRich(staging.flip())); }
                catch (RuntimeException | LinkageError e) { gpuBytes -= bytes; throw e; }
                section.bytes += bytes;
                section.radius = Math.max(section.radius, (float)capture.radius());
            }
            if (capture.advance() && !section.ready) {
                section.ready = true; section.history = nextHistory += 8192;
            }
            if (capture.finished()) cancelCapture();
        } catch (RuntimeException | LinkageError e) {
            if (e instanceof CompletionException) {
                LOG.warn("Could not decode Vettura roads in {}", target.packet.key(), e.getCause());
                target.failed = true;
                cancelCapture(); failed++;
            } else {
                LOG.warn("Could not bake Vettura roads in {}", target.packet.key(), e);
                target.failed = true;
                for (var section : target.sections.values()) if (!section.ready) release(section);
                cancelCapture(); failed++;
            }
        }
        return true;
    }
    private static boolean reclaim(int needed) {
        var victims = new ArrayList<Section>();
        for (var column : columns.values()) if (column != target) for (var section : column.sections.values())
            if (!section.wanted && section.lastDraw != frame && section.bytes != 0) victims.add(section);
        victims.sort(Comparator.comparingLong(s -> s.lastDraw));
        int missing = gpuBytes + needed - GPU_BYTES;
        for (var section : victims) {
            missing -= section.bytes; release(section);
            if (missing <= 0) return true;
        }
        return false;
    }
    static Map<String, Object> diagnostics() {
        if (!loaded) return Map.of();
        synchronized (LOCK) {
            return Map.of("vetturaRoadChunks", columns.size(), "vetturaRoadQueued", queued.size(), "vetturaRoadQueuedBytes", queuedBytes,
                    "vetturaRoadGpuBytes", gpuBytes, "vetturaRoadVisibleSections", visible, "vetturaRoadFailures", failed,
                    "vetturaRoadSkipped", skipped, "vetturaRoadDesynced", desynced);
        }
    }
}
