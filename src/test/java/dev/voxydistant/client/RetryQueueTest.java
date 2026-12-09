package dev.voxydistant.client;

import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class RetryQueueTest {
    @Test
    void movedSkipsUnchangedEntriesAndUpdatesOrRemovesChangedOnes() {
        var queue = new RetryQueue();
        long now = 1_000_000_000L;

        long stay = ChunkPos.asLong(1, 2);
        long promoteDesired = ChunkPos.asLong(3, 4);
        long promoteUrgent = ChunkPos.asLong(5, 6);
        long demote = ChunkPos.asLong(7, 8);
        long outOfRange = ChunkPos.asLong(99, 99);
        long polledOut = ChunkPos.asLong(9, 10);

        var stayRetry = queue.failed(stay, 2, false, now);
        queue.failed(promoteDesired, 3, false, now + 1);
        queue.failed(promoteUrgent, 2, false, now + 2);
        queue.failed(demote, 1, true, now + 3);
        queue.failed(outOfRange, 2, false, now + 4);
        var polledRetry = queue.failed(polledOut, 2, false, 0L);

        // Poll out the earliest ready entry (at 2.5s, urgent 'demote' at ~3s is not yet due);
        // polledOut stays in entries (unscheduled) to keep its attempt count.
        assertEquals(polledOut, queue.poll(TimeUnit.MILLISECONDS.toNanos(2500)));
        assertFalse(queue.scheduled(polledOut));
        assertEquals(5, queue.size());

        long moveNow = now + TimeUnit.SECONDS.toNanos(1);
        queue.moved(
                pos -> pos != outOfRange,
                pos -> {
                    if (pos == promoteDesired) return 1;
                    if (pos == demote) return 3;
                    return 2;
                },
                pos -> pos == promoteUrgent,
                moveNow);

        assertEquals(4, queue.size());
        assertFalse(queue.scheduled(outOfRange));

        // Unchanged scheduled entry retains its exact Retry reference and schedule.
        var oldest = queue.oldest(10);
        var stayAfter = oldest.stream().filter(r -> r.position() == stay).findFirst().orElseThrow();
        assertSame(stayRetry, stayAfter, "unchanged entry must keep original Retry instance");

        // Promoted entries reset attempts and become due at moveNow.
        var pDesiredAfter = oldest.stream().filter(r -> r.position() == promoteDesired).findFirst().orElseThrow();
        assertEquals(1, pDesiredAfter.desired());
        assertEquals(0, pDesiredAfter.attempts());
        assertEquals(moveNow, pDesiredAfter.due());

        var pUrgentAfter = oldest.stream().filter(r -> r.position() == promoteUrgent).findFirst().orElseThrow();
        assertTrue(pUrgentAfter.urgent());
        assertEquals(0, pUrgentAfter.attempts());
        assertEquals(moveNow, pUrgentAfter.due());

        // Demoted entry retains attempts and original due while updating desired/urgent.
        var demoteAfter = oldest.stream().filter(r -> r.position() == demote).findFirst().orElseThrow();
        assertEquals(3, demoteAfter.desired());
        assertFalse(demoteAfter.urgent());
        assertEquals(1, demoteAfter.attempts());
        assertEquals(now + 3 + TimeUnit.SECONDS.toNanos(2), demoteAfter.due());

        // Unscheduled unchanged entry keeps its attempts and unscheduled status.
        assertFalse(queue.scheduled(polledOut));
        assertEquals(2, queue.failed(polledOut, 2, false, moveNow).attempts());
    }

    @Test
    void diagonalChunkPosCollisionsPerformWithoutDegeneracy() {
        var queue = new RetryQueue();
        long now = 5_000_000_000L;
        int half = 2048;
        Map<Long, RetryQueue.Retry> initial = new HashMap<>(half * 2);

        for (int k = -half; k < half; k++) {
            long pos = ChunkPos.asLong(k, k);
            initial.put(pos, queue.failed(pos, (k & 1) == 0 ? 2 : 3, (k & 3) == 0, now + k));
        }
        assertEquals(half * 2, queue.size());

        // Keep k in [-1024, 1024) in range: half unchanged, half promoted; remove the rest.
        long moveNow = now + TimeUnit.SECONDS.toNanos(1);
        queue.moved(
                pos -> {
                    int x = ChunkPos.getX(pos);
                    return x >= -1024 && x < 1024;
                },
                pos -> (ChunkPos.getX(pos) & 1) == 0 ? 2 : 1,
                pos -> (ChunkPos.getX(pos) & 3) == 0,
                moveNow);

        assertEquals(2048, queue.size());
        for (int k = -1024; k < 1024; k++) {
            long pos = ChunkPos.asLong(k, k);
            assertTrue(queue.scheduled(pos));
        }
        // Check unchanged entries keep exact original instances.
        for (var r : queue.oldest(2048)) {
            int k = ChunkPos.getX(r.position());
            if ((k & 1) == 0) {
                assertSame(initial.get(r.position()), r);
            } else {
                assertEquals(1, r.desired());
                assertEquals(moveNow, r.due());
            }
        }

        int polled = 0;
        long farFuture = moveNow + TimeUnit.SECONDS.toNanos(100);
        while (queue.poll(farFuture) != null) polled++;
        assertEquals(2048, polled);
        assertEquals(0, queue.size());
        queue.clear();
    }
}
