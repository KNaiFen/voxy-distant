package dev.voxydistant.objects;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class ObjectPacketsTest {
    private static final PoseTimeline.Sample SAMPLE = new PoseTimeline.Sample(7, 123, 1.25, -32.5, 30000000, 90, -180, 45, 127,-1.425f);
    private static final PlayerArmor.Piece EMPTY = PlayerArmor.Piece.EMPTY;
    private static final PlayerArmor EMPTY_ARMOR = new PlayerArmor(EMPTY, EMPTY, EMPTY, EMPTY);

    private static <T> T roundtrip(T value, BiConsumer<T, FriendlyByteBuf> write, Function<FriendlyByteBuf, T> read, int size) {
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            write.accept(value, b); assertEquals(size, b.readableBytes());
            T decoded = read.apply(b); assertEquals(0, b.readableBytes()); return decoded;
        } finally { b.release(); }
    }
    private static void rejects(Consumer<FriendlyByteBuf> write, Function<FriendlyByteBuf, ?> read) {
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try { write.accept(b); assertThrows(RuntimeException.class, () -> read.apply(b)); }
        finally { b.release(); }
    }

    @Test void controlAndPlayerRoundtripsHaveBoundedPayloads() {
        var reset = new ObjectPackets.Reset(1, "minecraft:overworld", 0, 256);
        assertEquals(reset, roundtrip(reset, ObjectPackets::writeReset, ObjectPackets::readReset, 36));
        var subscription = new ObjectPackets.Subscription(3, true, 8192, 256, 131072);
        assertEquals(subscription, roundtrip(subscription, ObjectPackets::writeSubscription, ObjectPackets::readSubscription, 17));
        var removed = new ObjectPackets.Removed(5, 42);
        assertEquals(removed, roundtrip(removed, ObjectPackets::writeRemoved, ObjectPackets::readRemoved, 16));
        var added = new ObjectPackets.PlayerAdded(1, 42, UUID.randomUUID(), 0, 1, EMPTY_ARMOR, SAMPLE);
        assertEquals(added, roundtrip(added, ObjectPackets::writePlayerAdded, ObjectPackets::readPlayerAdded, 95));
        var pose = new ObjectPackets.Pose(42, SAMPLE);
        assertEquals(pose, roundtrip(pose, ObjectPackets::writePose, ObjectPackets::readPose, 60));
    }

    @Test void armorV8RoundtripsFourSlotsAndAccountsForExactBytes() {
        var id = ResourceLocation.tryParse("mod:piece");
        var mixed = new PlayerArmor(new PlayerArmor.Piece(id, true, 0xFF000000),
                new PlayerArmor.Piece(id, false, 0), new PlayerArmor.Piece(null, true, 0),
                new PlayerArmor.Piece(id, true, 0xFFFFFFFF));
        assertEquals(0, mixed.head().rgb24());
        assertEquals(0xFFFFFF, mixed.chest().rgb24());
        assertEquals(EMPTY, mixed.legs());
        assertEquals(0xFFFFFF, mixed.feet().rgb24());
        int armorBytes = ObjectPackets.armorBytes(mixed);
        assertEquals(40, armorBytes);
        var appearance = new ObjectPackets.Appearance(1, 1, Integer.MAX_VALUE, mixed);
        assertEquals(appearance, roundtrip(appearance, ObjectPackets::writeAppearance, ObjectPackets::readAppearance, 12 + armorBytes));
        var added = new ObjectPackets.PlayerAdded(2, 42, UUID.randomUUID(), 1, 17, mixed, SAMPLE);
        assertEquals(added, roundtrip(added, ObjectPackets::writePlayerAdded, ObjectPackets::readPlayerAdded, 91 + armorBytes));
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ObjectPackets.writeAppearance(appearance, b);
            b.skipBytes(12);
            int[] flags = {2, 1, 0, 2};
            for (int slot = 0; slot < flags.length; slot++) {
                int flag = flags[slot];
                assertEquals(flag, b.readUnsignedByte());
                if (flag == 0) continue;
                assertEquals(9, b.readVarInt());
                assertEquals("mod:piece", b.readCharSequence(9, StandardCharsets.UTF_8));
                if (flag == 2) assertEquals(slot == 0 ? 0 : 0xFFFFFF, b.readUnsignedMedium());
            }
            assertFalse(b.isReadable());
        } finally { b.release(); }
    }

    @Test void armorV8ChecksUtf8ByteLengthAndCompletePayload() {
        for (int length : new int[]{127, 128}) {
            var id = ResourceLocation.tryParse("m:" + "a".repeat(length - 2));
            var armor = new PlayerArmor(new PlayerArmor.Piece(id, false, 0), EMPTY, EMPTY, EMPTY);
            var appearance = new ObjectPackets.Appearance(1, 1, 1, armor);
            int expected = 4 + (length == 127 ? 1 : 2) + length;
            assertEquals(expected, ObjectPackets.armorBytes(armor));
            assertEquals(appearance, roundtrip(appearance, ObjectPackets::writeAppearance, ObjectPackets::readAppearance, 12 + expected));
        }
        for (String id : List.of("m:" + "a".repeat(127), "mod:", "m:" + "é".repeat(63), "m:" + "é".repeat(64))) {
            byte[] bytes = id.getBytes(StandardCharsets.UTF_8);
            rejects(b -> {
                b.writeInt(1); b.writeInt(1); b.writeInt(1);
                b.writeByte(1); b.writeVarInt(bytes.length); b.writeBytes(bytes); b.writeZero(3);
            }, ObjectPackets::readAppearance);
        }
        for (int length : new int[]{0, -1, 128}) {
            rejects(b -> {
                b.writeInt(1); b.writeInt(1); b.writeInt(1);
                b.writeByte(1); b.writeVarInt(length);
            }, ObjectPackets::readAppearance);
        }
        rejects(b -> {
            b.writeInt(1); b.writeInt(1); b.writeInt(1);
            byte[] id = "mod:piece".getBytes(StandardCharsets.UTF_8);
            b.writeByte(2); b.writeVarInt(id.length); b.writeBytes(id); b.writeShort(0);
        }, ObjectPackets::readAppearance);
    }

    @Test void vehicleAndRelationRoundtripWithExactPayloadBounds() {
        var visual = new ObjectPackets.VehicleVisual(.125f, -.25f, .5f, -179.5f, 35);
        for (var kind : ObjectPackets.VehicleKind.values()) {
            var added = new ObjectPackets.VehicleAdded(1, 2, UUID.randomUUID(), 3, kind,
                    kind == ObjectPackets.VehicleKind.MINECART ? 0 : 8, SAMPLE,
                    kind == ObjectPackets.VehicleKind.MINECART ? visual : null);
            assertEquals(added, roundtrip(added, ObjectPackets::writeVehicleAdded, ObjectPackets::readVehicleAdded,
                    kind == ObjectPackets.VehicleKind.MINECART ? 102 : 82));
        }
        var relation = new ObjectPackets.Relation(1, 2, 3, 4, SAMPLE, false);
        assertEquals(relation, roundtrip(relation, ObjectPackets::writeRelation, ObjectPackets::readRelation, 68));
        var removed = new ObjectPackets.Removed(1, 2, 999);
        assertEquals(removed, roundtrip(removed, ObjectPackets::writeRemoved, ObjectPackets::readRemoved, 16));
        var pose = new ObjectPackets.Pose(1, SAMPLE, 0, visual);
        assertEquals(pose, roundtrip(pose, ObjectPackets::writePose, ObjectPackets::readPose, 80));
        var batch = new ObjectPackets.Poses(1, java.util.Collections.nCopies(64, pose));
        assertEquals(batch, roundtrip(batch, ObjectPackets::writePoses, ObjectPackets::readPoses, 5125));
    }

    @Test void rejectsInvalidVehicleAndRelationWireFields() {
        for (int version : new int[]{0, -1}) rejects(b -> ObjectPackets.writeRelation(
                new ObjectPackets.Relation(1, 2, version, 0, SAMPLE, false), b), ObjectPackets::readRelation);
        rejects(b -> ObjectPackets.writeRelation(new ObjectPackets.Relation(1, 2, 1, -1, SAMPLE, false), b), ObjectPackets::readRelation);
        rejects(b -> ObjectPackets.writeRemoved(new ObjectPackets.Removed(1, 2, -1), b), ObjectPackets::readRemoved);
        rejects(b -> ObjectPackets.writePose(new ObjectPackets.Pose(1, SAMPLE, -1, null), b), ObjectPackets::readPose);
        for (float value : new float[]{Float.NaN, Float.POSITIVE_INFINITY, 4.01f}) rejects(b -> ObjectPackets.writePose(
                new ObjectPackets.Pose(1, SAMPLE, 0, new ObjectPackets.VehicleVisual(value, 0, 0, 0, 0)), b), ObjectPackets::readPose);
        for (int variant : new int[]{1, 255}) rejects(b -> ObjectPackets.writeVehicleAdded(
                new ObjectPackets.VehicleAdded(1, 2, UUID.randomUUID(), 3, ObjectPackets.VehicleKind.MINECART, variant, SAMPLE, null), b), ObjectPackets::readVehicleAdded);
        rejects(b -> ObjectPackets.writeVehicleAdded(new ObjectPackets.VehicleAdded(1, 2, UUID.randomUUID(), 3,
                ObjectPackets.VehicleKind.MINECART, 0, SAMPLE, null), b), ObjectPackets::readVehicleAdded);
        rejects(b -> ObjectPackets.writeVehicleAdded(new ObjectPackets.VehicleAdded(1, 2, UUID.randomUUID(), 3,
                ObjectPackets.VehicleKind.BOAT, 0, SAMPLE, new ObjectPackets.VehicleVisual(0, 0, 0, 0, 0)), b), ObjectPackets::readVehicleAdded);
        rejects(b -> { b.writeInt(1); b.writeInt(2); b.writeUUID(UUID.randomUUID()); b.writeInt(3); b.writeByte(3); }, ObjectPackets::readVehicleAdded);
    }

    @Test void rejectsInvalidAppearanceBoundsAndArmorFlags() {
        for (int[] fields : new int[][]{{0, 1, 1}, {1, 0, 1}, {1, 1, 0}, {1, 1, -1}}) {
            rejects(b -> ObjectPackets.writeAppearance(new ObjectPackets.Appearance(fields[0], fields[1], fields[2], EMPTY_ARMOR), b),
                    ObjectPackets::readAppearance);
        }
        for (int flag : new int[]{3, 255}) {
            for (int slot = 0; slot < 4; slot++) {
                int invalidSlot = slot;
                rejects(b -> {
                    b.writeInt(1); b.writeInt(1); b.writeInt(1);
                    for (int i = 0; i < 4; i++) b.writeByte(i == invalidSlot ? flag : 0);
                }, ObjectPackets::readAppearance);
            }
        }
        rejects(b -> { b.writeInt(1); b.writeInt(1); b.writeInt(1); b.writeByte(1); b.writeShort(0); }, ObjectPackets::readAppearance);
    }

    @Test void angularQuantizationStaysWithinHalfAUnit() {
        for (float angle : new float[]{-1080, -540, -180, -179.999f, -.001f, 0, .001f, 179.999f, 180, 540, 1079.9f}) {
            var sample = new PoseTimeline.Sample(0, 0, 0, 0, 0, angle, angle, angle, 0);
            var decoded = roundtrip(new ObjectPackets.Pose(1, sample), ObjectPackets::writePose, ObjectPackets::readPose, 60).sample();
            double error = Math.IEEEremainder(angle - decoded.bodyYaw(), 360);
            assertTrue(Math.abs(error) <= 180.0 / 65536 + .00002, "angle=" + angle);
            assertEquals(decoded.bodyYaw(), decoded.headYaw()); assertEquals(decoded.bodyYaw(), decoded.pitch());
        }
    }

    @Test void batchesRespectTheLimitAndRetainOrder() {
        var pose = new ObjectPackets.Pose(1, SAMPLE);
        var batch = new ObjectPackets.Poses(1, java.util.Collections.nCopies(64, pose));
        assertEquals(batch, roundtrip(batch, ObjectPackets::writePoses, ObjectPackets::readPoses, 3845));
        var pair = new ObjectPackets.Poses(1, List.of(pose, new ObjectPackets.Pose(2, SAMPLE)));
        assertEquals(pair, roundtrip(pair, ObjectPackets::writePoses, ObjectPackets::readPoses, 125));
        for (int size : new int[]{0, 65}) rejects(b -> { b.writeInt(1); b.writeVarInt(size); }, ObjectPackets::readPoses);
        rejects(b -> { b.writeInt(0); b.writeVarInt(1); ObjectPackets.writePose(pose, b); }, ObjectPackets::readPoses);
    }

    @Test void rejectsInvalidControlBoundsAndDimensions() {
        for (int epoch : new int[]{0, -1}) rejects(b -> ObjectPackets.writeRemoved(new ObjectPackets.Removed(epoch, 1), b), ObjectPackets::readRemoved);
        rejects(b -> ObjectPackets.writeRemoved(new ObjectPackets.Removed(1, 0), b), ObjectPackets::readRemoved);
        for (int radius : new int[]{63, 8193}) rejects(b -> ObjectPackets.writeSubscription(new ObjectPackets.Subscription(1, false, radius, 1, 0), b), ObjectPackets::readSubscription);
        for (int capacity : new int[]{0, 257}) {
            rejects(b -> ObjectPackets.writeSubscription(new ObjectPackets.Subscription(1, true, 64, capacity, 0), b), ObjectPackets::readSubscription);
            rejects(b -> ObjectPackets.writeReset(new ObjectPackets.Reset(1, "minecraft:overworld", 0, capacity), b), ObjectPackets::readReset);
        }
        for (int bandwidth : new int[]{-1, 131073}) rejects(b -> ObjectPackets.writeSubscription(new ObjectPackets.Subscription(1, true, 64, 1, bandwidth), b), ObjectPackets::readSubscription);
        rejects(b -> ObjectPackets.writeReset(new ObjectPackets.Reset(1, "Bad:Dimension", 0, 1), b), ObjectPackets::readReset);
        rejects(b -> { b.writeInt(1); b.writeVarInt(257); b.writeBytes(new byte[257]); }, ObjectPackets::readReset);
        rejects(b -> ObjectPackets.writeReset(new ObjectPackets.Reset(1, "minecraft:overworld", -1, 1), b), ObjectPackets::readReset);
        for (int entityId : new int[]{-1}) rejects(b -> ObjectPackets.writePlayerAdded(new ObjectPackets.PlayerAdded(1, 1, UUID.randomUUID(), entityId, 1, EMPTY_ARMOR, SAMPLE), b), ObjectPackets::readPlayerAdded);
        rejects(b -> ObjectPackets.writePlayerAdded(new ObjectPackets.PlayerAdded(1, 1, UUID.randomUUID(), 1, 0, EMPTY_ARMOR, SAMPLE), b), ObjectPackets::readPlayerAdded);
    }

    @Test void rejectsInvalidPoseFieldsAtTheDecodeBoundary() {
        for (var sample : List.of(
                new PoseTimeline.Sample(-1, 0, 0, 0, 0, 0, 0, 0, 0),
                new PoseTimeline.Sample(0, -1, 0, 0, 0, 0, 0, 0, 0),
                new PoseTimeline.Sample(0, 0, Double.NaN, 0, 0, 0, 0, 0, 0),
                new PoseTimeline.Sample(0, 0, 0, Double.POSITIVE_INFINITY, 0, 0, 0, 0, 0),
                new PoseTimeline.Sample(0, 0, 30000001, 0, 0, 0, 0, 0, 0),
                new PoseTimeline.Sample(0, 0, 0, -20000001, 0, 0, 0, 0, 0),
                new PoseTimeline.Sample(0, 0, 0, 0, -30000001, 0, 0, 0, 0),
                new PoseTimeline.Sample(0, 0, 0, 0, 0, 0, 0, 0, 128),
                new PoseTimeline.Sample(0, 0, 0, 0, 0, 0, 0, 0, 0,Float.NaN),
                new PoseTimeline.Sample(0, 0, 0, 0, 0, 0, 0, 0, 0,17))) {
            rejects(b -> ObjectPackets.writePose(new ObjectPackets.Pose(1, sample), b), ObjectPackets::readPose);
        }
    }
}
