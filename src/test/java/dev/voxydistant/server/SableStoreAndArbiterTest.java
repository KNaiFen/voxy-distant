package dev.voxydistant.server;

import dev.voxydistant.compat.sable.SableStore;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.network.ByteBudget;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.server.objects.SableShapes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dev.voxydistant.server.ObjectSendArbiter.Lane.*;
import static dev.voxydistant.server.objects.SableShapes.PersistResult.Status.WRITTEN;
import static org.junit.jupiter.api.Assertions.*;

class SableStoreAndArbiterTest {
    @TempDir Path directory;
    private static final UUID ID = UUID.randomUUID();

    private static SubLevelData.Pose pose(String dimension, int version, long tick) {
        return new SubLevelData.Pose(new SubLevelData.Key(ID, dimension), tick, 2, 40, 3, 0, 0, 0, 1, 20_742_143.35, 50.5, -41.2, 17, version, true);
    }
    private static SableStore.Body body(byte value) {
        var bytes = new byte[2048]; java.util.Arrays.fill(bytes, value);
        return new SableStore.Body(ColumnCodec.compress(bytes, 1), 52);
    }

    @Test void scansHeadersReadsBodiesAndAtomicallyReplacesOnlyTheTargetDimension() throws IOException {
        var store = new SableStore(directory);
        var current = pose("a:plot/sub", 1, 15);
        var other = pose("a_plot:sub", 1, 20);
        var guard = new SableStore.Generation(); long generation = guard.advance();
        assertTrue(store.write(current, body((byte) 3), guard, generation));
        assertTrue(store.write(other, body((byte) 6), new SableStore.Generation(), 0));
        assertNotEquals(store.path(current.key()).getParent(), store.path(other.key()).getParent());
        assertEquals(2, store.scan().size());
        assertTrue(store.scan().stream().anyMatch(header -> header.pose().equals(current) && header.blocks() == 52));
        assertEquals(3, ColumnCodec.uncompress(store.read(current.key(), 1).encoded())[0]);
        var replacement = pose("a:plot/sub", 2, 22);
        assertTrue(store.write(replacement, body((byte) 7), guard, guard.advance()));
        assertNull(store.read(current.key(), 1));
        assertEquals(7, ColumnCodec.uncompress(store.read(current.key(), 2).encoded())[0]);
        assertEquals(6, ColumnCodec.uncompress(store.read(other.key(), 1).encoded())[0]);
        try (var files = Files.list(store.path(current.key()).getParent())) {
            assertEquals(List.of(store.path(current.key())), files.toList());
        }
    }

    @Test void rejectsOutOfOrderWritesAndDeletesWithoutResurrectingRemovedFiles() throws IOException {
        var store = new SableStore(directory); var guard = new SableStore.Generation();
        var first = pose("a:plots", 1, 10); long old = guard.advance();
        var latest = pose("a:plots", 2, 12); long latestGeneration = guard.advance();
        assertTrue(store.write(latest, body((byte) 8), guard, latestGeneration));
        assertFalse(store.write(first, body((byte) 7), guard, old));
        store.delete(first.key(), guard, old);
        assertEquals(latest, store.scan().get(0).pose());
        store.delete(latest.key(), guard, guard.advance());
        assertFalse(store.write(latest, body((byte) 8), guard, latestGeneration));
        assertNull(store.read(latest.key(), 2)); assertTrue(store.scan().isEmpty());
    }

    @Test void exactGenerationCleanupKeepsOldFileUntilCurrentAndDoesNotChangeExplicitDeletion() throws IOException {
        var store = new SableStore(directory);
        var first = pose("a:plots", 1, 10); var guard = new SableStore.Generation();
        long old = guard.advance(); assertTrue(store.write(first, body((byte) 1), guard, old));
        long current = guard.advance();
        store.deleteIfCurrent(first.key(), guard, old);
        assertEquals(first, store.scan().getFirst().pose());
        store.deleteIfCurrent(first.key(), guard, current);
        assertTrue(store.scan().isEmpty());

        var latest = pose("a:plots", 2, 20);
        assertTrue(store.write(latest, body((byte) 2), guard, current));
        store.deleteIfCurrent(latest.key(), guard, old);
        assertEquals(latest, store.scan().getFirst().pose());
        guard.advance();
        store.delete(latest.key(), guard, current); // Explicit removal still accepts the last published generation.
        assertTrue(store.scan().isEmpty());
    }

    @Test void skipsTruncatedFilesAndDrainsQueuedStoreOperationsOnStop() throws IOException {
        var store = new SableStore(directory); var guard = new SableStore.Generation(); long generation = guard.advance();
        var good = pose("a:good", 1, 10); var bad = pose("a:damaged", 1, 5);
        assertTrue(store.write(good, body((byte) 9), guard, generation));
        assertTrue(store.write(bad, body((byte) 1), guard, generation));
        var path = store.path(bad.key()); var bytes = Files.readAllBytes(path);
        byte[] corrupt = bytes.clone(); corrupt[corrupt.length - 1] ^= 1;
        Files.write(path, corrupt);
        assertEquals(2, store.scan().size()); // Header scans do not decode the payload.
        assertThrows(IOException.class, () -> store.read(bad.key(), 1));
        Files.write(path, java.util.Arrays.copyOf(bytes, bytes.length - 1));
        assertEquals(List.of(good), store.scan().stream().map(SableStore.Header::pose).toList());
        assertThrows(IOException.class, () -> store.read(bad.key(), 1));
        var shapes = new SableShapes(store);
        var latest = pose("a:good", 1, 12);
        var pending = shapes.persist(latest, null, guard, generation);
        shapes.delete(bad.key(), guard, generation);
        assertTrue(shapes.stop());
        assertTrue(pending.isDone()); assertEquals(WRITTEN, SableShapes.result(pending).status());
        assertFalse(Files.exists(path)); assertEquals(latest, store.scan().get(0).pose());
    }

    @Test void allFourObjectLanesAndTerrainShareBandwidthWithoutStarvationOrOverspending() {
        var arbiter = new ObjectSendArbiter();
        var total = new ByteBudget(); var timely = new ByteBudget(); var bulk = new ByteBudget();
        var peers = new UUID[]{new UUID(1, 0), new UUID(1, 1), new UUID(1, 2)};
        var personal = new ByteBudget[]{new ByteBudget(), new ByteBudget(), new ByteBudget()};
        int[][] last = new int[3][4], counts = new int[3][4];
        long[] terrain = new long[3], personalBytes = new long[3];
        int[] sizes = {256, 33_025, 65_536, 8264};
        var lanes = List.of(TIMELY, TRACK, TRAIN, SUBLEVEL);
        long totalBytes = 0, timelyBytes = 0, bulkBytes = 0;
        for (int tick = 0; tick < 10_000; tick++) {
            long now = 1 + 50_000_000L * tick;
            total.update(now, 125_000); timely.update(now, 12_500); bulk.update(now, 31_250);
            for (int next = 0; next < 3; next++) {
                int i = (tick + next) % 3;
                personal[i].update(now, 65_536);
                int bytes = arbiter.terrainAvailable(peers[i], total, personal[i], now, 31_250);
                total.spend(bytes); personal[i].spend(bytes); terrain[i] += bytes; totalBytes += bytes; personalBytes[i] += bytes;
            }
            for (int i = 0; i < peers.length; i++) {
                var id = peers[i]; arbiter.begin(id);
                var order = new ArrayList<>(lanes); var first = arbiter.bulkLane(id);
                if (first != null) { order.remove(first); order.add(0, first); }
                for (var lane : order) {
                    int type = lane.ordinal(), bytes = sizes[type]; var share = lane == TIMELY ? timely : bulk;
                    if (arbiter.trySend(id, lane, bytes, 65_536, total, personal[i], share, now, 31_250)) {
                        assertFalse(arbiter.trySend(id, lane, bytes, 65_536, total, personal[i], share, now, 31_250, false));
                        counts[i][type]++; last[i][type] = tick; totalBytes += bytes; personalBytes[i] += bytes;
                        if (lane == TIMELY) timelyBytes += bytes; else bulkBytes += bytes;
                    }
                    assertTrue(tick - last[i][type] < 1000, "starved " + id + " lane " + lane);
                }
                arbiter.end(id);
                assertTrue(personalBytes[i] <= (tick + 1) * (65_536 / 20.0));
            }
            assertTrue(totalBytes <= (tick + 1) * 6250L);
            assertTrue(timelyBytes <= (tick + 1) * 625L);
            assertTrue(bulkBytes <= (tick + 1) * 1562.5);
        }
        for (int i = 0; i < peers.length; i++) {
            assertTrue(terrain[i] > 0);
            for (int count : counts[i]) assertTrue(count >= 2);
        }
    }
}
