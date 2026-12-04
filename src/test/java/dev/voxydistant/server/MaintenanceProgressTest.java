package dev.voxydistant.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MaintenanceProgressTest {
    private static final long SEC = 1_000_000_000L;

    @Test
    void inspectRegionHeaderCountsValidNonExcludedSlots(@TempDir Path dir) throws IOException {
        Path mca = dir.resolve("r.-1.2.mca");
        // Allocate 32 sectors (128 KiB) so sectors 2..31 are in-bounds and >= 32 are out-of-bounds.
        byte[] fileBytes = new byte[32 * 4096];
        // Valid slot at local (0, 0) -> chunk (-32, 64), offset=2, sectors=3 (ends at sector 5 <= 32)
        putLocation(fileBytes, 0, 0, (2 << 8) | 3);
        // Valid slot at local (5, 7) -> chunk (-27, 71), offset=10, sectors=4 (excluded by filter)
        putLocation(fileBytes, 5, 7, (10 << 8) | 4);
        // Invalid offset < 2 at local (1, 0)
        putLocation(fileBytes, 1, 0, (1 << 8) | 2);
        // Invalid sectorCount == 0 at local (2, 0)
        putLocation(fileBytes, 2, 0, (5 << 8));
        // Out-of-bounds sector range at local (3, 0): offset=30, sectors=5 -> ends at 35 > 32
        putLocation(fileBytes, 3, 0, (30 << 8) | 5);
        // Valid multi-sector slot at local (31, 31) -> chunk (-1, 95), offset=20, sectors=8 (ends at 28 <= 32)
        putLocation(fileBytes, 31, 31, (20 << 8) | 8);
        Files.write(mca, fileBytes);

        byte[] scratch = new byte[4096];
        var unfiltered = MaintenanceSupport.inspectRegionHeader(mca, -1, 2, scratch, null);
        assertEquals(3, unfiltered.columns());
        assertEquals(3 + 4 + 8, unfiltered.sectors());

        boolean[] present = new boolean[1024];
        var filtered = MaintenanceSupport.inspectRegionSlots(mca, -1, 2, scratch, (x, z) -> x == -27 && z == 71, present);
        assertEquals(2, filtered.columns());
        assertEquals(3 + 8, filtered.sectors());
        assertTrue(present[0]);                 // local (0, 0)
        assertFalse(present[(7 << 5) | 5]);     // local (5, 7) excluded
        assertFalse(present[1]);                // invalid offset
        assertFalse(present[2]);                // invalid sectorCount
        assertFalse(present[3]);                // out-of-bounds sector range
        assertTrue(present[(31 << 5) | 31]);    // local (31, 31)

        Path truncated = dir.resolve("r.0.0.mca");
        Files.write(truncated, new byte[1024]);
        var empty = MaintenanceSupport.inspectRegionSlots(truncated, 0, 0, scratch, null, present);
        assertEquals(0, empty.columns());
        assertEquals(0, empty.sectors());
        assertFalse(present[0]);
    }

    @Test
    void progressTrackerRespectsWarmupPausesAndSlidingWindow() {
        long t = 1_000_000L;
        var tracker = new MaintenanceProgress(t);

        // Before warm-up (< 2s or < 16 columns) ETA stays unknown.
        tracker.update(t + SEC, 100, false);
        assertTrue(tracker.etaSeconds(1000, true, false) < 0);
        tracker.update(t + 3 * SEC, 10, false);
        assertTrue(tracker.etaSeconds(1000, true, false) < 0);

        // Steady 100 cols/sec for 10s -> 1000 done, 2000 remaining -> ~20s ETA.
        tracker = new MaintenanceProgress(t);
        for (int s = 1; s <= 10; s++) {
            tracker.update(t + s * SEC, s * 100L, false);
        }
        assertEquals(100.0, tracker.recentRate(), 1.0);
        assertEquals(20.0, tracker.etaSeconds(3000, true, false), 0.5);

        // Pause for 60 seconds: active time and rate must not degrade.
        for (int s = 11; s <= 70; s++) {
            tracker.update(t + s * SEC, 1000L, true);
        }
        assertEquals(10.0, tracker.activeSeconds(), 0.01);
        assertTrue(tracker.etaSeconds(3000, true, true) < 0);
        // Resume for 1s at the same 100 cols/sec.
        tracker.update(t + 71 * SEC, 1100L, false);
        assertEquals(11.0, tracker.activeSeconds(), 0.01);
        assertEquals(100.0, tracker.recentRate(), 1.0);
        assertEquals(19.0, tracker.etaSeconds(3000, true, false), 0.5);

        // Slow down to 20 cols/sec for 35 active seconds -> sliding window adapts to ~20 cols/sec.
        long done = 1100L;
        for (int i = 1; i <= 35; i++) {
            done += 20;
            tracker.update(t + (71 + i) * SEC, done, false);
        }
        assertEquals(20.0, tracker.recentRate(), 1.0);
        assertEquals((3000 - done) / 20.0, tracker.etaSeconds(3000, true, false), 2.0);

        // Completion yields 0s remaining while running, -1s once finished.
        tracker.update(t + 107 * SEC, 3000, false);
        assertEquals(0.0, tracker.etaSeconds(3000, true, false), 0.01);
        assertTrue(tracker.etaSeconds(3000, false, false) < 0);
    }

    @Test
    void pauseTransitionSamplesExcludeUnobservedReopenGap() {
        long t = 1_000_000L;
        var tracker = new MaintenanceProgress(t);
        for (int s = 1; s <= 10; s++) {
            tracker.update(t + s * SEC, s * 100L, false);
        }
        // Reopen lasts 25s with zero intermediate ticks; pause end transition is sampled with paused=true.
        tracker.update(t + 35 * SEC, 1000L, true);
        tracker.update(t + 36 * SEC, 1100L, false);
        assertEquals(11.0, tracker.activeSeconds(), 0.01);
        assertEquals(100.0, tracker.recentRate(), 1.0);
        assertEquals(19.0, tracker.etaSeconds(3000, true, false), 0.5);
    }

    private static void putLocation(byte[] header, int localX, int localZ, int value) {
        int off = ((localZ << 5) + localX) << 2;
        header[off] = (byte) (value >>> 24);
        header[off + 1] = (byte) (value >>> 16);
        header[off + 2] = (byte) (value >>> 8);
        header[off + 3] = (byte) value;
    }
}
