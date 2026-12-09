package dev.voxydistant.data;

import dev.voxydistant.pbt.PropertyTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for LodDatabase version watermarks, strictly read-only legacy completion checks,
 * stale write isolation, and corrupt header handling (commits 0b62122, 8627d70).
 */
class LodDatabasePbtTest {
    private static byte[] columnKey(int x, int z) {
        return LodDatabase.key("minecraft:overworld", (x & 0xffffffffL) | ((long) z << 32), 1);
    }

    private static byte[] columnBody(long version, int mask) {
        byte[] raw = ByteBuffer.allocate(25)
                .putInt(1).putInt(0).putInt(0).putInt(-4)
                .putLong(version).put((byte) mask).array();
        return LodDatabase.pack(ColumnCodec.compress(raw, 1));
    }

    @Test
    void versionWatermarkRemainsMonotonicAcrossReservationsAndRestarts(@TempDir Path dir) {
        Path dbPath = dir.resolve("watermark");
        final long[] floorHigh = {0L};
        final LodDatabase[] handle = {new LodDatabase(dbPath, 0)};
        try {
            PropertyTestSupport.forAll("LodDatabase_WatermarkMonotonicity", 200, 0x0B62122L, (rng, trial) -> {
                if (trial > 0 && trial % 10 == 0) {
                    handle[0].close();
                    handle[0] = new LodDatabase(dbPath, 0);
                }
                long requestedFloor = rng.nextBoolean() ? floorHigh[0] + rng.nextInt(1, 50) : rng.nextLong(0, floorHigh[0] + 10);
                long span = 1 + rng.nextInt(25);
                var range = handle[0].reserveVersions(requestedFloor, span);
                assertTrue(range.start() >= floorHigh[0],
                        "Reserved start " + range.start() + " regressed below watermark " + floorHigh[0]);
                assertTrue(range.start() >= requestedFloor,
                        "Reserved start " + range.start() + " violated requested floor " + requestedFloor);
                assertEquals(range.start() + span, range.end());
                floorHigh[0] = range.end();

                // Interleave storeColumn and invalidation bumps below or at reserved watermark
                if (rng.nextInt(3) == 0) {
                    int x = trial & 15, z = trial >> 4;
                    long writeVer = range.start() + rng.nextInt((int) span);
                    assertTrue(handle[0].storeColumn(columnKey(x, z), columnBody(writeVer, 31), writeVer, 31));
                }
            });
        } finally {
            if (handle[0] != null) handle[0].close();
        }
    }

    @Test
    void regionCurrentColumnsReadOnlyLegacyInspectionAndStaleRollbackProperty(@TempDir Path dir) {
        Path dbPath = dir.resolve("coverage");
        final LodDatabase[] handle = {new LodDatabase(dbPath, 0)};
        try {
            // Keep one persistent state per trial across unique non-overlapping regions rx = trial
            PropertyTestSupport.forAll("LodDatabase_ReadOnlyLegacyCompletionAndRollback", 200, 0x8627D70L, (rng, trial) -> {
                if (trial > 0 && trial % 25 == 0) {
                    handle[0].close();
                    handle[0] = new LodDatabase(dbPath, 0);
                }
                LodDatabase db = handle[0];
                int rx = trial;
                int baseX = rx << 5;
                boolean[] present = new boolean[1024];
                boolean[] expected = new boolean[1024];
                var memInvalid = new HashMap<Long, Long>();
                int unmigratedCheckedSlot = -1;

                // Populate 12 sample slots within region rx across all state categories
                for (int slot = 0; slot < 12; slot++) {
                    int x = baseX + slot, z = 0;
                    byte[] colKey = columnKey(x, z);
                    byte[] invKey = LodDatabase.key("minecraft:overworld", (x & 0xffffffffL) | ((long) z << 32), 2);
                    present[slot] = true;
                    int kind = rng.nextInt(6);
                    long version = 10 + rng.nextInt(50);
                    long diskInv = rng.nextBoolean() ? 0 : version + rng.nextInt(-5, 10);
                    long memInv = rng.nextBoolean() ? 0 : version + rng.nextInt(-5, 10);
                    if (memInv > 0) memInvalid.put(((long) x << 32) ^ (z & 0xffffffffL), memInv);

                    if (kind == 0) {
                        // Migrated complete 5-level metadata entry
                        assertTrue(db.storeColumn(colKey, columnBody(version, 31), version, 31));
                        if (diskInv > 0) db.invalidationsAndMissing(Map.of(invKey, ByteBuffer.allocate(8).putLong(diskInv).array()), List.of());
                        expected[slot] = version >= Math.max(diskInv, memInv);
                    } else if (kind == 1) {
                        // Unmigrated valid complete 5-level legacy body (raw put without metadata)
                        db.put(colKey, columnBody(version, 31));
                        if (diskInv > 0) db.put(invKey, ByteBuffer.allocate(8).putLong(diskInv).array());
                        unmigratedCheckedSlot = slot;
                        expected[slot] = version >= Math.max(diskInv, memInv);
                    } else if (kind == 2) {
                        // Unmigrated partial-mask legacy body
                        db.put(colKey, columnBody(version, 7));
                        unmigratedCheckedSlot = slot;
                        expected[slot] = false;
                    } else if (kind == 3) {
                        // Corrupted / truncated legacy body (including empty 0-byte case)
                        byte[] junk = switch (rng.nextInt(3)) {
                            case 0 -> new byte[0];
                            case 1 -> new byte[]{0, 1, 2};
                            default -> new byte[]{1, 0, 0, 0, 25, 9, 9, 9};
                        };
                        db.put(colKey, junk);
                        unmigratedCheckedSlot = slot;
                        expected[slot] = false;
                    } else if (kind == 4) {
                        // Missing on disk even though marked present
                        expected[slot] = false;
                    } else {
                        // Marked absent in present[]; even if migrated complete exists, present[slot]==false stays false
                        assertTrue(db.storeColumn(colKey, columnBody(version, 31), version, 31));
                        present[slot] = false;
                        expected[slot] = false;
                    }

                    // Stale storeColumn write check: version strictly lower than persisted version must fail cleanly
                    if (kind == 0) {
                        byte[] staleKey = columnKey(x, z);
                        assertFalse(db.storeColumn(staleKey, columnBody(1, 31), 1, 31),
                                "Stale write must never overwrite newer column version");
                    }
                }

                LodDatabase.RevisionLookup lookup = (x, z) -> memInvalid.getOrDefault(((long) x << 32) ^ (z & 0xffffffffL), 0L);
                boolean[] actual = db.regionCurrentColumns("minecraft:overworld", rx, 0, present, lookup);
                for (int slot = 0; slot < 12; slot++) {
                    assertEquals(expected[slot], actual[slot], "Mismatch at trial=" + trial + " slot=" + slot);
                }

                // Read-only invariant: legacy slot inspection must never synthesize region metadata records
                if (unmigratedCheckedSlot >= 0) {
                    assertEquals(0, db.region("minecraft:overworld", rx, 0)[unmigratedCheckedSlot].mask(),
                            "regionCurrentColumns must remain strictly read-only for unmigrated legacy slots");
                }
            });
        } finally {
            if (handle[0] != null) handle[0].close();
        }
    }
}
