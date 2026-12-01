package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class SubLevelShapeCodec {
    public static final int CHUNK_BYTES = 8192, RAW_LIMIT = 16 * 1024 * 1024, MAX_BLOCKS = 65_536;
    public static final class LimitException extends RuntimeException {
        public LimitException() { super("Sublevel shape exceeds its size bound"); }
    }
    private SubLevelShapeCodec() {}

    public static ColumnCodec.Encoded encode(SubLevelData.Shape shape) {
        int count = shape.blocks().size();
        if (count > MAX_BLOCKS) throw new LimitException();
        var b = new FriendlyByteBuf(Unpooled.buffer(256, RAW_LIMIT));
        byte[] raw;
        try {
            b.writeInt(1).writeInt(shape.originX()).writeInt(shape.originY()).writeInt(shape.originZ());
            var palette = new LinkedHashMap<BlockState, Integer>();
            for (var block : shape.blocks()) palette.computeIfAbsent(block.state(), state -> palette.size());
            b.writeVarInt(count).writeVarInt(palette.size());
            for (var state : palette.keySet()) b.writeNbt(NbtUtils.writeBlockState(state));
            for (var block : shape.blocks())
                b.writeVarInt(block.dx()).writeVarInt(block.dy()).writeVarInt(block.dz()).writeVarInt(palette.get(block.state()));
            raw = new byte[b.readableBytes()];
            b.readBytes(raw);
        } catch (IndexOutOfBoundsException error) {
            throw new LimitException();
        } finally { b.release(); }
        return ColumnCodec.compress(raw, 1);
    }

    public static SubLevelData.Shape decode(UUID id, int version, ColumnCodec.Encoded encoded, int expectedBlocks) {
        if (encoded.rawLength() > RAW_LIMIT || encoded.bytes().length > RAW_LIMIT || expectedBlocks > MAX_BLOCKS)
            throw new LimitException();
        ColumnCodec.bounded(encoded.rawLength(), 1, RAW_LIMIT);
        ColumnCodec.bounded(encoded.bytes().length, 1, RAW_LIMIT);
        var b = new FriendlyByteBuf(Unpooled.wrappedBuffer(ColumnCodec.uncompress(encoded)));
        try {
            if (b.readInt() != 1) throw new IllegalArgumentException("Unknown sublevel shape schema");
            int x = b.readInt(), y = b.readInt(), z = b.readInt();
            int count = b.readVarInt();
            if (count > MAX_BLOCKS) throw new LimitException();
            if (count < 0 || count != expectedBlocks) throw new IllegalArgumentException("Sublevel block count mismatch");
            int states = ColumnCodec.bounded(b.readVarInt(), count == 0 ? 0 : 1, count);
            var palette = new ArrayList<BlockState>(states);
            for (int i = 0; i < states; i++)
                palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), Objects.requireNonNull(b.readNbt())));
            var blocks = new ArrayList<SubLevelData.Block>(count);
            for (int i = 0; i < count; i++) {
                int dx = b.readVarInt(), dy = b.readVarInt(), dz = b.readVarInt();
                blocks.add(new SubLevelData.Block(dx, dy, dz, palette.get(ColumnCodec.bounded(b.readVarInt(), 0, states - 1))));
            }
            if (b.isReadable()) throw new IllegalArgumentException("Trailing sublevel shape bytes");
            return new SubLevelData.Shape(id, version, x, y, z, List.copyOf(blocks));
        } finally { b.release(); }
    }
}
