package dev.voxydistant.server.objects;

import com.mojang.logging.LogUtils;
import dev.voxydistant.compat.sable.SableStore;
import dev.voxydistant.objects.SubLevelPackets.UnavailableReason;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One worker for capture extraction, shape compression and the dedicated store. */
public final class SableShapes {
    private static final long LIMIT = 64L << 20, JOB_BYTES = 55L << 20;
    private static final long PERSIST_QUEUE_LIMIT = 32L << 20, PERSIST_LIMIT = 96L << 20;
    private static final long SNAPSHOT_BASE_BYTES = 256;
    private static final int MAX_PERSIST_SNAPSHOTS = 16, MAX_PERSIST_WRITES = 32;
    public static final int MAX_PENDING = 2;
    public record Key(SubLevelData.Key object, int version) {}
    public record SectionCopy(int x, int y, int z, PalettedContainer<BlockState> states) {}
    public record Snapshot(int x, int y, int z, List<SectionCopy> sections,
                           List<SubLevelData.LightEmitter> emitters, List<SubLevelData.BlockEntityTag> blockEntities,
                           List<SubLevelData.SubContraption> contraptions) {
        public Snapshot {
            sections = List.copyOf(sections); emitters = List.copyOf(emitters);
            blockEntities = List.copyOf(blockEntities); contraptions = List.copyOf(contraptions);
        }
    }
    public record PersistResult(Status status, UnavailableReason reason, String detail) {
        public enum Status { WRITTEN, STRUCTURAL_UNAVAILABLE, WRITE_FAILED, QUEUE_REJECTED }
        private static final PersistResult WRITTEN = new PersistResult(Status.WRITTEN, null, null);
    }
    // A detail identifies a structural failure, as opposed to a missing/unreadable file or a worker fault.
    private record Result(SableStore.Body body, UnavailableReason unavailable, String detail) {}
    private static final class Entry {
        Future<Result> future;
        Result result;
        int pins;
        long lastUse;
    }
    private record Write(Future<PersistResult> future, Entry pinned, long snapshotBytes) {}

    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "Voxy Sable Shapes");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private final Map<Key, Entry> entries = new LinkedHashMap<>();
    private final List<Write> writes = new ArrayList<>();
    private final SableStore store;
    private Set<Key> lastWanted = Set.of();
    private long cachedBytes, queuedSnapshotBytes;
    private int pending, pendingSnapshots;

    public SableShapes(SableStore store) { this.store = store; }
    public Future<List<SableStore.Header>> scan() { return worker.submit(store::scan); }

    public void tick(Set<Key> wanted, long tick) {
        lastWanted = Set.copyOf(wanted);
        reapCompleted();
        for (var it = entries.entrySet().iterator(); it.hasNext();) {
            var item = it.next(); var entry = item.getValue();
            if (wanted.contains(item.getKey())) entry.lastUse = tick;
            if (entry.future == null && entry.pins == 0 && tick - entry.lastUse >= 40) {
                cachedBytes -= bodyBytes(entry);
                it.remove();
            }
        }
    }

    public void reapCompleted() {
        drainWrites();
        for (var item : entries.entrySet()) {
            var entry = item.getValue();
            if (entry.future != null && entry.future.isDone()) {
                var future = entry.future;
                entry.future = null;
                pending--;
                try { entry.result = result(future); }
                catch (IllegalStateException e) {
                    LogUtils.getLogger().warn("Sable LOD worker failed for {}", item.getKey(), e);
                    entry.result = new Result(null, UnavailableReason.MISSING, null);
                }
                cachedBytes += bodyBytes(entry);
            }
        }
    }

    private static int bodyBytes(Entry entry) {
        return entry.result == null || entry.result.body == null ? 0 : entry.result.body.encoded().bytes().length;
    }

    public boolean canSubmit(Key key, Set<Key> wanted) {
        reapCompleted();
        return !entries.containsKey(key) && pending < MAX_PENDING && makeRoom(LIMIT - JOB_BYTES - queuedSnapshotBytes, wanted);
    }

    private boolean makeRoom(long cacheLimit, Set<Key> wanted) {
        if (cacheLimit < 0) return false;
        for (var it = entries.entrySet().iterator(); cachedBytes > cacheLimit && it.hasNext();) {
            var item = it.next();
            var entry = item.getValue();
            int bytes = bodyBytes(entry);
            if (bytes > 0 && entry.future == null && entry.pins == 0 && !wanted.contains(item.getKey())) {
                cachedBytes -= bytes; it.remove();
            }
        }
        return cachedBytes <= cacheLimit;
    }

    public void encode(Key key, Snapshot snapshot, long tick) {
        submit(key, tick, () -> encode(key, snapshot));
    }
    public void read(Key key, long tick) {
        submit(key, tick, () -> {
            try {
                var body = store.read(key.object(), key.version());
                return new Result(body, body == null ? UnavailableReason.MISSING : null, null);
            } catch (IOException | RuntimeException e) {
                LogUtils.getLogger().warn("Could not read Sable LOD {}", key.object(), e);
                return new Result(null, UnavailableReason.MISSING, null);
            }
        });
    }
    private void submit(Key key, long tick, Callable<Result> job) {
        var entry = new Entry(); entry.lastUse = tick; entry.future = worker.submit(job);
        entries.put(key, entry); pending++;
    }

    private static Result encode(Key key, Snapshot snapshot) {
        var blocks = new ArrayList<SubLevelData.Block>();
        for (var section : snapshot.sections()) {
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                var state = section.states().get(x, y, z);
                if (state.isAir()) continue;
                long dx = (long) section.x() + x - snapshot.x(), dy = (long) section.y() + y - snapshot.y(), dz = (long) section.z() + z - snapshot.z();
                if (blocks.size() == SubLevelShapeCodec.MAX_BLOCKS)
                    return new Result(null, UnavailableReason.CAPTURE_LIMIT, "blocks > " + SubLevelShapeCodec.MAX_BLOCKS);
                if (Math.abs(dx) > 4096 || Math.abs(dy) > 2047 || Math.abs(dz) > 4096)
                    return new Result(null, UnavailableReason.CAPTURE_LIMIT, "block coordinates out of range: " + dx + ", " + dy + ", " + dz);
                blocks.add(new SubLevelData.Block((int) dx, (int) dy, (int) dz, state));
            }
        }
        long totalBlocks = blocks.size();
        for (var part : snapshot.contraptions()) totalBlocks += part.blocks().size();
        if (totalBlocks == 0) return new Result(null, UnavailableReason.MISSING, "empty snapshot");
        if (totalBlocks > SubLevelShapeCodec.MAX_BLOCKS)
            return new Result(null, UnavailableReason.CAPTURE_LIMIT, "blocks including contraptions: " + totalBlocks + " > " + SubLevelShapeCodec.MAX_BLOCKS);
        try {
            var shape = new SubLevelData.Shape(key.object().id(), key.version(), snapshot.x(), snapshot.y(), snapshot.z(), blocks,
                    snapshot.emitters(), snapshot.blockEntities(), snapshot.contraptions());
            return new Result(new SableStore.Body(SubLevelShapeCodec.encode(shape), blocks.size()), null, null);
        } catch (SubLevelShapeCodec.LimitException e) {
            return new Result(null, UnavailableReason.ENCODE_LIMIT, "ENCODE_LIMIT: " + totalBlocks + " blocks, "
                    + snapshot.sections().size() + " sections, " + snapshot.contraptions().size() + " contraptions");
        }
    }

    public SableStore.Body ready(Key key) {
        var entry = entries.get(key);
        return entry == null || entry.result == null ? null : entry.result.body;
    }
    public UnavailableReason unavailable(Key key) {
        var entry = entries.get(key);
        return entry == null || entry.result == null ? null : entry.result.unavailable;
    }
    public boolean contains(Key key) { return entries.containsKey(key); }

    private void drainWrites() {
        for (var it = writes.iterator(); it.hasNext();) {
            var write = it.next();
            if (!write.future.isDone()) continue;
            if (write.pinned != null) write.pinned.pins--;
            else {
                pendingSnapshots--;
                queuedSnapshotBytes -= write.snapshotBytes;
            }
            it.remove();
        }
    }

    private static long estimateSnapshotBytes(Snapshot snapshot) {
        // Include the packed block states, palette and references of each copied section.
        long bytes = SNAPSHOT_BASE_BYTES + snapshot.sections().size() * (16L << 10)
                + snapshot.emitters().size() * 40L + tagBytes(snapshot.blockEntities());
        for (var part : snapshot.contraptions())
            bytes += 128 + part.blocks().size() * 40L + part.emitters().size() * 40L + tagBytes(part.blockEntities());
        return bytes;
    }

    private static long tagBytes(List<SubLevelData.BlockEntityTag> tags) {
        long bytes = 0;
        for (var tag : tags) bytes += 48L + tag.tag().sizeInBytes();
        return bytes;
    }

    private long activeJobBytes() {
        return pending > 0 || pendingSnapshots > 0 ? JOB_BYTES : 0;
    }

    public boolean canPersistSnapshot() {
        reapCompleted();
        return hasSnapshotRoom(SNAPSHOT_BASE_BYTES);
    }

    private boolean hasSnapshotRoom(long bytes) {
        return writes.size() < MAX_PERSIST_WRITES && pendingSnapshots < MAX_PERSIST_SNAPSHOTS
                && queuedSnapshotBytes + bytes <= PERSIST_QUEUE_LIMIT
                && makeRoom(PERSIST_LIMIT - JOB_BYTES - queuedSnapshotBytes - bytes, lastWanted);
    }

    /** During server shutdown only, make room without extending the shared flush deadline. */
    public boolean awaitSnapshotRoom(Snapshot snapshot, long deadline) {
        long bytes = estimateSnapshotBytes(snapshot);
        for (;;) {
            reapCompleted();
            if (hasSnapshotRoom(bytes)) return true;
            Future<?> next = writes.isEmpty() ? null : writes.get(0).future;
            if (next == null) for (var entry : entries.values()) if (entry.future != null) { next = entry.future; break; }
            if (next == null) return false;
            try { next.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
            catch (TimeoutException e) { return false; }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            catch (ExecutionException e) { /* Reaped with regular completion accounting on the next pass. */ }
        }
    }

    public Future<PersistResult> persist(SubLevelData.Pose pose, Snapshot snapshot, SableStore.Generation guard, long generation) {
        if (guard.current() != generation) return CompletableFuture.completedFuture(PersistResult.WRITTEN);
        reapCompleted();
        var key = new Key(pose.key(), pose.shapeVersion());
        var entry = entries.get(key);
        var cached = entry == null ? null : entry.result;
        var flight = entry == null ? null : entry.future;
        var cold = entry == null ? snapshot : null;
        long bytes = cold == null ? 0 : estimateSnapshotBytes(cold);
        if (writes.size() >= MAX_PERSIST_WRITES || entry == null && !hasSnapshotRoom(bytes))
            return CompletableFuture.completedFuture(new PersistResult(PersistResult.Status.QUEUE_REJECTED, null,
                    "persistence queue full: " + writes.size() + " writes, " + pendingSnapshots + " snapshots, "
                            + queuedSnapshotBytes + " queued bytes, " + bytes + " new bytes, "
                            + cachedBytes + " cached bytes"));
        var future = worker.submit(() -> {
            if (guard.current() != generation) return PersistResult.WRITTEN;
            try {
                var encoded = cached != null ? cached : flight != null ? result(flight) : null;
                if (cold != null) encoded = encode(key, cold);
                if (encoded != null && encoded.detail != null) {
                    String detail = encoded.detail;
                    try { store.deleteIfCurrent(pose.key(), guard, generation); }
                    catch (IOException | RuntimeException e) { detail += "; could not delete old snapshot: " + e; }
                    return guard.current() != generation ? PersistResult.WRITTEN
                            : new PersistResult(PersistResult.Status.STRUCTURAL_UNAVAILABLE, encoded.unavailable, detail);
                }
                SableStore.Body body = encoded != null ? encoded.body : store.read(key.object(), key.version());
                if (body == null) return new PersistResult(PersistResult.Status.WRITE_FAILED, null, "no shape body to persist");
                if (store.write(pose, body, guard, generation) || guard.current() != generation) return PersistResult.WRITTEN;
                return new PersistResult(PersistResult.Status.WRITE_FAILED, null, "shape write interrupted");
            } catch (IOException | RuntimeException e) {
                return guard.current() != generation ? PersistResult.WRITTEN
                        : new PersistResult(PersistResult.Status.WRITE_FAILED, null, e.toString());
            }
        });
        if (entry == null) {
            pendingSnapshots++;
            queuedSnapshotBytes += bytes;
        } else entry.pins++;
        writes.add(new Write(future, entry, bytes));
        return future;
    }

    private interface StoreDelete { void run() throws IOException; }
    private void submitDelete(SubLevelData.Key key, StoreDelete action) {
        worker.submit(() -> {
            try { action.run(); }
            catch (IOException e) { LogUtils.getLogger().warn("Could not delete Sable LOD {}", key, e); }
        });
    }

    public void delete(SubLevelData.Key key, SableStore.Generation guard, long generation) {
        submitDelete(key, () -> store.delete(key, guard, generation));
    }

    public void deleteIfCurrent(SubLevelData.Key key, SableStore.Generation guard, long generation) {
        submitDelete(key, () -> store.deleteIfCurrent(key, guard, generation));
    }

    public boolean stop() {
        return stop(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2000));
    }
    public boolean stop(long deadline) {
        worker.shutdown();
        try {
            if (worker.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) return true;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        worker.shutdownNow();
        return false;
    }

    public static <T> T result(Future<T> future) {
        try { return future.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
        catch (ExecutionException e) { throw new IllegalStateException(e.getCause()); }
    }

    public Map<String, Object> diagnostics() {
        return Map.of("entries", entries.size(), "pending", pending + pendingSnapshots, "pendingSnapshots", pendingSnapshots,
                "queuedSnapshotBytes", queuedSnapshotBytes, "reservedBytes", cachedBytes + queuedSnapshotBytes + activeJobBytes());
    }
}
