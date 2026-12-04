package dev.voxydistant.server;

import dev.voxydistant.compat.sable.SableStore;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.SubLevelPackets.UnavailableReason;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.server.objects.SableShapes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import static dev.voxydistant.server.objects.SableShapes.PersistResult.Status.*;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class SableShapesTest {
    private static final long MIB = 1L << 20;
    @TempDir Path directory;
    private SableStore store;
    private SableShapes shapes;
    private ExecutorService worker;

    @BeforeAll static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        //?}
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) { boot.setBoolean(null, true); net.minecraft.core.registries.BuiltInRegistries.bootStrap(); }
    }

    @BeforeEach void start() throws ReflectiveOperationException {
        store = new SableStore(directory);
        shapes = new SableShapes(store);
        var field = SableShapes.class.getDeclaredField("worker"); field.setAccessible(true);
        worker = (ExecutorService) field.get(shapes);
    }

    @AfterEach void stop() { assertTrue(shapes.stop()); }

    @Test void admitsSeveralColdSnapshotsWithCachedBodyAndOrdinaryJobsThenReapsTheQueue() throws Exception {
        var cached = cache(2 * (int) MIB);
        var ordinary = key();
        var missing = key();
        var snapshot = snapshot(128, 0);
        long bytes = 256 + 128 * 16_384L;
        var pending = new java.util.ArrayList<Future<SableShapes.PersistResult>>();
        try (var gate = new Gate()) {
            assertTrue(shapes.canSubmit(ordinary, Set.of(cached)));
            shapes.encode(ordinary, snapshot(1, 0), 0);
            assertTrue(shapes.canSubmit(missing, Set.of(cached)));
            shapes.read(missing, 0);
            assertFalse(shapes.canSubmit(key(), Set.of(cached)));
            for (int i = 0; i < 8; i++) pending.add(persist(key(), snapshot));
            assertTrue(pending.stream().noneMatch(Future::isDone));
            assertNull(shapes.ready(ordinary));
            assertNotNull(shapes.ready(cached));
            assertEquals(10, shapes.diagnostics().get("pending"));
            assertEquals(8 * bytes, shapes.diagnostics().get("queuedSnapshotBytes"));
            assertEquals(57 * MIB + 8 * bytes, reserved());
        }
        for (var write : pending) assertEquals(WRITTEN, write.get(10, SECONDS).status());
        shapes.tick(Set.of(), 1);
        assertEquals(0, shapes.diagnostics().get("pending"));
        assertEquals(0L, shapes.diagnostics().get("queuedSnapshotBytes"));
        assertEquals(2 * MIB + shapes.ready(ordinary).encoded().bytes().length, reserved());
        assertTrue(shapes.canPersistSnapshot());
        assertEquals(9, store.scan().size());
    }

    @Test void exactSnapshotSlotsAndCachedWriteSlotsRecoverAfterDrain() throws Exception {
        var cached = cache(1024);
        var rejected = key();
        var old = new SableStore.Generation(1);
        assertTrue(store.write(pose(rejected, 1), body(1024), old, 1));
        try (var gate = new Gate()) {
            for (int i = 0; i < 16; i++) assertFalse(persist(key(), snapshot(1, 0)).isDone());
            assertEquals(QUEUE_REJECTED, persist(rejected, snapshot(1, 4097)).get(10, SECONDS).status());
            for (int i = 0; i < 16; i++) assertFalse(persist(cached, null).isDone());
            assertEquals(QUEUE_REJECTED, persist(cached, null).get(10, SECONDS).status());
            shapes.tick(Set.of(), 40);
            assertNotNull(shapes.ready(cached));
            assertEquals(16, shapes.diagnostics().get("pendingSnapshots"));
            assertEquals(1, store.read(rejected.object(), 1).encoded().bytes()[0]);
        }
        barrier();
        assertTrue(shapes.canPersistSnapshot()); // Admission itself reaps completed writes.
        assertEquals(1024L, reserved());
        assertEquals(WRITTEN, persist(cached, null).get(10, SECONDS).status());
        shapes.tick(Set.of(), 41);
        assertFalse(shapes.contains(cached));
        assertEquals(0L, reserved());
        assertTrue(new SableStore(directory).scan().stream().anyMatch(h -> h.pose().equals(pose(rejected, 1))));
    }

    @Test void byteBoundsAreInclusiveAndSpareWantedPinnedAndUnneededEvictions() throws Exception {
        var wanted = cache(8 * (int) MIB);
        var pinned = cache((int) MIB - 1);
        var idle = cache(1);
        var spare = cache(1);
        shapes.tick(Set.of(wanted), 1);
        var big = snapshot(512, 0);
        var exactTail = snapshot(511, 0);
        // Four snapshot headers are 1024 bytes. Substitute one 16 KiB section with an equal NBT estimate.
        var extra = new CompoundTag();
        extra.putByteArray("a", new byte[0]);
        extra.putByteArray("a", new byte[(16_384 - 1024) / 2 - 48 - extra.sizeInBytes()]);
        var withTag = new SableShapes.Snapshot(0, 0, 0, exactTail.sections(), List.of(),
                List.of(new SubLevelData.BlockEntityTag(0, 0, 0, extra),
                        new SubLevelData.BlockEntityTag(1, 0, 0, extra.copy())), List.of());
        try (var gate = new Gate()) {
            assertFalse(persist(pinned, null).isDone());
            for (int i = 0; i < 3; i++) assertFalse(persist(key(), big).isDone());
            assertFalse(persist(key(), withTag).isDone());
            assertEquals(32 * MIB, shapes.diagnostics().get("queuedSnapshotBytes"));
            assertEquals(96 * MIB, reserved());
            assertTrue(shapes.contains(wanted));
            assertTrue(shapes.contains(pinned));
            assertFalse(shapes.contains(idle));
            assertTrue(shapes.contains(spare));
            assertEquals(QUEUE_REJECTED, persist(key(), snapshot(0, 0)).get(10, SECONDS).status());
            assertFalse(shapes.canSubmit(key(), Set.of(wanted)));
        }
        barrier();
        shapes.tick(Set.of(wanted), 41);
        assertEquals(8 * MIB, reserved());
        assertFalse(shapes.contains(pinned));
    }

    @Test void wantedCacheCanExhaustTotalMemoryBeforeTheSnapshotByteLimit() throws Exception {
        var wanted = cache(10 * (int) MIB);
        shapes.tick(Set.of(wanted), 1);
        try (var gate = new Gate()) {
            for (int i = 0; i < 3; i++) assertFalse(persist(key(), snapshot(512, 0)).isDone());
            var tail = snapshot(480, 0);
            assertEquals(QUEUE_REJECTED, persist(key(), tail).get(10, SECONDS).status());
            assertTrue(shapes.contains(wanted));
            shapes.tick(Set.of(), 1);
            assertFalse(persist(key(), tail).isDone());
            assertFalse(shapes.contains(wanted));
            assertTrue((long) shapes.diagnostics().get("queuedSnapshotBytes") < 32 * MIB);
            assertTrue(reserved() <= 96 * MIB);
        }
    }

    @Test void ordinaryCompletionPreservesOneSharedJobReservationDuringHandoff() throws Exception {
        var ordinary = key();
        var snapshot = snapshot(1, 0);
        var first = new Gate();
        Gate second;
        try (first) {
            assertTrue(shapes.canSubmit(ordinary, Set.of()));
            shapes.encode(ordinary, snapshot, 0);
            second = new Gate(false);
            persist(key(), snapshot);
            assertEquals(55 * MIB + 16_640, reserved());
        }
        try (second) {
            second.entered();
            shapes.tick(Set.of(ordinary), 1);
            assertEquals(55 * MIB + 16_640 + shapes.ready(ordinary).encoded().bytes().length, reserved());
            assertEquals(1, shapes.diagnostics().get("pending"));
        }
        barrier();
        shapes.tick(Set.of(ordinary), 2);
        assertEquals((long) shapes.ready(ordinary).encoded().bytes().length, reserved());
    }

    @Test void uncaughtEncodeFailureIsSettledOnceAndOtherJobsKeepWorking() throws Exception {
        var broken = key();
        var good = key();
        var snapshot = new SableShapes.Snapshot(0, 0, 0, List.of(new SableShapes.SectionCopy(0, 0, 0, null)),
                List.of(), List.of(), List.of());
        try (var gate = new Gate()) {
            assertTrue(shapes.canSubmit(broken, Set.of()));
            shapes.encode(broken, snapshot, 0);
            assertTrue(shapes.canSubmit(good, Set.of()));
            shapes.encode(good, snapshot(1, 0), 0);
            assertEquals(55 * MIB, reserved());
        }
        barrier();
        for (int tick = 1; tick <= 2; tick++) {
            shapes.tick(Set.of(good, broken), tick);
            assertEquals(UnavailableReason.MISSING, shapes.unavailable(broken));
            assertEquals(0, shapes.diagnostics().get("pending"));
            assertEquals((long) shapes.ready(good).encoded().bytes().length, reserved());
        }
        assertEquals(WRITE_FAILED, persist(key(), snapshot).get(10, SECONDS).status());
        assertTrue(shapes.canPersistSnapshot());
        assertEquals(0L, shapes.diagnostics().get("queuedSnapshotBytes"));
        assertEquals(WRITTEN, persist(key(), snapshot(1, 0)).get(10, SECONDS).status());
    }

    @Test void structuralFailuresDeleteOldBodiesAndIoFailureKeepsCachedAndOnDiskBodies() throws Exception {
        var empty = key();
        var coordinates = key();
        var blocks = key();
        var encoded = key();
        var guard = new SableStore.Generation(1);
        for (var key : List.of(empty, coordinates, blocks, encoded))
            assertTrue(store.write(pose(key, 1), body(1024), guard, 1));

        assertEquals(UnavailableReason.MISSING, persist(empty, snapshot(0, 0)).get(10, SECONDS).reason());
        var blockLimit = persist(blocks, denseSections(17)).get(10, SECONDS);
        assertEquals(STRUCTURAL_UNAVAILABLE, blockLimit.status());
        assertTrue(blockLimit.detail().contains("65536"));
        var oversize = new SableShapes.Snapshot(0, 0, 0, snapshot(1, 0).sections(),
                Collections.nCopies(SubLevelShapeCodec.MAX_BLOCKS + 1, new SubLevelData.LightEmitter(0, 0, 0, 1)), List.of(), List.of());
        assertEquals(UnavailableReason.ENCODE_LIMIT, persist(encoded, oversize).get(10, SECONDS).reason());
        assertTrue(shapes.canSubmit(coordinates, Set.of()));
        shapes.encode(coordinates, snapshot(1, 4097), 0);
        barrier();
        var fromCache = persist(coordinates, null).get(10, SECONDS);
        assertEquals(STRUCTURAL_UNAVAILABLE, fromCache.status());
        assertTrue(fromCache.detail().contains("4097"));
        assertTrue(new SableStore(directory).scan().isEmpty());

        var cached = cache(1024);
        var target = store.path(cached.object());
        byte[] old = Files.readAllBytes(target);
        Files.createDirectory(target.resolveSibling(target.getFileName() + ".tmp"));
        assertEquals(WRITE_FAILED, persist(cached, null).get(10, SECONDS).status());
        shapes.tick(Set.of(cached), 1);
        assertArrayEquals(old, Files.readAllBytes(target));
        assertNotNull(shapes.ready(cached));
        assertNull(shapes.unavailable(cached));
        assertEquals(List.of(pose(cached, 1)), new SableStore(directory).scan().stream().map(SableStore.Header::pose).toList());
    }

    private static SableShapes.Snapshot snapshot(int sections, int x) {
        var stone = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        stone.set(0, 0, 0, Blocks.STONE.defaultBlockState());
        var copies = new java.util.ArrayList<SableShapes.SectionCopy>();
        for (int i = 0; i < sections; i++) copies.add(new SableShapes.SectionCopy(x + (i % 32) * 16, 0, (i / 32) * 16, stone));
        return new SableShapes.Snapshot(0, 0, 0, copies, List.of(), List.of(), List.of());
    }

    private static SableShapes.Snapshot denseSections(int sections) {
        var stone = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        return new SableShapes.Snapshot(0, 0, 0, Collections.nCopies(sections, new SableShapes.SectionCopy(0, 0, 0, stone)),
                List.of(), List.of(), List.of());
    }

    private SableShapes.Key cache(int bytes) throws Exception {
        var key = key();
        assertTrue(store.write(pose(key, 1), body(bytes), new SableStore.Generation(1), 1));
        assertTrue(shapes.canSubmit(key, Set.of()));
        shapes.read(key, 0);
        barrier();
        shapes.tick(Set.of(key), 0);
        assertNotNull(shapes.ready(key));
        return key;
    }

    private static SableStore.Body body(int bytes) {
        byte[] raw = new byte[bytes]; raw[0] = 1;
        return new SableStore.Body(new ColumnCodec.Encoded(false, bytes, raw), 1);
    }

    private static SableShapes.Key key() {
        return new SableShapes.Key(new SubLevelData.Key(UUID.randomUUID(), "minecraft:overworld"), 1);
    }

    private static SubLevelData.Pose pose(SableShapes.Key key, long tick) {
        return new SubLevelData.Pose(key.object(), tick, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, key.version(), true);
    }

    private Future<SableShapes.PersistResult> persist(SableShapes.Key key, SableShapes.Snapshot snapshot) {
        return shapes.persist(pose(key, 2), snapshot, new SableStore.Generation(1), 1);
    }

    private void barrier() throws Exception { worker.submit(() -> {}).get(10, SECONDS); }
    private long reserved() { return (long) shapes.diagnostics().get("reservedBytes"); }

    private final class Gate implements AutoCloseable {
        private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        private final Future<?> task;
        Gate() throws Exception { this(true); }
        Gate(boolean wait) throws Exception {
            task = worker.submit(() -> {
                entered.countDown();
                assertTrue(release.await(10, SECONDS));
                return null;
            });
            if (wait) entered();
        }
        void entered() throws InterruptedException { assertTrue(entered.await(10, SECONDS)); }
        public void close() throws Exception { release.countDown(); task.get(10, SECONDS); }
    }
}
