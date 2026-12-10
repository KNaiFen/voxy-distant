//? if >=1.21.1 {
package dev.voxydistant.objects;

import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.config.ServerSettings;
import dev.voxydistant.network.PacketTransport;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.objects.VetturaRoadData.*;
import dev.voxydistant.objects.VetturaRoadPackets.ChunkAdded;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class VetturaRoadCodecTest {
    private static final ChunkKey KEY = new ChunkKey(ResourceLocation.parse("test:road"), -5, 12);

    @BeforeAll static void bootstrap() throws Exception { SubLevelShapeCodecTest.bootstrap(); }

    @Test void compressedAndRawRoadsRoundTrip() {
        for (int entries : new int[]{0, 80}) {
            var list = new java.util.ArrayList<Entry>();
            for (int i = 0; i < entries; i++) {
                var tag = new CompoundTag();
                boolean marking = (i & 1) == 0;
                tag.putString(marking ? "Marks" : "Material", "repeated appearance ".repeat(20));
                list.add(new Entry(i, marking, Blocks.STONE.defaultBlockState(), 0xF1, marking ? Blocks.DIRT.defaultBlockState() : null, tag));
            }
            var chunk = new Chunk(4, List.copyOf(list));
            var encoded = VetturaRoadData.compress(chunk);
            assertNotNull(encoded);
            assertEquals(entries != 0, encoded.compressed());
            var packet = new ChunkAdded(1, KEY, 72, encoded.compressed(), encoded.rawLength(), encoded.bytes());
            var b = new FriendlyByteBuf(Unpooled.buffer());
            try {
                VetturaRoadPackets.writeAdded(packet, b);
                assertEquals(VetturaRoadPackets.bytes(packet), b.readableBytes() + 32);
                var decoded = VetturaRoadPackets.readAdded(b);
                assertEquals(KEY, decoded.key());
                assertEquals(72, decoded.version());
                assertEquals(chunk, VetturaRoadData.decode(decoded));
            } finally { b.release(); }
        }
    }

    @Test void wholePacketAllowsExactly64KiBAndRejectsOneByteMore() {
        int payload = VetturaRoadPackets.MAX_PAYLOAD;
        // 32 reserve + 4 epoch + 2 UTF prefix + 8 coordinates + 8 version + 1 flag + 3 raw + 3 payload.
        var dimension = "test:" + "a".repeat(65536 - payload - 61 - "test:".length());
        var packet = new ChunkAdded(1, new ChunkKey(ResourceLocation.parse(dimension), 0, 0), 1, true, 60001, new byte[payload]);
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            assertEquals(65536, VetturaRoadPackets.bytes(packet));
            VetturaRoadPackets.writeAdded(packet, b);
            assertEquals(65504, b.readableBytes());
            assertEquals(payload, VetturaRoadPackets.readAdded(b).payload().length);
            var over = new ChunkAdded(1, new ChunkKey(ResourceLocation.parse(dimension + "a"), 0, 0), 1, true, 60001, new byte[payload]);
            assertThrows(IllegalArgumentException.class, () -> VetturaRoadPackets.writeAdded(over, b));
            b.clear();
            b.writeInt(1).writeUtf(over.key().dimension().toString()).writeInt(0).writeInt(0).writeLong(1);
            b.writeBoolean(true).writeVarInt(60001).writeByteArray(over.payload());
            assertThrows(IllegalArgumentException.class, () -> VetturaRoadPackets.readAdded(b));
        } finally { b.release(); }
    }

    @Test void rejectsExcessRawLengthDuplicatePositionAndInvalidAppearance() {
        var invalid = new ChunkAdded(1, KEY, 1, true, VetturaRoadData.MAX_RAW_BYTES + 1, new byte[3]);
        assertThrows(IllegalArgumentException.class, () -> VetturaRoadData.decode(invalid));
        var tag = new CompoundTag();
        assertThrows(IllegalArgumentException.class, () -> VetturaRoadData.decode(raw(5, tag, 5, tag)));
        assertThrows(IllegalArgumentException.class, () -> VetturaRoadData.decode(raw(1 << 20, tag, 5, tag)));
        tag.putInt("x", 80);
        assertThrows(IllegalArgumentException.class, () -> VetturaRoadData.decode(raw(3, tag, 5, new CompoundTag())));
        var malformed = raw(3, new CompoundTag(), 5, new CompoundTag());
        malformed.payload()[malformed.payload().length - 1] = 127;
        assertThrows(RuntimeException.class, () -> VetturaRoadData.decode(malformed));
    }

    private static ChunkAdded raw(int first, CompoundTag tag, int second, CompoundTag other) {
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            b.writeVarInt(0);
            ObjectWireCodec.writeBlockPalette(b, Set.of(Blocks.STONE.defaultBlockState()));
            b.writeVarInt(2);
            b.writeVarInt(first).writeByte(0).writeVarInt(0).writeByte(0).writeNbt(tag);
            b.writeVarInt(second).writeByte(0).writeVarInt(0).writeByte(0).writeNbt(other);
            byte[] body = new byte[b.readableBytes()]; b.readBytes(body);
            return new ChunkAdded(1, KEY, 1, false, body.length, body);
        } finally { b.release(); }
    }

    @Test void appearanceKeepsOnlyEachRoadTypesOwnKeys() {
        var tag = new CompoundTag();
        var keys = Set.of("Shape", "Material", "Ground", "More", "Details", "Copies", "Marks");
        keys.forEach(key -> tag.putString(key, key));
        for (var key : List.of("id", "x", "y", "z", "Owner", "attachments")) tag.putInt(key, 2);
        assertEquals(keys, VetturaRoadData.appearance(tag, false).getAllKeys());
        assertEquals(Set.of("Marks"), VetturaRoadData.appearance(tag, true).getAllKeys());
    }

    @Test void compressRejectsChunkExceedingDecodeNbtAccounterBudget() {
        // Dense nested empty compounds serialize compactly (< MAX_RAW_BYTES) but expand past the 1 MiB NbtAccounter limit.
        var list = new java.util.ArrayList<Entry>();
        var heavyList = new net.minecraft.nbt.ListTag();
        for (int j = 0; j < 250; j++) heavyList.add(new CompoundTag());
        for (int i = 0; i < 100; i++) {
            var tag = new CompoundTag();
            tag.put("Details", heavyList.copy());
            list.add(new Entry(i, false, Blocks.STONE.defaultBlockState(), 0xF0, null, tag));
        }
        assertNull(VetturaRoadData.compress(new Chunk(0, List.copyOf(list))));
        // A smaller slice under the same budget still compresses and round-trips through decode().
        var small = new Chunk(0, List.copyOf(list.subList(0, 40)));
        var encoded = VetturaRoadData.compress(small);
        assertNotNull(encoded);
        var packet = new ChunkAdded(1, KEY, 9, encoded.compressed(), encoded.rawLength(), encoded.bytes());
        assertEquals(small, VetturaRoadData.decode(packet));
    }

    @Test void existingChannelsAndSettingsKeepTheirVersions() throws Exception {
        var version = PacketTransport.class.getDeclaredField("version");
        version.setAccessible(true);
        assertEquals("20", version.get(Protocol.TRANSPORT));
        assertEquals("8", version.get(ObjectProtocol.TRANSPORT));
        assertEquals(54, ServerSettings.FIELDS.size());
        assertEquals(7, DistantConfig.CURRENT_CONFIG_VERSION);
    }
}
//?}
