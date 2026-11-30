package dev.voxydistant.data;

import com.github.luben.zstd.Zstd;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;
import it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;

public final class ColumnCodec {
    public static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int RETAINED_BYTES = 1 << 20;
    private static final ThreadLocal<Encoder> ENCODER = ThreadLocal.withInitial(Encoder::new);
    private static final class Encoder {
        final Int2IntLinkedOpenHashMap states = new Int2IntLinkedOpenHashMap(), biomes = new Int2IntLinkedOpenHashMap();
        final Long2IntLinkedOpenHashMap palette = new Long2IntLinkedOpenHashMap();
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        byte[] compressed = new byte[0];
    }
    public record Encoded(boolean compressed, int rawLength, byte[] bytes) {}

    public static Encoded encode(LodColumn column, int mask) {
        return encode(column, mask, 1);
    }

    public static Encoded encode(LodColumn column, int mask, int compressionLevel) {
        return compress(encodeRaw(column,mask),compressionLevel);
    }

    public static Encoded compress(byte[] raw,int compressionLevel) {
        var encoder = ENCODER.get();
        int bound = (int) Zstd.compressBound(raw.length);
        byte[] compressed = encoder.compressed;
        if (bound > RETAINED_BYTES) compressed = new byte[bound];
        else if (bound > compressed.length) compressed = encoder.compressed = new byte[Integer.highestOneBit(Math.max(1, bound - 1)) << 1];
        long rc = Zstd.compressByteArray(compressed, 0, compressed.length, raw, 0, raw.length, compressionLevel);
        if (Zstd.isError(rc)) throw new IllegalStateException("Zstd compression failed: " + Zstd.getErrorName(rc));
        int length = (int) rc;
        return length + 16 < raw.length ? new Encoded(true, raw.length, Arrays.copyOf(compressed, length)) : new Encoded(false, raw.length, raw);
    }

    public static byte[] encodeRaw(LodColumn column,int mask) {
        var encoder = ENCODER.get();
        var buf = encoder.buffer;
        var states = encoder.states; states.clear(); states.put(0, 0);
        var biomes = encoder.biomes; biomes.clear();
        var palette = encoder.palette;
        try {
            buf.writeInt(3); buf.writeInt(column.x()); buf.writeInt(column.z()); buf.writeInt(column.minY());
            buf.writeLong(column.version()); buf.writeByte(mask);
            // Palette contains only values used by transmitted levels.
            for (var section : column.sections()) for (int l = 0; l < 5; l++) if ((mask & (1 << l)) != 0)
                for (long v : section[l]) {
                    states.putIfAbsent(LodColumn.state(v), states.size());
                    biomes.putIfAbsent(LodColumn.biome(v), biomes.size());
                }
            buf.writeVarInt(states.size());
            for (var it = states.keySet().iterator(); it.hasNext();) buf.writeNbt(NbtUtils.writeBlockState(column.states().get(it.nextInt())));
            buf.writeVarInt(biomes.size());
            for (var it = biomes.keySet().iterator(); it.hasNext();) buf.writeUtf(column.biomes().get(it.nextInt()), 256);
            buf.writeVarInt(column.sections().length);
            for (var section : column.sections()) for (int l = 0; l < 5; l++) if ((mask & (1 << l)) != 0) {
                long[] values = section[l];
                palette.clear();
                for (long v : values) palette.putIfAbsent(v, palette.size());
                buf.writeVarInt(palette.size());
                for (var it = palette.keySet().iterator(); it.hasNext();) {
                    long v = it.nextLong();
                    buf.writeVarInt(states.get(LodColumn.state(v))); buf.writeVarInt(biomes.get(LodColumn.biome(v)));
                    buf.writeByte(LodColumn.light(v)); buf.writeByte((int) (v >>> 48) & 15);
                    buf.writeByte(FlatWaterSummary.code(v));
                }
                if (palette.size() > 1) for (long v : values) buf.writeVarInt(palette.get(v));
            }
            byte[] raw = new byte[buf.readableBytes()]; buf.readBytes(raw);
            return raw;
        } finally {
            if (buf.capacity() > RETAINED_BYTES) {
                buf.release();
                encoder.buffer = new FriendlyByteBuf(Unpooled.buffer());
            } else buf.clear();
        }
    }

    public static LodColumn decode(Encoded encoded) {
        return decodeLevels(encoded,31);
    }

    /** Read and validate every stored level, but only expand requested levels. */
    public static LodColumn decodeLevels(Encoded encoded,int wantedMask) {
        return decodeRaw(uncompress(encoded),wantedMask);
    }

    public static byte[] uncompress(Encoded encoded) {
        if (encoded.rawLength < 1 || encoded.rawLength > MAX_BYTES || encoded.bytes.length > MAX_BYTES)
            throw new IllegalArgumentException("LOD payload exceeds memory bound");
        byte[] raw = encoded.compressed ? Zstd.decompress(encoded.bytes, encoded.rawLength) : encoded.bytes;
        if (raw.length != encoded.rawLength) throw new IllegalArgumentException("LOD length mismatch");
        return raw;
    }

    public static LodColumn decodeRaw(byte[] raw,int wantedMask) {
        var buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(raw));
        try {
            int schema = bounded(buf.readInt(), 1, 3);
            int x = buf.readInt(), z = buf.readInt(), minY = buf.readInt(); long revision = buf.readLong();
            int mask = buf.readUnsignedByte();
            if (mask == 0 || mask > 31) throw new IllegalArgumentException("Invalid LOD mask");
            int count = bounded(buf.readVarInt(), 1, 65536);
            var states = new ArrayList<BlockState>(count);
            for (int i = 0; i < count; i++) states.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), Objects.requireNonNull(buf.readNbt())));
            if (!states.getFirst().isAir()) throw new IllegalArgumentException("Palette zero must be air");
            count = bounded(buf.readVarInt(), 1, 65536);
            var biomes = new ArrayList<String>(count);
            for (int i = 0; i < count; i++) biomes.add(buf.readUtf(256));
            count = bounded(buf.readVarInt(), 1, 256);
            if (minY < -256 || minY + count > 256) throw new IllegalArgumentException("Invalid height");
            long[][][] sections = new long[count][5][];
            for (var section : sections) for (int l = 0; l < 5; l++) if ((mask & (1 << l)) != 0) {
                int length = 4096 >> (l * 3);
                int paletteSize = bounded(buf.readVarInt(), 1, length);
                boolean wanted = (wantedMask & (1 << l)) != 0;
                long[] palette = wanted ? new long[paletteSize] : null;
                for (int i = 0; i < paletteSize; i++) {
                    int state = bounded(buf.readVarInt(), 0, states.size() - 1), biome = bounded(buf.readVarInt(), 0, biomes.size() - 1);
                    int light = buf.readUnsignedByte(), occupancy = bounded(buf.readUnsignedByte(), 0, 15);
                    int code = schema >= 2 ? bounded(buf.readUnsignedByte(), 0, (1 << l) + 1) : 0;
                    if (wanted) palette[i] = FlatWaterSummary.withCode(LodColumn.voxel(state, biome, light, occupancy), code);
                }
                if(wanted){
                    long[] values = section[l] = new long[length];
                    if (paletteSize == 1) Arrays.fill(values, palette[0]);
                    else for (int i = 0; i < length; i++) values[i] = palette[bounded(buf.readVarInt(), 0, paletteSize - 1)];
                }else if(paletteSize>1){
                    // Stored palette indices normally take one or two bytes. Validate
                    // them directly instead of dispatching through ByteBuf per byte.
                    int cursor=buf.readerIndex();
                    for(int i=0;i<length;i++){
                        int value=raw[cursor++]&255;
                        if(value>=128){
                            int next=raw[cursor++]&255;
                            if(next<128)value=(value&127)|(next<<7);
                            else{buf.readerIndex(cursor-2);value=buf.readVarInt();cursor=buf.readerIndex();}
                        }
                        bounded(value,0,paletteSize-1);
                    }
                    buf.readerIndex(cursor);
                }
            }
            if (buf.isReadable()) throw new IllegalArgumentException("Trailing LOD bytes");
            return new LodColumn(x, z, minY, revision, List.copyOf(states), List.copyOf(biomes), sections);
        } finally { buf.release(); }
    }
    public static int bounded(int value, int min, int max) {
        if (value < min || value > max) throw new IllegalArgumentException("LOD value outside bounds: " + value);
        return value;
    }
    private ColumnCodec() {}
}
