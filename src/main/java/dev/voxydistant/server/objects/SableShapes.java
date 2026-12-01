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
    private static final long LIMIT = 64L << 20, JOB_BYTES = 55L << 20, QUEUED_SNAPSHOT_BYTES = 8L << 20;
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
    private record Result(SableStore.Body body, UnavailableReason unavailable) {}
    private static final class Entry {
        Future<Result> future;
        Result result;
        int pins;
        long lastUse;
    }
    private record Write(Future<UnavailableReason> future, Entry pinned) {}

    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "Voxy Sable Shapes");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private final Map<Key, Entry> entries = new LinkedHashMap<>();
    private final List<Write> writes = new ArrayList<>();
    private final SableStore store;
    private long reserved;
    private int pending, pendingSnapshots;

    public SableShapes(SableStore store) { this.store = store; }
    public Future<List<SableStore.Header>> scan() { return worker.submit(store::scan); }

    public void tick(Set<Key> wanted, long tick) {
        drainWrites();
        for (var it = entries.entrySet().iterator(); it.hasNext();) {
            var item = it.next(); var entry = item.getValue();
            if (wanted.contains(item.getKey())) entry.lastUse = tick;
            if (entry.future != null && entry.future.isDone()) {
                entry.result = result(entry.future); entry.future = null; pending--; reserved -= JOB_BYTES;
                reserved += bodyBytes(entry);
            }
            if (entry.future == null && entry.pins == 0 && tick - entry.lastUse >= 40) { reserved -= bodyBytes(entry); it.remove(); }
        }
    }

    private static int bodyBytes(Entry entry) {
        return entry.result == null || entry.result.body == null ? 0 : entry.result.body.encoded().bytes().length;
    }

    public boolean canSubmit(Key key, Set<Key> wanted) {
        if (entries.containsKey(key) || pending + pendingSnapshots >= MAX_PENDING) return false;
        for (var it = entries.entrySet().iterator(); reserved + writeReservation(pendingSnapshots) + JOB_BYTES > LIMIT && it.hasNext();) {
            var item = it.next();
            if (item.getValue().future == null && item.getValue().pins == 0 && !wanted.contains(item.getKey())) {
                reserved -= bodyBytes(item.getValue()); it.remove();
            }
        }
        return reserved + writeReservation(pendingSnapshots) + JOB_BYTES <= LIMIT;
    }

    public void encode(Key key, Snapshot snapshot, long tick) {
        submit(key, tick, () -> encode(key, snapshot));
    }
    public void read(Key key, long tick) {
        submit(key, tick, () -> {
            try {
                var body = store.read(key.object(), key.version());
                return new Result(body, body == null ? UnavailableReason.MISSING : null);
            } catch (IOException | RuntimeException e) {
                LogUtils.getLogger().warn("Could not read Sable LOD {}", key.object(), e);
                return new Result(null, UnavailableReason.MISSING);
            }
        });
    }
    private void submit(Key key, long tick, Callable<Result> job) {
        var entry = new Entry(); entry.lastUse = tick; entry.future = worker.submit(job);
        entries.put(key, entry); pending++; reserved += JOB_BYTES;
    }

    private static Result encode(Key key, Snapshot snapshot) {
        var blocks = new ArrayList<SubLevelData.Block>();
        for (var section : snapshot.sections()) {
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                var state = section.states().get(x, y, z);
                if (state.isAir()) continue;
                long dx = (long) section.x() + x - snapshot.x(), dy = (long) section.y() + y - snapshot.y(), dz = (long) section.z() + z - snapshot.z();
                if (blocks.size() == SubLevelShapeCodec.MAX_BLOCKS || Math.abs(dx) > 4096 || Math.abs(dy) > 2047 || Math.abs(dz) > 4096)
                    return new Result(null, UnavailableReason.CAPTURE_LIMIT);
                blocks.add(new SubLevelData.Block((int) dx, (int) dy, (int) dz, state));
            }
        }
        if (blocks.isEmpty() && snapshot.contraptions().stream().allMatch(part -> part.blocks().isEmpty())) return new Result(null, UnavailableReason.MISSING);
        try {
            var shape = new SubLevelData.Shape(key.object().id(), key.version(), snapshot.x(), snapshot.y(), snapshot.z(), blocks,
                    snapshot.emitters(), snapshot.blockEntities(), snapshot.contraptions());
            return new Result(new SableStore.Body(SubLevelShapeCodec.encode(shape), blocks.size()), null);
        } catch (SubLevelShapeCodec.LimitException e) { return new Result(null, UnavailableReason.ENCODE_LIMIT); }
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
            else pendingSnapshots--;
            it.remove();
        }
    }

    private long writeReservation(int snapshots) {
        if (snapshots == 0) return 0;
        return pending == 0 ? JOB_BYTES + (snapshots - 1) * QUEUED_SNAPSHOT_BYTES : snapshots * QUEUED_SNAPSHOT_BYTES;
    }

    public boolean canPersistSnapshot() {
        drainWrites();
        return pending + pendingSnapshots < MAX_PENDING && reserved + writeReservation(pendingSnapshots + 1) <= LIMIT;
    }

    /** During server shutdown only, make room without extending the shared flush deadline. */
    public boolean awaitSnapshotRoom(long deadline, long tick) {
        while (!canPersistSnapshot()) {
            Future<?> next = writes.isEmpty() ? null : writes.get(0).future;
            if (next == null) for (var entry : entries.values()) if (entry.future != null) { next = entry.future; break; }
            if (next == null) return false;
            try { next.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
            catch (TimeoutException e) { return false; }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            catch (ExecutionException e) { throw new IllegalStateException(e.getCause()); }
            tick(Set.of(), tick);
        }
        return true;
    }

    public Future<UnavailableReason> persist(SubLevelData.Pose pose, Snapshot snapshot, SableStore.Generation guard, long generation) {
        var key = new Key(pose.key(), pose.shapeVersion());
        var entry = entries.get(key);
        var cached = entry == null ? null : entry.result;
        var flight = entry == null ? null : entry.future;
        if (entry == null) {
            if (!canPersistSnapshot()) return CompletableFuture.completedFuture(UnavailableReason.CAPTURE_LIMIT);
            pendingSnapshots++;
        } else entry.pins++;
        var future = worker.submit(() -> {
            if (guard.current() != generation) return null;
            try {
                var encoded = cached != null ? cached : flight != null ? result(flight) : null;
                if (encoded == null && snapshot != null) encoded = encode(key, snapshot);
                SableStore.Body body = encoded != null ? encoded.body : store.read(key.object(), key.version());
                if (body == null) return encoded == null ? UnavailableReason.MISSING : encoded.unavailable;
                store.write(pose, body, guard, generation);
                return null;
            } catch (IOException | RuntimeException e) {
                LogUtils.getLogger().warn("Could not persist Sable LOD {}", pose.key(), e);
                return UnavailableReason.MISSING;
            }
        });
        writes.add(new Write(future, entry));
        return future;
    }

    public void delete(SubLevelData.Key key, SableStore.Generation guard, long generation) {
        worker.submit(() -> {
            try { store.delete(key, guard, generation); }
            catch (IOException e) { LogUtils.getLogger().warn("Could not delete Sable LOD {}", key, e); }
        });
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
        return Map.of("entries", entries.size(), "pending", pending + pendingSnapshots, "reservedBytes", reserved + writeReservation(pendingSnapshots));
    }
}
