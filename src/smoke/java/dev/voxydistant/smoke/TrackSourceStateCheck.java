package dev.voxydistant.smoke;

import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.smoke.TrackReadStub;
import java.util.*;
import dev.voxydistant.server.objects.StraightTrackSources;

/** Synthetic capacity state machine; no proxy players, region files or generated chunks. */
public final class TrackSourceStateCheck {
    public static String admission(net.minecraft.server.level.ServerLevel level) {
        var memory = dev.voxydistant.config.DistantConfig.SERVER_MEMORY;
        int previous = memory.get();
        try {
            memory.set(32);
            StraightTrackSources.reset();
            var disk = new TrackData.ChunkKey(level.dimension().location(), 1_000_000, 1_000_000);
            var spawn = level.getSharedSpawnPos();
            var live = new TrackData.ChunkKey(level.dimension().location(), spawn.getX() >> 4, spawn.getZ() >> 4);
            if (level.getChunkSource().getChunkNow(disk.x(), disk.z()) != null
                    || level.getChunkSource().getChunkNow(live.x(), live.z()) == null) throw new AssertionError("fixture live/disk boundary");
            var check = dev.voxydistant.server.RemoteServer.readTrackChunk(disk, ignored -> {});
            if (check == dev.voxydistant.server.RemoteServer.TrackReadAdmission.BUSY)
                return "{\"busy\":true}";
            if (check != dev.voxydistant.server.RemoteServer.TrackReadAdmission.DEFERRED)
                throw new AssertionError("disk admission at 32MiB: " + check);
            var before = dev.voxydistant.server.RemoteServer.trackDiagnostics();
            begin(); demand(List.of(disk, live)); tick();
            var after = dev.voxydistant.server.RemoteServer.trackDiagnostics();
            long liveBytes = level.getSectionsCount() * dev.voxydistant.generation.ChunkSnapshot.RESERVED_BYTES;
            if (!Boolean.TRUE.equals(after.get("reading")) || ((Number)after.get("readBytes")).longValue() != liveBytes
                    || ((Number)after.get("memoryDeferrals")).longValue() <= ((Number)before.get("memoryDeferrals")).longValue()
                    || ((Number)after.get("lastDeferredBytes")).longValue() != liveBytes + (32L << 20))
                throw new AssertionError("disk did not defer before live admission: " + after);
            if (dev.voxydistant.server.RemoteServer.readTrackChunk(live, ignored -> {}) != dev.voxydistant.server.RemoteServer.TrackReadAdmission.BUSY)
                throw new AssertionError("read reentered while pending");
            return new com.google.gson.Gson().toJson(Map.of("before", before, "after", after, "memoryMiB", 32, "liveKey", live, "diskKey", disk));
        } finally { memory.set(previous); StraightTrackSources.reset(); }
    }
    public static String admissionFinished() {
        var reads = dev.voxydistant.server.RemoteServer.trackDiagnostics();
        if (Boolean.TRUE.equals(reads.get("reading"))) return "{\"busy\":true}";
        if (((Number)reads.get("readBytes")).longValue() != 0 || ((Number)StraightTrackSources.diagnostics().get("demand")).intValue() != 0)
            throw new AssertionError("read reservation or fixture demand remains: " + reads);
        return new com.google.gson.Gson().toJson(Map.of("reads", reads, "source", StraightTrackSources.diagnostics()));
    }
    private static void begin() { invoke("begin"); }
    private static void demand(List<TrackData.ChunkKey> keys) { demand(new UUID(0,0), keys); }
    private static void demand(UUID observer, List<TrackData.ChunkKey> keys) { invoke("demand", observer, keys); }
    private static void tick() { invoke("tick"); }
    private static void invoke(String name, Object... values) {
        try {
            var method = StraightTrackSources.class.getDeclaredMethod(name, values.length == 0 ? new Class<?>[0] : new Class<?>[]{UUID.class,List.class});
            method.setAccessible(true); method.invoke(null, values);
        } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }
    public static String run() {
        var result = new LinkedHashMap<String, Object>();
        TrackReadStub.active = true;
        try {
            StraightTrackSources.reset();
            var keys = new ArrayList<TrackData.ChunkKey>();
            var dimension = new net.minecraft.resources.ResourceLocation("minecraft", "overworld");
            for (int i = 0; i < 9; i++) keys.add(new TrackData.ChunkKey(dimension, i, 0));
            for (int n = 0; n < 8; n++) {
                begin(); demand(keys); tick(); TrackReadStub.complete(4096);
            }
            begin(); demand(keys); tick(); TrackReadStub.complete(1);
            result.put("capacity_rejected", StraightTrackSources.diagnostics());
            int reads = TrackReadStub.reads;
            var rejected = TrackReadStub.key;
            keys.remove(keys.stream().filter(key -> !key.equals(rejected)).findFirst().orElseThrow());
            for (int n = 0; n < 20; n++) {
                begin(); demand(keys); tick();
                if (TrackReadStub.callback != null) TrackReadStub.complete(1);
            }
            result.put("capacity_after_demand_shrinks", StraightTrackSources.diagnostics());
            result.put("capacity_retry_reads", TrackReadStub.reads - reads);
            StraightTrackSources.reset(); TrackReadStub.reads = 0;
            var groups = new ArrayList<List<TrackData.ChunkKey>>();
            for (int group = 0; group < 3; group++) {
                var values = new ArrayList<TrackData.ChunkKey>();
                for (int i = 0; i < 128; i++) values.add(new TrackData.ChunkKey(dimension, group * 128 + i, 0));
                groups.add(values);
            }
            for (int n = 0; n < 1600; n++) {
                begin();
                for (int offset = 0; offset < 3; offset++) {int group=(n + offset) % 3;demand(new UUID(0,group),groups.get(group));}
                tick();
                if (TrackReadStub.callback != null) TrackReadStub.complete(1);
                if (n == 799) { result.put("three_observer_mid_reads", TrackReadStub.reads); result.put("three_observer_mid", StraightTrackSources.diagnostics()); }
            }
            result.put("three_observer_final_reads", TrackReadStub.reads); result.put("three_observer_final", StraightTrackSources.diagnostics());
            return new com.google.gson.Gson().toJson(result);
        } finally {
            TrackReadStub.active = false; TrackReadStub.callback = null; StraightTrackSources.reset();
        }
    }
}
