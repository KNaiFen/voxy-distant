package dev.voxydistant.client.objects;

import dev.voxydistant.DebugLog;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.ObjectPackets;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.objects.RelationTimeline;
import dev.voxydistant.objects.TrainPackets;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.objects.TrackPackets;
import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.objects.create.CarriageData;
import dev.voxydistant.objects.PlayerArmor;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.Connection;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import java.util.*;
import java.util.function.BiFunction;

/** One bounded wire inbox and one render-thread scene; no world reads on workers. */
public final class ObjectClient {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final Object LOCK = new Object();
    private static final ArrayDeque<Object> controls = new ArrayDeque<>();
    // Static track updates have no player/vehicle ordering dependency. Keep only the latest per key.
    private static final Map<Object, Object> trackControls = new LinkedHashMap<>();
    private static final Map<Integer, ObjectPackets.Pose> poses = new LinkedHashMap<>();
    private static final Set<Integer> wireHandles = new HashSet<>();
    private static final Map<Integer, ObjectPackets.VehicleKind> wireVehicles = new HashMap<>();
    private static final Map<Integer, CarriageData.Key> wireTrains = new HashMap<>();
    private static final Map<Integer, TrainPackets.PoseItem> trainPoses = new LinkedHashMap<>();
    private static final Map<Integer, SubLevelData.Key> wireSubLevels = new HashMap<>();
    private static final Map<Integer, SubLevelPackets.PoseItem> subLevelPoses = new LinkedHashMap<>();
    private static final Map<TrackData.CurveKey, Long> wireTracks = new HashMap<>();
    private record TrackChunkWire(long version, int blocks) {}
    private static final Map<TrackData.ChunkKey, TrackChunkWire> wireTrackChunks = new HashMap<>();
    private static int wireTrackBlocks;
    private static Connection wireConnection;
    private static volatile Connection connection;
    private static volatile int wireEpoch;
    private static volatile boolean wireDesynced;
    private static int stoppedWireEpoch;
    private static int wireCapacity, epoch, capacity;
    private static String wireDimension;
    private static String dimension;
    private static Object level;
    private static final Map<Integer, Player> players = new LinkedHashMap<>();
    private static final Map<Integer, Vehicle> vehicles = new LinkedHashMap<>();
    private static final Map<Integer, Long> retirements = new HashMap<>();
    private static final ArrayList<DistantObjectRenderer.Instance> instances = new ArrayList<>();
    private record RetiredShapeMeshes(List<ObjectMesh> meshes, Runnable releaseBudget) {
        void free() { for (var mesh : meshes) mesh.free(); releaseBudget.run(); }
    }
    private static final ArrayList<RetiredShapeMeshes> retiredShapeMeshes = new ArrayList<>();
    private static final ArrayList<Player> framePlayers = new ArrayList<>();
    private static final Vector4f WHITE = new Vector4f(1);
    private static final PlayerMeshes.Part[] PARTS = PlayerMeshes.Part.values();
    private static final PlayerArmor.Slot[] ARMOR_SLOTS = PlayerArmor.Slot.values();
    private static final ArmorModels armorModels = new ArmorModels();
    private static AbstractRenderPipeline pipeline;
    private static PlayerMeshes meshes;
    private static ArmorMeshes armorMeshes;
    private static VehicleMeshes vehicleMeshes;
    private static ObjectPackets.Subscription subscription;
    private static long localTick, newestServerTick, lastArrival, diagnosticAt;
    private static double clockOffset;
    private static double lastDisplayTick = Double.NaN;
    private static boolean clockReady;
    private static boolean submitted;
    private static int visible, vanilla;
    private static int textureUploads;
    private static long nextHistoryKey;
    private static long poseResets;
    private static long clockResets;
    private static int visibleVehicles, vanillaVehicles;
    private static int captureLane;

    private static final class Player {
        final UUID uuid;
        final int entityId;
        final long activeTick;
        final RelationTimeline timeline;
        RelationTimeline.Frame frame;
        int renderedRelation;
        boolean vanillaReady;
        boolean ownedByVanilla;
        double walkPhase;
        double previousDisplayTick = Double.NaN;
        PoseTimeline.Sample previousDraw;
        long lastArrivalTick = localTick;
        float stride;
        boolean armorDetail;
        PlayerArmor armor;
        int appearanceVersion;
        long historyBase;
        long parentHistory;
        final Matrix4f root = new Matrix4f();
        final Matrix4f[] parts = new Matrix4f[PARTS.length];
        PoseTimeline.Sample framePose;
        final ArmorModels.Appearance[] frameArmor = new ArmorModels.Appearance[ARMOR_SLOTS.length];
        Player(ObjectPackets.PlayerAdded add) {
            this.uuid = add.uuid(); this.entityId = add.entityId();
            this.activeTick = add.pose().tick();
            this.timeline = new RelationTimeline(add.relationVersion(), add.parentHandle(), add.pose());
            this.armor = add.armor(); this.appearanceVersion = add.appearanceVersion();
            this.historyBase = reserveHistory();
            for (int i = 0; i < parts.length; i++) parts[i] = new Matrix4f();
        }
    }

    private static final class Vehicle {
        final UUID uuid;
        final int entityId, variant;
        final ObjectPackets.VehicleKind kind;
        final long activeTick;
        final PoseTimeline timeline = new PoseTimeline(), visual = new PoseTimeline();
        long lastArrivalTick = localTick, historyBase = reserveHistory();
        boolean needed, vanillaChild, vanillaReady, drawable, realtime;
        PoseTimeline.Sample anchor;
        final Matrix4f transform = new Matrix4f();
        Vehicle(ObjectPackets.VehicleAdded add) {
            this.uuid = add.uuid(); this.entityId = add.entityId(); this.kind = add.kind(); this.variant = add.variant();
            this.activeTick = add.pose().tick();
            this.timeline.add(add.pose()); this.addVisual(add.pose(), add.visual());
        }
        void addVisual(PoseTimeline.Sample pose, ObjectPackets.VehicleVisual body) {
            if (body != null) this.visual.add(new PoseTimeline.Sample(pose.sequence(), pose.tick(), body.dx(), body.dy(), body.dz(),
                    body.yaw(), 0, body.pitch(), pose.flags()));
        }
    }

    /** Network thread: bounded control order and at most one pending pose per live handle. */
    public static void receive(Connection source, Object message) {
        synchronized (LOCK) {
            if (!source.isConnected() || connection != null && source != connection && connection.isConnected()) return;
            if (source != wireConnection) {
                clearWire(); wireEpoch = 0; wireConnection = source;
            }
            if (message instanceof ObjectPackets.Reset reset) {
                if (reset.epoch() <= wireEpoch) return;
                clearWire();
                wireEpoch = reset.epoch(); wireCapacity = reset.capacity(); wireDimension = reset.dimension(); controls.add(reset);
                return;
            }
            if (wireDesynced) return;
            if (message instanceof ObjectPackets.PlayerAdded add) {
                if (add.epoch() != wireEpoch) return;
                if (!wireHandles.add(add.handle()) || wireHandles.size() > wireCapacity) {
                    desync("Object subscription exceeds negotiated capacity");
                    return;
                }
                if (add.parentHandle() != 0 && !wireVehicles.containsKey(add.parentHandle()) && !wireTrains.containsKey(add.parentHandle())) {
                    desync("Player requires its declared vehicle first");
                    return;
                }
                controls.add(add);
            } else if (message instanceof ObjectPackets.VehicleAdded add) {
                if (add.epoch() != wireEpoch) return;
                if (!wireHandles.add(add.handle()) || wireHandles.size() > wireCapacity) {
                    desync("Object subscription exceeds negotiated capacity");
                    return;
                }
                wireVehicles.put(add.handle(), add.kind()); controls.add(add);
            } else if (message instanceof ObjectPackets.Relation relation) {
                if (relation.epoch() != wireEpoch) return;
                if (!wireHandles.contains(relation.handle()) || wireVehicles.containsKey(relation.handle()) || wireTrains.containsKey(relation.handle()) || wireSubLevels.containsKey(relation.handle())
                        || relation.parentHandle() != 0 && !wireVehicles.containsKey(relation.parentHandle()) && !wireTrains.containsKey(relation.parentHandle())) {
                    desync("Invalid player vehicle relation");
                    return;
                }
                controls.add(relation);
            } else if (message instanceof ObjectPackets.Removed remove) {
                if (remove.epoch() != wireEpoch) return;
                wireHandles.remove(remove.handle()); wireVehicles.remove(remove.handle()); wireTrains.remove(remove.handle());
                wireSubLevels.remove(remove.handle()); subLevelPoses.remove(remove.handle());
                poses.remove(remove.handle()); trainPoses.remove(remove.handle()); controls.add(remove);
            } else if (message instanceof TrainPackets.Added add) {
                if (add.epoch() != wireEpoch) return;
                if (!wireHandles.add(add.handle()) || wireHandles.size() > wireCapacity) {
                    desync("Object subscription exceeds negotiated capacity");
                    return;
                }
                wireTrains.put(add.handle(), add.pose().key()); controls.add(add);
            } else if (message instanceof TrainPackets.Poses batch) {
                if (batch.epoch() != wireEpoch) return;
                for (var pose : batch.items()) {
                    var key = wireTrains.get(pose.handle());
                    if (key == null) continue;
                    if (!key.equals(pose.pose().key())) {
                        desync("Train pose changed object identity");
                        return;
                    }
                    var previous = trainPoses.get(pose.handle());
                    if (previous == null || pose.pose().tick() > previous.pose().tick()) trainPoses.put(pose.handle(), pose);
                }
            } else if (message instanceof TrainPackets.ShapeOffer offer) {
                if (offer.epoch() == wireEpoch) controls.add(offer);
            } else if (message instanceof TrainPackets.ShapeChunk chunk) {
                if (chunk.epoch() == wireEpoch) controls.add(chunk);
            } else if (message instanceof TrainPackets.ShapeUnavailable unavailable) {
                if (unavailable.epoch() == wireEpoch) controls.add(unavailable);
            } else if (message instanceof SubLevelPackets.Added add) {
                if (add.epoch() != wireEpoch) return;
                if (!wireHandles.add(add.handle()) || wireHandles.size() > wireCapacity) {
                    desync("Object subscription exceeds negotiated capacity");
                    return;
                }
                if (!add.pose().key().dimension().equals(wireDimension)) {
                    desync("Sublevel dimension differs from session");
                    return;
                }
                wireSubLevels.put(add.handle(), add.pose().key()); controls.add(add);
            } else if (message instanceof SubLevelPackets.Poses batch) {
                if (batch.epoch() != wireEpoch) return;
                for (var item : batch.items()) {
                    var key = wireSubLevels.get(item.handle());
                    if (key == null) continue;
                    if (!key.equals(item.pose().key())) {
                        desync("Sublevel pose changed object identity");
                        return;
                    }
                    var previous = subLevelPoses.get(item.handle());
                    if (previous == null || item.pose().tick() >= previous.pose().tick()) subLevelPoses.put(item.handle(), item);
                }
            } else if (message instanceof SubLevelPackets.ShapeOffer offer) {
                if (offer.epoch() == wireEpoch) controls.add(offer);
            } else if (message instanceof SubLevelPackets.ShapeChunk chunk) {
                if (chunk.epoch() == wireEpoch) controls.add(chunk);
            } else if (message instanceof SubLevelPackets.ShapeUnavailable unavailable) {
                if (unavailable.epoch() == wireEpoch) controls.add(unavailable);
            } else if (message instanceof TrackPackets.Added add) {
                if (add.epoch() != wireEpoch) return;
                Long previous = wireTracks.get(add.curve().key());
                if (previous != null && previous >= add.curve().version()) return;
                wireTracks.put(add.curve().key(), add.curve().version());
                if (wireTracks.size() > 1024) {
                    desync("Track subscription exceeds capacity");
                    return;
                }
                trackControls.put(add.curve().key(), add);
            } else if (message instanceof TrackPackets.Removed remove) {
                if (remove.epoch() != wireEpoch) return;
                Long previous = wireTracks.get(remove.key());
                if (previous != null && previous > remove.version()) return;
                wireTracks.remove(remove.key()); trackControls.put(remove.key(), remove);
            } else if (message instanceof TrackPackets.StraightAdded add) {
                if (add.epoch() != wireEpoch) return;
                var previous = wireTrackChunks.get(add.chunk().key());
                if (previous != null && previous.version() >= add.chunk().version()) return;
                int blocks = add.chunk().blocks().size();
                wireTrackBlocks += blocks - (previous == null ? 0 : previous.blocks());
                wireTrackChunks.put(add.chunk().key(), new TrackChunkWire(add.chunk().version(), blocks));
                if (wireTrackChunks.size() > 128 || wireTrackBlocks > 32768) {
                    desync("Straight track inbox exceeds capacity");
                    return;
                }
                trackControls.put(add.chunk().key(), add);
            } else if (message instanceof TrackPackets.StraightRemoved remove) {
                if (remove.epoch() != wireEpoch) return;
                var previous = wireTrackChunks.get(remove.key());
                if (previous != null && previous.version() > remove.version()) return;
                if (previous != null) {
                    wireTrackChunks.remove(remove.key()); wireTrackBlocks -= previous.blocks();
                }
                trackControls.put(remove.key(), remove);
            } else if (message instanceof ObjectPackets.Appearance appearance) {
                if (appearance.epoch() != wireEpoch || !wireHandles.contains(appearance.handle())) return;
                if (wireVehicles.containsKey(appearance.handle()) || wireTrains.containsKey(appearance.handle()) || wireSubLevels.containsKey(appearance.handle())) {
                    desync("Appearance requires a player");
                    return;
                }
                controls.add(appearance);
            } else if (message instanceof ObjectPackets.Poses batch) {
                if (batch.epoch() != wireEpoch) return;
                for (var pose : batch.values()) if (wireHandles.contains(pose.handle())) {
                    if (wireTrains.containsKey(pose.handle()) || wireSubLevels.containsKey(pose.handle()) || wireVehicles.containsKey(pose.handle()) != (pose.relationVersion() == 0)
                            || (wireVehicles.get(pose.handle()) == ObjectPackets.VehicleKind.MINECART) != (pose.visual() != null)) {
                        desync("Pose kind differs from its declared object");
                        return;
                    }
                    var old = poses.get(pose.handle());
                    if (old == null || pose.sample().sequence() > old.sample().sequence()) poses.put(pose.handle(), pose);
                }
            }
            if (controls.size() > 1024) desync("Object control inbox overflow");
            else if (trackControls.size() > 2048) desync("Track control inbox overflow");
        }
    }

    private static void desync(String reason) {
        int failedEpoch = wireEpoch;
        DebugLog.warnObject(LOG, "Discarded object epoch {}: {}", failedEpoch, reason);
        clearWire();
        wireEpoch = failedEpoch;
        wireDesynced = true;
    }

    /** Called under LOCK when the connection or epoch changes. */
    private static void clearWire() {
        controls.clear(); trackControls.clear(); poses.clear(); trainPoses.clear(); wireHandles.clear();
        wireVehicles.clear(); wireTrains.clear(); wireTracks.clear(); wireTrackChunks.clear(); wireTrackBlocks = 0;
        wireSubLevels.clear(); subLevelPoses.clear(); wireDimension = null; wireCapacity = 0;
        wireDesynced = false;
    }

    public static void tick() {
        TrainClient.drainRetired();
        SubLevelClient.drainRetired();
        TrackClient.drainRetired();
        var mc = Minecraft.getInstance();
        Connection active = mc.getConnection() == null ? null : mc.getConnection().getConnection();
        if (active != connection) { closeScene(); epoch = 0; subscription = null; stoppedWireEpoch = 0; connection = active; }
        if (mc.level != level) {
            if (mc.level == null || !mc.level.dimension().location().toString().equals(dimension)) {
                closeScene(); epoch = 0; subscription = null;
            } else {
                // Same-dimension respawn can precede Reset; retain the ordered scene, but drop the old armor context.
                clearDraws();
                armorModels.close();
            }
            level = mc.level;
        }
        if (active == null) {
            synchronized (LOCK) { if (wireConnection != null && !wireConnection.isConnected()) { clearWire(); wireConnection = null; wireEpoch = 0; } }
            return;
        }
        int failedEpoch;
        synchronized (LOCK) { failedEpoch = wireConnection == active && wireDesynced ? wireEpoch : 0; }
        if (failedEpoch != 0) {
            if (stoppedWireEpoch != failedEpoch) {
                closeScene(); epoch = 0; subscription = null;
                if (active.isConnected()) {
                    // The disabled packets still require legal radii and capacities on the wire.
                    ObjectProtocol.sendToServer(new ObjectPackets.Subscription(failedEpoch, false, 64, 1, 0));
                    ObjectProtocol.sendToServer(new TrackPackets.Subscription(failedEpoch, false, 64, 1, 1));
                }
                stoppedWireEpoch = failedEpoch;
            }
            return;
        }
        if (mc.level == null) return;
        if (!mc.isPaused()) localTick++;
        if (dev.voxydistant.DebugLog.enabled()) {
            long now = System.nanoTime();
            if (now - diagnosticAt >= java.util.concurrent.TimeUnit.SECONDS.toNanos(DistantConfig.DEBUG_INTERVAL.get())) {
                diagnosticAt = now;
                dev.voxydistant.DebugLog.log("CLIENT objects state={}", summary());
            }
        }
        if (epoch == 0 && wireEpoch == 0) return;
        var ready = new ArrayList<Object>(64);
        var latest = new ArrayList<ObjectPackets.Pose>();
        var trainLatest = new ArrayList<TrainPackets.PoseItem>();
        var subLevelLatest = new ArrayList<SubLevelPackets.PoseItem>();
        synchronized (LOCK) {
            if (wireConnection == active && !wireDesynced) {
                boolean sceneReady = epoch == wireEpoch && mc.level.dimension().location().toString().equals(dimension);
                for (int n = 0; n < 64 && !controls.isEmpty(); n++) {
                    if (controls.peekFirst() instanceof ObjectPackets.Reset reset
                            && !reset.dimension().equals(mc.level.dimension().location().toString())) break;
                    Object message = controls.removeFirst();
                    if (message instanceof ObjectPackets.Reset) sceneReady = true;
                    ready.add(message);
                }
                if (controls.isEmpty()) {
                    latest.addAll(poses.values()); poses.clear(); trainLatest.addAll(trainPoses.values()); trainPoses.clear();
                    subLevelLatest.addAll(subLevelPoses.values()); subLevelPoses.clear();
                }
                if (sceneReady) {
                    int count = 0, straightUpdates = 0;
                    for (var iterator = trackControls.values().iterator(); iterator.hasNext() && count < 64;) {
                        Object message = iterator.next();
                        if (message instanceof TrackPackets.StraightAdded) {
                            if (straightUpdates == 1) continue;
                            straightUpdates++;
                        }
                        ready.add(message); iterator.remove(); count++;
                    }
                }
            }
        }
        applyControls(ready);
        for (var pose : latest) {
            Player player = players.get(pose.handle());
            if (player != null) {
                var previous = player.timeline.latest();
                double dx = pose.sample().x() - previous.x(), dy = pose.sample().y() - previous.y(), dz = pose.sample().z() - previous.z();
                if (player.timeline.addPose(pose.relationVersion(), pose.sample())) {
                    if ((pose.sample().flags() & 32) != 0 || dx*dx + dy*dy + dz*dz > 256) { player.historyBase = reserveHistory(); poseResets++; }
                    player.lastArrivalTick = localTick; advanceClock(pose.sample().tick());
                }
            } else {
                var vehicle = vehicles.get(pose.handle());
                if (vehicle != null) {
                    var previous = vehicle.timeline.latest();
                    double dx = pose.sample().x() - previous.x(), dy = pose.sample().y() - previous.y(), dz = pose.sample().z() - previous.z();
                    if (vehicle.timeline.add(pose.sample())) {
                        vehicle.addVisual(pose.sample(), pose.visual());
                        vehicle.lastArrivalTick = localTick; advanceClock(pose.sample().tick());
                        if ((pose.sample().flags() & 32) != 0 || dx*dx + dy*dy + dz*dz > 256) vehicle.historyBase = reserveHistory();
                    }
                }
            }
        }
        for (var pose : trainLatest) { TrainClient.pose(pose, localTick); advanceClock(pose.pose().tick()); }
        for (var pose : subLevelLatest) if (SubLevelClient.pose(pose, localTick)) advanceClock(pose.pose().tick());
        if (!mc.isPaused() && clockReady) retireObjects(Math.min(newestServerTick + 2, localTick + clockOffset - 4));
        if (epoch != 0 && !wireDesynced && mc.level.dimension().location().toString().equals(dimension)) {
            boolean objects = DistantConfig.OBJECTS.get();
            boolean rendering = (objects || DistantConfig.TRACKS.get()) && dev.voxydistant.compat.VoxyBridge.enabled();
            boolean enabled = objects && rendering;
            var next = new ObjectPackets.Subscription(epoch, enabled, DistantConfig.OBJECT_RADIUS.get(),
                    Math.min(capacity, DistantConfig.OBJECT_LIMIT.get()), 0);
            if (!next.equals(subscription)) { ObjectProtocol.sendToServer(next); subscription = next; }
            TrainClient.tick(enabled);
            SubLevelClient.tick(enabled);
            TrackClient.tick(rendering);
            if (!enabled) {
                //? if >=1.21.1 {
                if (VetturaRoadClient.active(mc)) SubLevelClient.clearDraws();
                else clearDraws();
                //?} else {
                /*clearDraws();
                *///?}
                if (meshes != null) { meshes.close(); meshes = null; }
                if (armorMeshes != null) { armorMeshes.close(); armorMeshes = null; }
                armorModels.close();
                if (vehicleMeshes != null) { vehicleMeshes.close(); vehicleMeshes = null; }
            }
        }
    }

    private static void applyControls(List<Object> ready) {
        for (Object message : ready) {
            if (message instanceof ObjectPackets.Reset reset) {
                closeScene(); epoch = reset.epoch(); dimension = reset.dimension(); capacity = reset.capacity();
                TrainClient.reset(epoch);
                SubLevelClient.reset(epoch);
                TrackClient.reset(epoch);
                clockReady = false; advanceClock(reset.tick()); subscription = null;
            } else if (message instanceof ObjectPackets.PlayerAdded add) {
                players.put(add.handle(), new Player(add)); advanceClock(add.pose().tick());
            } else if (message instanceof ObjectPackets.VehicleAdded add) {
                vehicles.put(add.handle(), new Vehicle(add)); advanceClock(add.pose().tick());
            } else if (message instanceof ObjectPackets.Relation relation) {
                var player = players.get(relation.handle());
                if (player != null) {
                    advanceClock(relation.boundaryPose().tick());
                    player.timeline.sample(Math.min(newestServerTick + 2, localTick + clockOffset - 4));
                    try {
                        if (player.timeline.addRelation(relation.relationVersion(), relation.parentHandle(), relation.boundaryPose(), relation.reset()))
                            player.lastArrivalTick = localTick;
                    } catch (IllegalArgumentException e) {
                        DebugLog.warnObject(LOG, "Discarded player {} with invalid relation timeline in epoch {}", relation.handle(), epoch, e);
                        players.remove(relation.handle());
                    }
                }
            } else if (message instanceof ObjectPackets.Removed remove) {
                retirements.put(remove.handle(), remove.effectiveTick()); advanceClock(remove.effectiveTick());
            } else if (message instanceof TrainPackets.Added add) {
                TrainClient.add(add, localTick); advanceClock(add.pose().tick());
            } else if (message instanceof TrainPackets.ShapeOffer offer) {
                TrainClient.offer(offer);
            } else if (message instanceof TrainPackets.ShapeChunk chunk) {
                TrainClient.chunk(chunk);
            } else if (message instanceof TrainPackets.ShapeUnavailable unavailable) {
                TrainClient.unavailable(unavailable);
            } else if (message instanceof SubLevelPackets.Added add) {
                SubLevelClient.add(add, localTick); advanceClock(add.pose().tick());
            } else if (message instanceof SubLevelPackets.ShapeOffer offer) {
                SubLevelClient.offer(offer);
            } else if (message instanceof SubLevelPackets.ShapeChunk chunk) {
                SubLevelClient.chunk(chunk);
            } else if (message instanceof SubLevelPackets.ShapeUnavailable unavailable) {
                SubLevelClient.unavailable(unavailable);
            } else if (message instanceof TrackPackets.Added add) {
                if (dimension == null || !add.curve().key().dimension().toString().equals(dimension)) {
                    DebugLog.warnObject(LOG, "Discarded track from another dimension in epoch {}: {}", epoch, add.curve().key());
                    continue;
                }
                TrackClient.add(add);
            } else if (message instanceof TrackPackets.Removed remove) {
                TrackClient.remove(remove);
            } else if (message instanceof TrackPackets.StraightAdded add) {
                if (dimension == null || !add.chunk().key().dimension().toString().equals(dimension)) {
                    DebugLog.warnObject(LOG, "Discarded track chunk from another dimension in epoch {}: {}", epoch, add.chunk().key());
                    continue;
                }
                TrackClient.add(add);
            } else if (message instanceof TrackPackets.StraightRemoved remove) {
                TrackClient.remove(remove);
            }
            else if (message instanceof ObjectPackets.Appearance appearance) {
                Player player = players.get(appearance.handle());
                if (player != null && appearance.appearanceVersion() > player.appearanceVersion) {
                    player.armor = appearance.armor(); player.appearanceVersion = appearance.appearanceVersion();
                    player.historyBase = reserveHistory();
                }
            }
        }
    }

    private static void advanceClock(long sampleTick) {
        if (!clockReady) { clockOffset = sampleTick - localTick; clockReady = true; }
        else if (sampleTick > newestServerTick) {
            double error = sampleTick - localTick - clockOffset;
            // Joining/loading can stall the client for seconds after Reset. Do not spend dozens
            // of one-Hz keepalives catching up an obsolete clock; preserve only small jitter smoothing.
            if (Math.abs(error) > 8) {
                clockOffset = sampleTick - localTick; clockResets++;
                for (var player : players.values()) {
                    player.historyBase = reserveHistory(); player.previousDraw = null;
                    player.previousDisplayTick = Double.NaN; player.stride = 0;
                }
                for (var vehicle : vehicles.values()) vehicle.historyBase = reserveHistory();
                TrainClient.resetHistory();
                SubLevelClient.resetHistory();
            } else clockOffset += Math.max(-.5, Math.min(.5, error * .1));
        }
        newestServerTick = Math.max(newestServerTick, sampleTick); lastArrival = localTick;
    }

    /** Called at Noxy's current-frame viewport entry, before objects and vanilla entities draw. */
    public static void render(AbstractRenderPipeline current, Viewport<?> view) {
        var mc = Minecraft.getInstance();
        boolean roads = false;
        int lanes = 3;
        //? if >=1.21.1 {
        roads = VetturaRoadClient.active(mc);
        if (roads) lanes = 4;
        //?}
        if (epoch == 0 && !roads && !submitted) return;
        if (current != pipeline) {
            clearDraws(); pipeline = current; SubLevelClient.reload();
            //? if >=1.21.1 {
            VetturaRoadClient.reload();
            //?}
            if (vehicleMeshes != null) { vehicleMeshes.close(); vehicleMeshes = null; }
        }
        instances.clear(); freeRetiredShapeMeshes(); visible = 0; vanilla = 0;
        visibleVehicles = vanillaVehicles = 0;
        textureUploads = 0;
        if (view == null || mc.level == null || mc.player == null || !dev.voxydistant.compat.VoxyBridge.enabled()
                || !current.supportsObjects()) { clearDraws(); return; }
        boolean objects = epoch == wireEpoch && subscription != null && !wireDesynced
                && mc.level.dimension().location().toString().equals(dimension);
        if (!objects && !roads) { clearDraws(); return; }
        boolean dynamic = objects && subscription.enabled() && localTick - lastArrival <= 100;
        double displayTick = 0;
        if (objects) {
            displayTick = Math.min(newestServerTick + 2, localTick + (mc.isPaused() ? 0 : mc.getTimer().getGameTimeDeltaPartialTick(false)) + clockOffset - 4);
            if (mc.isPaused() && Double.isFinite(lastDisplayTick)) displayTick = lastDisplayTick;
            lastDisplayTick = displayTick;
            retireObjects(displayTick);
            SubLevelClient.beginFrame();
        }
        var frustum = new ObjectFrustum(view.frustum, current.worldCurvature());
        boolean captured = false;
        for (int n = 0; n < lanes; n++) {
            switch ((captureLane + n) % lanes) {
                case 0 -> captured |= objects && TrackClient.render(view, frustum, instances, !captured);
                case 1 -> captured |= dynamic && renderObjects(view, frustum, displayTick, !captured);
                case 2 -> captured |= objects && subscription.enabled() && SubLevelClient.render(current, view, displayTick, localTick, instances, !captured);
                //? if >=1.21.1 {
                case 3 -> captured |= VetturaRoadClient.render(current, view, frustum, instances, !captured);
                //?}
            }
        }
        captureLane = (captureLane + 1) % lanes;
        if (!instances.isEmpty() || submitted) current.getObjectRenderer().setInstances(instances);
        submitted = !instances.isEmpty();
        if (objects) {
            armorModels.submitted();
            SubLevelClient.submitted(localTick);
        }
    }

    /** Clears pending Sable vanilla suppression when a deferred Noxy frame is abandoned before drawing. */
    public static void discardDeferredFrame() { SubLevelClient.clearDraws(); }

    static long localTick() { return localTick; }

    private static boolean renderObjects(Viewport<?> view, ObjectFrustum frustum, double displayTick, boolean allowCapture) {
        var mc = Minecraft.getInstance();
        if (meshes == null && !players.isEmpty()) meshes = new PlayerMeshes();
        for (var vehicle : vehicles.values()) { vehicle.needed = false; vehicle.vanillaChild = false; }
        TrainClient.beginFrame();
        // Resolve relationships once, before choosing either member's rendering owner.
        for (var player : players.values()) {
            player.frame = player.timeline.sample(displayTick);
            player.vanillaReady = false;
            if (displayTick < player.activeTick || localTick - player.lastArrivalTick > 100) continue;
            var entity = mc.level.getEntity(player.entityId);
            player.vanillaReady = entity instanceof AbstractClientPlayer && entity.getUUID().equals(player.uuid) && vanillaReady(entity);
            var parent = vehicles.get(player.frame.parentHandle());
            if (parent != null) { parent.needed = true; parent.vanillaChild |= player.vanillaReady; }
            else TrainClient.need(player.frame.parentHandle(), player.vanillaReady);
        }
        if (vehicleMeshes != null) vehicleMeshes.beginFrame();
        for (var vehicle : vehicles.values()) renderVehicle(vehicle, displayTick, view, frustum);
        boolean captured = TrainClient.render(view, frustum, displayTick, localTick, instances, allowCapture);
        captured |= renderPlayers(mc, view, frustum, displayTick, allowCapture && !captured,
                (slot, piece) -> armorModels.probe(mc, slot, piece));
        return captured;
    }

    static boolean renderPlayers(Minecraft mc, Viewport<?> view, ObjectFrustum frustum, double displayTick, boolean allowCapture,
                                 BiFunction<PlayerArmor.Slot, PlayerArmor.Piece, ArmorModels.Appearance> probe) {
        try {
            boolean captured = collectPlayers(view, frustum, displayTick, allowCapture, probe);
            // An armor hook can replace a texture and release its ID. Resolve IDs only after the last hook.
            drawPlayers(mc, displayTick);
            return captured;
        } finally {
            for (var player : framePlayers) {
                player.framePose = null;
                Arrays.fill(player.frameArmor, null);
            }
            framePlayers.clear();
        }
    }

    private static boolean collectPlayers(Viewport<?> view, ObjectFrustum frustum, double displayTick, boolean allowCapture,
                                          BiFunction<PlayerArmor.Slot, PlayerArmor.Piece, ArmorModels.Appearance> probe) {
        boolean captured = false;
        var armor = new ArmorModels.Appearance[ARMOR_SLOTS.length];
        for (Player player : players.values()) {
            if (displayTick < player.activeTick || localTick - player.lastArrivalTick > 100) continue;
            if (player.vanillaReady) { player.ownedByVanilla = true; vanilla++; continue; }
            var frame = player.frame;
            var pose = frame.pose();
            // Invisibility and bed-aligned sleeping need rendering paths outside the opaque player proxy.
            if (pose == null || (pose.flags() & (16 | 64)) != 0) continue;
            if (player.ownedByVanilla || player.renderedRelation != frame.relationVersion()) {
                player.ownedByVanilla = false; player.renderedRelation = frame.relationVersion();
                player.historyBase = reserveHistory(); player.previousDraw = null; player.stride = 0;
            }
            boolean riding = frame.parentHandle() != 0;
            if (riding) {
                var parent = vehicles.get(frame.parentHandle());
                long parentHistory;
                if (parent != null) {
                    if (!parent.drawable || parent.anchor == null) continue;
                    parentHistory = parent.historyBase; pose = compose(parent.anchor, pose);
                } else {
                    pose = TrainClient.passenger(frame.parentHandle(), pose);
                    if (pose == null) continue;
                    parentHistory = TrainClient.parentHistory(frame.parentHandle());
                }
                if (player.parentHistory != parentHistory) {
                    player.parentHistory = parentHistory; player.historyBase = reserveHistory(); player.previousDraw = null;
                }
            }
            float x = (float)(pose.x() - view.cameraX), y = (float)(pose.y() + .9 - view.cameraY), z = (float)(pose.z() - view.cameraZ);
            double distance = Math.sqrt(x*x + y*y + z*z);
            double pixelHeight = view.height * .9 * Math.abs(view.projection.m11()) / Math.max(1, distance);
            if (distance > subscription.radius() + 64 || pixelHeight < 1) continue;
            player.armorDetail = pixelHeight >= (player.armorDetail ? 6.4 : 8);
            boolean bodyVisible = frustum.sphere(x, y, z, 1.2f);
            if (!bodyVisible && (!player.armorDetail || !frustum.sphere(x, y, z, ArmorModelExtractor.MAX_ENVELOPE))) continue;
            if (player.armorDetail) {
                float radius = 1.2f;
                for (var slot : ARMOR_SLOTS) {
                    var piece = player.armor.piece(slot);
                    var appearance = piece.itemId() == null ? null : armorModels.lookup(slot, piece);
                    if (piece.itemId() != null && appearance == null && allowCapture && !captured) {
                        captured = true;
                        appearance = probe.apply(slot, piece);
                    }
                    armor[slot.ordinal()] = appearance;
                    if (appearance != null) radius = Math.max(radius, appearance.radius());
                }
                if (!bodyVisible && !frustum.sphere(x, y, z, radius)) continue;
                // A later probe can evict this appearance; the mesh remains live through submission.
                System.arraycopy(armor, 0, player.frameArmor, 0, armor.length);
            }
            player.framePose = pose;
            framePlayers.add(player);
        }
        return captured;
    }

    private static void drawPlayers(Minecraft mc, double displayTick) {
        for (var player : framePlayers) {
            var pose = player.framePose;
            boolean riding = player.frame.parentHandle() != 0;
            var info = mc.getConnection().getPlayerInfo(player.uuid);
//? if >=1.21.1 {
            var playerSkin = info == null ? DefaultPlayerSkin.get(player.uuid) : info.getSkin();
            var skin = playerSkin.texture();
            boolean slim = playerSkin.model() == net.minecraft.client.resources.PlayerSkin.Model.SLIM;
//?} else {
/*            var skin = info == null ? DefaultPlayerSkin.getDefaultSkin(player.uuid) : info.getSkinLocation();
            boolean slim = "slim".equals(info == null ? DefaultPlayerSkin.getSkinModelName(player.uuid) : info.getModelName());
*///?}
            int texture = boundedTexture(skin);
            if (texture == 0) continue;
            boolean crouch = (pose.flags() & 1) != 0;
            if (!riding && player.previousDraw != null && displayTick > player.previousDisplayTick) {
                double dx = pose.x() - player.previousDraw.x(), dz = pose.z() - player.previousDraw.z();
                double moved = Math.sqrt(dx * dx + dz * dz);
                if (moved < 4) {
                    player.walkPhase += moved * 4;
                    player.stride = (float)Math.min(.8, moved / (displayTick - player.previousDisplayTick) * 4);
                } else player.stride = 0;
            }
            player.previousDraw = pose; player.previousDisplayTick = displayTick;
            float swing = riding ? 0 : (float)Math.cos(player.walkPhase) * player.stride;
            var root = player.root.rotationY((float)Math.toRadians(180 - pose.bodyYaw()));
            if ((pose.flags() & 12) != 0) root.rotateX((float)Math.toRadians(-90 - pose.pitch()));
            if ((pose.flags() & 4) != 0) root.translate(0, -1, .3f);
            root.scale(-.9375f, -.9375f, .9375f).translate(0, crouch ? -1.35f : -1.5f, 0);
            var parts = player.parts;
            for (var part : PARTS) {
                var transform = parts[part.ordinal()].translation(part.pivotX / 16, part.pivotY(slim) / 16, 0);
                if (part == PlayerMeshes.Part.HEAD) transform.rotateY((float)Math.toRadians(pose.headYaw() - pose.bodyYaw())).rotateX((float)Math.toRadians(pose.pitch()));
                else if (crouch && part == PlayerMeshes.Part.BODY) transform.rotateX(.5f);
                else if (part == PlayerMeshes.Part.LEFT_ARM || part == PlayerMeshes.Part.RIGHT_LEG) transform.rotateX(swing);
                else if (part == PlayerMeshes.Part.RIGHT_ARM || part == PlayerMeshes.Part.LEFT_LEG) transform.rotateX(-swing);
                if (riding) {
                    if (part == PlayerMeshes.Part.RIGHT_ARM || part == PlayerMeshes.Part.LEFT_ARM) transform.rotateX(-(float)Math.PI / 5);
                    if (part == PlayerMeshes.Part.RIGHT_LEG || part == PlayerMeshes.Part.LEFT_LEG) {
                        float side = part == PlayerMeshes.Part.RIGHT_LEG ? 1 : -1;
                        transform.rotateZYX(side * .07853982f, side * (float)Math.PI / 10, -1.4137167f);
                    }
                }
            }
            instances.add(new DistantObjectRenderer.Instance(meshes.mesh(slim), pose.x(), pose.y(), pose.z(), root, WHITE, texture, 0, 1, 10000, player.historyBase, parts));
            // Armor layers share the player's animated part palette.
            if (player.armorDetail) {
                for (var slot : ARMOR_SLOTS) {
                    var appearance = player.frameArmor[slot.ordinal()];
                    if (appearance == null || appearance.layers().isEmpty()) continue;
                    var mesh = appearance.mesh();
                    if (mesh == null) {
                        if (armorMeshes == null) armorMeshes = new ArmorMeshes();
                        mesh = armorMeshes.mesh(slot);
                    }
                    for (var layer : appearance.layers()) {
                        int armorTexture = boundedTexture(layer.texture());
                        if (armorTexture == 0) continue;
                        long armorHistory = player.historyBase + 1 + slot.ordinal() * 8L + layer.layerIndex();
                        instances.add(new DistantObjectRenderer.Instance(mesh, pose.x(), pose.y(), pose.z(), root, layer.tint(),
                                armorTexture, 0, 1, 10000, armorHistory, parts));
                    }
                }
            }
            visible++;
        }
    }

    private static boolean vanillaReady(net.minecraft.world.entity.Entity entity) {
        var mc = Minecraft.getInstance(); var camera = mc.gameRenderer.getMainCamera(); var p = camera.getPosition();
        return (mc.getEntityRenderDispatcher().shouldRender(entity, mc.levelRenderer.getFrustum(), p.x, p.y, p.z)
                    || entity.hasIndirectPassenger(mc.player))
                && (mc.level.isOutsideBuildHeight(entity.blockPosition().getY()) || mc.levelRenderer.isSectionCompiled(entity.blockPosition()))
                && (entity != camera.getEntity() || camera.isDetached()
                    || entity instanceof net.minecraft.world.entity.LivingEntity living && living.isSleeping());
    }

    private static void renderVehicle(Vehicle vehicle, double displayTick, Viewport<?> view, ObjectFrustum frustum) {
        vehicle.drawable = false; vehicle.anchor = null; vehicle.vanillaReady = false;
        if (!vehicle.needed || displayTick < vehicle.activeTick || localTick - vehicle.lastArrivalTick > 100) return;
        var mc = Minecraft.getInstance();
        var real = mc.level.getEntity(vehicle.entityId);
        boolean tracked = real != null && real.getUUID().equals(vehicle.uuid);
        boolean realReady = tracked && vanillaReady(real);
        boolean realtime = tracked && (realReady || vehicle.vanillaChild);
        if (vehicle.realtime != realtime) { vehicle.realtime = realtime; vehicle.historyBase = reserveHistory(); }
        var anchor = vehicle.timeline.sample(displayTick);
        // Mixed ownership follows the same current-frame logical parent used by vanilla riders.
        // Decorative boat rocking and minecart rail pitch never enter this seat frame.
        if (realtime) {
            float partial = mc.getTimer().getGameTimeDeltaPartialTick(false);
            double x = real.tickCount == 0 ? real.getX() : net.minecraft.util.Mth.lerp(partial, real.xOld, real.getX());
            double y = real.tickCount == 0 ? real.getY() : net.minecraft.util.Mth.lerp(partial, real.yOld, real.getY());
            double z = real.tickCount == 0 ? real.getZ() : net.minecraft.util.Mth.lerp(partial, real.zOld, real.getZ());
            float yaw = net.minecraft.util.Mth.lerp(partial, real.yRotO, real.getYRot());
            anchor = new PoseTimeline.Sample(anchor.sequence(), anchor.tick(), x, y, z, yaw, yaw, 0, anchor.flags());
        } else if (!tracked && vehicle.vanillaChild) return;
        vehicle.anchor = anchor;
        if (realReady) { vehicle.drawable = true; vehicle.vanillaReady = true; vanillaVehicles++; return; }
        if (vehicleMeshes == null) vehicleMeshes = new VehicleMeshes();
        var asset = vehicleMeshes.get(vehicle.kind, vehicle.variant);
        if (asset == null) return;
        int texture = boundedTexture(asset.texture());
        if (texture == 0) return;
        vehicle.drawable = true;
        float x = (float)(anchor.x() - view.cameraX), y = (float)(anchor.y() - view.cameraY), z = (float)(anchor.z() - view.cameraZ);
        if (!frustum.sphere(x, y, z, 2) || x*x + y*y + z*z > Math.pow(subscription.radius() + 64, 2)) return;
        var transform = vehicle.transform.identity();
        if (vehicle.kind == ObjectPackets.VehicleKind.MINECART) {
            var body = vehicle.visual.sample(displayTick);
            if (tracked && vehicle.vanillaChild) {
                var cart = (net.minecraft.world.entity.vehicle.Minecart)real;
                double px = anchor.x(), py = anchor.y(), pz = anchor.z();
                var center = cart.getPos(px, py, pz);
                float yaw = anchor.bodyYaw(), pitch = cart.getXRot();
                double dx = 0, dy = 0, dz = 0;
                if (center != null) {
                    var front = cart.getPosOffs(px, py, pz, .3); var back = cart.getPosOffs(px, py, pz, -.3);
                    if (front == null) front = center;
                    if (back == null) back = center;
                    dx = center.x - px; dy = (front.y + back.y) / 2 - py; dz = center.z - pz;
                    var direction = back.subtract(front);
                    if (direction.lengthSqr() != 0) {
                        direction = direction.normalize(); yaw = (float)Math.toDegrees(Math.atan2(direction.z, direction.x));
                        pitch = (float)(Math.atan(direction.y) * 73);
                    }
                }
                body = new PoseTimeline.Sample(anchor.sequence(), anchor.tick(), dx, dy, dz, yaw, 0, pitch, anchor.flags());
            }
            transform.translate((float)body.x(), .375f + (float)body.y(), (float)body.z())
                    .rotateY((float)Math.toRadians(180 - body.bodyYaw())).rotateZ((float)Math.toRadians(-body.pitch())).scale(-1, -1, 1);
        } else transform.translate(0, .375f, 0).rotateY((float)Math.toRadians(180 - anchor.bodyYaw())).scale(-1, -1, 1).rotateY((float)Math.PI / 2);
        instances.add(new DistantObjectRenderer.Instance(asset.mesh(), anchor.x(), anchor.y(), anchor.z(), transform, WHITE, texture, 0, 1, 10000, vehicle.historyBase));
        visibleVehicles++;
    }

    private static PoseTimeline.Sample compose(PoseTimeline.Sample parent, PoseTimeline.Sample child) {
        double angle = Math.toRadians(parent.bodyYaw()), cosine = Math.cos(angle), sine = Math.sin(angle);
        return new PoseTimeline.Sample(child.sequence(), child.tick(), parent.x() + cosine*child.x() - sine*child.z(),
                parent.y() + child.y(), parent.z() + sine*child.x() + cosine*child.z(),
                parent.bodyYaw() + child.bodyYaw(), parent.bodyYaw() + child.headYaw(), child.pitch(), child.flags());
    }

    private static void retireObjects(double displayTick) {
        for (var iterator = retirements.entrySet().iterator(); iterator.hasNext();) {
            var retired = iterator.next();
            if (displayTick < retired.getValue()) continue;
            players.remove(retired.getKey()); vehicles.remove(retired.getKey()); TrainClient.remove(retired.getKey()); SubLevelClient.remove(retired.getKey()); iterator.remove();
        }
    }

    /** Resource-model capture must be rebuilt after resource reload; fixed player geometry is reusable. */
    public static void reloadModels() {
        clearDraws();
        TrainClient.reload();
        SubLevelClient.reload();
        TrackClient.reload();
        //? if >=1.21.1 {
        VetturaRoadClient.reload();
        //?}
        armorModels.close();
        if (vehicleMeshes != null) { vehicleMeshes.close(); vehicleMeshes = null; }
        for (var player : players.values()) player.historyBase = reserveHistory();
        for (var vehicle : vehicles.values()) vehicle.historyBase = reserveHistory();
    }

    private static void clearDraws() {
        SubLevelClient.clearDraws();
        if (submitted && pipeline != null && !pipeline.isFreed()) pipeline.getObjectRenderer().setInstances(List.of());
        submitted = false;
        instances.clear();
        freeRetiredShapeMeshes();
    }
    // Tick can detach a shape before the previous render list is replaced.
    static void releaseShapeMeshes(List<ObjectMesh> meshes, boolean beforeDraw, Runnable releaseBudget) {
        if (submitted && !beforeDraw) retiredShapeMeshes.add(new RetiredShapeMeshes(new ArrayList<>(meshes), releaseBudget));
        else new RetiredShapeMeshes(meshes, releaseBudget).free();
        meshes.clear();
    }
    private static void freeRetiredShapeMeshes() {
        for (var retired : retiredShapeMeshes) retired.free();
        retiredShapeMeshes.clear();
    }
    private static void closeScene() {
        clearDraws(); players.clear(); vehicles.clear(); retirements.clear(); if (meshes != null) { meshes.close(); meshes = null; }
        TrainClient.close();
        SubLevelClient.close();
        TrackClient.close();
        armorModels.close();
        if (armorMeshes != null) { armorMeshes.close(); armorMeshes = null; }
        if (vehicleMeshes != null) { vehicleMeshes.close(); vehicleMeshes = null; }
        pipeline = null; clockReady = false; newestServerTick = 0; lastDisplayTick = Double.NaN; visible = 0; vanilla = 0;
        visibleVehicles = vanillaVehicles = 0;
    }
    public static int subscribed() { return players.size(); }
    public static int visible() { return visible; }
    public static int vanilla() { return vanilla; }
    public static int visibleVehicles() { return visibleVehicles; }
    /** Low-frequency troubleshooting snapshot; never called by the render loop. */
    private static Map<String, Object> summary() {
        var result = new LinkedHashMap<String, Object>();
        result.put("epoch", epoch); result.put("wireEpoch", wireEpoch);
        result.put("enabled", subscription != null && subscription.enabled()); result.put("dimension", dimension);
        result.put("serverSampleAgeTicks", localTick - lastArrival);
        result.put("poseResets", poseResets); result.put("clockResets", clockResets); result.put("localTick", localTick);
        result.put("displayTick", Double.isFinite(lastDisplayTick) ? lastDisplayTick : null);
        result.putAll(TrainClient.diagnostics(localTick));
        result.putAll(SubLevelClient.diagnostics(localTick));
        result.putAll(TrackClient.diagnostics());
        //? if >=1.21.1 {
        result.putAll(VetturaRoadClient.diagnostics());
        //?}
        result.put("players", players.size()); result.put("visiblePlayers", visible);
        result.put("vehicles", vehicles.size()); result.put("visibleVehicles", visibleVehicles); result.put("vanillaVehicles", vanillaVehicles);
        return result;
    }
    public static Map<String, Object> diagnostics() {
        var result = summary();
        result.put("trainParents", TrainClient.parents());
        if (!vehicles.isEmpty()) {
            var vehicle = vehicles.values().iterator().next();
            result.put("vehicleKind", vehicle.kind); result.put("vehicleVariant", vehicle.variant);
            result.put("vehiclePose", vehicle.timeline.latest()); result.put("vehicleAnchor", vehicle.anchor);
            result.put("vehicleVisual", vehicle.visual.latest()); result.put("vehicleRealtime", vehicle.realtime);
        }
        var mc = Minecraft.getInstance();
        var relationships = new ArrayList<Map<String, Object>>(players.size());
        for (var entry : players.entrySet()) if (entry.getValue().frame != null) {
            var player = entry.getValue(); var frame = player.frame;
            var relation = new LinkedHashMap<String, Object>();
            relation.put("handle", entry.getKey()); relation.put("uuid", player.uuid); relation.put("parentHandle", frame.parentHandle());
            relation.put("relationVersion", frame.relationVersion()); relation.put("pose", frame.pose()); relation.put("draw", player.previousDraw);
            relationships.add(relation);
        }
        result.put("relationships", relationships);
        if (!players.isEmpty() && mc.level != null) {
            var player = players.values().iterator().next(); var pose = player.timeline.latest();
            result.put("pose", pose); result.put("age", localTick - player.lastArrivalTick);
            result.put("entityId", player.entityId); result.put("uuid", player.uuid);
            result.put("handle", players.keySet().iterator().next());
            if (player.frame != null) { result.put("parentHandle", player.frame.parentHandle()); result.put("relationVersion", player.frame.relationVersion()); }
            result.put("appearanceVersion", player.appearanceVersion); result.put("armor", player.armor);
            var entity = mc.level.getEntity(player.entityId);
            result.put("entity", entity == null ? "absent" : entity.position().toString());
            if (entity != null) {
                var p = mc.gameRenderer.getMainCamera().getPosition();
                result.put("vanillaShouldRender", mc.getEntityRenderDispatcher().shouldRender(entity, mc.levelRenderer.getFrustum(), p.x, p.y, p.z));
                result.put("chunkCompiled", mc.levelRenderer.isSectionCompiled(entity.blockPosition()));
            }
        }
        return result;
    }
    private static long reserveHistory() { nextHistoryKey = Math.addExact(nextHistoryKey, 64); return nextHistoryKey; }
    static boolean connectionActive() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.getConnection().isConnected();
    }
    private static int boundedTexture(net.minecraft.resources.ResourceLocation location) {
        var manager = Minecraft.getInstance().getTextureManager();
        var texture = manager.getTexture(location, null);
        if (texture == null) {
            if (textureUploads == 1) return 0;
            textureUploads++;
            texture = manager.getTexture(location);
        }
        return texture.getId();
    }
    private ObjectClient() {}
}
