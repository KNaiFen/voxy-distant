package dev.voxydistant.objects;

import dev.voxydistant.objects.sable.SubLevelData;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class SubLevelPacketsTest {
    private static final UUID ID = UUID.randomUUID();
    private static final SubLevelData.Pose POSE = pose("voxy:test_plot", 1, 1, 20_742_144.75, 40);

    private static SubLevelData.Pose pose(String dimension, double x, float qw, double rx, float radius) {
        return new SubLevelData.Pose(new SubLevelData.Key(ID, dimension), 42, x, 64, 2, 0, 0, 0, qw, rx, 60, -41, radius, 18, true);
    }

    private static <T> T roundtrip(T value, BiConsumer<T, FriendlyByteBuf> write, Function<FriendlyByteBuf, T> read) {
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try { write.accept(value, b); var result = read.apply(b); assertFalse(b.isReadable()); return result; }
        finally { b.release(); }
    }

    @Test void allSevenPacketsRoundtripAndPoseEstimateCoversWireBytes() {
        var add = new SubLevelPackets.Added(1, 2, POSE);
        assertEquals(add, roundtrip(add, SubLevelPackets::writeAdded, SubLevelPackets::readAdded));
        var batch = new SubLevelPackets.Poses(1, Collections.nCopies(32, new SubLevelPackets.PoseItem(2, POSE)));
        assertEquals(batch, roundtrip(batch, SubLevelPackets::writePoses, SubLevelPackets::readPoses));
        var req = new SubLevelPackets.ShapeRequest(1, ID, 3, 8);
        assertEquals(req, roundtrip(req, SubLevelPackets::writeRequest, SubLevelPackets::readRequest));
        var offer = new SubLevelPackets.ShapeOffer(1, ID, 3, 8, true, 10000, 581, 32);
        assertEquals(offer, roundtrip(offer, SubLevelPackets::writeOffer, SubLevelPackets::readOffer));
        var credit = new SubLevelPackets.ShapeCredit(1, ID, 3, 8, true);
        assertEquals(credit, roundtrip(credit, SubLevelPackets::writeCredit, SubLevelPackets::readCredit));
        var chunk = new SubLevelPackets.ShapeChunk(1, ID, 3, 8, 8192, new byte[SubLevelShapeCodec.CHUNK_BYTES]);
        var actual = roundtrip(chunk, SubLevelPackets::writeChunk, SubLevelPackets::readChunk);
        assertEquals(new SubLevelPackets.ShapeChunk(1, ID, 3, 8, 8192, actual.bytes()), actual);
        assertArrayEquals(chunk.bytes(), actual.bytes());
        for (var reason : SubLevelPackets.UnavailableReason.values()) {
            var unavailable = new SubLevelPackets.ShapeUnavailable(1, ID, 3, 8, reason);
            assertEquals(unavailable, roundtrip(unavailable, SubLevelPackets::writeUnavailable, SubLevelPackets::readUnavailable));
        }
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SubLevelPackets.writeAdded(add, b);
            assertTrue(SubLevelPackets.poseBytes(POSE) >= b.readableBytes());
            b.clear(); SubLevelPackets.writePoses(batch, b);
            assertTrue(32 * SubLevelPackets.poseBytes(POSE) >= b.readableBytes());
        } finally { b.release(); }
    }

    @Test void rejectsInvalidQuaternionCoordinatesAnchorDimensionAndRadius() {
        for (var p : new SubLevelData.Pose[]{pose("a:b", Double.NaN, 1, 0, 0), pose("a:b", 30_000_001, 1, 0, 0),
                pose("a:b", 0, 0, 0, 0), pose("a:b", 0, Float.POSITIVE_INFINITY, 0, 0), pose("a:b", 0, 1.2f, 0, 0),
                pose("a:b", 0, 1, 1_000_000_001, 0), pose("a:b", 0, 1, Double.NEGATIVE_INFINITY, 0),
                pose("a:b", 0, 1, 0, Float.NaN), pose("a:b", 0, 1, 0, 4097), pose("Invalid dimension!", 0, 1, 0, 0)}) {
            var add = new SubLevelPackets.Added(1, 1, p);
            assertThrows(IllegalArgumentException.class, () -> roundtrip(add, SubLevelPackets::writeAdded, SubLevelPackets::readAdded));
        }
        var add = new SubLevelPackets.Added(1, 1, pose("a:b", -30_000_000, .97f, 1_000_000_000, 4096));
        assertEquals(1f, roundtrip(add, SubLevelPackets::writeAdded, SubLevelPackets::readAdded).pose().qw());
    }

    @Test void rejectsOversizedBatchAndFragmentsAndInconsistentOffer() {
        var batch = new SubLevelPackets.Poses(1, Collections.nCopies(33, new SubLevelPackets.PoseItem(2, POSE)));
        assertThrows(IllegalArgumentException.class, () -> roundtrip(batch, SubLevelPackets::writePoses, SubLevelPackets::readPoses));
        for (var chunk : new SubLevelPackets.ShapeChunk[]{new SubLevelPackets.ShapeChunk(1, ID, 3, 8, 0, new byte[0]),
                new SubLevelPackets.ShapeChunk(1, ID, 3, 8, 0, new byte[8193]),
                new SubLevelPackets.ShapeChunk(1, ID, 3, 8, SubLevelShapeCodec.RAW_LIMIT - 1, new byte[2])}) {
            assertThrows(RuntimeException.class, () -> roundtrip(chunk, SubLevelPackets::writeChunk, SubLevelPackets::readChunk));
        }
        for (var offer : new SubLevelPackets.ShapeOffer[]{new SubLevelPackets.ShapeOffer(1, ID, 3, 8, false, 100, 99, 32),
                new SubLevelPackets.ShapeOffer(1, ID, 3, 8, true, 100, 99, 65537),
                new SubLevelPackets.ShapeOffer(1, ID, 3, 8, true, SubLevelShapeCodec.RAW_LIMIT + 1, 99, 32)}) {
            assertThrows(IllegalArgumentException.class, () -> roundtrip(offer, SubLevelPackets::writeOffer, SubLevelPackets::readOffer));
        }
    }
}
