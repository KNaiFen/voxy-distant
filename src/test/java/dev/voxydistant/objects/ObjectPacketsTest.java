package dev.voxydistant.objects;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class ObjectPacketsTest {
    private static final PoseTimeline.Sample SAMPLE = new PoseTimeline.Sample(7, 123, 1.25, -32.5, 30000000, 90, -180, 45, 63);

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
        assertEquals(removed, roundtrip(removed, ObjectPackets::writeRemoved, ObjectPackets::readRemoved, 8));
        var added = new ObjectPackets.PlayerAdded(1, 42, UUID.randomUUID(), 0, 1, SAMPLE);
        assertEquals(added, roundtrip(added, ObjectPackets::writePlayerAdded, ObjectPackets::readPlayerAdded, 79));
        var pose = new ObjectPackets.Pose(42, SAMPLE);
        assertEquals(pose, roundtrip(pose, ObjectPackets::writePose, ObjectPackets::readPose, 51));
    }

    @Test void angularQuantizationStaysWithinHalfAUnit() {
        for (float angle : new float[]{-1080, -540, -180, -179.999f, -.001f, 0, .001f, 179.999f, 180, 540, 1079.9f}) {
            var sample = new PoseTimeline.Sample(0, 0, 0, 0, 0, angle, angle, angle, 0);
            var decoded = roundtrip(new ObjectPackets.Pose(1, sample), ObjectPackets::writePose, ObjectPackets::readPose, 51).sample();
            double error = Math.IEEEremainder(angle - decoded.bodyYaw(), 360);
            assertTrue(Math.abs(error) <= 180.0 / 65536 + .00002, "angle=" + angle);
            assertEquals(decoded.bodyYaw(), decoded.headYaw()); assertEquals(decoded.bodyYaw(), decoded.pitch());
        }
    }

    @Test void batchesRespectTheLimitAndRetainOrder() {
        var pose = new ObjectPackets.Pose(1, SAMPLE);
        var batch = new ObjectPackets.Poses(1, java.util.Collections.nCopies(64, pose));
        assertEquals(batch, roundtrip(batch, ObjectPackets::writePoses, ObjectPackets::readPoses, 3269));
        var pair = new ObjectPackets.Poses(1, List.of(pose, new ObjectPackets.Pose(2, SAMPLE)));
        assertEquals(pair, roundtrip(pair, ObjectPackets::writePoses, ObjectPackets::readPoses, 107));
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
        for (int entityId : new int[]{-1}) rejects(b -> ObjectPackets.writePlayerAdded(new ObjectPackets.PlayerAdded(1, 1, UUID.randomUUID(), entityId, 1, SAMPLE), b), ObjectPackets::readPlayerAdded);
        rejects(b -> ObjectPackets.writePlayerAdded(new ObjectPackets.PlayerAdded(1, 1, UUID.randomUUID(), 1, 0, SAMPLE), b), ObjectPackets::readPlayerAdded);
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
                new PoseTimeline.Sample(0, 0, 0, 0, 0, 0, 0, 0, 64))) {
            rejects(b -> ObjectPackets.writePose(new ObjectPackets.Pose(1, sample), b), ObjectPackets::readPose);
        }
    }
}
