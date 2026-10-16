package dev.voxydistant.client.objects;

import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.objects.ObjectPackets;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.objects.PlayerArmor;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.Connection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import java.util.*;

/** One bounded wire inbox and one render-thread scene; no proxy entities or world reads on workers. */
public final class ObjectClient {
    private static final Object LOCK = new Object();
    private static final ArrayDeque<Object> controls = new ArrayDeque<>();
    private static final Map<Integer, ObjectPackets.Pose> poses = new LinkedHashMap<>();
    private static final Set<Integer> wireHandles = new HashSet<>();
    private static Connection wireConnection;
    private static volatile Connection connection;
    private static volatile int wireEpoch;
    private static int wireCapacity, epoch, capacity;
    private static String dimension;
    private static Object level;
    private static final Map<Integer, Player> players = new LinkedHashMap<>();
    private static final ArrayList<DistantObjectRenderer.Instance> instances = new ArrayList<>();
    private static final Vector4f WHITE = new Vector4f(1);
    private static final PlayerMeshes.Part[] PARTS = PlayerMeshes.Part.values();
    private static final PlayerArmor.Slot[] ARMOR_SLOTS = PlayerArmor.Slot.values();
    private static final net.minecraft.resources.ResourceLocation[][] ARMOR_TEXTURES = armorTextures();
    private static final net.minecraft.resources.ResourceLocation[] LEATHER_OVERLAYS = {
            new net.minecraft.resources.ResourceLocation("minecraft", "textures/models/armor/leather_layer_1_overlay.png"),
            new net.minecraft.resources.ResourceLocation("minecraft", "textures/models/armor/leather_layer_2_overlay.png")};
    private static AbstractRenderPipeline pipeline;
    private static PlayerMeshes meshes;
    private static ArmorMeshes armorMeshes;
    private static ObjectPackets.Subscription subscription;
    private static long localTick, newestServerTick, lastArrival;
    private static double clockOffset;
    private static double lastDisplayTick = Double.NaN;
    private static boolean clockReady;
    private static boolean submitted;
    private static int visible, vanilla;
    private static int textureUploads;
    private static long nextHistoryKey;
    private static long poseResets;
    private static long clockResets;

    private static final class Player {
        final UUID uuid;
        final int entityId;
        final PoseTimeline timeline = new PoseTimeline();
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
        Player(ObjectPackets.PlayerAdded add) {
            this.uuid = add.uuid(); this.entityId = add.entityId(); this.timeline.add(add.pose());
            this.armor = add.armor(); this.appearanceVersion = add.appearanceVersion();
            this.historyBase = reserveHistory();
        }
    }

    /** Network thread: bounded control order and at most one pending pose per live handle. */
    public static void receive(Connection source, Object message) {
        synchronized (LOCK) {
            if (!source.isConnected() || connection != null && source != connection && connection.isConnected()) return;
            if (source != wireConnection) {
                controls.clear(); poses.clear(); wireHandles.clear(); wireEpoch = 0; wireConnection = source;
            }
            if (message instanceof ObjectPackets.Reset reset) {
                if (reset.epoch() <= wireEpoch) return;
                controls.clear(); poses.clear(); wireHandles.clear();
                wireEpoch = reset.epoch(); wireCapacity = reset.capacity(); controls.add(reset);
            } else if (message instanceof ObjectPackets.PlayerAdded add) {
                if (add.epoch() != wireEpoch) return;
                if (!wireHandles.add(add.handle()) || wireHandles.size() > wireCapacity)
                    throw new IllegalArgumentException("Object subscription exceeds negotiated capacity");
                controls.add(add);
            } else if (message instanceof ObjectPackets.Removed remove) {
                if (remove.epoch() != wireEpoch) return;
                wireHandles.remove(remove.handle()); poses.remove(remove.handle()); controls.add(remove);
            } else if (message instanceof ObjectPackets.Appearance appearance) {
                if (appearance.epoch() != wireEpoch || !wireHandles.contains(appearance.handle())) return;
                controls.add(appearance);
            } else if (message instanceof ObjectPackets.Poses batch) {
                if (batch.epoch() != wireEpoch) return;
                for (var pose : batch.values()) if (wireHandles.contains(pose.handle())) {
                    var old = poses.get(pose.handle());
                    if (old == null || pose.sample().sequence() > old.sample().sequence()) poses.put(pose.handle(), pose);
                }
            }
            if (controls.size() > 1024) throw new IllegalArgumentException("Object control inbox overflow");
        }
    }

    public static void tick() {
        var mc = Minecraft.getInstance();
        Connection active = mc.getConnection() == null ? null : mc.getConnection().getConnection();
        if (active != connection) { closeScene(); epoch = 0; subscription = null; connection = active; }
        if (mc.level != level) {
            if (mc.level == null || !mc.level.dimension().location().toString().equals(dimension)) {
                closeScene(); epoch = 0; subscription = null;
            } else clearDraws(); // Same-dimension respawn can precede the new Reset; keep its ordered scene.
            level = mc.level;
        }
        if (active == null) {
            synchronized (LOCK) { if (wireConnection != null && !wireConnection.isConnected()) { controls.clear(); poses.clear(); wireHandles.clear(); wireConnection = null; wireEpoch = 0; } }
            return;
        }
        if (mc.level == null) return;
        if (!mc.isPaused()) localTick++;
        if (epoch == 0 && wireEpoch == 0) return;
        var ready = new ArrayList<Object>(64);
        var latest = new ArrayList<ObjectPackets.Pose>();
        synchronized (LOCK) {
            if (wireConnection == active) {
                for (int n = 0; n < 64 && !controls.isEmpty(); n++) {
                    if (controls.peekFirst() instanceof ObjectPackets.Reset reset
                            && !reset.dimension().equals(mc.level.dimension().location().toString())) break;
                    ready.add(controls.removeFirst());
                }
                if (controls.isEmpty()) { latest.addAll(poses.values()); poses.clear(); }
            }
        }
        for (Object message : ready) {
            if (message instanceof ObjectPackets.Reset reset) {
                closeScene(); epoch = reset.epoch(); dimension = reset.dimension(); capacity = reset.capacity();
                clockReady = false; advanceClock(reset.tick()); subscription = null;
            } else if (message instanceof ObjectPackets.PlayerAdded add) {
                players.put(add.handle(), new Player(add)); advanceClock(add.pose().tick());
            } else if (message instanceof ObjectPackets.Removed remove) players.remove(remove.handle());
            else if (message instanceof ObjectPackets.Appearance appearance) {
                Player player = players.get(appearance.handle());
                if (player != null && appearance.appearanceVersion() > player.appearanceVersion) {
                    player.armor = appearance.armor(); player.appearanceVersion = appearance.appearanceVersion();
                    player.historyBase = reserveHistory();
                }
            }
        }
        for (var pose : latest) {
            Player player = players.get(pose.handle());
            if (player != null) {
                var previous = player.timeline.latest();
                double dx = pose.sample().x() - previous.x(), dy = pose.sample().y() - previous.y(), dz = pose.sample().z() - previous.z();
                if (player.timeline.add(pose.sample())) {
                    if ((pose.sample().flags() & 32) != 0 || dx*dx + dy*dy + dz*dz > 256) { player.historyBase = reserveHistory(); poseResets++; }
                    player.lastArrivalTick = localTick; advanceClock(pose.sample().tick());
                }
            }
        }
        if (epoch != 0 && mc.level.dimension().location().toString().equals(dimension)) {
            boolean enabled = DistantConfig.OBJECTS.get() && dev.voxydistant.compat.VoxyBridge.enabled();
            var next = new ObjectPackets.Subscription(epoch, enabled, DistantConfig.OBJECT_RADIUS.get(),
                    Math.min(capacity, DistantConfig.OBJECT_LIMIT.get()), 0);
            if (!next.equals(subscription)) { ObjectProtocol.CHANNEL.sendToServer(next); subscription = next; }
            if (!enabled) {
                clearDraws();
                if (meshes != null) { meshes.close(); meshes = null; }
                if (armorMeshes != null) { armorMeshes.close(); armorMeshes = null; }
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
            } else clockOffset += Math.max(-.5, Math.min(.5, error * .1));
        }
        newestServerTick = Math.max(newestServerTick, sampleTick); lastArrival = localTick;
    }

    /** Called at Noxy's current-frame viewport entry, before objects and vanilla entities draw. */
    public static void render(AbstractRenderPipeline current, Viewport<?> view) {
        var mc = Minecraft.getInstance();
        if (epoch == 0 && !submitted) return;
        if (current != pipeline) { clearDraws(); pipeline = current; }
        instances.clear(); visible = 0; vanilla = 0;
        textureUploads = 0;
        if (view == null || mc.level == null || mc.player == null || epoch != wireEpoch || subscription == null || !subscription.enabled()
                || !current.supportsObjects() || !mc.level.dimension().location().toString().equals(dimension)
                || localTick - lastArrival > 100) { clearDraws(); return; }
        if (meshes == null && !players.isEmpty()) meshes = new PlayerMeshes();
        double displayTick = Math.min(newestServerTick + 2, localTick + (mc.isPaused() ? 0 : mc.getFrameTime()) + clockOffset - 4);
        if (mc.isPaused() && Double.isFinite(lastDisplayTick)) displayTick = lastDisplayTick;
        lastDisplayTick = displayTick;
        var camera = mc.gameRenderer.getMainCamera();
        for (Player player : players.values()) {
            if (localTick - player.lastArrivalTick > 100) continue;
            var entity = mc.level.getEntity(player.entityId);
            boolean tracked = entity instanceof AbstractClientPlayer && entity.getUUID().equals(player.uuid);
            var cameraPosition = camera.getPosition();
            boolean vanillaReady = tracked
                    && (mc.getEntityRenderDispatcher().shouldRender(entity, mc.levelRenderer.getFrustum(), cameraPosition.x, cameraPosition.y, cameraPosition.z)
                        || entity.hasIndirectPassenger(mc.player))
                    && (mc.level.isOutsideBuildHeight(entity.blockPosition().getY()) || mc.levelRenderer.isChunkCompiled(entity.blockPosition()))
                    && (entity != camera.getEntity() || camera.isDetached()
                        || entity instanceof net.minecraft.world.entity.LivingEntity living && living.isSleeping());
            if (vanillaReady) { player.ownedByVanilla = true; vanilla++; continue; }
            var pose = player.timeline.sample(displayTick);
            // Invisibility and bed-aligned sleeping need rendering paths outside the opaque player proxy.
            if (pose == null || (pose.flags() & (16 | 64)) != 0) continue;
            // Once the real entity drops out, seed from its final authority sample rather than old interpolation history.
            if (player.ownedByVanilla) { var last = player.timeline.latest(); player.timeline.reset(); player.timeline.add(last); pose = last; player.ownedByVanilla = false; player.historyBase = reserveHistory(); }
            float x = (float)(pose.x() - view.cameraX), y = (float)(pose.y() + .9 - view.cameraY), z = (float)(pose.z() - view.cameraZ);
            if (!view.frustum.testSphere(x, y, z, 1.2f)) continue;
            double distance = Math.sqrt(x*x + y*y + z*z);
            double pixelHeight = view.height * .9 * Math.abs(view.projection.m11()) / Math.max(1, distance);
            if (distance > subscription.radius() + 64 || pixelHeight < 1) continue;
            player.armorDetail = pixelHeight >= (player.armorDetail ? 6.4 : 8);
            var info = mc.getConnection().getPlayerInfo(player.uuid);
            var skin = info == null ? DefaultPlayerSkin.getDefaultSkin(player.uuid) : info.getSkinLocation();
            boolean slim = "slim".equals(info == null ? DefaultPlayerSkin.getSkinModelName(player.uuid) : info.getModelName());
            int texture = boundedTexture(skin);
            if (texture == 0) continue;
            boolean crouch = (pose.flags() & 1) != 0;
            if (player.previousDraw != null && displayTick > player.previousDisplayTick) {
                double dx = pose.x() - player.previousDraw.x(), dz = pose.z() - player.previousDraw.z();
                double moved = Math.sqrt(dx * dx + dz * dz);
                if (moved < 4) {
                    player.walkPhase += moved * 4;
                    player.stride = (float)Math.min(.8, moved / (displayTick - player.previousDisplayTick) * 4);
                } else player.stride = 0;
            }
            player.previousDraw = pose; player.previousDisplayTick = displayTick;
            float swing = (float)Math.cos(player.walkPhase) * player.stride;
            var root = new Matrix4f().rotateY((float)Math.toRadians(180 - pose.bodyYaw()));
            if ((pose.flags() & 12) != 0) root.rotateX((float)Math.toRadians(-90 - pose.pitch()));
            if ((pose.flags() & 4) != 0) root.translate(0, -1, .3f);
            root.scale(-.9375f, -.9375f, .9375f).translate(0, crouch ? -1.35f : -1.5f, 0);
            var parts = new Matrix4fc[PARTS.length];
            for (var part : PARTS) {
                var transform = new Matrix4f().translation(part.pivotX / 16, part.pivotY(slim) / 16, 0);
                if (part == PlayerMeshes.Part.HEAD) transform.rotateY((float)Math.toRadians(pose.headYaw() - pose.bodyYaw())).rotateX((float)Math.toRadians(pose.pitch()));
                else if (crouch && part == PlayerMeshes.Part.BODY) transform.rotateX(.5f);
                else if (part == PlayerMeshes.Part.LEFT_ARM || part == PlayerMeshes.Part.RIGHT_LEG) transform.rotateX(swing);
                else if (part == PlayerMeshes.Part.RIGHT_ARM || part == PlayerMeshes.Part.LEFT_LEG) transform.rotateX(-swing);
                parts[part.ordinal()] = transform;
            }
            instances.add(new DistantObjectRenderer.Instance(meshes.mesh(slim), pose.x(), pose.y(), pose.z(), root, WHITE, texture, 0, 1, 10000, player.historyBase, parts));
            // One draw per equipped slot, sharing the body's part palette.
            if (player.armorDetail) {
                for (var slot : ARMOR_SLOTS) {
                    var piece = player.armor.piece(slot);
                    if (piece.material() == PlayerArmor.Material.NONE) continue;
                    if (armorMeshes == null) armorMeshes = new ArmorMeshes();
                    int layer = slot == PlayerArmor.Slot.LEGS ? 1 : 0;
                    var tint = piece.material() == PlayerArmor.Material.LEATHER
                            ? new Vector4f((piece.rgb24() >> 16 & 255)/255f, (piece.rgb24() >> 8 & 255)/255f, (piece.rgb24() & 255)/255f, 1) : WHITE;
                    var mesh = armorMeshes.mesh(slot);
                    int armourTexture = boundedTexture(ARMOR_TEXTURES[piece.material().id - 1][layer]);
                    if (armourTexture == 0) continue;
                    long armorHistory = player.historyBase + 1 + slot.ordinal() * 2L;
                    instances.add(new DistantObjectRenderer.Instance(mesh, pose.x(), pose.y(), pose.z(), root, tint, armourTexture, 0, 1, 10000, armorHistory, parts));
                    if (piece.material() == PlayerArmor.Material.LEATHER) {
                        int overlay = boundedTexture(LEATHER_OVERLAYS[layer]);
                        if (overlay != 0) instances.add(new DistantObjectRenderer.Instance(mesh, pose.x(), pose.y(), pose.z(), root, WHITE, overlay, 0, 1, 10000, armorHistory + 1, parts));
                    }
                }
            }
            visible++;
        }
        if (!instances.isEmpty() || submitted) current.getObjectRenderer().setInstances(instances);
        submitted = !instances.isEmpty();
    }

    private static void clearDraws() {
        if (submitted && pipeline != null && !pipeline.isFreed()) pipeline.getObjectRenderer().setInstances(List.of());
        submitted = false;
        instances.clear();
    }
    private static void closeScene() {
        clearDraws(); players.clear(); if (meshes != null) { meshes.close(); meshes = null; }
        if (armorMeshes != null) { armorMeshes.close(); armorMeshes = null; }
        pipeline = null; clockReady = false; newestServerTick = 0; lastDisplayTick = Double.NaN; visible = 0; vanilla = 0;
    }
    public static int subscribed() { return players.size(); }
    public static int visible() { return visible; }
    public static int vanilla() { return vanilla; }
    /** Low-frequency troubleshooting snapshot; never called by the render loop. */
    public static Map<String, Object> diagnostics() {
        var result = new LinkedHashMap<String, Object>();
        result.put("epoch", epoch); result.put("wireEpoch", wireEpoch);
        result.put("poseResets", poseResets); result.put("clockResets", clockResets); result.put("localTick", localTick);
        result.put("displayTick", Double.isFinite(lastDisplayTick) ? lastDisplayTick : null);
        var mc = Minecraft.getInstance();
        if (!players.isEmpty() && mc.level != null) {
            var player = players.values().iterator().next(); var pose = player.timeline.latest();
            result.put("pose", pose); result.put("age", localTick - player.lastArrivalTick);
            result.put("entityId", player.entityId); result.put("uuid", player.uuid);
            result.put("handle", players.keySet().iterator().next());
            result.put("appearanceVersion", player.appearanceVersion); result.put("armor", player.armor);
            var entity = mc.level.getEntity(player.entityId);
            result.put("entity", entity == null ? "absent" : entity.position().toString());
            if (entity != null) {
                var p = mc.gameRenderer.getMainCamera().getPosition();
                result.put("vanillaShouldRender", mc.getEntityRenderDispatcher().shouldRender(entity, mc.levelRenderer.getFrustum(), p.x, p.y, p.z));
                result.put("chunkCompiled", mc.levelRenderer.isChunkCompiled(entity.blockPosition()));
            }
        }
        return result;
    }
    private static long reserveHistory() { nextHistoryKey = Math.addExact(nextHistoryKey, 64); return nextHistoryKey; }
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
    private static net.minecraft.resources.ResourceLocation[][] armorTextures() {
        var result = new net.minecraft.resources.ResourceLocation[6][2];
        String[] names = {"leather", "chainmail", "iron", "gold", "diamond", "netherite"};
        for (int material = 0; material < names.length; material++) for (int layer = 0; layer < 2; layer++)
            result[material][layer] = new net.minecraft.resources.ResourceLocation("minecraft", "textures/models/armor/" + names[material] + "_layer_" + (layer + 1) + ".png");
        return result;
    }
    private ObjectClient() {}
}
