package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Set;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

public final class VetturaRoadData {
    public static final int MAX_ENTRIES = 4096, MAX_RAW_BYTES = 524288;
    public static final long MAX_DECODE_NBT_BYTES = 2L * MAX_RAW_BYTES;
    private static final int NBT_CHECK_THRESHOLD = 2048;
    private static final int MAX_LOCAL = (1 << 20) - 1;
    private static final Set<String> SHAPE_KEYS = Set.of("Shape", "Material", "Ground", "More", "Details", "Copies", "Marks");
    private static final Set<String> MARKING_KEYS = Set.of("Marks");

    public record ChunkKey(ResourceLocation dimension, int x, int z) {
        public long pos() { return ChunkPos.asLong(x, z); }
    }
    public record Entry(int packedLocal, boolean marking, BlockState state, int light, BlockState below, CompoundTag tag) {
        public int y() { return (packedLocal >>> 8) - 2048; }
        public BlockPos pos(ChunkKey key) { return new BlockPos((key.x() << 4) + (packedLocal & 15), y(), (key.z() << 4) + (packedLocal >>> 4 & 15)); }
    }
    public record Chunk(int skipped, List<Entry> entries) {}

    private VetturaRoadData() {}

    public static int pack(BlockPos pos) {
        return (pos.getX() & 15) | ((pos.getZ() & 15) << 4) | ((ColumnCodec.bounded(pos.getY(), -2048, 2047) + 2048) << 8);
    }

    public static CompoundTag appearance(CompoundTag tag, boolean marking) {
        var result = new CompoundTag();
        for (var key : marking ? MARKING_KEYS : SHAPE_KEYS) {
            var value = tag.get(key);
            if (value != null) result.put(key, value.copy());
        }
        return result;
    }

    /** Returns null if this column cannot fit the raw envelope. */
    public static ColumnCodec.Encoded compress(Chunk chunk) {
        var palette = new LinkedHashMap<BlockState, Integer>();
        for (var entry : chunk.entries()) {
            palette.computeIfAbsent(entry.state(), state -> palette.size());
            if (entry.below() != null) palette.computeIfAbsent(entry.below(), state -> palette.size());
        }
        if (palette.size() > 256) return null;
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            b.writeVarInt(ColumnCodec.bounded(chunk.skipped(), 0, 65536));
            ObjectWireCodec.writeBlockPalette(b, palette.keySet());
            b.writeVarInt(ColumnCodec.bounded(chunk.entries().size(), 0, MAX_ENTRIES));
            int entriesStart = b.writerIndex(), nbtBytes = 0;
            var positions = new IntOpenHashSet();
            for (var entry : chunk.entries()) {
                int pos = ColumnCodec.bounded(entry.packedLocal(), 0, MAX_LOCAL);
                if (!positions.add(pos)) throw new IllegalArgumentException("Duplicate Vettura road position");
                if (entry.below() != null && !entry.marking()) throw new IllegalArgumentException("Unexpected road support state");
                b.writeVarInt(pos);
                b.writeByte((entry.marking() ? 1 : 0) | (entry.below() == null ? 0 : 2));
                b.writeVarInt(palette.get(entry.state()));
                b.writeByte(ColumnCodec.bounded(entry.light(), 0, 255));
                if (entry.below() != null) b.writeVarInt(palette.get(entry.below()));
                int nbtStart = b.writerIndex();
                b.writeNbt(entry.tag());
                nbtBytes += b.writerIndex() - nbtStart;
                if (b.readableBytes() > MAX_RAW_BYTES) return null;
            }
            if (b.readableBytes() > MAX_RAW_BYTES) return null;
            if (nbtBytes > NBT_CHECK_THRESHOLD && !fitsDecodeNbtBudget(b, entriesStart, chunk.entries().size())) return null;
            return ObjectWireCodec.compressBuffer(b, 0, null);
        } finally { b.release(); }
    }

    private static boolean fitsDecodeNbtBudget(FriendlyByteBuf encoded, int entriesStart, int count) {
        var check = new FriendlyByteBuf(encoded.slice(entriesStart, encoded.writerIndex() - entriesStart));
        var nbt = NbtAccounter.create(MAX_DECODE_NBT_BYTES);
        try {
            for (int i = 0; i < count; i++) {
                check.readVarInt();
                int flags = check.readUnsignedByte();
                check.readVarInt();
                check.readUnsignedByte();
                if ((flags & 2) != 0) check.readVarInt();
                if (!(check.readNbt(nbt) instanceof CompoundTag)) return false;
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static Chunk decode(VetturaRoadPackets.ChunkAdded packet) {
        VetturaRoadPackets.bytes(packet);
        byte[] raw = ColumnCodec.decompressUnowned(new ColumnCodec.Encoded(packet.compressed(), packet.rawLength(), packet.payload()));
        var b = new FriendlyByteBuf(Unpooled.wrappedBuffer(raw, 0, packet.rawLength()));
        try {
            int skipped = ColumnCodec.bounded(b.readVarInt(), 0, 65536);
            var palette = ObjectWireCodec.readBlockPalette(b, ColumnCodec.bounded(b.readVarInt(), 0, 256));
            int count = ColumnCodec.bounded(b.readVarInt(), 0, MAX_ENTRIES);
            var entries = new ArrayList<Entry>(count);
            var positions = new IntOpenHashSet(count);
            var nbt = NbtAccounter.create(MAX_DECODE_NBT_BYTES);
            for (int i = 0; i < count; i++) {
                int pos = ColumnCodec.bounded(b.readVarInt(), 0, MAX_LOCAL);
                if (!positions.add(pos)) throw new IllegalArgumentException("Duplicate Vettura road position");
                int flags = ColumnCodec.bounded(b.readUnsignedByte(), 0, 3);
                if (flags == 2) throw new IllegalArgumentException("Unexpected road support state");
                boolean marking = (flags & 1) != 0;
                var state = palette.get(ColumnCodec.bounded(b.readVarInt(), 0, palette.size() - 1));
                int light = b.readUnsignedByte();
                var below = (flags & 2) == 0 ? null : palette.get(ColumnCodec.bounded(b.readVarInt(), 0, palette.size() - 1));
                if (!(b.readNbt(nbt) instanceof CompoundTag tag) || !(marking ? MARKING_KEYS : SHAPE_KEYS).containsAll(tag.getAllKeys()))
                    throw new IllegalArgumentException("Invalid Vettura road appearance tag");
                entries.add(new Entry(pos, marking, state, light, below, tag));
            }
            if (b.isReadable()) throw new IllegalArgumentException("Trailing Vettura road data");
            return new Chunk(skipped, List.copyOf(entries));
        } finally { b.release(); }
    }
}
