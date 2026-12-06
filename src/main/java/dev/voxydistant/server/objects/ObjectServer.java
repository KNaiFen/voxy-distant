package dev.voxydistant.server.objects;

import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.ObjectPackets;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.PlayerArmor;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.objects.TrainPackets;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.compat.sable.SableSources;
import dev.voxydistant.objects.TrackPackets;
import dev.voxydistant.objects.TrainShapeCodec;
import dev.voxydistant.objects.create.CarriageData;
import dev.voxydistant.compat.create.CreateSources;
import dev.voxydistant.server.RemoteServer;
import dev.voxydistant.server.ObjectSendArbiter;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.ChestBoat;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.ToIntFunction;

/** Server-thread player directory and bounded object control/pose sender. */
public final class ObjectServer {
    private static ObjectServer instance;
    private final MinecraftServer server;
    private final Map<UUID, Observer> observers = new LinkedHashMap<>();
    private final Map<ServerLevel, List<ServerPlayer>> playersByLevel = new HashMap<>();
    private final List<Observer> activeObservers = new ArrayList<>();
    private final Set<UUID> desiredPlayers = new LinkedHashSet<>();
    private final Set<Parent> desiredParents = new HashSet<>();
    private final List<Known> relationSnapshot = new ArrayList<>();
    private final Map<UUID, PlayerSource> sources = new LinkedHashMap<>();
    private final Map<UUID, VehicleSource> vehicles = new LinkedHashMap<>();
    private final boolean create = dev.voxydistant.platform.Platform.isLoaded("create");
    private final TrainShapes trainShapes = new TrainShapes();
    private final Map<CarriageData.Key, CarriageData.Pose> trains = new LinkedHashMap<>();
    private final Map<SubLevelData.Key, SubLevelData.Pose> subLevels = new LinkedHashMap<>();
    private final Set<TrainShapes.Key> trainDemands = new HashSet<>();
    private final Set<SableShapes.Key> subLevelDemands = new LinkedHashSet<>();
    private final Set<UUID> retainedVehicles = new HashSet<>(), liveSourceIds = new HashSet<>();
    static final class SubLevelKnown {
        final int handle;
        SubLevelData.Pose pose;
        SubLevelKnown(int handle, SubLevelData.Pose pose) { this.handle = handle; this.pose = pose; }
    }
    static final class TrainKnown {
        final int handle;
        CarriageData.Pose pose;
        long removeTick;
        TrainKnown(int handle,CarriageData.Pose pose){this.handle=handle;this.pose=pose;}
    }
    private static final class ShapeSend {
        final long requestId;
        boolean offered, credited;
        int offset;
        ShapeSend(long requestId){this.requestId=requestId;}
    }
    private final Map<UUID, AppearanceState> appearances = new HashMap<>();
    private final Set<UUID> dirtyArmor = new HashSet<>();
    private final Set<UUID> dirtyTeleport = new HashSet<>();
    private final Map<UUID, Long> lastTeleportSequence = new HashMap<>();
    private record AppearanceState(int version, PlayerArmor armor) {}
    private record Parent(UUID vehicle,CarriageData.Key train) {}
    private record Boundary(int version, Parent parent, PoseTimeline.Sample pose) {}
    private static final class PlayerSource {
        PoseTimeline.Sample pose;
        Parent parent;
        int version = 1;
        final ArrayDeque<Boundary> boundaries = new ArrayDeque<>(8);
    }
    private static final class VehicleSource {
        final Entity entity;
        final ObjectPackets.VehicleKind kind;
        final int variant;
        PoseTimeline.Sample pose;
        ObjectPackets.VehicleVisual visual;
        VehicleSource(Entity entity, ObjectPackets.VehicleKind kind, int variant) {
            this.entity = entity; this.kind = kind; this.variant = variant;
        }
    }
    private int nextEpoch;
    private int observerCursor;
    private long tick;
    private int controlLeft;
    private int sentControls, sentPoses;
    private long diagnosticAt;

    private static final class Known {
        final UUID uuid;
        final int handle, entityId;
        final boolean vehicle;
        long lastSequence;
        long removeTick;
        int relationVersion;
        Parent parent;
        int lastAppearanceVersion;
        PoseTimeline.Sample lastPose;
        ObjectPackets.VehicleVisual lastVisual;
        boolean removing;
        Known(UUID uuid, int handle, int entityId, PoseTimeline.Sample pose, int appearanceVersion, boolean vehicle) {
            this.uuid = uuid; this.handle = handle; this.entityId = entityId; this.lastSequence = pose.sequence(); this.lastPose = pose;
            this.lastAppearanceVersion = appearanceVersion; this.vehicle = vehicle;
        }
    }
    static final class Observer {
        final ServerPlayer player;
        int epoch;
        final Map<UUID, Known> known = new LinkedHashMap<>();
        final Map<CarriageData.Key,TrainKnown> trains=new LinkedHashMap<>();
        final Map<TrainShapes.Key,ShapeSend> shapes=new LinkedHashMap<>();
        final Map<SubLevelData.Key, SubLevelKnown> subLevels = new LinkedHashMap<>();
        final Map<SableShapes.Key, ShapeSend> subLevelShapes = new LinkedHashMap<>();
        final TrackServer.View tracks = new TrackServer.View();
        boolean reset = true, enabled;
        int radius, capacity = 1, bandwidth, nextHandle, controls, shapeCursor, subLevelShapeCursor;
        int poseLane, playerPoseCursor, trainPoseCursor, subLevelPoseCursor;
        boolean addFirst;
        Observer(ServerPlayer player, int epoch) { this.player = player; this.epoch = epoch; }
        int size() { return known.size() + trains.size() + subLevels.size(); }
    }

    private ObjectServer(MinecraftServer server) { this.server = server; }

    public static void start(MinecraftServer server) { StraightTrackSources.reset(); instance = new ObjectServer(server); }
    public static void stop(MinecraftServer server) {
        var current=instance;
        if(current==null||current.server!=server)return;
        instance=null;
        try { current.trainShapes.close(); }
        finally { StraightTrackSources.reset(); }
    }
    public static void playerJoined(ServerPlayer player) { if(instance!=null)instance.add(player); }
    public static void playerLeft(UUID player) { if(instance!=null)instance.remove(player); }
    public static void playerReplaced(ServerPlayer player) { if(instance!=null)instance.replace(player); }
    public static void equipmentChanged(ServerPlayer player, net.minecraft.world.entity.EquipmentSlot slot) {
        if(instance!=null) switch(slot) {
            case HEAD, CHEST, LEGS, FEET -> instance.dirtyArmor.add(player.getUUID());
        }
    }
    public static void serverTick() { if(instance!=null)instance.tick(); }

    private void add(ServerPlayer player) {
        if (ObjectProtocol.hasClientChannel(player)) {
            this.nextEpoch = Math.incrementExact(this.nextEpoch);
            this.observers.put(player.getUUID(), new Observer(player, this.nextEpoch));
        }
    }
    private void remove(UUID uuid) {
        RemoteServer.clearObjectSends(uuid);
        this.observers.remove(uuid);
        this.sources.remove(uuid);
        this.appearances.remove(uuid);
        this.dirtyArmor.remove(uuid);
        this.dirtyTeleport.remove(uuid);
        this.lastTeleportSequence.remove(uuid);
        for (Observer observer : this.observers.values()) {
            Known known = observer.known.get(uuid);
            if (known != null) known.removing = true;
        }
    }
    private void replace(ServerPlayer player) { this.remove(player.getUUID()); this.add(player); }

    /** Called after the server connection applies an authoritative position discontinuity. */
    public static void teleported(ServerPlayer player) {
        if (instance != null) instance.dirtyTeleport.add(player.getUUID());
    }

    /** Successful vanilla command teleport; passengers are moved without the player connection hook. */
    public static void teleportedVehicle(Entity vehicle) {
        if (instance == null || vehicle.isRemoved() || vehicleKind(vehicle) == null) return;
        instance.dirtyTeleport.add(vehicle.getUUID());
        for (Entity passenger : vehicle.getPassengers()) if (passenger instanceof ServerPlayer player)
            instance.dirtyTeleport.add(player.getUUID());
    }

    public static void subscribe(ServerPlayer player, ObjectPackets.Subscription message) {
        if (instance == null || player == null) return;
        Observer observer = instance.observers.get(player.getUUID());
        if (observer == null || observer.player != player || observer.reset || observer.epoch != message.epoch()) return;
        RemoteServer.clearObjectSends(player.getUUID());
        observer.enabled = message.enabled();
        observer.radius = Math.min(message.radius(), DistantConfig.SERVER_OBJECT_RADIUS.get());
        observer.capacity = Math.min(message.capacity(), DistantConfig.SERVER_OBJECT_LIMIT.get());
        observer.bandwidth = message.bandwidthKiB();
    }

    public static void subscribeTracks(ServerPlayer player, TrackPackets.Subscription message) {
        if (instance == null || player == null) return;
        var observer = instance.observers.get(player.getUUID());
        if (observer == null || observer.player != player || observer.reset || observer.epoch != message.epoch()) return;
        RemoteServer.clearObjectSends(player, ObjectSendArbiter.Lane.TRACK);
        TrackServer.subscribe(observer.tracks, message);
    }

    private void tick() {
        this.tick=this.server.getTickCount();
        if(this.create){
            this.trains.clear();
            for(var pose:CreateSources.samples())this.trains.put(pose.key(),pose);
            try {
                for(var observer:this.observers.values())if(observer.enabled&&DistantConfig.SERVER_OBJECTS.get())
                    trainDemands.addAll(observer.shapes.keySet());
                this.trainShapes.tick(trainDemands,this.tick);
            } finally { trainDemands.clear(); }
        }
        if (SableSources.active()) {
            subLevels.clear();
            SableSources.copyPosesInto(subLevels);
            try {
                if (DistantConfig.SERVER_OBJECTS.get()) for (var observer : observers.values()) {
                    if (observer.enabled) subLevelDemands.addAll(observer.subLevelShapes.keySet());
                }
                SableSources.demand(subLevelDemands);
            } finally { subLevelDemands.clear(); }
        }
        StraightTrackSources.begin();
        if (this.observers.isEmpty()) { StraightTrackSources.tick(); return; }
        boolean sampling = DistantConfig.SERVER_OBJECTS.get() && this.observers.values().stream().anyMatch(observer -> observer.enabled);
        boolean samplePose = (this.tick & 3) == 0;
        if (sampling) {
            for (ServerPlayer player : this.server.getPlayerList().getPlayers()) {
                this.playersByLevel.computeIfAbsent(player.serverLevel(), ignored -> new ArrayList<>()).add(player);
                if (!samplePose) continue;
                if (!this.appearances.containsKey(player.getUUID())) this.dirtyArmor.add(player.getUUID());
                Entity riding = player.getVehicle();
                ObjectPackets.VehicleKind kind = vehicleKind(riding);
                if (kind != null) {
                    int variant = riding instanceof Boat boat ? boat.getVariant().ordinal() : 0;
                    var existing = this.vehicles.get(riding.getUUID());
                    if (existing != null && (existing.entity != riding || existing.variant != variant)) {
                        for (var observer : this.observers.values()) if (observer.known.containsKey(riding.getUUID())) this.resetObserver(observer);
                        this.vehicles.remove(riding.getUUID());
                    }
                    var vehicle = this.vehicles.computeIfAbsent(riding.getUUID(), uuid -> new VehicleSource(riding, kind,
                            variant));
                    if (vehicle.pose == null || vehicle.pose.tick() != this.tick) this.sampleVehicle(vehicle);
                }
                var rider=this.create?CreateSources.rider(player):null;
                Parent parent = kind != null ? new Parent(riding.getUUID(),null) : rider != null&&this.trains.containsKey(rider.parent()) ? new Parent(null,rider.parent()) : null;
                int flags = (player.isCrouching() ? 1 : 0) | (player.isSprinting() ? 2 : 0)
                        | (player.isVisuallySwimming() ? 4 : 0) | (player.isFallFlying() ? 8 : 0)
                        | (player.isInvisible() ? 16 : 0) | (player.isSleeping() ? 64 : 0);
                double px = player.getX(), py = player.getY(), pz = player.getZ();
                float body = player.yBodyRot, head = player.yHeadRot;
                float worldYOffset=0;
                if (parent != null&&parent.vehicle()!=null) {
                    Vec3 relative = player.position().subtract(riding.position()).yRot(riding.getYRot() * ((float)Math.PI / 180));
                    px = relative.x; py = relative.y; pz = relative.z;
                    body -= riding.getYRot(); head -= riding.getYRot();
                }else if(parent!=null){
                    px=rider.x();py=rider.y();pz=rider.z();worldYOffset=rider.worldYOffset();
                    float parentYaw=this.trains.get(parent.train()).yaw();body-=parentYaw;head-=parentYaw;
                }
                var pose = new PoseTimeline.Sample(this.tick, this.tick, quantize(px), quantize(py), quantize(pz),
                        angle(body), angle(head), angle(player.getXRot()), flags,worldYOffset);
                var source = this.sources.computeIfAbsent(player.getUUID(), uuid -> new PlayerSource());
                if (source.pose != null && !java.util.Objects.equals(parent, source.parent)) {
                    source.version = Math.incrementExact(source.version);
                    if (source.boundaries.size() == 8) source.boundaries.removeFirst();
                    source.boundaries.add(new Boundary(source.version, parent, pose));
                }
                source.parent = parent; source.pose = pose;
                if (this.dirtyTeleport.remove(player.getUUID())) this.lastTeleportSequence.put(player.getUUID(), this.tick);
            }
        }
        if (sampling && samplePose) {
            for (var source : this.sources.values()) {
                if (source.parent != null&&source.parent.vehicle()!=null) retainedVehicles.add(source.parent.vehicle());
                for (var boundary : source.boundaries) if (boundary.parent != null&&boundary.parent.vehicle()!=null) retainedVehicles.add(boundary.parent.vehicle());
            }
            for (var observer : this.observers.values()) for (var known : observer.known.values()) if (known.vehicle) retainedVehicles.add(known.uuid);
            this.vehicles.keySet().retainAll(retainedVehicles);
            retainedVehicles.clear();
            liveSourceIds.addAll(this.sources.keySet()); liveSourceIds.addAll(this.vehicles.keySet());
            this.dirtyTeleport.retainAll(liveSourceIds); this.lastTeleportSequence.keySet().retainAll(liveSourceIds);
            liveSourceIds.clear();
        }
        if (sampling) {
            for (UUID uuid : this.dirtyArmor) {
                ServerPlayer player = this.server.getPlayerList().getPlayer(uuid);
                AppearanceState previous = this.appearances.get(uuid);
                PlayerArmor armor = PlayerArmor.capture(player);
                if (previous == null) this.appearances.put(uuid, new AppearanceState(1, armor));
                else if (!armor.equals(previous.armor()))
                    this.appearances.put(uuid, new AppearanceState(Math.incrementExact(previous.version()), armor));
            }
            this.dirtyArmor.clear();
        }
        this.controlLeft = 128;
        var active = this.activeObservers;
        for (var observer : this.observers.values()) active.add(observer);
        try {
            int first = Math.floorMod(this.observerCursor++, active.size());
            for (int i = 0; i < active.size(); i++) this.send(active.get((first + i) % active.size()));
        } finally {
            active.clear();
            this.playersByLevel.values().forEach(List::clear);
        }
        StraightTrackSources.tick();
        if (dev.voxydistant.DebugLog.enabled()) {
            long now = System.nanoTime();
            if (now - this.diagnosticAt >= java.util.concurrent.TimeUnit.SECONDS.toNanos(DistantConfig.DEBUG_INTERVAL.get())) {
                this.diagnosticAt = now;
                int enabled = 0, known = 0, shapes = 0, offered = 0, credited = 0, knownSubLevels = 0, subLevelRequests = 0;
                for (var observer : this.observers.values()) {
                    if (observer.enabled) enabled++;
                    known += observer.trains.size(); shapes += observer.shapes.size();
                    knownSubLevels += observer.subLevels.size(); subLevelRequests += observer.subLevelShapes.size();
                    for (var shape : observer.shapes.values()) { if (shape.offered) offered++; if (shape.credited) credited++; }
                }
                dev.voxydistant.DebugLog.log("SERVER objects enabled={} create={} observers={} subscribed={} train_poses={} known_trains={} shape_requests={} offered={} credited={} shapes={} tracks={} sends={} sublevels={} known_sublevels={} sublevel_requests={} sublevel_shapes={}",
                        DistantConfig.SERVER_OBJECTS.get(), this.create, this.observers.size(), enabled, this.trains.size(), known, shapes, offered, credited,
                        this.trainShapes.diagnostics(), StraightTrackSources.diagnostics(), RemoteServer.objectSendDiagnostics(),
                        subLevels.size(), knownSubLevels, subLevelRequests, SableSources.active() ? SableSources.shapes().diagnostics() : Map.of());
            }
        }
    }

    private void send(Observer observer) {
        var connection = observer.player.connection.getConnection();
        if (connection.channel() == null || !connection.channel().isWritable()) { RemoteServer.clearObjectSends(observer.player.getUUID()); return; }
        observer.controls = 0;
        RemoteServer.beginObjectSend(observer.player);
        try {
            // An admitted bulk lane must remain reachable even when dynamic control/poses wait.
            var first = RemoteServer.objectBulkLane(observer.player);
            if (observer.reset) first = null;
            if (first == ObjectSendArbiter.Lane.TRACK) this.sendTracks(observer);
            else if (first == ObjectSendArbiter.Lane.TRAIN) this.sendTrainShapes(observer);
            else if (first == ObjectSendArbiter.Lane.SUBLEVEL) this.sendSubLevelShapes(observer);
            this.sendDynamic(observer);
            if (!observer.reset) {
                if (first != ObjectSendArbiter.Lane.TRACK) this.sendTracks(observer);
                if (first != ObjectSendArbiter.Lane.TRAIN) this.sendTrainShapes(observer);
                if (first != ObjectSendArbiter.Lane.SUBLEVEL) this.sendSubLevelShapes(observer);
            }
        } finally {
            this.desiredPlayers.clear(); this.desiredParents.clear(); this.relationSnapshot.clear();
            RemoteServer.endObjectSend(observer.player);
        }
    }
    private void sendTracks(Observer observer) {
        TrackServer.tick(observer.tracks, observer.player, observer.epoch, this.create, (message, bytes, permitted) -> this.trackControl(observer, message, bytes, permitted));
    }
    private void sendDynamic(Observer observer) {
        String observerDimension = observer.player.level().dimension().location().toString();
        if (observer.reset) {
            if (!this.control(observer, new ObjectPackets.Reset(observer.epoch,
                    observerDimension, this.tick, DistantConfig.SERVER_OBJECT_LIMIT.get()), 320)) return;
            observer.reset = false;
        }
        boolean enabled = observer.enabled && DistantConfig.SERVER_OBJECTS.get();
        int radius = Math.min(observer.radius, DistantConfig.SERVER_OBJECT_RADIUS.get());
        int capacity = Math.min(observer.capacity, DistantConfig.SERVER_OBJECT_LIMIT.get());
        // Previous train slots yield before players and their vanilla parent closure.
        var desiredPlayers = this.desiredPlayers;
        var desiredParents = this.desiredParents;
        if (enabled) for (ServerPlayer target : this.playersByLevel.getOrDefault(observer.player.serverLevel(), List.of())) {
            UUID uuid = target.getUUID(); PlayerSource source = this.sources.get(uuid);
            Known old = observer.known.get(uuid);
            double range = radius + (old == null ? 0 : 64.0);
            if (source == null || !eligible(observer.player, target)
                    || observer.player.distanceToSqr(target) > range * range) continue;
            if (source.parent != null && !this.usableParent(source.parent)) continue;
            int added = 1 + (source.parent != null && !desiredParents.contains(source.parent) ? 1 : 0);
            if (desiredPlayers.size() + desiredParents.size() + added > capacity) continue;
            desiredPlayers.add(uuid); if (source.parent != null) desiredParents.add(source.parent);
        }
        int playerSlots=desiredPlayers.size()+desiredParents.size();
        if((!observer.trains.isEmpty()||!observer.shapes.isEmpty())
                && !this.removeTrains(observer,observerDimension,enabled,radius,capacity-playerSlots,desiredParents))return;
        int otherTrains = observer.trains.size();
        for (var parent : desiredParents) if (parent.train() != null && observer.trains.containsKey(parent.train())) otherTrains--;
        if ((!observer.subLevels.isEmpty() || !observer.subLevelShapes.isEmpty())
                && !removeSubLevels(observer, observerDimension, enabled, radius, capacity - playerSlots - otherTrains)) return;
        for (Known known : observer.known.values()) if (!known.vehicle) {
            ServerPlayer target = this.server.getPlayerList().getPlayer(known.uuid);
            if (!desiredPlayers.contains(known.uuid) || target.getId() != known.entityId) known.removing = true;
        }
        for (Iterator<Map.Entry<UUID, Known>> entries = observer.known.entrySet().iterator(); entries.hasNext();) {
            Known known = entries.next().getValue();
            if (known.vehicle || !known.removing) continue;
            if (!this.control(observer, new ObjectPackets.Removed(observer.epoch, known.handle, this.tick), 32)) return;
            this.releasedParent(observer, known.parent, this.tick); entries.remove();
        }
        if (!this.removeVehicles(observer, desiredParents)) return;
        if (!observer.known.isEmpty()) {
            for (Known known : observer.known.values()) this.relationSnapshot.add(known);
            for (Known known : this.relationSnapshot) {
                if (known.vehicle) continue;
                PlayerSource source = this.sources.get(known.uuid);
                if (known.relationVersion == source.version) continue;
                boolean reset = source.version - known.relationVersion >= 8 || source.boundaries.isEmpty()
                        || source.boundaries.getFirst().version > known.relationVersion + 1;
                if (!reset) for (var boundary : source.boundaries) if (boundary.version > known.relationVersion
                        && boundary.parent != null && (!usableParent(boundary.parent)
                            || !this.parentKnown(observer,boundary.parent) && this.parentTick(boundary.parent) > boundary.pose.tick())) {
                    reset = true; break;
                }
                if (reset) {
                    int parent = this.ensureParent(observer, source.parent, capacity);
                    if (parent < 0) return;
                    if (!this.control(observer, new ObjectPackets.Relation(observer.epoch, known.handle, source.version, parent, source.pose, true), 100)) return;
                    this.releasedParent(observer, known.parent, source.pose.tick());
                    known.parent = source.parent; known.relationVersion = source.version;
                    known.lastPose = source.pose; known.lastSequence = source.pose.sequence();
                } else for (var boundary : source.boundaries) if (boundary.version > known.relationVersion) {
                    int parent = this.ensureParent(observer, boundary.parent, capacity);
                    if (parent < 0) return;
                    if (!this.control(observer, new ObjectPackets.Relation(observer.epoch, known.handle, boundary.version, parent, boundary.pose, false), 100)) return;
                    this.releasedParent(observer, known.parent, boundary.pose.tick());
                    known.parent = boundary.parent; known.relationVersion = boundary.version;
                    known.lastPose = boundary.pose; known.lastSequence = boundary.pose.sequence();
                }
            }
        }
        if (!this.removeVehicles(observer, desiredParents)) return;
        if (!enabled) return;
        if (!observer.known.isEmpty()) for (Known known : observer.known.values()) {
            if (known.vehicle) continue;
            AppearanceState appearance = this.appearances.get(known.uuid);
            if (known.lastAppearanceVersion == appearance.version()) continue;
            if (!this.control(observer, new ObjectPackets.Appearance(observer.epoch, known.handle, appearance.version(), appearance.armor()),
                    64 + ObjectPackets.armorBytes(appearance.armor()))) return;
            known.lastAppearanceVersion = appearance.version();
        }
        // After a pose turn, give a new object a chance even with only one packet's credit.
        boolean addFirst = observer.addFirst;
        if (addFirst) {
            int before = observer.size();
            if (!addPlayers(observer, capacity, true) || observer.size() == before && !addTrains(observer, observerDimension, radius, capacity, true)
                    || observer.size() == before && !addSubLevels(observer, observerDimension, radius, capacity, true)) return;
            observer.addFirst = false;
        }
        if (observer.size() != 0 && !sendPoseRotation(observer, playerPoses(observer, batch -> flushPoses(observer, batch)), trainPoses(observer, trains, batch -> flushTrainPoses(observer, batch)),
                subLevelPoses(observer, subLevels, batch -> flushSubLevelPoses(observer, batch)), !addFirst)) return;
        if (addPlayers(observer, capacity, false) && addTrains(observer, observerDimension, radius, capacity, false))
            addSubLevels(observer, observerDimension, radius, capacity, false);
    }

    private boolean addPlayers(Observer observer, int capacity, boolean one) {
        for (UUID uuid : desiredPlayers) {
            if (observer.known.containsKey(uuid)) continue;
            PlayerSource source = this.sources.get(uuid);
            if (this.tick - source.pose.tick() >= 4) continue;
            int parent = this.ensureParent(observer, source.parent, capacity);
            if (parent < 0) return false;
            if (observer.size() >= capacity) { this.resetObserver(observer); return false; }
            ServerPlayer target = this.server.getPlayerList().getPlayer(uuid);
            int handle = observer.nextHandle = Math.incrementExact(observer.nextHandle);
            AppearanceState appearance = this.appearances.get(uuid);
            if (!this.control(observer, new ObjectPackets.PlayerAdded(observer.epoch, handle, uuid, target.getId(), appearance.version(), appearance.armor(),
                    source.pose, source.version, parent), 128 + ObjectPackets.armorBytes(appearance.armor()))) return false;
            Known known = new Known(uuid, handle, target.getId(), source.pose, appearance.version(), false);
            known.parent = source.parent; known.relationVersion = source.version; observer.known.put(uuid, known);
            if (one) break;
        }
        return true;
    }

    private PoseBatches<Known, Known> playerPoses(Observer observer, Predicate<List<Known>> send) {
        return new PoseBatches<>(observer.known.values(), observer.playerPoseCursor, 64, known -> known.handle, known -> {
            PoseTimeline.Sample latest = known.vehicle ? this.vehicles.get(known.uuid).pose : this.sources.get(known.uuid).pose;
            ObjectPackets.VehicleVisual visual = known.vehicle ? this.vehicles.get(known.uuid).visual : null;
            if (known.removing || latest == null || latest.sequence() <= known.lastSequence
                    || known.lastSequence >= this.lastTeleportSequence.getOrDefault(known.uuid, 0L)
                        && samePose(latest, known.lastPose) && java.util.Objects.equals(visual, known.lastVisual)
                        && latest.tick() - known.lastPose.tick() < 20) return null;
            return known.vehicle || known.relationVersion == this.sources.get(known.uuid).version ? known : null;
        }, batch -> {
            if (!send.test(batch)) return false;
            for (var known : batch) {
                known.lastPose = known.vehicle ? this.vehicles.get(known.uuid).pose : this.sources.get(known.uuid).pose;
                known.lastSequence = known.lastPose.sequence(); known.lastVisual = known.vehicle ? this.vehicles.get(known.uuid).visual : null;
            }
            return true;
        }, cursor -> observer.playerPoseCursor = cursor);
    }

    enum PoseResult { EMPTY, SENT, BLOCKED }

    // Known maps retain insertion order, and newly inserted handles strictly increase.
    static final class PoseBatches<T, P> {
        private final List<T> known;
        private final int limit;
        private final ToIntFunction<T> handle;
        private final Function<T, P> update;
        private final Predicate<List<P>> send;
        private final IntConsumer saveCursor;
        private int index, remaining;

        PoseBatches(java.util.Collection<T> known, int cursor, int limit, ToIntFunction<T> handle,
                    Function<T, P> update, Predicate<List<P>> send, IntConsumer saveCursor) {
            this.known = List.copyOf(known);
            this.limit = limit; this.handle = handle; this.update = update; this.send = send; this.saveCursor = saveCursor;
            remaining = this.known.size();
            while (index < remaining && handle.applyAsInt(this.known.get(index)) <= cursor) index++;
            if (index == remaining) index = 0;
        }

        PoseResult send() {
            ArrayList<P> batch = null;
            int first = 0, last = 0;
            while (remaining > 0 && (batch == null || batch.size() < limit)) {
                var item = known.get(index);
                if (++index == known.size()) index = 0;
                remaining--;
                var pose = update.apply(item);
                if (pose == null) continue;
                last = handle.applyAsInt(item);
                if (batch == null) {
                    batch = new ArrayList<>(Math.min(limit, remaining + 1));
                    first = last;
                }
                batch.add(pose);
            }
            if (batch == null) return PoseResult.EMPTY;
            if (!send.test(batch)) {
                saveCursor.accept(first - 1);
                return PoseResult.BLOCKED;
            }
            saveCursor.accept(last);
            return PoseResult.SENT;
        }
    }

    static boolean sendPoseRotation(Observer observer, PoseBatches<?, ?> players, PoseBatches<?, ?> trains,
                                    PoseBatches<?, ?> subLevels, boolean giveAddsNextTurn) {
        int lane = observer.poseLane;
        for (int empty = 0; empty < 3; lane = (lane + 1) % 3) {
            var result = (lane == 0 ? players : lane == 1 ? trains : subLevels).send();
            if (result == PoseResult.BLOCKED) { observer.poseLane = lane; return false; }
            if (result == PoseResult.EMPTY) empty++;
            else {
                observer.poseLane = (lane + 1) % 3;
                if (giveAddsNextTurn) observer.addFirst = true;
                empty = 0;
            }
        }
        return true;
    }

    private boolean flushPoses(Observer observer, List<Known> poses) {
        if (!RemoteServer.tryObjectSend(observer.player, 64 + 80 * poses.size(), observer.bandwidth)) return false;
        var values = new ArrayList<ObjectPackets.Pose>(poses.size());
        for (Known known : poses) {
            PoseTimeline.Sample latest = known.vehicle ? this.vehicles.get(known.uuid).pose : this.sources.get(known.uuid).pose;
            if (known.lastSequence < this.lastTeleportSequence.getOrDefault(known.uuid, 0L)) {
                latest = new PoseTimeline.Sample(latest.sequence(), latest.tick(), latest.x(), latest.y(), latest.z(),
                        latest.bodyYaw(), latest.headYaw(), latest.pitch(), latest.flags() | 32,latest.worldYOffset());
            }
            values.add(new ObjectPackets.Pose(known.handle, latest, known.relationVersion, known.vehicle ? this.vehicles.get(known.uuid).visual : null));
        }
        ObjectProtocol.send(observer.player, new ObjectPackets.Poses(observer.epoch, List.copyOf(values)));
        this.sentPoses += poses.size();
        return true;
    }

    private boolean trainEligible(Observer observer,String observerDimension,CarriageData.Pose pose,int radius,boolean known){
        if(pose.shapeVersion()==0||!pose.key().dimension().equals(observerDimension))return false;
        double dx=pose.x()-observer.player.getX(),dy=pose.y()-observer.player.getY(),dz=pose.z()-observer.player.getZ();
        double range=radius+(known?64:0);return dx*dx+dy*dy+dz*dz<=range*range;
    }
    private boolean removeTrains(Observer observer,String observerDimension,boolean enabled,int radius,int remaining,Set<Parent> desiredParents){
        int retained=0;
        for(var iterator=observer.trains.entrySet().iterator();iterator.hasNext();){
            var item=iterator.next();var current=this.trains.get(item.getKey());var known=item.getValue();
            var parent=new Parent(null,item.getKey());
            boolean required=desiredParents.contains(parent)||this.parentReferenced(observer,parent);
            if(current!=null&&(required||enabled&&retained<remaining&&trainEligible(observer,observerDimension,current,radius,true))){if(!desiredParents.contains(parent))retained++;continue;}
            if(this.parentReferenced(observer,parent))continue;
            long removed=known.removeTick!=0?known.removeTick:current==null?this.tick:current.tick();
            if(!this.control(observer,new ObjectPackets.Removed(observer.epoch,known.handle,removed),32))return false;
            iterator.remove();
        }
        pruneShapes(observer);
        return true;
    }
    private static boolean knownShape(Observer observer,TrainShapes.Key key){
        for(var known:observer.trains.values())if(known.pose.key().carriage().equals(key.carriage())&&known.pose.shapeVersion()==key.version())return true;
        return false;
    }
    private static void pruneShapes(Observer observer) {
        if (observer.shapes.keySet().removeIf(key -> !knownShape(observer, key)))
            RemoteServer.clearObjectSends(observer.player, ObjectSendArbiter.Lane.TRAIN);
    }
    private boolean addTrains(Observer observer,String observerDimension,int radius,int capacity,boolean one){
        for(var pose:this.trains.values()){
            if(observer.size()>=capacity)break;
            if(observer.trains.containsKey(pose.key())||!trainEligible(observer,observerDimension,pose,radius,false))continue;
            int handle=observer.nextHandle=Math.incrementExact(observer.nextHandle);
            if(!this.control(observer,new TrainPackets.Added(observer.epoch,handle,pose),TrainPackets.poseBytes(pose)))return false;
            observer.trains.put(pose.key(),new TrainKnown(handle,pose));
            if(one)break;
        }
        return true;
    }
    static PoseBatches<TrainKnown, TrainPackets.PoseItem> trainPoses(Observer observer,Map<CarriageData.Key,CarriageData.Pose> trains,
                                                                    Predicate<List<TrainPackets.PoseItem>> send){
        return new PoseBatches<>(observer.trains.values(),observer.trainPoseCursor,32,known->known.handle,known->{
            var pose=trains.get(known.pose.key());
            if(pose==null||pose.tick()<=known.pose.tick())return null;
            boolean boundary=pose.shapeVersion()!=known.pose.shapeVersion()||pose.initialYaw()!=known.pose.initialYaw()
                    ||pose.cutoffMin()!=known.pose.cutoffMin()||pose.cutoffMax()!=known.pose.cutoffMax()||!sameBogeyMetadata(pose,known.pose)
                    ||pose.entityId()!=known.pose.entityId()||!java.util.Objects.equals(pose.entityUuid(),known.pose.entityUuid());
            boolean moving=pose.x()!=known.pose.x()||pose.y()!=known.pose.y()||pose.z()!=known.pose.z()
                    ||pose.yaw()!=known.pose.yaw()||pose.pitch()!=known.pose.pitch()||!pose.bogeys().equals(known.pose.bogeys());
            return !boundary&&pose.tick()-known.pose.tick()<(moving?2:20)?null:new TrainPackets.PoseItem(known.handle,pose);
        },batch->{
            if(!send.test(batch))return false;
            for(var item:batch)observer.trains.get(item.pose().key()).pose=item.pose();
            return true;
        },cursor->observer.trainPoseCursor=cursor);
    }
    private void sendTrainShapes(Observer observer) {
        if (!observer.enabled || !DistantConfig.SERVER_OBJECTS.get()) { observer.shapes.clear(); return; }
        pruneShapes(observer);
        if (observer.shapes.isEmpty()) return;
        var shapeSends=new ArrayList<>(observer.shapes.entrySet());
        int first=Math.floorMod(observer.shapeCursor++,shapeSends.size());
        boolean sent = false;
        for(int attempt=0;attempt<shapeSends.size();attempt++){
            var item=shapeSends.get((first+attempt)%shapeSends.size());
            var send=item.getValue();
            var unavailable=this.trainShapes.unavailable(item.getKey());
            if(unavailable!=null){
                if(!this.control(observer,new TrainPackets.ShapeUnavailable(observer.epoch,item.getKey().carriage(),item.getKey().version(),send.requestId,unavailable),72))return;
                observer.shapes.remove(item.getKey());return;
            }
            var entry=this.trainShapes.ready(item.getKey());if(entry==null)continue;
            var encoded=entry.encoded;var key=item.getKey();
            if(!send.offered){
                if(!RemoteServer.tryObjectShapeSend(observer.player,96,observer.bandwidth,!sent&&observer.controls<16&&this.controlLeft>0))return;
                ObjectProtocol.send(observer.player,new TrainPackets.ShapeOffer(observer.epoch,key.carriage(),key.version(),send.requestId,encoded.compressed(),encoded.rawLength(),encoded.bytes().length,entry.shape.blocks().size(),entry.shape.unsupportedDataBlocks()));
                observer.controls++;this.controlLeft--;this.sentControls++;send.offered=true;sent=true;continue;
            }
            if(!send.credited)continue;
            int count=Math.min(TrainShapeCodec.CHUNK_BYTES,encoded.bytes().length-send.offset);
            if(!RemoteServer.tryObjectShapeSend(observer.player,72+count,observer.bandwidth,!sent))return;
            byte[] bytes=java.util.Arrays.copyOfRange(encoded.bytes(),send.offset,send.offset+count);
            ObjectProtocol.send(observer.player,new TrainPackets.ShapeChunk(observer.epoch,key.carriage(),key.version(),send.requestId,send.offset,bytes));
            send.offset+=count;sent=true;
            if(send.offset==encoded.bytes().length)observer.shapes.remove(item.getKey());
            else {
                int next=Math.min(TrainShapeCodec.CHUNK_BYTES,encoded.bytes().length-send.offset);
                RemoteServer.tryObjectShapeSend(observer.player,72+next,observer.bandwidth,false);return;
            }
        }
    }
    private boolean flushTrainPoses(Observer observer,List<TrainPackets.PoseItem> batch){
        int bytes=64;for(var item:batch)bytes+=TrainPackets.poseBytes(item.pose());
        if(!RemoteServer.tryObjectSend(observer.player,bytes,observer.bandwidth))return false;
        ObjectProtocol.send(observer.player,new TrainPackets.Poses(observer.epoch,List.copyOf(batch)));
        this.sentPoses+=batch.size();return true;
    }
    private static boolean sameBogeyMetadata(CarriageData.Pose a,CarriageData.Pose b){
        if(a.bogeySpacing()!=b.bogeySpacing()||a.bogeys().size()!=b.bogeys().size())return false;
        for(int i=0;i<a.bogeys().size();i++){
            var x=a.bogeys().get(i);var y=b.bogeys().get(i);
            if(!x.type().equals(y.type())||!x.style().equals(y.style())||!x.size().equals(y.size())||x.upsideDown()!=y.upsideDown()||x.wheelRadius()!=y.wheelRadius())return false;
        }
        return true;
    }
    public static void shapeRequest(ServerPlayer player,TrainPackets.ShapeRequest request){
        var self=instance;if(self==null||player==null||!self.create)return;
        var observer=self.observers.get(player.getUUID());
        if(observer==null||observer.player!=player||observer.reset||!observer.enabled||observer.epoch!=request.epoch())return;
        var key=new TrainShapes.Key(request.key(),request.version());
        if(!knownShape(observer,key))return;
        // A pose update can invalidate both old slots after this tick's shape-send pass.
        pruneShapes(observer);
        var previous=observer.shapes.get(key);
        if(previous!=null){if(request.requestId()>previous.requestId){observer.shapes.put(key,new ShapeSend(request.requestId()));RemoteServer.clearObjectSends(player,ObjectSendArbiter.Lane.TRAIN);}}
        else if(observer.shapes.size()<2){observer.shapes.put(key,new ShapeSend(request.requestId()));RemoteServer.clearObjectSends(player,ObjectSendArbiter.Lane.TRAIN);}
    }
    public static void shapeCredit(ServerPlayer player,TrainPackets.ShapeCredit credit){
        var self=instance;if(self==null||player==null)return;
        var observer=self.observers.get(player.getUUID());
        if(observer==null||observer.player!=player||observer.reset||observer.epoch!=credit.epoch())return;
        var key=new TrainShapes.Key(credit.key(),credit.version());var send=observer.shapes.get(key);
        if(send==null||send.requestId!=credit.requestId())return;
        if(!credit.accepted()){observer.shapes.remove(key);RemoteServer.clearObjectSends(player,ObjectSendArbiter.Lane.TRAIN);return;}
        if(!knownShape(observer,key))return;
        if(!send.offered)throw new IllegalArgumentException("Train shape credit before offer");
        send.credited=true;
    }
    public static Map<String,Object> trainDiagnostics(){return instance==null?Map.of():instance.trainShapes.diagnostics();}

    private static boolean subLevelEligible(Observer observer, String observerDimension, SubLevelData.Pose pose, int radius, boolean known) {
        if (!pose.key().dimension().equals(observerDimension)) return false;
        double range = radius + (known ? 64 : 0);
        return observer.player.distanceToSqr(pose.x(), pose.y(), pose.z()) <= range * range;
    }

    private boolean removeSubLevels(Observer observer, String observerDimension, boolean enabled, int radius, int remaining) {
        int retained = 0;
        for (var it = observer.subLevels.values().iterator(); it.hasNext();) {
            var known = it.next(); var current = subLevels.get(known.pose.key());
            if (enabled && retained < remaining && current != null && subLevelEligible(observer, observerDimension, current, radius, true)) { retained++; continue; }
            if (!control(observer, new ObjectPackets.Removed(observer.epoch, known.handle, tick), 32)) return false;
            it.remove();
        }
        pruneSubLevelShapes(observer);
        return true;
    }

    private boolean addSubLevels(Observer observer, String observerDimension, int radius, int capacity, boolean one) {
        for (var pose : subLevels.values()) {
            if (observer.size() >= capacity) break;
            if (observer.subLevels.containsKey(pose.key()) || !subLevelEligible(observer, observerDimension, pose, radius, false)) continue;
            int handle = observer.nextHandle = Math.incrementExact(observer.nextHandle);
            if (!control(observer, new SubLevelPackets.Added(observer.epoch, handle, pose), SubLevelPackets.poseBytes(pose))) return false;
            observer.subLevels.put(pose.key(), new SubLevelKnown(handle, pose));
            if (one) break;
        }
        return true;
    }

    static PoseBatches<SubLevelKnown, SubLevelPackets.PoseItem> subLevelPoses(Observer observer, Map<SubLevelData.Key, SubLevelData.Pose> subLevels,
                                     Predicate<List<SubLevelPackets.PoseItem>> send) {
        return new PoseBatches<>(observer.subLevels.values(), observer.subLevelPoseCursor, 32, known -> known.handle, known -> {
            var pose = subLevels.get(known.pose.key());
            var old = known.pose;
            if (pose == null || pose.tick() <= old.tick()) return null;
            boolean boundary = pose.shapeVersion() != old.shapeVersion() || pose.dormant() != old.dormant();
            boolean moving = !pose.dormant() && (pose.x() != old.x() || pose.y() != old.y() || pose.z() != old.z()
                    || pose.qx() != old.qx() || pose.qy() != old.qy() || pose.qz() != old.qz() || pose.qw() != old.qw()
                    || pose.rx() != old.rx() || pose.ry() != old.ry() || pose.rz() != old.rz());
            return !boundary && pose.tick() - old.tick() < (moving ? 2 : 20) ? null : new SubLevelPackets.PoseItem(known.handle, pose);
        }, batch -> {
            if (!send.test(batch)) return false;
            for (var item : batch) observer.subLevels.get(item.pose().key()).pose = item.pose();
            return true;
        }, cursor -> observer.subLevelPoseCursor = cursor);
    }

    private boolean flushSubLevelPoses(Observer observer, List<SubLevelPackets.PoseItem> batch) {
        int bytes = 64;
        for (var item : batch) bytes += SubLevelPackets.poseBytes(item.pose());
        if (!RemoteServer.tryObjectSend(observer.player, bytes, observer.bandwidth)) return false;
        ObjectProtocol.send(observer.player, new SubLevelPackets.Poses(observer.epoch, List.copyOf(batch)));
        sentPoses += batch.size();
        return true;
    }

    private static boolean knownSubLevelShape(Observer observer, SableShapes.Key key) {
        var known = observer.subLevels.get(key.object());
        return known != null && known.pose.shapeVersion() == key.version();
    }

    private static void pruneSubLevelShapes(Observer observer) {
        if (observer.subLevelShapes.keySet().removeIf(key -> !knownSubLevelShape(observer, key)))
            RemoteServer.clearObjectSends(observer.player, ObjectSendArbiter.Lane.SUBLEVEL);
    }

    private void sendSubLevelShapes(Observer observer) {
        var backend = SableSources.shapes();
        if (backend == null || !observer.enabled || !DistantConfig.SERVER_OBJECTS.get()) { observer.subLevelShapes.clear(); return; }
        pruneSubLevelShapes(observer);
        if (observer.subLevelShapes.isEmpty()) return;
        var sends = new ArrayList<>(observer.subLevelShapes.entrySet());
        int first = Math.floorMod(observer.subLevelShapeCursor++, sends.size());
        boolean sent = false;
        for (int i = 0; i < sends.size(); i++) {
            var item = sends.get((first + i) % sends.size());
            var key = item.getKey(); var send = item.getValue();
            var unavailable = SableSources.unavailable(key);
            if (unavailable == null) unavailable = backend.unavailable(key);
            UUID id = key.object().id(); int version = key.version();
            if (unavailable != null) {
                if (control(observer, new SubLevelPackets.ShapeUnavailable(observer.epoch, id, version, send.requestId, unavailable), 72))
                    observer.subLevelShapes.remove(key);
                return;
            }
            var entry = backend.ready(key);
            if (entry == null) continue;
            var encoded = entry.encoded();
            if (!send.offered) {
                if (!RemoteServer.trySubLevelShapeSend(observer.player, 96, observer.bandwidth, !sent && observer.controls < 16 && controlLeft > 0)) return;
                ObjectProtocol.send(observer.player, new SubLevelPackets.ShapeOffer(observer.epoch, id, version, send.requestId,
                        encoded.compressed(), encoded.rawLength(), encoded.bytes().length, entry.blocks()));
                observer.controls++; controlLeft--; sentControls++; send.offered = true; sent = true;
                continue;
            }
            if (!send.credited) continue;
            int count = Math.min(SubLevelShapeCodec.CHUNK_BYTES, encoded.bytes().length - send.offset);
            if (!RemoteServer.trySubLevelShapeSend(observer.player, 72 + count, observer.bandwidth, !sent)) return;
            byte[] bytes = java.util.Arrays.copyOfRange(encoded.bytes(), send.offset, send.offset + count);
            ObjectProtocol.send(observer.player, new SubLevelPackets.ShapeChunk(observer.epoch, id, version, send.requestId, send.offset, bytes));
            send.offset += count; sent = true;
            if (send.offset == encoded.bytes().length) observer.subLevelShapes.remove(key);
            else {
                int next = Math.min(SubLevelShapeCodec.CHUNK_BYTES, encoded.bytes().length - send.offset);
                RemoteServer.trySubLevelShapeSend(observer.player, 72 + next, observer.bandwidth, false);
                return;
            }
        }
    }

    public static void subLevelShapeRequest(ServerPlayer player, SubLevelPackets.ShapeRequest request) {
        if (player == null || instance == null || !SableSources.active()) return;
        var observer = instance.observers.get(player.getUUID());
        if (observer == null || observer.player != player || observer.reset || !observer.enabled || observer.epoch != request.epoch()) return;
        var key = new SableShapes.Key(new SubLevelData.Key(request.id(), player.level().dimension().location().toString()), request.version());
        if (!knownSubLevelShape(observer, key)) return;
        pruneSubLevelShapes(observer);
        var previous = observer.subLevelShapes.get(key);
        if (previous == null ? observer.subLevelShapes.size() < 2 : request.requestId() > previous.requestId) {
            observer.subLevelShapes.put(key, new ShapeSend(request.requestId()));
            RemoteServer.clearObjectSends(player, ObjectSendArbiter.Lane.SUBLEVEL);
        }
    }

    public static void subLevelShapeCredit(ServerPlayer player, SubLevelPackets.ShapeCredit credit) {
        if (player == null || instance == null) return;
        var observer = instance.observers.get(player.getUUID());
        if (observer == null || observer.player != player || observer.reset || observer.epoch != credit.epoch()) return;
        var key = new SableShapes.Key(new SubLevelData.Key(credit.id(), player.level().dimension().location().toString()), credit.version());
        var send = observer.subLevelShapes.get(key);
        if (send == null || send.requestId != credit.requestId()) return;
        if (!credit.accepted()) {
            observer.subLevelShapes.remove(key);
            RemoteServer.clearObjectSends(player, ObjectSendArbiter.Lane.SUBLEVEL);
            return;
        }
        if (!knownSubLevelShape(observer, key)) return;
        if (!send.offered) throw new IllegalArgumentException("Sublevel shape credit before offer");
        send.credited = true;
    }

    private static boolean eligible(ServerPlayer observer, ServerPlayer target) {
        return target != observer && target.isAlive() && !target.isRemoved() && !target.isSpectator()
                && target.level() == observer.level() && !target.isInvisibleTo(observer);
    }
    private boolean control(Observer observer, Object message, int bytes) {
        if (!RemoteServer.tryObjectSend(observer.player, bytes, observer.bandwidth, observer.controls < 16 && this.controlLeft > 0)) return false;
        ObjectProtocol.send(observer.player, message); observer.controls++; this.controlLeft--; this.sentControls++;
        return true;
    }
    private boolean trackControl(Observer observer, Object message, int bytes, boolean permitted) {
        if (!RemoteServer.tryTrackSend(observer.player, bytes, observer.bandwidth, permitted && observer.controls < 16 && this.controlLeft > 0)) return false;
        ObjectProtocol.send(observer.player, message); observer.controls++; this.controlLeft--; this.sentControls++;
        return true;
    }
    private void resetObserver(Observer observer) {
        RemoteServer.clearObjectSends(observer.player.getUUID());
        observer.epoch = this.nextEpoch = Math.incrementExact(this.nextEpoch);
        observer.known.clear();observer.trains.clear();observer.shapes.clear(); observer.subLevels.clear(); observer.subLevelShapes.clear();
        observer.tracks.reset(); observer.nextHandle = 0; observer.reset = true;
        observer.poseLane = observer.playerPoseCursor = observer.trainPoseCursor = observer.subLevelPoseCursor = 0;
        observer.addFirst = false;
    }
    private boolean usableVehicle(UUID uuid) {
        VehicleSource source = this.vehicles.get(uuid);
        return source != null && !source.entity.isRemoved();
    }
    private boolean usableParent(Parent parent){return parent.vehicle()!=null?this.usableVehicle(parent.vehicle()):this.trains.containsKey(parent.train());}
    private boolean parentKnown(Observer observer,Parent parent){return parent.vehicle()!=null?observer.known.containsKey(parent.vehicle()):observer.trains.containsKey(parent.train());}
    private long parentTick(Parent parent){return parent.vehicle()!=null?this.vehicles.get(parent.vehicle()).pose.tick():this.trains.get(parent.train()).tick();}
    private boolean parentReferenced(Observer observer,Parent parent){
        for(var child:observer.known.values())if(!child.vehicle&&parent.equals(child.parent))return true;
        return false;
    }
    /** Returns -1 when a reliable parent add must wait or the observer needs an atomic reset. */
    private int ensureParent(Observer observer, Parent parent, int capacity) {
        if (parent == null) return 0;
        if(parent.train()!=null){
            var known=observer.trains.get(parent.train());if(known!=null)return known.handle;
            if(observer.size()>=capacity){this.resetObserver(observer);return -1;}
            var pose=this.trains.get(parent.train());
            int handle=observer.nextHandle=Math.incrementExact(observer.nextHandle);
            if(!this.control(observer,new TrainPackets.Added(observer.epoch,handle,pose),TrainPackets.poseBytes(pose)))return -1;
            observer.trains.put(parent.train(),new TrainKnown(handle,pose));return handle;
        }
        var uuid=parent.vehicle();
        Known known = observer.known.get(uuid);
        if (known != null) return known.handle;
        if (observer.size() >= capacity) { this.resetObserver(observer); return -1; }
        VehicleSource source = this.vehicles.get(uuid);
        int handle = observer.nextHandle = Math.incrementExact(observer.nextHandle);
        if (!this.control(observer, new ObjectPackets.VehicleAdded(observer.epoch, handle, uuid, source.entity.getId(), source.kind,
                source.variant, source.pose, source.visual), 128)) return -1;
        known = new Known(uuid, handle, source.entity.getId(), source.pose, 0, true);
        known.lastVisual = source.visual; observer.known.put(uuid, known);
        return handle;
    }
    private void releasedParent(Observer observer, Parent parent, long tick) {
        if (parent == null) return;
        if(parent.train()!=null){var known=observer.trains.get(parent.train());if(known!=null)known.removeTick=Math.max(known.removeTick,tick);return;}
        Known known = observer.known.get(parent.vehicle());
        if (known != null) known.removeTick = Math.max(known.removeTick, tick);
    }
    private boolean removeVehicles(Observer observer, Set<Parent> desiredParents) {
        for (var iterator = observer.known.values().iterator(); iterator.hasNext();) {
            Known known = iterator.next();
            var parent=new Parent(known.uuid,null);
            if (!known.vehicle || desiredParents.contains(parent)||this.parentReferenced(observer,parent)) continue;
            if (!this.control(observer, new ObjectPackets.Removed(observer.epoch, known.handle,
                    known.removeTick == 0 ? this.tick : known.removeTick), 32)) return false;
            iterator.remove();
        }
        return true;
    }
    private static ObjectPackets.VehicleKind vehicleKind(Entity entity) {
        if (entity != null && entity.getClass() == Boat.class && entity.getType() == EntityType.BOAT) return ObjectPackets.VehicleKind.BOAT;
        if (entity != null && entity.getClass() == ChestBoat.class && entity.getType() == EntityType.CHEST_BOAT) return ObjectPackets.VehicleKind.CHEST_BOAT;
        if (entity != null && entity.getClass() == Minecart.class && entity.getType() == EntityType.MINECART) return ObjectPackets.VehicleKind.MINECART;
        return null;
    }
    private void sampleVehicle(VehicleSource source) {
        Entity entity = source.entity;
        source.pose = new PoseTimeline.Sample(this.tick, this.tick, quantize(entity.getX()), quantize(entity.getY()), quantize(entity.getZ()),
                angle(entity.getYRot()), angle(entity.getYRot()), angle(entity.getXRot()), 0);
        if (this.dirtyTeleport.remove(entity.getUUID())) this.lastTeleportSequence.put(entity.getUUID(), this.tick);
        if (entity instanceof Minecart cart) {
            Vec3 center = cart.getPos(cart.getX(), cart.getY(), cart.getZ());
            float yaw = cart.getYRot(), pitch = cart.getXRot();
            float dx = 0, dy = 0, dz = 0;
            if (center != null) {
                Vec3 front = cart.getPosOffs(cart.getX(), cart.getY(), cart.getZ(), .3);
                Vec3 back = cart.getPosOffs(cart.getX(), cart.getY(), cart.getZ(), -.3);
                if (front == null) front = center;
                if (back == null) back = center;
                dx = (float)(center.x - cart.getX()); dy = (float)((front.y + back.y) / 2 - cart.getY()); dz = (float)(center.z - cart.getZ());
                Vec3 direction = back.subtract(front);
                if (direction.lengthSqr() != 0) {
                    direction = direction.normalize(); yaw = (float)Math.toDegrees(Math.atan2(direction.z, direction.x));
                    pitch = (float)(Math.atan(direction.y) * 73);
                }
            }
            source.visual = new ObjectPackets.VehicleVisual(dx, dy, dz, angle(yaw), pitch);
        }
    }
    private static double quantize(double value) { return Math.rint(value * 256) / 256; }
    private static float angle(float value) { return (short) Math.round(value * (65536.0 / 360)) * (360f / 65536); }
    private static boolean samePose(PoseTimeline.Sample a, PoseTimeline.Sample b) {
        return a.x() == b.x() && a.y() == b.y() && a.z() == b.z() && a.bodyYaw() == b.bodyYaw()
                && a.headYaw() == b.headYaw() && a.pitch() == b.pitch() && a.flags() == b.flags()&&a.worldYOffset()==b.worldYOffset();
    }
    public static int observers() { return instance == null ? 0 : instance.observers.size(); }
    public static int sentControls() { return instance == null ? 0 : instance.sentControls; }
    public static int sentPoses() { return instance == null ? 0 : instance.sentPoses; }
}
