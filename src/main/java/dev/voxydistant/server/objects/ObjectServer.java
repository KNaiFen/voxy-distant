package dev.voxydistant.server.objects;

import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.ObjectPackets;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.PlayerArmor;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.server.RemoteServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.ChestBoat;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Server-thread player directory and bounded object control/pose sender. */
public final class ObjectServer {
    private static ObjectServer instance;
    private final MinecraftServer server;
    private final Map<UUID, Observer> observers = new LinkedHashMap<>();
    private final Map<UUID, PlayerSource> sources = new LinkedHashMap<>();
    private final Map<UUID, VehicleSource> vehicles = new LinkedHashMap<>();
    private final Map<UUID, AppearanceState> appearances = new HashMap<>();
    private final Set<UUID> dirtyArmor = new HashSet<>();
    private final Set<UUID> dirtyTeleport = new HashSet<>();
    private final Map<UUID, Long> lastTeleportSequence = new HashMap<>();
    private record AppearanceState(int version, PlayerArmor armor) {}
    private record Boundary(int version, UUID parent, PoseTimeline.Sample pose) {}
    private static final class PlayerSource {
        PoseTimeline.Sample pose;
        UUID parent;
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

    private static final class Known {
        final UUID uuid;
        final int handle, entityId;
        final boolean vehicle;
        long lastSequence;
        long removeTick;
        int relationVersion;
        UUID parent;
        int lastAppearanceVersion;
        PoseTimeline.Sample lastPose;
        ObjectPackets.VehicleVisual lastVisual;
        boolean removing;
        Known(UUID uuid, int handle, int entityId, PoseTimeline.Sample pose, int appearanceVersion, boolean vehicle) {
            this.uuid = uuid; this.handle = handle; this.entityId = entityId; this.lastSequence = pose.sequence(); this.lastPose = pose;
            this.lastAppearanceVersion = appearanceVersion; this.vehicle = vehicle;
        }
    }
    private static final class Observer {
        final ServerPlayer player;
        int epoch;
        final Map<UUID, Known> known = new LinkedHashMap<>();
        boolean reset = true, enabled;
        int radius, capacity = 1, bandwidth, nextHandle, controls;
        Observer(ServerPlayer player, int epoch) { this.player = player; this.epoch = epoch; }
    }

    private ObjectServer(MinecraftServer server) { this.server = server; }

    public static void register() {
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener((ServerStartedEvent event) -> instance = new ObjectServer(event.getServer()));
        bus.addListener((ServerStoppingEvent event) -> instance = null);
        bus.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (instance != null && event.getEntity() instanceof ServerPlayer player) instance.add(player);
        });
        bus.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (instance != null) instance.remove(event.getEntity().getUUID());
        });
        bus.addListener((PlayerEvent.PlayerChangedDimensionEvent event) -> {
            if (instance != null && event.getEntity() instanceof ServerPlayer player) instance.replace(player);
        });
        bus.addListener((PlayerEvent.PlayerRespawnEvent event) -> {
            if (instance != null && event.getEntity() instanceof ServerPlayer player) instance.replace(player);
        });
        bus.addListener((LivingEquipmentChangeEvent event) -> {
            if (instance != null && event.getEntity() instanceof ServerPlayer player) {
                switch (event.getSlot()) {
                    case HEAD, CHEST, LEGS, FEET -> instance.dirtyArmor.add(player.getUUID());
                }
            }
        });
        bus.addListener((TickEvent.ServerTickEvent event) -> {
            if (instance != null && event.phase == TickEvent.Phase.END) instance.tick();
        });
    }

    private void add(ServerPlayer player) {
        if (ObjectProtocol.present(player.connection.connection)) {
            this.nextEpoch = Math.incrementExact(this.nextEpoch);
            this.observers.put(player.getUUID(), new Observer(player, this.nextEpoch));
        }
    }
    private void remove(UUID uuid) {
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
        observer.enabled = message.enabled();
        observer.radius = Math.min(message.radius(), DistantConfig.SERVER_OBJECT_RADIUS.get());
        observer.capacity = Math.min(message.capacity(), DistantConfig.SERVER_OBJECT_LIMIT.get());
        observer.bandwidth = message.bandwidthKiB();
    }

    private void tick() {
        this.tick++;
        if (this.observers.isEmpty()) return;
        boolean sampling = DistantConfig.SERVER_OBJECTS.get() && this.observers.values().stream().anyMatch(observer -> observer.enabled);
        if (sampling && (this.tick & 3) == 0) {
            for (ServerPlayer player : this.server.getPlayerList().getPlayers()) {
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
                UUID parent = kind == null ? null : riding.getUUID();
                int flags = (player.isCrouching() ? 1 : 0) | (player.isSprinting() ? 2 : 0)
                        | (player.isVisuallySwimming() ? 4 : 0) | (player.isFallFlying() ? 8 : 0)
                        | (player.isInvisible() ? 16 : 0) | (player.isSleeping() ? 64 : 0);
                double px = player.getX(), py = player.getY(), pz = player.getZ();
                float body = player.yBodyRot, head = player.yHeadRot;
                if (parent != null) {
                    Vec3 relative = player.position().subtract(riding.position()).yRot(riding.getYRot() * ((float)Math.PI / 180));
                    px = relative.x; py = relative.y; pz = relative.z;
                    body -= riding.getYRot(); head -= riding.getYRot();
                }
                var pose = new PoseTimeline.Sample(this.tick, this.tick, quantize(px), quantize(py), quantize(pz),
                        angle(body), angle(head), angle(player.getXRot()), flags);
                var source = this.sources.computeIfAbsent(player.getUUID(), uuid -> new PlayerSource());
                if (source.pose != null && !java.util.Objects.equals(parent, source.parent)) {
                    source.version = Math.incrementExact(source.version);
                    if (source.boundaries.size() == 8) source.boundaries.removeFirst();
                    source.boundaries.add(new Boundary(source.version, parent, pose));
                }
                source.parent = parent; source.pose = pose;
                if (this.dirtyTeleport.remove(player.getUUID())) this.lastTeleportSequence.put(player.getUUID(), this.tick);
            }
            var retained = new HashSet<UUID>();
            for (var source : this.sources.values()) {
                if (source.parent != null) retained.add(source.parent);
                for (var boundary : source.boundaries) if (boundary.parent != null) retained.add(boundary.parent);
            }
            for (var observer : this.observers.values()) for (var known : observer.known.values()) if (known.vehicle) retained.add(known.uuid);
            this.vehicles.keySet().retainAll(retained);
            var liveSources = new HashSet<>(this.sources.keySet()); liveSources.addAll(this.vehicles.keySet());
            this.dirtyTeleport.retainAll(liveSources); this.lastTeleportSequence.keySet().retainAll(liveSources);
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
        var active = new ArrayList<>(this.observers.values());
        if (!active.isEmpty()) {
            int first = Math.floorMod(this.observerCursor++, active.size());
            for (int i = 0; i < active.size(); i++) this.send(active.get((first + i) % active.size()));
        }
    }

    private void send(Observer observer) {
        var connection = observer.player.connection.connection;
        if (connection.channel() == null || !connection.channel().isWritable()) return;
        observer.controls = 0;
        if (observer.reset) {
            if (!this.control(observer, new ObjectPackets.Reset(observer.epoch,
                    observer.player.level().dimension().location().toString(), this.tick, DistantConfig.SERVER_OBJECT_LIMIT.get()), 320)) return;
            observer.reset = false;
        }
        boolean enabled = observer.enabled && DistantConfig.SERVER_OBJECTS.get();
        int radius = Math.min(observer.radius, DistantConfig.SERVER_OBJECT_RADIUS.get());
        int capacity = Math.min(observer.capacity, DistantConfig.SERVER_OBJECT_LIMIT.get());
        var desiredPlayers = new java.util.LinkedHashSet<UUID>();
        var desiredParents = new HashSet<UUID>();
        if (enabled) for (ServerPlayer target : this.server.getPlayerList().getPlayers()) {
            UUID uuid = target.getUUID(); PlayerSource source = this.sources.get(uuid);
            Known old = observer.known.get(uuid);
            double range = radius + (old == null ? 0 : 64.0);
            if (source == null || !eligible(observer.player, target)
                    || observer.player.distanceToSqr(target) > range * range) continue;
            if (source.parent != null && !this.usableVehicle(source.parent)) continue;
            int added = 1 + (source.parent != null && !desiredParents.contains(source.parent) ? 1 : 0);
            if (desiredPlayers.size() + desiredParents.size() + added > capacity) continue;
            desiredPlayers.add(uuid); if (source.parent != null) desiredParents.add(source.parent);
        }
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
        for (Known known : new ArrayList<>(observer.known.values())) {
            if (known.vehicle) continue;
            PlayerSource source = this.sources.get(known.uuid);
            if (known.relationVersion == source.version) continue;
            boolean reset = source.version - known.relationVersion >= 8 || source.boundaries.isEmpty()
                    || source.boundaries.getFirst().version > known.relationVersion + 1;
            if (!reset) for (var boundary : source.boundaries) if (boundary.version > known.relationVersion
                    && boundary.parent != null && (!usableVehicle(boundary.parent)
                        || !observer.known.containsKey(boundary.parent) && this.vehicles.get(boundary.parent).pose.tick() > boundary.pose.tick())) {
                reset = true; break;
            }
            if (reset) {
                int parent = this.ensureVehicle(observer, source.parent, capacity);
                if (parent < 0) return;
                if (!this.control(observer, new ObjectPackets.Relation(observer.epoch, known.handle, source.version, parent, source.pose, true), 96)) return;
                this.releasedParent(observer, known.parent, source.pose.tick());
                known.parent = source.parent; known.relationVersion = source.version;
                known.lastPose = source.pose; known.lastSequence = source.pose.sequence();
            } else for (var boundary : source.boundaries) if (boundary.version > known.relationVersion) {
                int parent = this.ensureVehicle(observer, boundary.parent, capacity);
                if (parent < 0) return;
                if (!this.control(observer, new ObjectPackets.Relation(observer.epoch, known.handle, boundary.version, parent, boundary.pose, false), 96)) return;
                this.releasedParent(observer, known.parent, boundary.pose.tick());
                known.parent = boundary.parent; known.relationVersion = boundary.version;
                known.lastPose = boundary.pose; known.lastSequence = boundary.pose.sequence();
            }
        }
        if (!this.removeVehicles(observer, desiredParents)) return;
        if (!enabled) return;
        for (Known known : observer.known.values()) {
            if (known.vehicle) continue;
            AppearanceState appearance = this.appearances.get(known.uuid);
            if (known.lastAppearanceVersion == appearance.version()) continue;
            if (!this.control(observer, new ObjectPackets.Appearance(observer.epoch, known.handle, appearance.version(), appearance.armor()), 64)) return;
            known.lastAppearanceVersion = appearance.version();
        }
        for (UUID uuid : desiredPlayers) {
            if (observer.known.containsKey(uuid)) continue;
            PlayerSource source = this.sources.get(uuid);
            if (this.tick - source.pose.tick() >= 4) continue;
            int parent = this.ensureVehicle(observer, source.parent, capacity);
            if (parent < 0) return;
            if (observer.known.size() >= capacity) { this.resetObserver(observer); return; }
            ServerPlayer target = this.server.getPlayerList().getPlayer(uuid);
            int handle = observer.nextHandle = Math.incrementExact(observer.nextHandle);
            AppearanceState appearance = this.appearances.get(uuid);
            if (!this.control(observer, new ObjectPackets.PlayerAdded(observer.epoch, handle, uuid, target.getId(), appearance.version(), appearance.armor(),
                    source.pose, source.version, parent), 128)) return;
            Known known = new Known(uuid, handle, target.getId(), source.pose, appearance.version(), false);
            known.parent = source.parent; known.relationVersion = source.version; observer.known.put(uuid, known);
        }
        var poses = new ArrayList<Known>(64);
        for (Known known : observer.known.values()) {
            PoseTimeline.Sample latest = known.vehicle ? this.vehicles.get(known.uuid).pose : this.sources.get(known.uuid).pose;
            ObjectPackets.VehicleVisual visual = known.vehicle ? this.vehicles.get(known.uuid).visual : null;
            if (latest == null || latest.sequence() <= known.lastSequence
                    || known.lastSequence >= this.lastTeleportSequence.getOrDefault(known.uuid, 0L)
                        && samePose(latest, known.lastPose) && java.util.Objects.equals(visual, known.lastVisual)
                        && latest.tick() - known.lastPose.tick() < 20) continue;
            if (!known.vehicle && known.relationVersion != this.sources.get(known.uuid).version) continue;
            poses.add(known);
            if (poses.size() == 64) { if (!this.flushPoses(observer, poses)) return; poses.clear(); }
        }
        if (!poses.isEmpty()) this.flushPoses(observer, poses);
    }

    private boolean flushPoses(Observer observer, List<Known> poses) {
        if (!RemoteServer.tryObjectSend(observer.player, 64 + 76 * poses.size(), observer.bandwidth)) return false;
        var values = new ArrayList<ObjectPackets.Pose>(poses.size());
        for (Known known : poses) {
            PoseTimeline.Sample latest = known.vehicle ? this.vehicles.get(known.uuid).pose : this.sources.get(known.uuid).pose;
            if (known.lastSequence < this.lastTeleportSequence.getOrDefault(known.uuid, 0L)) {
                latest = new PoseTimeline.Sample(latest.sequence(), latest.tick(), latest.x(), latest.y(), latest.z(),
                        latest.bodyYaw(), latest.headYaw(), latest.pitch(), latest.flags() | 32);
            }
            values.add(new ObjectPackets.Pose(known.handle, latest, known.relationVersion, known.vehicle ? this.vehicles.get(known.uuid).visual : null));
        }
        ObjectProtocol.send(observer.player, new ObjectPackets.Poses(observer.epoch, List.copyOf(values)));
        for (Known known : poses) {
            known.lastPose = known.vehicle ? this.vehicles.get(known.uuid).pose : this.sources.get(known.uuid).pose;
            known.lastSequence = known.lastPose.sequence(); known.lastVisual = known.vehicle ? this.vehicles.get(known.uuid).visual : null;
        }
        this.sentPoses += poses.size();
        return true;
    }

    private static boolean eligible(ServerPlayer observer, ServerPlayer target) {
        return target != observer && target.isAlive() && !target.isRemoved() && !target.isSpectator()
                && target.level() == observer.level() && !target.isInvisibleTo(observer);
    }
    private boolean control(Observer observer, Object message, int bytes) {
        if (observer.controls == 16 || this.controlLeft == 0 || !RemoteServer.tryObjectSend(observer.player, bytes, observer.bandwidth)) return false;
        ObjectProtocol.send(observer.player, message); observer.controls++; this.controlLeft--; this.sentControls++;
        return true;
    }
    private void resetObserver(Observer observer) {
        observer.epoch = this.nextEpoch = Math.incrementExact(this.nextEpoch);
        observer.known.clear(); observer.nextHandle = 0; observer.reset = true;
    }
    private boolean usableVehicle(UUID uuid) {
        VehicleSource source = this.vehicles.get(uuid);
        return source != null && !source.entity.isRemoved();
    }
    /** Returns -1 when a reliable parent add must wait or the observer needs an atomic reset. */
    private int ensureVehicle(Observer observer, UUID uuid, int capacity) {
        if (uuid == null) return 0;
        Known known = observer.known.get(uuid);
        if (known != null) return known.handle;
        if (observer.known.size() >= capacity) { this.resetObserver(observer); return -1; }
        VehicleSource source = this.vehicles.get(uuid);
        int handle = observer.nextHandle = Math.incrementExact(observer.nextHandle);
        if (!this.control(observer, new ObjectPackets.VehicleAdded(observer.epoch, handle, uuid, source.entity.getId(), source.kind,
                source.variant, source.pose, source.visual), 128)) return -1;
        known = new Known(uuid, handle, source.entity.getId(), source.pose, 0, true);
        known.lastVisual = source.visual; observer.known.put(uuid, known);
        return handle;
    }
    private void releasedParent(Observer observer, UUID parent, long tick) {
        if (parent == null) return;
        Known known = observer.known.get(parent);
        if (known != null) known.removeTick = Math.max(known.removeTick, tick);
    }
    private boolean removeVehicles(Observer observer, Set<UUID> desiredParents) {
        for (var iterator = observer.known.values().iterator(); iterator.hasNext();) {
            Known known = iterator.next();
            if (!known.vehicle || desiredParents.contains(known.uuid)) continue;
            boolean referenced = false;
            for (Known child : observer.known.values()) if (!child.vehicle && known.uuid.equals(child.parent)) { referenced = true; break; }
            if (referenced) continue;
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
                && a.headYaw() == b.headYaw() && a.pitch() == b.pitch() && a.flags() == b.flags();
    }
    public static int observers() { return instance == null ? 0 : instance.observers.size(); }
    public static int sentControls() { return instance == null ? 0 : instance.sentControls; }
    public static int sentPoses() { return instance == null ? 0 : instance.sentPoses; }
}
