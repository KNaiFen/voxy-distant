package dev.voxydistant.server;

import dev.voxydistant.data.LodDatabase;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RemoteServerRegressionTest {
    @Test void regionDistanceRejectsFarCoordinatesBeforeSquaring() {
        assertFalse(RemoteServer.withinRadius(1L << 32, 0, 2048));
        assertFalse(RemoteServer.withinRadius(1L << 36, -(1L << 36), 2048));
        assertTrue(RemoteServer.withinRadius(3, 4, 5));
        assertFalse(RemoteServer.withinRadius(4, 4, 5));
    }

    @Test void finalInvalidationsKeepHighestRevisionAndUnconfirmedMissingChecks(@TempDir Path path) {
        var updated = new RemoteServer.Key(Level.OVERWORLD, 0, 0);
        var unconfirmed = new RemoteServer.Key(Level.OVERWORLD, 1, 0);
        var missing = new RemoteServer.Key(Level.OVERWORLD, 2, 0);
        var dirty = new LinkedHashMap<>(Map.of(updated, 12L));
        var checks = new LinkedHashSet<RemoteServer.Key>();
        var inFlight = new RemoteServer.DirtyBatch(Map.of(updated, 10L, unconfirmed, 11L), List.of(unconfirmed, missing));
        inFlight.mergeInto(dirty, checks);
        try (var db = new LodDatabase(path, 8L << 20)) {
            new RemoteServer.DirtyBatch(dirty, List.copyOf(checks)).write(db);
        }
        try (var db = new LodDatabase(path, 8L << 20)) {
            assertEquals(12, ByteBuffer.wrap(db.get(updated.key(2))).getLong());
            assertEquals(12, ByteBuffer.wrap(db.pendingValue(updated.key(3))).getLong());
            assertEquals(11, ByteBuffer.wrap(db.pendingValue(unconfirmed.key(3))).getLong());
            assertNull(db.pendingValue(unconfirmed.key(4)));
            assertNotNull(db.pendingValue(missing.key(4)));
        }
    }

    @Test void terrainSubmissionFollowsChannelWritability() {
        var channel = new EmbeddedChannel();
        try {
            assertTrue(RemoteServer.terrainWritable(null));
            assertTrue(RemoteServer.terrainWritable(channel));
            channel.unsafe().outboundBuffer().setUserDefinedWritability(1, false);
            assertFalse(RemoteServer.terrainWritable(channel));
            channel.unsafe().outboundBuffer().setUserDefinedWritability(1, true);
            assertTrue(RemoteServer.terrainWritable(channel));
        } finally { channel.finishAndReleaseAll(); }
    }

    @Test void replacedDimensionSessionRejectsPreviousEpochs() {
        assertFalse(RemoteServer.acceptEpoch(2, 0, 2));
        assertFalse(RemoteServer.acceptEpoch(1, 0, 2));
        assertTrue(RemoteServer.acceptEpoch(3, 0, 2));
        assertTrue(RemoteServer.acceptEpoch(3, 3, 2));
        assertFalse(RemoteServer.acceptEpoch(2, 3, 2));
        assertTrue(RemoteServer.acceptEpoch(1, 0, 0));
    }

    @Test void highClientViewDistanceClampsToServerViewDistance() {
        assertEquals(10, RemoteServer.acceptView(109, 10));
        assertEquals(10, RemoteServer.acceptView(Integer.MAX_VALUE, 10));
        assertEquals(8, RemoteServer.acceptView(8, 10));
        assertEquals(0, RemoteServer.acceptView(0, 10));
        assertThrows(IllegalArgumentException.class, () -> RemoteServer.acceptView(-1, 10));
    }
}
