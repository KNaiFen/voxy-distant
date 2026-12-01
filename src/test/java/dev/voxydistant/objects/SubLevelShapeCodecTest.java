package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.NbtUtils;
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
        byte[] badPalette = raw.clone(); badPalette[badPalette.length - 1] = 1;
        assertThrows(IllegalArgumentException.class, () -> SubLevelShapeCodec.decode(ID, 1, new ColumnCodec.Encoded(false, badPalette.length, badPalette), 1));
        raw[3] = 8;
        assertThrows(IllegalArgumentException.class, () -> SubLevelShapeCodec.decode(ID, 1, new ColumnCodec.Encoded(false, raw.length, raw), 1));
    }
}
