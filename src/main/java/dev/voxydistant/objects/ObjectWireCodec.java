package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** Shared wire bounds, palette serialization, and chunk-transfer validation for object codecs and packets. */
public final class ObjectWireCodec {
    private ObjectWireCodec() {}

    public static int positiveInt(FriendlyByteBuf b) {
        return ColumnCodec.bounded(b.readInt(), 1, Integer.MAX_VALUE);
    }

    public static long positiveLong(FriendlyByteBuf b, String errorMessage) {
        long value = b.readLong();
        if (value <= 0) throw new IllegalArgumentException(errorMessage);
        return value;
    }

    public static boolean allFinite(double... values) {
        for (double value : values) if (!Double.isFinite(value)) return false;
        return true;
    }

    public static boolean within(double x, double y, double z, double limit) {
        return allFinite(x, y, z) && Math.abs(x) <= limit && Math.abs(y) <= limit && Math.abs(z) <= limit;
    }

    public static double finite(double value, double limit, String errorMessage) {
        if (!Double.isFinite(value) || Math.abs(value) > limit) throw new IllegalArgumentException(errorMessage);
        return value;
    }

    public static <E extends Enum<E>> E readEnum(FriendlyByteBuf b, E[] values) {
        return values[ColumnCodec.bounded(b.readUnsignedByte(), 0, values.length - 1)];
    }

    public static <T> List<T> readList(FriendlyByteBuf b, int minCount, int maxCount, Function<FriendlyByteBuf, T> reader) {
        int count = ColumnCodec.bounded(b.readVarInt(), minCount, maxCount);
        var items = new ArrayList<T>(count);
        for (int i = 0; i < count; i++) items.add(reader.apply(b));
        return List.copyOf(items);
    }

    public static void writeBlockPalette(FriendlyByteBuf b, Set<BlockState> states) {
        b.writeVarInt(states.size());
        for (var state : states) b.writeNbt(NbtUtils.writeBlockState(state));
    }

    public static List<BlockState> readBlockPalette(FriendlyByteBuf b, int count) {
        var palette = new ArrayList<BlockState>(count);
        var lookup = BuiltInRegistries.BLOCK.asLookup();
        for (int i = 0; i < count; i++) {
            palette.add(NbtUtils.readBlockState(lookup, Objects.requireNonNull(b.readNbt())));
        }
        return palette;
    }

    public static void checkEncodedBounds(ColumnCodec.Encoded encoded, int rawLimit) {
        ColumnCodec.bounded(encoded.rawLength(), 1, rawLimit);
        ColumnCodec.bounded(encoded.bytes().length, 1, rawLimit);
    }

    public static ColumnCodec.Encoded compressBuffer(FriendlyByteBuf b, int maxEncodedBytes, Supplier<RuntimeException> onOverflow) {
        byte[] raw = new byte[b.readableBytes()];
        b.readBytes(raw);
        var encoded = ColumnCodec.compress(raw, 1);
        if (maxEncodedBytes > 0 && encoded.bytes().length > maxEncodedBytes) throw onOverflow.get();
        return encoded;
    }

    public static void validateShapeOffer(boolean compressed, int raw, int encoded, int blocks,
                                          int rawLimit, int maxBlocks, String rawMismatchMessage) {
        ColumnCodec.bounded(raw, 1, rawLimit);
        ColumnCodec.bounded(encoded, 1, rawLimit);
        ColumnCodec.bounded(blocks, 0, maxBlocks);
        if (!compressed && raw != encoded) throw new IllegalArgumentException(rawMismatchMessage);
    }

    public static int readChunkOffset(FriendlyByteBuf b, int rawLimit) {
        return ColumnCodec.bounded(b.readInt(), 0, rawLimit - 1);
    }

    public static byte[] readChunkPayload(FriendlyByteBuf b, int offset, int chunkBytes, int rawLimit, String errorMessage) {
        byte[] bytes = b.readByteArray(chunkBytes);
        if (bytes.length == 0 || (long) offset + bytes.length > rawLimit) throw new IllegalArgumentException(errorMessage);
        return bytes;
    }
}
