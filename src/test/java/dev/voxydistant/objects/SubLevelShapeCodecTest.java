package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static dev.voxydistant.objects.SubLevelShapeCodec.*;
import static dev.voxydistant.objects.sable.SubLevelData.*;

import static org.junit.jupiter.api.Assertions.*;

class SubLevelShapeCodecTest {
    private static final UUID ID = UUID.randomUUID();

    @BeforeAll static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        //?}
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) { boot.setBoolean(null, true); net.minecraft.core.registries.BuiltInRegistries.bootStrap(); }
    }

    @Test void paletteAndZstdRoundtripAtLargeAbsoluteCoordinates() {
        var blocks = new ArrayList<SubLevelData.Block>();
        for (int i = -256; i < 256; i++)
            blocks.add(new SubLevelData.Block(i, 0, i % 4, i % 2 == 0 ? Blocks.STONE.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState()));
        int high = SubLevelData.midpoint(Integer.MAX_VALUE - 101, Integer.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE - 51, high);
        assertEquals(20_742_144, SubLevelData.midpoint(20_742_143, 20_742_145));
        assertEquals(Integer.MIN_VALUE + 50, SubLevelData.midpoint(Integer.MIN_VALUE, Integer.MIN_VALUE + 101));
        var shape = new SubLevelData.Shape(ID, 2, 20_742_144, 54, high, blocks);
        var encoded = SubLevelShapeCodec.encode(shape);
        assertTrue(encoded.compressed());
        assertEquals(shape, SubLevelShapeCodec.decode(ID, 2, encoded, blocks.size()));
    }

    @Test void rejectsOffsetsBeforePackingAndOnDecode() {
        for (int[] offsets : new int[][]{{4097, 0, 0}, {-4097, 0, 0}, {0, 2048, 0}, {0, -2048, 0}, {0, 0, 4097}, {0, 0, -4097}}) {
            assertThrows(IllegalArgumentException.class, () -> new SubLevelData.Block(offsets[0], offsets[1], offsets[2], Blocks.STONE.defaultBlockState()).pos());
            var b = new FriendlyByteBuf(Unpooled.buffer());
            try {
                b.writeInt(1).writeInt(20_742_144).writeInt(0).writeInt(0);
                b.writeVarInt(1).writeVarInt(1).writeNbt(NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState()));
                for (int offset : offsets) b.writeVarInt(offset);
                b.writeVarInt(0);
                byte[] bytes = new byte[b.readableBytes()]; b.readBytes(bytes);
                var encoded = new ColumnCodec.Encoded(false, bytes.length, bytes);
                assertThrows(IllegalArgumentException.class, () -> SubLevelShapeCodec.decode(ID, 1, encoded, 1));
            } finally { b.release(); }
        }
    }

    @Test void rejectsBlockLimitAndCorruptShapeBytes() {
        var block = new SubLevelData.Block(0, 0, 0, Blocks.STONE.defaultBlockState());
        var huge = new SubLevelData.Shape(ID, 1, 0, 0, 0, Collections.nCopies(SubLevelShapeCodec.MAX_BLOCKS + 1, block));
        assertThrows(SubLevelShapeCodec.LimitException.class, () -> SubLevelShapeCodec.encode(huge));
        var shape = new SubLevelData.Shape(ID, 1, 0, 0, 0, List.of(block));
        var valid = SubLevelShapeCodec.encode(shape);
        assertThrows(IllegalArgumentException.class, () -> SubLevelShapeCodec.decode(ID, 1, valid, 0));
        byte[] raw = ColumnCodec.uncompress(valid);
        byte[] trailing = Arrays.copyOf(raw, raw.length + 1);
        assertThrows(IllegalArgumentException.class, () -> SubLevelShapeCodec.decode(ID, 1, new ColumnCodec.Encoded(false, trailing.length, trailing), 1));
        byte[] badPalette = raw.clone();
        var payload = new FriendlyByteBuf(Unpooled.wrappedBuffer(badPalette));
        try {
            payload.skipBytes(16);
            assertEquals(1, payload.readVarInt()); assertEquals(1, payload.readVarInt());
            payload.readNbt();
            for (int n = 0; n < 3; n++) payload.readVarInt();
            badPalette[payload.readerIndex()] = 1;
        } finally { payload.release(); }
        assertThrows(IllegalArgumentException.class, () -> SubLevelShapeCodec.decode(ID, 1, new ColumnCodec.Encoded(false, badPalette.length, badPalette), 1));
        raw[3] = 8;
        assertThrows(IllegalArgumentException.class, () -> SubLevelShapeCodec.decode(ID, 1, new ColumnCodec.Encoded(false, raw.length, raw), 1));
    }

    @Test void schemaTwoRoundTripsSharedPaletteTagsLightsAndChildTransforms() {
        var stone = Blocks.STONE.defaultBlockState();
        var childOnly = Blocks.OAK_PLANKS.defaultBlockState();
        var tag = new CompoundTag(); tag.putString("Material", "minecraft:stone"); tag.putBoolean("EnableCT", true);
        var root = List.of(new Block(0, 1, 0, stone));
        var entities = List.of(new BlockEntityTag(0, 1, 0, tag));
        var lights = List.of(new LightEmitter(0, 1, 0, 15));
        float half = (float) Math.sqrt(.5);
        var parts = List.of(new SubContraption(1, 2, 3, 0, half, 0, half, List.of(new Block(-1, 0, 1, childOnly)),
                        List.of(new LightEmitter(-1, 0, 1, 5)), List.of(new BlockEntityTag(-1, 0, 1, tag))),
                new SubContraption(-1, 0, .5f, 0, 0, 0, 1, root, List.of(), List.of()));
        var shape = new Shape(ID, 9, 40, 50, 60, root, lights, entities, parts);
        assertEquals(shape, decode(ID, 9, encode(shape), 1));
        var childWithoutHull = new Shape(ID, 9, 40, 50, 60, List.of(), List.of(), List.of(), parts);
        assertEquals(childWithoutHull, decode(ID, 9, encode(childWithoutHull), 0));
    }

    @Test void schemaOneCacheReadsWithEmptyFidelityData() {
        var state = Blocks.STONE.defaultBlockState();
        var data = wire(b -> {
            b.writeInt(1).writeInt(6).writeInt(9).writeInt(12);
            b.writeVarInt(1).writeVarInt(1).writeNbt(NbtUtils.writeBlockState(state));
            b.writeVarInt(-4).writeVarInt(2).writeVarInt(8).writeVarInt(0);
        });
        assertEquals(new Shape(ID, 2, 6, 9, 12, List.of(new Block(-4, 2, 8, state))), decode(ID, 2, data, 1));
    }

    @Test void rejectsCumulativeBlocksAndContraptionCount() {
        var block = new Block(0, 0, 0, Blocks.STONE.defaultBlockState());
        var part = new SubContraption(0, 0, 0, 0, 0, 0, 1, List.of(block), List.of(), List.of());
        assertThrows(LimitException.class, () -> encode(shape(Collections.nCopies(MAX_BLOCKS, block), List.of(), List.of(part))));
        assertThrows(LimitException.class, () -> encode(shape(List.of(), List.of(), Collections.nCopies(MAX_CONTRAPTIONS + 1, part))));
        assertThrows(LimitException.class, () -> decode(ID, 1, wire(b -> {
            b.writeInt(2).writeZero(12); b.writeVarInt(1).writeVarInt(1).writeNbt(NbtUtils.writeBlockState(block.state()));
            b.writeZero(6); b.writeVarInt(1); writeTransform(b, 0, 1); b.writeVarInt(MAX_BLOCKS);
        }), 1));
        rejectsBody(b -> { b.writeZero(2); b.writeVarInt(MAX_CONTRAPTIONS + 1); });
    }

    @Test void rejectsTagCountSingleTagAndTotalTagBytes() {
        var tag = new CompoundTag(); tag.putInt("Status", 1);
        var entity = new BlockEntityTag(0, 0, 0, tag);
        assertThrows(LimitException.class, () -> encode(shape(List.of(), Collections.nCopies(MAX_BLOCK_ENTITIES + 1, entity), List.of())));
        var full = Collections.nCopies(MAX_BLOCK_ENTITIES, entity);
        var child = new SubContraption(0, 0, 0, 0, 0, 0, 1, List.of(), List.of(), List.of(entity));
        assertThrows(LimitException.class, () -> encode(shape(List.of(), full, List.of(child))));
        rejectsBody(b -> { b.writeByte(0); b.writeVarInt(MAX_BLOCK_ENTITIES + 1); });
        for (int size : new int[]{0, MAX_BE_TAG_BYTES + 1})
            rejectsBody(b -> { b.writeByte(0); b.writeVarInt(1).writeZero(3); b.writeVarInt(size); });
        var oversized = new CompoundTag(); oversized.putByteArray("Payload", new byte[MAX_BE_TAG_BYTES]);
        assertThrows(LimitException.class, () -> encode(shape(List.of(), List.of(new BlockEntityTag(0, 0, 0, oversized)), List.of())));
        var large = new CompoundTag(); large.putByteArray("Payload", new byte[6000]);
        byte[] encoded = tagBytes(large);
        int count = MAX_BE_TOTAL_BYTES / encoded.length + 1;
        assertThrows(LimitException.class, () -> encode(shape(List.of(), Collections.nCopies(count, new BlockEntityTag(0, 0, 0, large)), List.of())));
        rejectsBody(b -> {
            b.writeByte(0); b.writeVarInt(count);
            for (int i = 0; i < count; i++) { b.writeZero(3); b.writeVarInt(encoded.length); b.writeBytes(encoded); }
            b.writeByte(0);
        });
    }

    @Test void rejectsInvalidTransformEmitterAndTruncatedBody() {
        for (float[] transform : new float[][]{{Float.POSITIVE_INFINITY, 1}, {0, Float.NaN}, {0, .5f}}) {
            assertThrows(IllegalArgumentException.class, () -> new SubContraption(transform[0], 0, 0, 0, 0, 0, transform[1], List.of(), List.of(), List.of()));
            assertThrows(IllegalArgumentException.class, () -> decode(ID, 1, noHull(b -> {
                b.writeZero(2); b.writeVarInt(1); writeTransform(b, transform[0], transform[1]); b.writeZero(3);
            }), 0));
        }
        assertThrows(IllegalArgumentException.class, () -> new LightEmitter(0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> decode(ID, 1, noHull(b -> b.writeVarInt(1).writeZero(3).writeByte(16)), 0));
        rejectsBody(b -> { b.writeZero(2); b.writeVarInt(1); });
        assertThrows(IllegalArgumentException.class, () -> decode(ID, 1, noHull(b -> b.writeZero(4)), 0));
    }

    private static void rejectsBody(Consumer<FriendlyByteBuf> data) {
        assertThrows(LimitException.class, () -> decode(ID, 1, noHull(data), 0));
    }
    private static Shape shape(List<Block> blocks, List<BlockEntityTag> entities, List<SubContraption> children) {
        return new Shape(ID, 1, 0, 0, 0, blocks, List.of(), entities, children);
    }
    private static void writeTransform(FriendlyByteBuf b, float tx, float qw) {
        b.writeFloat(tx).writeZero(20).writeFloat(qw);
    }
    private static ColumnCodec.Encoded noHull(Consumer<FriendlyByteBuf> data) {
        return wire(b -> { b.writeInt(2).writeZero(14); data.accept(b); });
    }
    private static ColumnCodec.Encoded wire(Consumer<FriendlyByteBuf> data) {
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            data.accept(b);
            byte[] bytes = new byte[b.readableBytes()]; b.readBytes(bytes);
            return new ColumnCodec.Encoded(false, bytes.length, bytes);
        } finally { b.release(); }
    }
}
