package dev.voxydistant.compat.create;

import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.pbt.PropertyTestSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for TrackSources curve ownership handoffs and canonical override cleanup
 * (commit 62e4883).
 */
class TrackSourcesPbtTest {
    @AfterEach
    void reset() {
        TrackSources.stop();
    }

    @SuppressWarnings("unchecked")
    private static <T> Map<TrackData.CurveKey, T> mapField(String name) throws Exception {
        Field f = TrackSources.class.getDeclaredField(name);
        f.setAccessible(true);
        return (Map<TrackData.CurveKey, T>) f.get(null);
    }

    private static TrackData.Curve curve(TrackData.CurveKey key, boolean girder) {
        return new TrackData.Curve(key, 0, ResourceLocation.fromNamespaceAndPath("create", "track"),
                Vec3.atLowerCornerOf(BlockPos.of(key.first())), Vec3.atLowerCornerOf(BlockPos.of(key.second())),
                new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1), new Vec3(0, 0, -1),
                true, girder, false, 0, 0, false);
    }

    @Test
    void trackSourcesOwnershipMigrationAndCanonicalRemovalNeverLeakStaleOverrides() throws Exception {
        Method publish = TrackSources.class.getDeclaredMethod("publish", UUID.class, Map.class, Map.class);
        publish.setAccessible(true);
        Map<TrackData.CurveKey, TrackData.Curve> pendingOverrides = mapField("pendingOverrides");
        Map<TrackData.CurveKey, TrackData.Curve> overrides = mapField("overrides");
        Map<TrackData.CurveKey, AABB> overrideBounds = mapField("overrideBounds");
        Map<TrackData.CurveKey, UUID> owners = mapField("owners");
        var dimension = ResourceLocation.fromNamespaceAndPath("minecraft", "overworld");

        PropertyTestSupport.forAll("TrackSources_OverrideAndOwnershipCleanup", 220, 0x62E4883_2L, (rng, trial) -> {
            TrackSources.stop();
            UUID g1 = new UUID(1, trial + 1);
            UUID g2 = new UUID(2, trial + 1);

            int keyCount = 2 + rng.nextInt(5);
            var keys = new ArrayList<TrackData.CurveKey>(keyCount);
            var rawEnds = new ArrayList<long[]>(keyCount);
            for (int i = 0; i < keyCount; i++) {
                int x = trial * 16 + i * 3;
                long p1 = BlockPos.asLong(x, 64, i);
                long p2 = BlockPos.asLong(x + 2, 64, i + 1);
                rawEnds.add(new long[]{p1, p2});
                keys.add(new TrackData.CurveKey(dimension, Math.min(p1, p2), Math.max(p1, p2)));
            }

            var g1Curves = new LinkedHashMap<TrackData.CurveKey, TrackData.Curve>();
            var g1Boxes = new HashMap<TrackData.CurveKey, AABB>();
            for (var key : keys) {
                g1Curves.put(key, curve(key, false));
                g1Boxes.put(key, new AABB(Vec3.atLowerCornerOf(BlockPos.of(key.first())),
                        Vec3.atLowerCornerOf(BlockPos.of(key.second())).add(1, 1, 1)));
                if (rng.nextBoolean()) {
                    var overrideCurve = curve(key, true);
                    overrides.put(key, overrideCurve);
                    pendingOverrides.put(key, overrideCurve);
                    overrideBounds.put(key, new AABB(-10, 60, -10, 10, 70, 10));
                }
            }
            publish.invoke(null, g1, g1Curves, g1Boxes);

            for (var key : keys) {
                TrackData.Curve got = TrackSources.get(key);
                assertNotNull(got);
                assertEquals(overrides.containsKey(key), got.girder(),
                        "Override must win over graph scan copy");
                assertEquals(g1, owners.get(key));
            }

            // Migrate key[0] from g1 to g2 in random publication order before or after removal from g1
            var sharedKey = keys.getFirst();
            boolean newOwnerFirst = rng.nextBoolean();
            if (newOwnerFirst) {
                publish.invoke(null, g2, Map.of(sharedKey, curve(sharedKey, false)), Map.of(sharedKey, new AABB(0, 64, 0, 5, 68, 5)));
                var shrunkG1 = new LinkedHashMap<>(g1Curves);
                shrunkG1.remove(sharedKey);
                publish.invoke(null, g1, shrunkG1, g1Boxes);
            } else {
                var shrunkG1 = new LinkedHashMap<>(g1Curves);
                shrunkG1.remove(sharedKey);
                publish.invoke(null, g1, shrunkG1, g1Boxes);
                assertNull(TrackSources.get(sharedKey));
                publish.invoke(null, g2, Map.of(sharedKey, curve(sharedKey, false)), Map.of(sharedKey, new AABB(0, 64, 0, 5, 68, 5)));
            }
            assertNotNull(TrackSources.get(sharedKey), "Moved curve must belong to new graph owner g2");
            assertEquals(g2, owners.get(sharedKey));

            // Remove random subset of keys using either (a, b) or swapped (b, a) ordering
            for (int i = 0; i < keys.size(); i++) {
                if (rng.nextInt(3) == 0 || i == 0) {
                    var k = keys.get(i);
                    long[] ends = rawEnds.get(i);
                    if (rng.nextBoolean()) TrackSources.connectionRemoved(dimension, ends[0], ends[1]);
                    else TrackSources.connectionRemoved(dimension, ends[1], ends[0]);
                    assertFalse(pendingOverrides.containsKey(k), "pendingOverrides leaked after connectionRemoved");
                    assertFalse(overrides.containsKey(k), "overrides leaked after connectionRemoved");
                    assertFalse(overrideBounds.containsKey(k), "overrideBounds leaked after connectionRemoved");
                }
            }

            // Publish empty graphs and confirm directory/owners drain cleanly while cleared overrides stay gone
            publish.invoke(null, g1, Map.of(), Map.of());
            publish.invoke(null, g2, Map.of(), Map.of());
            assertTrue(TrackSources.values().isEmpty());
            assertTrue(owners.isEmpty());
            assertEquals(0, TrackSources.diagnostics().get("curves"));
        });
    }
}
