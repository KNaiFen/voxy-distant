package dev.voxydistant.server.objects;

import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.ObjectPackets;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.PlayerArmor;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.server.RemoteServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import java.util.ArrayList;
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
    private final Map<UUID, PoseTimeline.Sample> sources = new HashMap<>();
    private final Map<UUID, AppearanceState> appearances = new HashMap<>();
    private final Set<UUID> dirtyArmor = new HashSet<>();
    private final Set<UUID> dirtyTeleport = new HashSet<>();
    private final Map<UUID, Long> lastTeleportSequence = new HashMap<>();
    private record AppearanceState(int version, PlayerArmor armor) {}
    private int nextEpoch;
    private int observerCursor;
    private long tick;
    private int controlLeft;
    private int sentControls, sentPoses;

    private static final class Known {
        final UUID uuid;
        final int handle, entityId;
        long lastSequence;
        int lastAppearanceVersion;
        PoseTimeline.Sample lastPose;
        boolean removing;
        Known(UUID uuid, int handle, int entityId, PoseTimeline.Sample pose, int appearanceVersion) {
            this.uuid = uuid; this.handle = handle; this.entityId = entityId; this.lastSequence = pose.sequence(); this.lastPose = pose;
            this.lastAppearanceVersion = appearanceVersion;
        }
    }
    private static final class Observer {
        final ServerPlayer player;
        final int epoch;
        final Map<UUID, Known> known = new LinkedHashMap<>();
        boolean reset = true, enabled;
        int radius, capacity = 1, bandwidth, nextHandle;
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
                int flags = (player.isCrouching() ? 1 : 0) | (player.isSprinting() ? 2 : 0)
                        | (player.isVisuallySwimming() ? 4 : 0) | (player.isFallFlying() ? 8 : 0)
                        | (player.isInvisible() ? 16 : 0) | (player.isSleeping() ? 64 : 0);
                this.sources.put(player.getUUID(), new PoseTimeline.Sample(this.tick, this.tick,
                        Math.rint(player.getX() * 256) / 256, Math.rint(player.getY() * 256) / 256,
                        Math.rint(player.getZ() * 256) / 256, angle(player.yBodyRot), angle(player.yHeadRot), angle(player.getXRot()), flags));
                if (this.dirtyTeleport.remove(player.getUUID())) this.lastTeleportSequence.put(player.getUUID(), this.tick);
            }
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
        int controls = 0;
        if (observer.reset) {
            if (this.controlLeft == 0 || !RemoteServer.tryObjectSend(observer.player, 320, observer.bandwidth)) return;
            ObjectProtocol.send(observer.player, new ObjectPackets.Reset(observer.epoch,
                    observer.player.level().dimension().location().toString(), this.tick, DistantConfig.SERVER_OBJECT_LIMIT.get()));
            observer.reset = false; this.controlLeft--; this.sentControls++; controls++;
        }
        boolean enabled = observer.enabled && DistantConfig.SERVER_OBJECTS.get();
        int radius = Math.min(observer.radius, DistantConfig.SERVER_OBJECT_RADIUS.get());
        int capacity = Math.min(observer.capacity, DistantConfig.SERVER_OBJECT_LIMIT.get());
        for (var entry : observer.known.entrySet()) {
            ServerPlayer target = this.server.getPlayerList().getPlayer(entry.getKey());
            Known known = entry.getValue();
            if (!enabled || target == null || target.getId() != known.entityId || !eligible(observer.player, target)
                    || observer.player.distanceToSqr(target) > (radius + 64.0) * (radius + 64.0)) known.removing = true;
        }
        int retained = 0;
        for (Known known : observer.known.values()) if (!known.removing && ++retained > capacity) known.removing = true;
        for (Iterator<Map.Entry<UUID, Known>> entries = observer.known.entrySet().iterator(); entries.hasNext();) {
            Known known = entries.next().getValue();
            if (!known.removing) continue;
            if (controls == 16 || this.controlLeft == 0 || !RemoteServer.tryObjectSend(observer.player, 32, observer.bandwidth)) return;
            ObjectProtocol.send(observer.player, new ObjectPackets.Removed(observer.epoch, known.handle));
            entries.remove(); controls++; this.controlLeft--; this.sentControls++;
        }
        if (!enabled) return;
        for (Known known : observer.known.values()) {
            AppearanceState appearance = this.appearances.get(known.uuid);
            if (known.lastAppearanceVersion == appearance.version()) continue;
            if (controls == 16 || this.controlLeft == 0 || !RemoteServer.tryObjectSend(observer.player, 64, observer.bandwidth)) return;
            ObjectProtocol.send(observer.player, new ObjectPackets.Appearance(observer.epoch, known.handle, appearance.version(), appearance.armor()));
            known.lastAppearanceVersion = appearance.version();
            controls++; this.controlLeft--; this.sentControls++;
        }
        for (ServerPlayer target : this.server.getPlayerList().getPlayers()) {
            if (observer.known.size() >= capacity) break;
            UUID uuid = target.getUUID();
            PoseTimeline.Sample pose = this.sources.get(uuid);
            if (observer.known.containsKey(uuid) || pose == null || this.tick - pose.tick() >= 4 || !eligible(observer.player, target)
                    || observer.player.distanceToSqr(target) > (double) radius * radius) continue;
            if (controls == 16 || this.controlLeft == 0 || !RemoteServer.tryObjectSend(observer.player, 128, observer.bandwidth)) break;
            int handle = observer.nextHandle = Math.incrementExact(observer.nextHandle);
            AppearanceState appearance = this.appearances.get(uuid);
            ObjectProtocol.send(observer.player, new ObjectPackets.PlayerAdded(observer.epoch, handle, uuid, target.getId(), appearance.version(), appearance.armor(), pose));
            observer.known.put(uuid, new Known(uuid, handle, target.getId(), pose, appearance.version()));
            controls++; this.controlLeft--; this.sentControls++;
        }
        var poses = new ArrayList<Known>(64);
        for (Known known : observer.known.values()) {
            PoseTimeline.Sample latest = this.sources.get(known.uuid);
            if (latest == null || latest.sequence() <= known.lastSequence
                    || known.lastSequence >= this.lastTeleportSequence.getOrDefault(known.uuid, 0L)
                        && samePose(latest, known.lastPose) && latest.tick() - known.lastPose.tick() < 20) continue;
            poses.add(known);
            if (poses.size() == 64) { if (!this.flushPoses(observer, poses)) return; poses.clear(); }
        }
        if (!poses.isEmpty()) this.flushPoses(observer, poses);
    }

    private boolean flushPoses(Observer observer, List<Known> poses) {
        if (!RemoteServer.tryObjectSend(observer.player, 64 + 51 * poses.size(), observer.bandwidth)) return false;
        var values = new ArrayList<ObjectPackets.Pose>(poses.size());
        for (Known known : poses) {
            PoseTimeline.Sample latest = this.sources.get(known.uuid);
            if (known.lastSequence < this.lastTeleportSequence.getOrDefault(known.uuid, 0L)) {
                latest = new PoseTimeline.Sample(latest.sequence(), latest.tick(), latest.x(), latest.y(), latest.z(),
                        latest.bodyYaw(), latest.headYaw(), latest.pitch(), latest.flags() | 32);
            }
            values.add(new ObjectPackets.Pose(known.handle, latest));
        }
        ObjectProtocol.send(observer.player, new ObjectPackets.Poses(observer.epoch, List.copyOf(values)));
        for (Known known : poses) {
            known.lastPose = this.sources.get(known.uuid); known.lastSequence = known.lastPose.sequence();
        }
        this.sentPoses += poses.size();
        return true;
    }

    private static boolean eligible(ServerPlayer observer, ServerPlayer target) {
        return target != observer && target.isAlive() && !target.isRemoved() && !target.isSpectator()
                && target.level() == observer.level() && !target.isInvisibleTo(observer);
    }
    private static float angle(float value) { return (short) Math.round(value * (65536.0 / 360)) * (360f / 65536); }
    private static boolean samePose(PoseTimeline.Sample a, PoseTimeline.Sample b) {
        return a.x() == b.x() && a.y() == b.y() && a.z() == b.z() && a.bodyYaw() == b.bodyYaw()
                && a.headYaw() == b.headYaw() && a.pitch() == b.pitch() && a.flags() == b.flags();
    }
    public static int observers() { return instance == null ? 0 : instance.observers.size(); }
    public static int sentControls() { return instance == null ? 0 : instance.sentControls; }
    public static int sentPoses() { return instance == null ? 0 : instance.sentPoses; }
}
