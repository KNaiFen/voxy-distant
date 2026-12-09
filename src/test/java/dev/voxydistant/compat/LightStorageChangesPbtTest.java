package dev.voxydistant.compat;

import dev.voxydistant.pbt.PropertyTestSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for LightStorageChanges 3x3x3 neighborhood filtering and notification tracking
 * (commit 3804500).
 */
class LightStorageChangesPbtTest {
    @Test
    void lightStorageTrackerFilters3x3x3NeighborhoodOnlyOnServerUntilCleared() {
        PropertyTestSupport.forAll("LightStorageChanges_NeighborhoodFiltering", 250, 0x3804500L, (rng, trial) -> {
            var tracker = new LightStorageChanges.Tracker();
            Set<Long> suppressedSections = new HashSet<>();

            int ops = 1 + rng.nextInt(12);
            for (int i = 0; i < ops; i++) {
                int bx = rng.nextInt(-800, 801);
                int by = rng.nextInt(-64, 320);
                int bz = rng.nextInt(-800, 801);
                long centerSection;
                if (rng.nextBoolean()) {
                    tracker.recordBlock(BlockPos.asLong(bx, by, bz));
                    for (int ox = -1; ox <= 1; ox++) {
                        for (int oy = -1; oy <= 1; oy++) {
                            for (int oz = -1; oz <= 1; oz++) {
                                long neighbor = SectionPos.asLong(
                                        SectionPos.blockToSectionCoord(bx + ox),
                                        SectionPos.blockToSectionCoord(by + oy),
                                        SectionPos.blockToSectionCoord(bz + oz));
                                suppressedSections.add(neighbor);
                            }
                        }
                    }
                } else {
                    centerSection = SectionPos.asLong(bx >> 4, by >> 4, bz >> 4);
                    tracker.recordSection(centerSection);
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dy = -1; dy <= 1; dy++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                suppressedSections.add(SectionPos.offset(centerSection, dx, dy, dz));
                            }
                        }
                    }
                }
            }

            for (long neighbor : suppressedSections) {
                SectionPos sp = SectionPos.of(neighbor);
                assertFalse(tracker.isLoadNotification(true, sp),
                        "Server neighborhood section must be suppressed: " + sp);
                assertFalse(tracker.isLoadNotification(false, sp),
                        "Client side must never be treated as a server load notification");
            }

            // Pick deterministic far section outside all recorded 3x3x3 neighborhoods
            SectionPos far = SectionPos.of(10_000 + trial, 4, -10_000 - trial);
            assertFalse(suppressedSections.contains(far.asLong()));
            assertTrue(tracker.isLoadNotification(true, far),
                    "Unmodified distant server section must be classified as load notification");
            assertFalse(tracker.isLoadNotification(false, far),
                    "Client side must return false even for distant unmodified sections");

            // After clear(), every previously suppressed neighborhood section becomes eligible again on server
            tracker.clear();
            for (long s : suppressedSections) {
                SectionPos sp = SectionPos.of(s);
                assertTrue(tracker.isLoadNotification(true, sp),
                        "Cleared tracker must treat server section as load notification: " + sp);
                assertFalse(tracker.isLoadNotification(false, sp));
            }
        });
    }

    @Test
    void loadNotificationThreadLocalRemainsIsolatedAndClearable() {
        PropertyTestSupport.forAll("LightStorageChanges_ThreadLocalIsolation", 200, 0x3804501L, (rng, trial) -> {
            assertNull(LightStorageChanges.LOAD_NOTIFICATION.get());
            SectionPos pos = SectionPos.of(rng.nextInt(-500, 501), rng.nextInt(-4, 20), rng.nextInt(-500, 501));
            LightStorageChanges.LOAD_NOTIFICATION.set(pos);
            try {
                assertSame(pos, LightStorageChanges.LOAD_NOTIFICATION.get());
            } finally {
                LightStorageChanges.LOAD_NOTIFICATION.remove();
            }
            assertNull(LightStorageChanges.LOAD_NOTIFICATION.get());
        });
    }
}
