package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.VetturaRoadData.ChunkKey;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import java.nio.charset.StandardCharsets;

public final class VetturaRoadPackets {
    public static final int MAX_BYTES = 65536, MAX_PAYLOAD = 60000;
    private static final int DIMENSION_LIMIT = 32767, OVERHEAD = 32;

    public record Reset(int epoch, String dimension) {}
    public record Subscription(int epoch, boolean enabled, int radius, int maxChunks) {}
    public record ChunkAdded(int epoch, ChunkKey key, long version, boolean compressed, int rawLength, byte[] payload) {}
    public record ChunkRemoved(int epoch, ChunkKey key, long version) {}

    private VetturaRoadPackets() {}

    public static void writeReset(Reset p, FriendlyByteBuf b) { b.writeInt(p.epoch()); b.writeUtf(p.dimension(), DIMENSION_LIMIT); }
    public static Reset readReset(FriendlyByteBuf b) {
        return new Reset(ObjectWireCodec.positiveInt(b), ResourceLocation.parse(b.readUtf(DIMENSION_LIMIT)).toString());
    }
    public static void writeSubscription(Subscription p, FriendlyByteBuf b) {
        b.writeInt(p.epoch()); b.writeBoolean(p.enabled()); b.writeInt(p.radius()); b.writeInt(p.maxChunks());
    }
    public static Subscription readSubscription(FriendlyByteBuf b) {
        return new Subscription(ObjectWireCodec.positiveInt(b), b.readBoolean(),
                ColumnCodec.bounded(b.readInt(), 64, 8192), ColumnCodec.bounded(b.readInt(), 1, 512));
    }

    public static void writeAdded(ChunkAdded p, FriendlyByteBuf b) {
        bytes(p);
        b.writeInt(p.epoch()); writeKey(b, p.key()); b.writeLong(p.version());
        b.writeBoolean(p.compressed()); b.writeVarInt(p.rawLength()); b.writeByteArray(p.payload());
    }
    public static ChunkAdded readAdded(FriendlyByteBuf b) {
        if (b.readableBytes() > MAX_BYTES - OVERHEAD) throw new IllegalArgumentException("Vettura road packet exceeds byte budget");
        int epoch = ObjectWireCodec.positiveInt(b);
        var key = readKey(b);
        long version = ObjectWireCodec.positiveLong(b, "Invalid Vettura road version");
        boolean compressed = b.readBoolean();
        int raw = ColumnCodec.bounded(b.readVarInt(), 1, VetturaRoadData.MAX_RAW_BYTES);
        int length = ColumnCodec.bounded(b.readVarInt(), 1, MAX_PAYLOAD);
        checkPayload(key, compressed, raw, length);
        if (b.readableBytes() != length) throw new IllegalArgumentException("Invalid Vettura road packet length");
        var bytes = new byte[length];
        b.readBytes(bytes);
        return new ChunkAdded(epoch, key, version, compressed, raw, bytes);
    }

    public static boolean fits(ChunkKey key, int rawLength, int payloadLength) {
        return payloadLength <= MAX_PAYLOAD && wireBytes(key, rawLength, payloadLength) <= MAX_BYTES;
    }
    public static int bytes(ChunkAdded p) { return checkPayload(p.key(), p.compressed(), p.rawLength(), p.payload().length); }
    private static int checkPayload(ChunkKey key, boolean compressed, int raw, int length) {
        ObjectWireCodec.validateShapeOffer(compressed, raw, length, 0,
                VetturaRoadData.MAX_RAW_BYTES, 0, "Invalid Vettura road payload length");
        if (!fits(key, raw, length)) throw new IllegalArgumentException("Vettura road packet exceeds byte budget");
        return wireBytes(key, raw, length);
    }
    private static int varIntBytes(int value) { return Math.max(1, (32 - Integer.numberOfLeadingZeros(value) + 6) / 7); }
    private static int wireBytes(ChunkKey key, int rawLength, int length) {
        int dimensionBytes = key.dimension().toString().getBytes(StandardCharsets.UTF_8).length;
        return OVERHEAD + 4 + varIntBytes(dimensionBytes) + dimensionBytes + 8 + 8 + 1
                + varIntBytes(rawLength) + varIntBytes(length) + length;
    }
    public static int removedBytes(ChunkKey key) { return wireBytes(key, 0, 0) - 3; }
    public static int resetBytes(Reset p) {
        int length = p.dimension().getBytes(StandardCharsets.UTF_8).length;
        return OVERHEAD + 4 + varIntBytes(length) + length;
    }
    public static void writeRemoved(ChunkRemoved p, FriendlyByteBuf b) {
        b.writeInt(p.epoch()); writeKey(b, p.key()); b.writeLong(p.version());
    }
    public static ChunkRemoved readRemoved(FriendlyByteBuf b) {
        return new ChunkRemoved(ObjectWireCodec.positiveInt(b), readKey(b), ObjectWireCodec.positiveLong(b, "Invalid Vettura road version"));
    }
    private static void writeKey(FriendlyByteBuf b, ChunkKey key) {
        b.writeUtf(key.dimension().toString(), DIMENSION_LIMIT); b.writeInt(key.x()); b.writeInt(key.z());
    }
    private static ChunkKey readKey(FriendlyByteBuf b) {
        return new ChunkKey(ResourceLocation.parse(b.readUtf(DIMENSION_LIMIT)),
                ColumnCodec.bounded(b.readInt(), -1875000, 1875000), ColumnCodec.bounded(b.readInt(), -1875000, 1875000));
    }
}
