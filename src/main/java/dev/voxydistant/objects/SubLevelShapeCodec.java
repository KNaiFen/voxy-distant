package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.sable.SubLevelData.*;
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.ByteBufOutputStream;
import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class SubLevelShapeCodec {
    public static final int CHUNK_BYTES = 8192, RAW_LIMIT = 16 * 1024 * 1024, MAX_BLOCKS = 65_536;
    public static final int MAX_BLOCK_ENTITIES = 4096, MAX_BE_TAG_BYTES = 8192, MAX_BE_TOTAL_BYTES = 1024 * 1024, MAX_CONTRAPTIONS = 64;
    public static final class LimitException extends RuntimeException {
        public LimitException() { this(null); }
        private LimitException(Throwable cause) { super("Sublevel shape exceeds its size bound", cause); }
    }
    private SubLevelShapeCodec() {}

    public static ColumnCodec.Encoded encode(Shape shape) {
        int count = shape.blocks().size();
        limit(shape.contraptions().size(), MAX_CONTRAPTIONS);
        int total = count;
        for (var part : shape.contraptions()) total = Math.addExact(total, part.blocks().size());
        limit(total, MAX_BLOCKS);
        var palette = new LinkedHashMap<BlockState, Integer>();
        addPalette(palette, shape.blocks());
        for (var part : shape.contraptions()) addPalette(palette, part.blocks());
        var b = new FriendlyByteBuf(Unpooled.buffer(256, RAW_LIMIT));
        byte[] raw;
        try {
            b.writeInt(2).writeInt(shape.originX()).writeInt(shape.originY()).writeInt(shape.originZ());
            b.writeVarInt(count).writeVarInt(palette.size());
            for (var state : palette.keySet()) b.writeNbt(NbtUtils.writeBlockState(state));
            var tags = new TagBudget();
            writePart(b, palette, tags, shape.blocks(), shape.emitters(), shape.blockEntities());
            b.writeVarInt(shape.contraptions().size());
            for (var part : shape.contraptions()) {
                b.writeFloat(part.tx()).writeFloat(part.ty()).writeFloat(part.tz());
                b.writeFloat(part.qx()).writeFloat(part.qy()).writeFloat(part.qz()).writeFloat(part.qw());
                b.writeVarInt(part.blocks().size());
                writePart(b, palette, tags, part.blocks(), part.emitters(), part.blockEntities());
            }
            raw = new byte[b.readableBytes()];
            b.readBytes(raw);
        } catch (IndexOutOfBoundsException error) {
            throw new LimitException();
        } finally { b.release(); }
        return ColumnCodec.compress(raw, 1);
    }

    private static void addPalette(Map<BlockState, Integer> palette, List<Block> blocks) {
        for (var block : blocks) palette.computeIfAbsent(block.state(), state -> palette.size());
    }

    private static void writePart(FriendlyByteBuf b, Map<BlockState, Integer> palette, TagBudget tags,
                                  List<Block> blocks, List<LightEmitter> emitters, List<BlockEntityTag> entities) {
        for (var block : blocks)
            b.writeVarInt(block.dx()).writeVarInt(block.dy()).writeVarInt(block.dz()).writeVarInt(palette.get(block.state()));
        b.writeVarInt(limit(emitters.size(), MAX_BLOCKS));
        for (var emitter : emitters)
            b.writeVarInt(emitter.dx()).writeVarInt(emitter.dy()).writeVarInt(emitter.dz()).writeByte(emitter.emission());
        b.writeVarInt(limit(entities.size(), MAX_BLOCK_ENTITIES));
        for (var entity : entities) {
            byte[] data = tagBytes(entity.tag());
            if (!tags.add(data.length)) throw new LimitException();
            b.writeVarInt(entity.dx()).writeVarInt(entity.dy()).writeVarInt(entity.dz()).writeVarInt(data.length).writeBytes(data);
        }
    }

    public static Shape decode(UUID id, int version, ColumnCodec.Encoded encoded, int expectedBlocks) {
        limit(encoded.rawLength(), RAW_LIMIT); limit(encoded.bytes().length, RAW_LIMIT); limit(expectedBlocks, MAX_BLOCKS);
        ColumnCodec.bounded(encoded.rawLength(), 1, RAW_LIMIT);
        ColumnCodec.bounded(encoded.bytes().length, 1, RAW_LIMIT);
        var b = new FriendlyByteBuf(Unpooled.wrappedBuffer(ColumnCodec.uncompress(encoded)));
        try {
            int schema = b.readInt();
            if (schema != 1 && schema != 2) throw new IllegalArgumentException("Unknown sublevel shape schema");
            int x = b.readInt(), y = b.readInt(), z = b.readInt();
            int count = limit(b.readVarInt(), MAX_BLOCKS);
            if (count != expectedBlocks) throw new IllegalArgumentException("Sublevel block count mismatch");
            int states = limit(b.readVarInt(), schema == 1 ? count : MAX_BLOCKS);
            var palette = new ArrayList<BlockState>(states);
            for (int i = 0; i < states; i++)
                palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), Objects.requireNonNull(b.readNbt())));
            var blocks = readBlocks(b, palette, count);
            if (schema == 1) {
                end(b);
                return new Shape(id, version, x, y, z, blocks);
            }
            var budget = new TagBudget();
            var emitters = readEmitters(b);
            var entities = readTags(b, budget);
            int parts = limit(b.readVarInt(), MAX_CONTRAPTIONS);
            var contraptions = new ArrayList<SubContraption>(parts);
            for (int i = 0; i < parts; i++) {
                float tx = b.readFloat(), ty = b.readFloat(), tz = b.readFloat();
                float qx = b.readFloat(), qy = b.readFloat(), qz = b.readFloat(), qw = b.readFloat();
                int size = limit(b.readVarInt(), MAX_BLOCKS - count);
                count += size;
                contraptions.add(new SubContraption(tx, ty, tz, qx, qy, qz, qw, readBlocks(b, palette, size), readEmitters(b), readTags(b, budget)));
            }
            if (states > count) throw new IllegalArgumentException("Sublevel palette exceeds block count");
            end(b);
            return new Shape(id, version, x, y, z, blocks, emitters, entities, contraptions);
        } catch (IndexOutOfBoundsException e) { throw new LimitException(); }
        finally { b.release(); }
    }

    private static List<Block> readBlocks(FriendlyByteBuf b, List<BlockState> palette, int count) {
        var blocks = new ArrayList<Block>(count);
        for (int i = 0; i < count; i++)
            blocks.add(new Block(b.readVarInt(), b.readVarInt(), b.readVarInt(),
                    palette.get(ColumnCodec.bounded(b.readVarInt(), 0, palette.size() - 1))));
        return blocks;
    }

    private static List<LightEmitter> readEmitters(FriendlyByteBuf b) {
        int count = limit(b.readVarInt(), MAX_BLOCKS);
        var emitters = new ArrayList<LightEmitter>(count);
        for (int i = 0; i < count; i++) emitters.add(new LightEmitter(b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readUnsignedByte()));
        return emitters;
    }

    private static List<BlockEntityTag> readTags(FriendlyByteBuf b, TagBudget tags) {
        int count = limit(b.readVarInt(), MAX_BLOCK_ENTITIES - tags.count);
        var entities = new ArrayList<BlockEntityTag>(count);
        for (int i = 0; i < count; i++) {
            int x = b.readVarInt(), y = b.readVarInt(), z = b.readVarInt();
            int bytes = limit(b.readVarInt(), MAX_BE_TAG_BYTES);
            if (bytes == 0 || !tags.add(bytes)) throw new LimitException();
            var input = new ByteBufInputStream(b.readSlice(bytes));
            try {
                var tag = readTag(input);
                if (tag == null || input.available() != 0) throw new IllegalArgumentException("Invalid sublevel update tag");
                entities.add(new BlockEntityTag(x, y, z, tag));
            } catch (IOException e) { throw new IllegalArgumentException("Invalid sublevel update tag", e); }
        }
        return entities;
    }

    private static CompoundTag readTag(ByteBufInputStream input) throws IOException {
        long budget = MAX_BE_TAG_BYTES;
        var counter = NbtAccounter.create(budget);
        try { return NbtIo.read(input, counter); }
        catch (RuntimeException e) {
            //? if >=1.21.1 {
            if (e instanceof net.minecraft.nbt.NbtAccounterException) throw new LimitException(e);
            //?} else {
            /*if (counter.getUsage() > budget) throw new LimitException(e);
            *///?}
            throw e;
        }
    }

    public static byte[] tagBytes(CompoundTag tag) {
        var buffer = Unpooled.buffer(128, MAX_BE_TAG_BYTES);
        try {
            NbtIo.write(tag, new ByteBufOutputStream(buffer));
            // Accounting includes the allocations a tag induces, in addition to its wire length.
            readTag(new ByteBufInputStream(buffer.duplicate()));
            byte[] result = new byte[buffer.readableBytes()];
            buffer.readBytes(result);
            return result;
        } catch (IndexOutOfBoundsException | java.io.UTFDataFormatException e) { throw new LimitException(); }
        catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        finally { buffer.release(); }
    }

    public static final class TagBudget {
        private int count, bytes;
        public boolean full() { return count == MAX_BLOCK_ENTITIES || bytes == MAX_BE_TOTAL_BYTES; }
        public boolean add(int size) {
            if (full() || size > MAX_BE_TOTAL_BYTES - bytes) return false;
            count++; bytes += size; return true;
        }
    }

    private static int limit(int value, int max) {
        if (value > max) throw new LimitException();
        if (value < 0) throw new IllegalArgumentException("Negative sublevel count");
        return value;
    }

    private static void end(FriendlyByteBuf b) {
        if (b.isReadable()) throw new IllegalArgumentException("Trailing sublevel shape bytes");
    }
}
