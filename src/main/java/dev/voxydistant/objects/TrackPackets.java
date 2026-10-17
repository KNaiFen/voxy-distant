package dev.voxydistant.objects;

import dev.voxydistant.objects.create.TrackData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;

/** Small static curve metadata on the independent object session. */
public final class TrackPackets {
    public record Subscription(int epoch, boolean enabled, int radius, int maxCurves, int maxChunks) {}
    public record Added(int epoch, TrackData.Curve curve) {}
    public record Removed(int epoch, TrackData.CurveKey key, long version) {}
    public record StraightAdded(int epoch, TrackData.StraightChunk chunk) {}
    public record StraightRemoved(int epoch, TrackData.ChunkKey key, long version) {}
    private TrackPackets() {}
    private static int bound(int value, int min, int max) {
        if (value < min || value > max) throw new IllegalArgumentException("Invalid track packet bound");
        return value;
    }
    private static int epoch(FriendlyByteBuf b) { return bound(b.readInt(), 1, Integer.MAX_VALUE); }
    private static long version(FriendlyByteBuf b) {
        long value = b.readLong();
        if (value <= 0) throw new IllegalArgumentException("Invalid curve version");
        return value;
    }
    private static void key(FriendlyByteBuf b, TrackData.CurveKey key) {
        b.writeResourceLocation(key.dimension()); b.writeLong(key.first()); b.writeLong(key.second());
    }
    private static TrackData.CurveKey key(FriendlyByteBuf b) {
        var dimension = b.readResourceLocation(); long first = b.readLong(), second = b.readLong();
        if (first >= second) throw new IllegalArgumentException("Noncanonical curve identity");
        return new TrackData.CurveKey(dimension, first, second);
    }
    private static void vec(FriendlyByteBuf b, Vec3 value) { b.writeDouble(value.x); b.writeDouble(value.y); b.writeDouble(value.z); }
    private static Vec3 vec(FriendlyByteBuf b, double limit) {
        double x = b.readDouble(), y = b.readDouble(), z = b.readDouble();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || Math.abs(x) > limit || Math.abs(y) > limit || Math.abs(z) > limit)
            throw new IllegalArgumentException("Invalid curve vector");
        return new Vec3(x, y, z);
    }
    public static int addedBytes(TrackData.Curve curve) {
        return 256 + curve.key().dimension().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                + curve.material().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
    public static int removedBytes(TrackData.CurveKey key) {
        return 64 + key.dimension().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
    public static void writeSubscription(Subscription p, FriendlyByteBuf b) { b.writeInt(p.epoch()); b.writeBoolean(p.enabled()); b.writeInt(p.radius()); b.writeInt(p.maxCurves()); b.writeInt(p.maxChunks()); }
    public static Subscription readSubscription(FriendlyByteBuf b) { return new Subscription(epoch(b), b.readBoolean(), bound(b.readInt(), 64, 8192), bound(b.readInt(), 1, 1024), bound(b.readInt(), 1, 128)); }
    public static void writeAdded(Added p, FriendlyByteBuf b) {
        b.writeInt(p.epoch()); var c = p.curve(); key(b, c.key()); b.writeLong(c.version()); b.writeResourceLocation(c.material());
        vec(b, c.start1()); vec(b, c.start2()); vec(b, c.axis1()); vec(b, c.axis2()); vec(b, c.normal1()); vec(b, c.normal2());
        b.writeBoolean(c.firstIsPrimary()); b.writeBoolean(c.girder()); b.writeBoolean(c.hasSmoothing());
        if (c.hasSmoothing()) { b.writeInt(c.smoothing1()); b.writeInt(c.smoothing2()); }
        b.writeBoolean(c.unsupportedCasing());
    }
    public static Added readAdded(FriendlyByteBuf b) {
        int epoch = epoch(b); var key = key(b); long version = version(b); var material = b.readResourceLocation();
        var start1 = vec(b, 30_000_001); var start2 = vec(b, 30_000_001);
        var axis1 = vec(b, 2); var axis2 = vec(b, 2); var normal1 = vec(b, 2); var normal2 = vec(b, 2);
        boolean primary = b.readBoolean(), girder = b.readBoolean(), smoothing = b.readBoolean();
        int s1 = smoothing ? b.readInt() : 0, s2 = smoothing ? b.readInt() : 0;
        if (start1.distanceToSqr(start2) > 512.0 * 512 || start1.distanceToSqr(Vec3.atLowerCornerOf(BlockPos.of(key.first()))) > 16
                || start2.distanceToSqr(Vec3.atLowerCornerOf(BlockPos.of(key.second()))) > 16
                || !unit(axis1) || !unit(axis2) || !unit(normal1) || !unit(normal2)
                || s1 < -64 || s1 > 64 || s2 < -64 || s2 > 64)
            throw new IllegalArgumentException("Curve exceeds supported geometry bounds");
        return new Added(epoch, new TrackData.Curve(key, version, material, start1, start2, axis1, axis2, normal1, normal2,
                primary, girder, smoothing, s1, s2, b.readBoolean()));
    }
    public static void writeRemoved(Removed p, FriendlyByteBuf b) { b.writeInt(p.epoch()); key(b, p.key()); b.writeLong(p.version()); }
    public static Removed readRemoved(FriendlyByteBuf b) { return new Removed(epoch(b), key(b), version(b)); }
    private static boolean unit(Vec3 value) { double length = value.lengthSqr(); return length >= .25 && length <= 2.25; }
    private static void chunkKey(FriendlyByteBuf b, TrackData.ChunkKey key) { b.writeResourceLocation(key.dimension()); b.writeInt(key.x()); b.writeInt(key.z()); }
    private static TrackData.ChunkKey chunkKey(FriendlyByteBuf b) { return new TrackData.ChunkKey(b.readResourceLocation(), bound(b.readInt(), -1875000, 1875000), bound(b.readInt(), -1875000, 1875000)); }
    public static void writeStraightAdded(StraightAdded p, FriendlyByteBuf b) {
        b.writeInt(p.epoch()); var c = p.chunk(); chunkKey(b, c.key()); b.writeLong(c.version()); b.writeVarInt(c.unsupported());
        var palette = new LinkedHashMap<BlockState, Integer>();
        for (var block : c.blocks()) palette.computeIfAbsent(block.state(), ignored -> palette.size());
        b.writeVarInt(palette.size()); for (var state : palette.keySet()) b.writeNbt(NbtUtils.writeBlockState(state));
        b.writeVarInt(c.blocks().size());
        for (var block : c.blocks()) { b.writeVarInt(block.packedLocal()); b.writeVarInt(palette.get(block.state())); }
    }
    public static StraightAdded readStraightAdded(FriendlyByteBuf b) {
        if (b.readableBytes() > 65536) throw new IllegalArgumentException("Track chunk packet exceeds budget");
        int epoch = epoch(b); var key = chunkKey(b); long version = version(b); int unsupported = bound(b.readVarInt(), 0, 65536);
        int count = bound(b.readVarInt(), 0, 256); var palette = new ArrayList<BlockState>(count);
        for (int i = 0; i < count; i++) palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), Objects.requireNonNull(b.readNbt())));
        count = bound(b.readVarInt(), 0, 4096); var blocks = new ArrayList<TrackData.Block>(count); var positions = new HashSet<Integer>();
        for (int i = 0; i < count; i++) {
            int pos = bound(b.readVarInt(), 0, (1 << 20) - 1);
            if (!positions.add(pos)) throw new IllegalArgumentException("Duplicate track block");
            blocks.add(new TrackData.Block(pos, palette.get(bound(b.readVarInt(), 0, palette.size() - 1))));
        }
        return new StraightAdded(epoch, new TrackData.StraightChunk(key, version, List.copyOf(blocks), unsupported));
    }
    public static int straightBytes(TrackData.StraightChunk chunk) {
        var buffer = new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try { writeStraightAdded(new StraightAdded(1, chunk), buffer); return buffer.readableBytes() + 32; }
        finally { buffer.release(); }
    }
    public static void writeStraightRemoved(StraightRemoved p, FriendlyByteBuf b) { b.writeInt(p.epoch()); chunkKey(b, p.key()); b.writeLong(p.version()); }
    public static StraightRemoved readStraightRemoved(FriendlyByteBuf b) { return new StraightRemoved(epoch(b), chunkKey(b), version(b)); }
}
