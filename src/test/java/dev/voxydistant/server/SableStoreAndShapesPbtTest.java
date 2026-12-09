package dev.voxydistant.server;

import dev.voxydistant.compat.sable.SableStore;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.pbt.PropertyTestSupport;
import dev.voxydistant.server.objects.SableShapes;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for SableStore generation/corruption guards and SableShapes persistence/cache budgets
 * (commit 61db537).
 */
class SableStoreAndShapesPbtTest {
    @BeforeAll
    static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        //?}
        SharedConstants.tryDetectVersion();
        var boot = Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            boot.setBoolean(null, true);
            BuiltInRegistries.bootStrap();
        }
    }

    private static SubLevelData.Pose pose(SubLevelData.Key key, long tick, int version) {
        return new SubLevelData.Pose(key, tick, 0, 64, 0, 0, 0, 0, 1, 0, 64, 0, 4f, version, true);
    }

    private static SableStore.Body body(int size, byte fill) {
        byte[] raw = new byte[size];
        Arrays.fill(raw, fill);
        return new SableStore.Body(new ColumnCodec.Encoded(false, size, raw), 1);
    }

    @Test
    void sableStoreGenerationGuardsAndScanResilienceProperty(@TempDir Path root) {
        var store = new SableStore(root);
        var guards = new HashMap<SubLevelData.Key, SableStore.Generation>();
        var liveVersions = new HashMap<SubLevelData.Key, Integer>();

        PropertyTestSupport.forAll("SableStore_GenerationGuardsAndScan", 220, 0x61DB537_1L, (rng, trial) -> {
            var key = new SubLevelData.Key(new UUID(1, trial % 16), "minecraft:overworld");
            var guard = guards.computeIfAbsent(key, ignored -> new SableStore.Generation());
            long observedGen = guard.current();
            int version = 1 + trial;
            byte fill = (byte) (trial + 1);

            boolean bumpBeforeWrite = rng.nextBoolean();
            if (bumpBeforeWrite) guard.advance();
            boolean wrote = store.write(pose(key, trial, version), body(64, fill), guard, observedGen);
            assertEquals(!bumpBeforeWrite, wrote, "Stale generation must be rejected atomically");
            if (wrote) {
                liveVersions.put(key, version);
                var loaded = store.read(key, version);
                assertNotNull(loaded);
                assertEquals(64, loaded.encoded().rawLength());
                assertNull(store.read(key, version + 1), "Wrong shapeVersion must return null");
            }

            // deleteIfCurrent ignores stale generations while delete removes matching active entries
            long preDeleteGen = guard.current();
            if (rng.nextInt(4) == 0) {
                long newGen = guard.advance();
                store.deleteIfCurrent(key, guard, preDeleteGen);
                // Previous write (if any) must remain readable if deleteIfCurrent saw stale gen and hadn't been overwritten
                Integer expectedVer = liveVersions.get(key);
                if (expectedVer != null && newGen != preDeleteGen) {
                    assertNotNull(store.read(key, expectedVer));
                }
            } else if (rng.nextInt(5) == 0) {
                store.delete(key, guard, preDeleteGen);
                liveVersions.remove(key);
                assertFalse(Files.exists(store.path(key)));
            }

            // Plant truncated / corrupt sidecar or .tmp file and ensure scan() stays resilient
            if (trial % 40 == 0) {
                Files.createDirectories(root);
                Files.write(root.resolve("corrupt_" + trial + ".vsl"), new byte[]{1, 2, 3, 4});
                Files.write(root.resolve("partial_" + trial + ".vsl.tmp"), new byte[]{9, 9});
            }
            var scanned = store.scan();
            assertEquals(liveVersions.size(), scanned.size(), "Scan count mismatch after generation ops and corrupt files");
        });
    }

    @Test
    void sableShapesBudgetAdmissionWantedEvictionAndStopCleanupProperty(@TempDir Path root) {
        var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        states.set(0, 0, 0, Blocks.STONE.defaultBlockState());
        var oneSection = new SableShapes.Snapshot(0, 0, 0, List.of(new SableShapes.SectionCopy(0, 0, 0, states)),
                List.of(), List.of(), List.of());

        PropertyTestSupport.forAll("SableShapes_BudgetEvictionAndStopCleanup", 200, 0x61DB537_2L, (rng, trial) -> {
            Path trialDir = root.resolve("t" + trial);
            var store = new SableStore(trialDir);
            var shapes = new SableShapes(store);
            try {
                var k1 = new SableShapes.Key(new SubLevelData.Key(UUID.randomUUID(), "minecraft:overworld"), 1);
                var k2 = new SableShapes.Key(new SubLevelData.Key(UUID.randomUUID(), "minecraft:overworld"), 2);
                var guard1 = new SableStore.Generation();

                // Seed k1 into cache via read after store.write, and persist/encode k2
                int byteSize = 1024 + rng.nextInt(8192);
                byte[] raw = new byte[byteSize];
                raw[0] = 1;
                var body = new SableStore.Body(new ColumnCodec.Encoded(false, byteSize, raw), 1);
                assertTrue(store.write(pose(k1.object(), 1, 1), body, guard1, guard1.current()));

                assertTrue(shapes.canSubmit(k1, Set.of(k1)));
                shapes.read(k1, 0);
                if (shapes.canSubmit(k2, Set.of(k1, k2))) {
                    shapes.encode(k2, oneSection, 1);
                }

                // Drain jobs cleanly and exercise tick() wanted-protection vs unneeded eviction
                assertTrue(shapes.stop(System.nanoTime() + 5_000_000_000L));
                shapes.reapCompleted();
                Set<SableShapes.Key> wanted = rng.nextBoolean() ? Set.of(k1) : Set.of();
                shapes.tick(wanted, 10);
                var diag = shapes.diagnostics();
                assertEquals(0, diag.get("pending"), "stop() + reapCompleted() must drain all pending jobs");
                assertEquals(0L, diag.get("queuedSnapshotBytes"), "stop() must leave zero queued snapshot bytes");
                if (wanted.contains(k1)) {
                    assertNotNull(shapes.ready(k1), "tick() must never evict a wanted ready shape when below limit");
                }
            } finally {
                assertTrue(shapes.stop(System.nanoTime() + 5_000_000_000L));
            }
        });
    }
}
