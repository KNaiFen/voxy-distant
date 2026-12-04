package dev.voxydistant.objects;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Object control and replaceable pose payloads; channel registration belongs to the caller. */
public final class ObjectPackets {
    public record Reset(int epoch, String dimension, long tick, int capacity) {}
    public record Subscription(int epoch, boolean enabled, int radius, int capacity, int bandwidthKiB) {}
    public record PlayerAdded(int epoch, int handle, UUID uuid, int entityId, int appearanceVersion,
                              PlayerArmor armor, PoseTimeline.Sample pose, int relationVersion, int parentHandle) {
        public PlayerAdded(int epoch, int handle, UUID uuid, int entityId, int appearanceVersion,
                           PlayerArmor armor, PoseTimeline.Sample pose) {
            this(epoch, handle, uuid, entityId, appearanceVersion, armor, pose, 1, 0);
        }
    }
    public enum VehicleKind { BOAT, CHEST_BOAT, MINECART }
    /** Position delta from logical anchor; yaw and pitch are absolute visual body angles. */
    public record VehicleVisual(float dx, float dy, float dz, float yaw, float pitch) {}
    public record VehicleAdded(int epoch, int handle, UUID uuid, int entityId, VehicleKind kind, int variant,
                               PoseTimeline.Sample pose, VehicleVisual visual) {}
    public record Relation(int epoch, int handle, int relationVersion, int parentHandle,
                           PoseTimeline.Sample boundaryPose, boolean reset) {}
    public record Appearance(int epoch, int handle, int appearanceVersion, PlayerArmor armor) {}
    public record Removed(int epoch, int handle, long effectiveTick) {
        public Removed(int epoch, int handle) { this(epoch, handle, 0); }
    }
    public record Pose(int handle, PoseTimeline.Sample sample, int relationVersion, VehicleVisual visual) {
        public Pose(int handle, PoseTimeline.Sample sample) { this(handle, sample, 1, null); }
    }
    public record Poses(int epoch, List<Pose> values) {}

    public static void writeReset(Reset m, FriendlyByteBuf b) {
        b.writeInt(m.epoch); b.writeUtf(m.dimension, 256); b.writeLong(m.tick); b.writeInt(m.capacity);
    }
    public static Reset readReset(FriendlyByteBuf b) {
        int epoch = bounded(b.readInt(), 1, Integer.MAX_VALUE);
        String dimension = b.readUtf(256);
        if (ResourceLocation.tryParse(dimension) == null) throw new IllegalArgumentException("Invalid object dimension");
        return new Reset(epoch, dimension, nonnegative(b.readLong()), bounded(b.readInt(), 1, 256));
    }

    public static void writeSubscription(Subscription m, FriendlyByteBuf b) {
        b.writeInt(m.epoch); b.writeBoolean(m.enabled); b.writeInt(m.radius);
        b.writeInt(m.capacity); b.writeInt(m.bandwidthKiB);
    }
    public static Subscription readSubscription(FriendlyByteBuf b) {
        return new Subscription(bounded(b.readInt(), 1, Integer.MAX_VALUE), b.readBoolean(),
                bounded(b.readInt(), 64, 8192), bounded(b.readInt(), 1, 256), bounded(b.readInt(), 0, 131072));
    }

    public static void writePlayerAdded(PlayerAdded m, FriendlyByteBuf b) {
        b.writeInt(m.epoch); b.writeInt(m.handle); b.writeUUID(m.uuid);
        b.writeInt(m.entityId); b.writeInt(m.appearanceVersion); writeArmor(m.armor, b); writeSample(m.pose, b);
        b.writeInt(m.relationVersion); b.writeInt(m.parentHandle);
    }
    public static PlayerAdded readPlayerAdded(FriendlyByteBuf b) {
        return new PlayerAdded(bounded(b.readInt(), 1, Integer.MAX_VALUE), bounded(b.readInt(), 1, Integer.MAX_VALUE),
                b.readUUID(), bounded(b.readInt(), 0, Integer.MAX_VALUE), bounded(b.readInt(), 1, Integer.MAX_VALUE), readArmor(b), readSample(b),
                bounded(b.readInt(), 1, Integer.MAX_VALUE), bounded(b.readInt(), 0, Integer.MAX_VALUE));
    }

    public static void writeVehicleAdded(VehicleAdded m, FriendlyByteBuf b) {
        b.writeInt(m.epoch); b.writeInt(m.handle); b.writeUUID(m.uuid); b.writeInt(m.entityId);
        b.writeByte(m.kind.ordinal()); b.writeByte(m.variant); writeSample(m.pose, b); writeVisual(m.visual, b);
    }
    public static VehicleAdded readVehicleAdded(FriendlyByteBuf b) {
        int epoch = bounded(b.readInt(), 1, Integer.MAX_VALUE), handle = bounded(b.readInt(), 1, Integer.MAX_VALUE);
        UUID uuid = b.readUUID(); int entity = bounded(b.readInt(), 0, Integer.MAX_VALUE);
        VehicleKind kind = VEHICLE_KINDS[bounded(b.readUnsignedByte(), 0, 2)];
        int variant = bounded(b.readUnsignedByte(), 0, kind == VehicleKind.MINECART ? 0 : 8);
        var pose = readSample(b); var visual = readVisual(b);
        if ((kind == VehicleKind.MINECART) != (visual != null)) throw new IllegalArgumentException("Vehicle visual does not match its kind");
        return new VehicleAdded(epoch, handle, uuid, entity, kind, variant, pose, visual);
    }
    public static void writeRelation(Relation m, FriendlyByteBuf b) {
        b.writeInt(m.epoch); b.writeInt(m.handle); b.writeInt(m.relationVersion); b.writeInt(m.parentHandle);
        writeSample(m.boundaryPose, b); b.writeBoolean(m.reset);
    }
    public static Relation readRelation(FriendlyByteBuf b) {
        return new Relation(bounded(b.readInt(), 1, Integer.MAX_VALUE), bounded(b.readInt(), 1, Integer.MAX_VALUE),
                bounded(b.readInt(), 1, Integer.MAX_VALUE), bounded(b.readInt(), 0, Integer.MAX_VALUE), readSample(b), b.readBoolean());
    }
    private static final VehicleKind[] VEHICLE_KINDS = VehicleKind.values();
    private static void writeVisual(VehicleVisual m, FriendlyByteBuf b) {
        b.writeBoolean(m != null);
        if (m != null) { b.writeFloat(m.dx); b.writeFloat(m.dy); b.writeFloat(m.dz); b.writeFloat(m.yaw); b.writeFloat(m.pitch); }
    }
    private static VehicleVisual readVisual(FriendlyByteBuf b) {
        if (!b.readBoolean()) return null;
        return new VehicleVisual((float)coordinate(b.readFloat(), 4), (float)coordinate(b.readFloat(), 4),
                (float)coordinate(b.readFloat(), 4), (float)coordinate(b.readFloat(), 360), (float)coordinate(b.readFloat(), 180));
    }

    public static void writeAppearance(Appearance m, FriendlyByteBuf b) {
        b.writeInt(m.epoch); b.writeInt(m.handle); b.writeInt(m.appearanceVersion); writeArmor(m.armor, b);
    }
    public static Appearance readAppearance(FriendlyByteBuf b) {
        return new Appearance(bounded(b.readInt(), 1, Integer.MAX_VALUE), bounded(b.readInt(), 1, Integer.MAX_VALUE),
                bounded(b.readInt(), 1, Integer.MAX_VALUE), readArmor(b));
    }

    private static final PlayerArmor.Slot[] ARMOR_SLOTS = PlayerArmor.Slot.values();

    /** Four flags, each optionally followed by a length-prefixed item ID and RGB24. */
    private static void writeArmor(PlayerArmor armor, FriendlyByteBuf b) {
        for (var slot : ARMOR_SLOTS) {
            var piece = armor.piece(slot);
            if (piece.itemId() == null) {
                b.writeByte(0);
                continue;
            }
            byte[] id = piece.itemId().toString().getBytes(StandardCharsets.UTF_8);
            bounded(id.length, 1, PlayerArmor.MAX_ID_BYTES);
            if (piece.itemId().getPath().isEmpty()) throw new IllegalArgumentException("Invalid armor item ID");
            b.writeByte(piece.dyed() ? 2 : 1);
            b.writeVarInt(id.length);
            b.writeBytes(id);
            if (piece.dyed()) b.writeMedium(piece.rgb24());
        }
    }

    public static int armorBytes(PlayerArmor armor) {
        int size = ARMOR_SLOTS.length;
        for (var slot : ARMOR_SLOTS) {
            var piece = armor.piece(slot);
            if (piece.itemId() == null) continue;
            // ResourceLocation only admits ASCII, and the length prefix is at most two bytes.
            int length = piece.itemId().getNamespace().length() + 1 + piece.itemId().getPath().length();
            size += (length < 128 ? 1 : 2) + length + (piece.dyed() ? 3 : 0);
        }
        return size;
    }
    private static PlayerArmor readArmor(FriendlyByteBuf b) {
        return new PlayerArmor(readArmorPiece(b), readArmorPiece(b), readArmorPiece(b), readArmorPiece(b));
    }
    private static PlayerArmor.Piece readArmorPiece(FriendlyByteBuf b) {
        int flags = bounded(b.readUnsignedByte(), 0, 2);
        if (flags == 0) return PlayerArmor.Piece.EMPTY;
        byte[] bytes = new byte[bounded(b.readVarInt(), 1, PlayerArmor.MAX_ID_BYTES)];
        b.readBytes(bytes);
        var id = ResourceLocation.tryParse(new String(bytes, StandardCharsets.UTF_8));
        if (id == null || id.getPath().isEmpty()) throw new IllegalArgumentException("Invalid armor item ID");
        return new PlayerArmor.Piece(id, flags == 2, flags == 2 ? b.readUnsignedMedium() : 0xFFFFFF);
    }

    public static void writeRemoved(Removed m, FriendlyByteBuf b) { b.writeInt(m.epoch); b.writeInt(m.handle); b.writeLong(m.effectiveTick); }
    public static Removed readRemoved(FriendlyByteBuf b) {
        return new Removed(bounded(b.readInt(), 1, Integer.MAX_VALUE), bounded(b.readInt(), 1, Integer.MAX_VALUE), nonnegative(b.readLong()));
    }

    /** Pose is 60 bytes for players/boats, 80 with minecart visual correction. */
    public static void writePose(Pose m, FriendlyByteBuf b) { b.writeInt(m.handle); writeSample(m.sample, b); b.writeInt(m.relationVersion); writeVisual(m.visual, b); }
    public static Pose readPose(FriendlyByteBuf b) {
        return new Pose(bounded(b.readInt(), 1, Integer.MAX_VALUE), readSample(b), bounded(b.readInt(), 0, Integer.MAX_VALUE), readVisual(b));
    }

    public static void writePoses(Poses m, FriendlyByteBuf b) {
        b.writeInt(m.epoch); b.writeVarInt(m.values.size());
        for (Pose pose : m.values) writePose(pose, b);
    }
    public static Poses readPoses(FriendlyByteBuf b) {
        int epoch = bounded(b.readInt(), 1, Integer.MAX_VALUE), count = bounded(b.readVarInt(), 1, 64);
        var values = new ArrayList<Pose>(count);
        for (int i = 0; i < count; i++) values.add(readPose(b));
        return new Poses(epoch, List.copyOf(values));
    }

    private static void writeSample(PoseTimeline.Sample m, FriendlyByteBuf b) {
        b.writeLong(m.sequence()); b.writeLong(m.tick());
        b.writeDouble(m.x()); b.writeDouble(m.y()); b.writeDouble(m.z());
        b.writeShort((int) Math.round(m.bodyYaw() * (65536.0 / 360)));
        b.writeShort((int) Math.round(m.headYaw() * (65536.0 / 360)));
        b.writeShort((int) Math.round(m.pitch() * (65536.0 / 360))); b.writeByte(m.flags());b.writeFloat(m.worldYOffset());
    }
    private static PoseTimeline.Sample readSample(FriendlyByteBuf b) {
        return new PoseTimeline.Sample(nonnegative(b.readLong()), nonnegative(b.readLong()),
                coordinate(b.readDouble(), 30000000), coordinate(b.readDouble(), 20000000), coordinate(b.readDouble(), 30000000),
                b.readShort() * (360f / 65536), b.readShort() * (360f / 65536), b.readShort() * (360f / 65536),
                bounded(b.readUnsignedByte(), 0, 127),(float)coordinate(b.readFloat(),16));
    }
    private static int bounded(int value, int min, int max) {
        if (value < min || value > max) throw new IllegalArgumentException("Object packet value out of range");
        return value;
    }
    private static long nonnegative(long value) {
        if (value < 0) throw new IllegalArgumentException("Negative object sequence or tick");
        return value;
    }
    private static double coordinate(double value, double limit) {
        if (!Double.isFinite(value) || Math.abs(value) > limit) throw new IllegalArgumentException("Invalid object position");
        return value;
    }
    private ObjectPackets() {}
}
