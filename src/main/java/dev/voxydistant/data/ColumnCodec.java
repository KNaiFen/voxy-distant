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
    static final int RETAINED_BYTES = 1 << 20;
    private static final ThreadLocal<Encoder> ENCODER = ThreadLocal.withInitial(Encoder::new);
    private static final class Encoder {
        final Int2IntLinkedOpenHashMap states = new Int2IntLinkedOpenHashMap(), biomes = new Int2IntLinkedOpenHashMap();
        final Long2IntLinkedOpenHashMap palette = new Long2IntLinkedOpenHashMap();
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        byte[] compressed = new byte[0], decompressed = new byte[0];
        SliceReader slices;
    }
    private static final ThreadLocal<StateCache> STATE_CACHE = ThreadLocal.withInitial(StateCache::new);
    private static final class StateCache {
        final Map<StateBytes, BlockState> states = new HashMap<>();
        final StateBytes lookup = new StateBytes();
        final SliceReader reader = new SliceReader();
    }
    private static final class StateBytes {
        byte[] bytes;
        int start, end, hash;

        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return other instanceof StateBytes key && Arrays.equals(bytes, start, end, key.bytes, key.start, key.end);
        }
    }
    public record Encoded(boolean compressed, int rawLength, byte[] bytes) {}
    public record ExtractResult(long version, int mask, Encoded[] encodings) {
        public Encoded encoding(int level) { return level >= 0 && level < encodings.length ? encodings[level] : null; }
    }

    public static Encoded encode(LodColumn column, int mask) {
        return encode(column, mask, 1);
    }

    public static Encoded encode(LodColumn column, int mask, int compressionLevel) {
        return compress(encodeRaw(column,mask),compressionLevel);
    }

    public static Encoded compress(byte[] raw,int compressionLevel) {
        return compress(raw, raw.length, compressionLevel, false);
    }

    static Encoded compress(byte[] raw, int rawLength, int compressionLevel) {
        return compress(raw, rawLength, compressionLevel, true);
    }

    private static Encoded compress(byte[] raw, int rawLength, int compressionLevel, boolean borrowed) {
        var encoder = ENCODER.get();
        int bound = (int) Zstd.compressBound(rawLength);
        byte[] compressed = encoder.compressed;
        if (bound > RETAINED_BYTES) compressed = new byte[bound];
        else if (bound > compressed.length) compressed = encoder.compressed = new byte[Integer.highestOneBit(Math.max(1, bound - 1)) << 1];
        long rc = Zstd.compressByteArray(compressed, 0, compressed.length, raw, 0, rawLength, compressionLevel);
        if (Zstd.isError(rc)) throw new IllegalStateException("Zstd compression failed: " + Zstd.getErrorName(rc));
        int length = (int) rc;
        return length + 16 < rawLength ? new Encoded(true, rawLength, Arrays.copyOf(compressed, length))
                : new Encoded(false, rawLength, borrowed ? Arrays.copyOf(raw, rawLength) : raw);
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
        return decodeRaw(decompressUnowned(encoded),0,encoded.rawLength,wantedMask);
    }

    public static byte[] uncompress(Encoded encoded) {
        byte[] raw = decompress(encoded);
        return encoded.compressed && encoded.rawLength <= RETAINED_BYTES ? Arrays.copyOf(raw, encoded.rawLength) : raw;
    }

    /** Consume only the first rawLength bytes before the next decompression on this thread. */
    public static byte[] decompressUnowned(Encoded encoded) {
        return decompress(encoded);
    }

    private static byte[] decompress(Encoded encoded) {
        if (encoded.rawLength < 1 || encoded.rawLength > MAX_BYTES || encoded.bytes.length > MAX_BYTES)
            throw new IllegalArgumentException("LOD payload exceeds memory bound");
        if (!encoded.compressed) {
            if (encoded.bytes.length != encoded.rawLength) throw new IllegalArgumentException("LOD length mismatch");
            return encoded.bytes;
        }
        var encoder = ENCODER.get();
        int length = encoded.rawLength;
        byte[] raw = encoder.decompressed;
        if (length > RETAINED_BYTES) raw = new byte[length];
        else if (length > raw.length) raw = encoder.decompressed = new byte[Integer.highestOneBit(Math.max(1, length - 1)) << 1];
        long rc = Zstd.decompressByteArray(raw, 0, length, encoded.bytes, 0, encoded.bytes.length);
        if (Zstd.isError(rc)) throw new IllegalArgumentException("Zstd decompression failed: " + Zstd.getErrorName(rc));
        if (rc != length) throw new IllegalArgumentException("LOD length mismatch");
        return raw;
    }

    /** Validate the stored column once, then remap each requested level without decoding NBT or voxels. */
    public static ExtractResult extractLevels(Encoded stored, int wantedMask, boolean batch, int compressionLevel) {
        var encoder = ENCODER.get();
        var in = encoder.slices;
        if (in == null) in = encoder.slices = new SliceReader();
        byte[] raw = decompress(stored);
        in.raw = raw;
        in.end = stored.rawLength;
        in.pos = 0;
        var out = encoder.buffer;
        try {
            int schema = bounded(in.readInt(), 1, 3);
            if (schema < 3) return null;
            in.skip(12);
            long version = (long)in.readInt() << 32 | Integer.toUnsignedLong(in.readInt());
            int mask = bounded(in.readByte(), 1, 31), wanted = mask & wantedMask;
            int states = bounded(in.varInt(), 1, 65536);
            if (in.states.length <= states) in.states = new int[states + 1];
            for (int i = 0; i < states; i++) {
                in.states[i] = in.pos;
                in.skipCompound();
            }
            in.states[states] = in.pos;
            int biomes = bounded(in.varInt(), 1, 65536);
            if (in.biomes.length <= biomes) in.biomes = new int[biomes + 1];
            for (int i = 0; i < biomes; i++) {
                in.biomes[i] = in.pos;
                in.skip(bounded(in.varInt(), 0, 768));
            }
            in.biomes[biomes] = in.pos;
            int sections = bounded(in.varInt(), 1, 256);
            bounded(in.intAt(12), -256, 256 - sections);
            for (int s = 0; s < sections; s++) for (int level = 0; level < 5; level++) {
                if ((mask & (1 << level)) == 0) continue;
                int slot = level * 256 + s, length = 4096 >> (level * 3);
                in.palettes[slot] = in.pos;
                int palette = bounded(in.varInt(), 1, length);
                for (int i = 0; i < palette; i++) {
                    bounded(in.varInt(), 0, states - 1); bounded(in.varInt(), 0, biomes - 1);
                    in.readByte(); bounded(in.readByte(), 0, 15); bounded(in.readByte(), 0, (1 << level) + 1);
                }
                in.indices[slot] = in.pos;
                if (palette > 1) for (int i = 0; i < length; i++) bounded(in.varInt(), 0, palette - 1);
                in.ends[slot] = in.pos;
            }
            if (in.pos != in.end) throw new IllegalArgumentException("Trailing LOD bytes");
            var encodings = new Encoded[5];
            for (int level = 0; level < 5; level++) {
                if ((wanted & (1 << level)) == 0) continue;
                var stateMap = encoder.states; stateMap.clear(); stateMap.put(0, 0);
                var biomeMap = encoder.biomes; biomeMap.clear();
                // The Schema v3 writer orders section palettes by first voxel use.
                for (int s = 0; s < sections; s++) {
                    in.pos = in.palettes[level * 256 + s];
                    int count = in.varInt();
                    for (int i = 0; i < count; i++) {
                        stateMap.putIfAbsent(in.varInt(), stateMap.size());
                        biomeMap.putIfAbsent(in.varInt(), biomeMap.size());
                        in.skip(3);
                    }
                }
                out.writeBytes(raw, 0, 24); out.writeByte(1 << level);
                out.writeVarInt(stateMap.size());
                for (var it = stateMap.keySet().iterator(); it.hasNext();) {
                    int i = it.nextInt(); out.writeBytes(raw, in.states[i], in.states[i + 1] - in.states[i]);
                }
                out.writeVarInt(biomeMap.size());
                for (var it = biomeMap.keySet().iterator(); it.hasNext();) {
                    int i = it.nextInt(); out.writeBytes(raw, in.biomes[i], in.biomes[i + 1] - in.biomes[i]);
                }
                out.writeVarInt(sections);
                for (int s = 0; s < sections; s++) {
                    int slot = level * 256 + s;
                    in.pos = in.palettes[slot];
                    int count = in.varInt();
                    out.writeVarInt(count);
                    for (int i = 0; i < count; i++) {
                        out.writeVarInt(stateMap.get(in.varInt()));
                        out.writeVarInt(biomeMap.get(in.varInt()));
                        out.writeBytes(raw, in.pos, 3); in.skip(3);
                    }
                    out.writeBytes(raw, in.indices[slot], in.ends[slot] - in.indices[slot]);
                }
                int length = out.writerIndex();
                byte[] bytes = out.array();
                encodings[level] = batch ? new Encoded(false, length, Arrays.copyOf(bytes, length))
                        : compress(bytes, length, compressionLevel);
                out.clear();
            }
            return new ExtractResult(version, mask, encodings);
        } finally {
            in.raw = null;
            if (out.capacity() > RETAINED_BYTES) {
                out.release();
                encoder.buffer = new FriendlyByteBuf(Unpooled.buffer());
            } else out.clear();
        }
    }

    private static final class SliceReader {
        byte[] raw;
        int pos, end;
        int[] states = new int[0], biomes = new int[0];
        final int[] palettes = new int[1280], indices = new int[1280], ends = new int[1280];

        void skip(int count) {
            if (count < 0 || count > end - pos) throw new IllegalArgumentException("Truncated LOD payload");
            pos += count;
        }
        int readByte() { skip(1); return raw[pos - 1] & 255; }
        int readUnsignedShort() { return readByte() << 8 | readByte(); }
        int intAt(int i) {
            return (raw[i] & 255) << 24 | (raw[i + 1] & 255) << 16 | (raw[i + 2] & 255) << 8 | raw[i + 3] & 255;
        }
        int readInt() { skip(4); return intAt(pos - 4); }
        int varInt() {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                int b = readByte();
                if (shift == 28 && b > 7) break;
                value |= (b & 127) << shift;
                if (b < 128) return value;
            }
            throw new IllegalArgumentException("Invalid LOD VarInt");
        }
        void skipCompound() {
            bounded(readByte(), 10, 10);
            //? if 1.20.1 {
            /*skip(readUnsignedShort());
            *///?}
            skipTag(10, 0);
        }
        void skipTag(int type, int depth) {
            if (depth > 512) throw new IllegalArgumentException("LOD NBT too deeply nested");
            switch (type) {
                case 1 -> skip(1);
                case 2 -> skip(2);
                case 3, 5 -> skip(4);
                case 4, 6 -> skip(8);
                case 7 -> skip(readInt());
                case 8 -> skip(readUnsignedShort());
                case 9 -> {
                    int element = bounded(readByte(), 0, 12);
                    int count = bounded(readInt(), 0, end - pos);
                    if (element == 0 && count != 0) throw new IllegalArgumentException("Invalid LOD NBT list");
                    for (int i = 0; i < count; i++) skipTag(element, depth + 1);
                }
                case 10 -> {
                    for (int tag; (tag = readByte()) != 0;) {
                        skip(readUnsignedShort());
                        skipTag(tag, depth + 1);
                    }
                }
                case 11 -> skip(bounded(readInt(), 0, (end - pos) / 4) * 4);
                case 12 -> skip(bounded(readInt(), 0, (end - pos) / 8) * 8);
                default -> throw new IllegalArgumentException("Invalid LOD NBT tag: " + type);
            }
        }
    }

    public static final class Scratch {
        final ArrayList<BlockState> states = new ArrayList<>();
        final ArrayList<String> biomes = new ArrayList<>();
        final List<BlockState> statesView = Collections.unmodifiableList(states);
        final List<String> biomesView = Collections.unmodifiableList(biomes);
        long[] palette = new long[0];
        final long[][][] sectionSlots = new long[256][5][];
        long[][][] view;

        public void clear() {
            states.clear();
            biomes.clear();
            palette = new long[0];
            for (var section : sectionSlots) Arrays.fill(section, null);
            view = null;
        }
    }

    public static LodColumn decodeRaw(byte[] raw,int wantedMask) {
        return decodeRaw(raw,0,raw.length,wantedMask);
    }

    public static LodColumn decodeRaw(byte[] raw,int offset,int length,int wantedMask) {
        return decodeRawCore(raw, offset, length, wantedMask, null);
    }

    public static LodColumn decodeRawInto(byte[] raw, int offset, int length, int wantedMask, Scratch scratch) {
        return decodeRawCore(raw, offset, length, wantedMask, Objects.requireNonNull(scratch, "scratch"));
    }

    private static LodColumn decodeRawCore(byte[] raw, int offset, int length, int wantedMask, Scratch scratch) {
        Objects.checkFromIndexSize(offset,length,raw.length);
        int end = offset + length;
        var buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(raw,offset,length));
        try {
            int schema = bounded(buf.readInt(), 1, 3);
            int x = buf.readInt(), z = buf.readInt(), minY = buf.readInt(); long revision = buf.readLong();
            int mask = buf.readUnsignedByte();
            if (mask == 0 || mask > 31) throw new IllegalArgumentException("Invalid LOD mask");
            int count = bounded(buf.readVarInt(), 1, 65536);
            final ArrayList<BlockState> states;
            if (scratch != null) {
                states = scratch.states;
                states.clear();
                states.ensureCapacity(count);
            } else states = new ArrayList<>(count);
            var cache = STATE_CACHE.get();
            var reader = cache.reader;
            reader.raw = raw; reader.end = end;
            var lookup = cache.lookup;
            lookup.bytes = raw;
            try {
                for (int i = 0; i < count; i++) {
                    int start = reader.pos = offset + buf.readerIndex();
                    reader.skipCompound();
                    int size = reader.pos - start;
                    BlockState state = null;
                    // Bound retained bytes as well as the entry count.
                    if (size <= 1024) {
                        lookup.start = start; lookup.end = reader.pos;
                        int hash = 1;
                        for (int j = start; j < reader.pos; j++) hash = 31 * hash + raw[j];
                        lookup.hash = hash;
                        state = cache.states.get(lookup);
                    }
                    if (state == null) {
                        buf.writerIndex(reader.pos - offset);
                        state = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), Objects.requireNonNull(buf.readNbt()));
                        if (buf.isReadable()) throw new IllegalArgumentException("Trailing block state NBT bytes");
                        buf.writerIndex(length);
                        if (size <= 1024) {
                            if (cache.states.size() == 4096) cache.states.clear();
                            var key = new StateBytes();
                            key.bytes = Arrays.copyOfRange(raw, start, reader.pos);
                            key.end = size; key.hash = lookup.hash;
                            cache.states.put(key, state);
                        }
                    } else buf.readerIndex(reader.pos - offset);
                    states.add(state);
                }
            } finally { reader.raw = null; lookup.bytes = null; }
            if (!states.getFirst().isAir()) throw new IllegalArgumentException("Palette zero must be air");
            count = bounded(buf.readVarInt(), 1, 65536);
            final ArrayList<String> biomes;
            if (scratch != null) {
                biomes = scratch.biomes;
                biomes.clear();
                biomes.ensureCapacity(count);
            } else biomes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) biomes.add(buf.readUtf(256));
            count = bounded(buf.readVarInt(), 1, 256);
            if (minY < -256 || minY > 256 - count) throw new IllegalArgumentException("Invalid height");
            final long[][][] sections;
            if (scratch != null) {
                if (scratch.view == null || scratch.view.length != count) scratch.view = new long[count][5][];
                sections = scratch.view;
            } else sections = new long[count][5][];
            for (int s = 0; s < count; s++) for (int l = 0; l < 5; l++) {
                if ((mask & (1 << l)) == 0) {
                    if (scratch != null) sections[s][l] = null;
                    continue;
                }
                int voxels = 4096 >> (l * 3);
                int paletteSize = bounded(buf.readVarInt(), 1, voxels);
                boolean wanted = (wantedMask & (1 << l)) != 0;
                long[] palette;
                if (!wanted) palette = null;
                else if (scratch != null) {
                    if (scratch.palette.length < paletteSize) scratch.palette = new long[paletteSize];
                    palette = scratch.palette;
                } else palette = new long[paletteSize];
                for (int i = 0; i < paletteSize; i++) {
                    int state = bounded(buf.readVarInt(), 0, states.size() - 1), biome = bounded(buf.readVarInt(), 0, biomes.size() - 1);
                    int light = buf.readUnsignedByte(), occupancy = bounded(buf.readUnsignedByte(), 0, 15);
                    int code = schema >= 2 ? bounded(buf.readUnsignedByte(), 0, (1 << l) + 1) : 0;
                    if (wanted) palette[i] = FlatWaterSummary.withCode(LodColumn.voxel(state, biome, light, occupancy), code);
                }
                long[] values;
                if (!wanted) {
                    if (scratch != null) sections[s][l] = null;
                    values = null;
                } else if (scratch != null) {
                    long[] slot = scratch.sectionSlots[s][l];
                    if (slot == null) slot = scratch.sectionSlots[s][l] = new long[voxels];
                    values = sections[s][l] = slot;
                } else values = sections[s][l] = new long[voxels];
                if (paletteSize == 1) {
                    if (wanted) Arrays.fill(values, palette[0]);
                } else {
                    // Stored palette indices normally take one or two bytes. Validate
                    // them directly instead of dispatching through ByteBuf per byte.
                    int cursor=offset+buf.readerIndex();
                    for(int i=0;i<voxels;i++){
                        if(cursor==end)throw new IllegalArgumentException("Truncated LOD palette indices");
                        int value=raw[cursor++]&255;
                        if(value>=128){
                            if(cursor==end)throw new IllegalArgumentException("Truncated LOD palette indices");
                            int next=raw[cursor++]&255;
                            if(next<128)value=(value&127)|(next<<7);
                            else{buf.readerIndex(cursor-offset-2);value=buf.readVarInt();cursor=offset+buf.readerIndex();}
                        }
                        int index=bounded(value,0,paletteSize-1);
                        if(wanted)values[i]=palette[index];
                    }
                    buf.readerIndex(cursor-offset);
                }
            }
            if (buf.isReadable()) throw new IllegalArgumentException("Trailing LOD bytes");
            return new LodColumn(x, z, minY, revision,
                    scratch != null ? scratch.statesView : List.copyOf(states),
                    scratch != null ? scratch.biomesView : List.copyOf(biomes),
                    sections);
        } finally { buf.release(); }
    }
    public static int bounded(int value, int min, int max) {
        if (value < min || value > max) throw new IllegalArgumentException("LOD value outside bounds: " + value);
        return value;
    }
    private ColumnCodec() {}
}
