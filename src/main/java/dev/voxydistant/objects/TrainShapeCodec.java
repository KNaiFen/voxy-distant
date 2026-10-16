package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.create.CarriageData;
import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;

public final class TrainShapeCodec {
    public static final int CHUNK_BYTES = 8192, RAW_LIMIT = 16 * 1024 * 1024;
    public static final class LimitException extends RuntimeException { public LimitException() { super("Train shape exceeds encoded memory bound"); } }
    private TrainShapeCodec() {}
    public static ColumnCodec.Encoded encode(CarriageData.Shape shape) {
        var b = new FriendlyByteBuf(Unpooled.buffer(256, RAW_LIMIT));
        try {
            int count = ColumnCodec.bounded(shape.blocks().size(),0,65536);
            ColumnCodec.bounded(shape.unsupportedDataBlocks(),0,count);
            b.writeInt(2); b.writeVarInt(count); b.writeVarInt(shape.unsupportedDataBlocks());
            var palette = new LinkedHashMap<BlockState,Integer>();
            for (var block : shape.blocks()) palette.computeIfAbsent(block.state(), ignored -> palette.size());
            b.writeVarInt(palette.size());
            for (var state : palette.keySet()) b.writeNbt(NbtUtils.writeBlockState(state));
            int requiresData=0;
            for (var block : shape.blocks()) { b.writeLong(block.pos()); b.writeVarInt(palette.get(block.state()));b.writeBoolean(block.requiresData());if(block.requiresData())requiresData++; }
            if(requiresData!=shape.unsupportedDataBlocks())throw new IllegalArgumentException("Train model-data count mismatch");
            byte[] raw = new byte[b.readableBytes()]; b.readBytes(raw);
            var encoded=ColumnCodec.compress(raw,1);
            if(encoded.bytes().length>RAW_LIMIT)throw new LimitException();
            return encoded;
        } catch(IndexOutOfBoundsException error) { throw new LimitException();
        } finally { b.release(); }
    }
    public static CarriageData.Shape decode(CarriageData.CarriageKey key, int version, ColumnCodec.Encoded encoded,
                                            int expectedBlocks, int expectedUnsupported) {
        ColumnCodec.bounded(encoded.rawLength(),1,RAW_LIMIT); ColumnCodec.bounded(encoded.bytes().length,1,RAW_LIMIT);
        byte[] raw = ColumnCodec.uncompress(encoded);
        var b = new FriendlyByteBuf(Unpooled.wrappedBuffer(raw));
        try {
            if (b.readInt() != 2) throw new IllegalArgumentException("Unknown train shape schema");
            int count = ColumnCodec.bounded(b.readVarInt(),0,65536), unsupported = ColumnCodec.bounded(b.readVarInt(),0,count);
            if (count != expectedBlocks || unsupported != expectedUnsupported) throw new IllegalArgumentException("Train shape metadata mismatch");
            int states = ColumnCodec.bounded(b.readVarInt(),count == 0 ? 0 : 1,count);
            var palette = new ArrayList<BlockState>(states);
            for (int i=0;i<states;i++) palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),Objects.requireNonNull(b.readNbt())));
            var blocks = new ArrayList<CarriageData.Block>(count);
            int requiresData=0;
            for (int i=0;i<count;i++) {
                long pos=b.readLong();var state=palette.get(ColumnCodec.bounded(b.readVarInt(),0,states-1));boolean data=b.readBoolean();
                blocks.add(new CarriageData.Block(pos,state,data));if(data)requiresData++;
            }
            if(requiresData!=unsupported)throw new IllegalArgumentException("Train model-data count mismatch");
            if (b.isReadable()) throw new IllegalArgumentException("Trailing train shape bytes");
            return new CarriageData.Shape(key,version,Collections.unmodifiableList(blocks),unsupported);
        } finally { b.release(); }
    }
}
