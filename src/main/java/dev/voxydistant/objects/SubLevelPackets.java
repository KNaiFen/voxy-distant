package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

public final class SubLevelPackets {
    public record Added(int epoch, int handle, SubLevelData.Pose pose) {}
    public record PoseItem(int handle, SubLevelData.Pose pose) {}
    public record Poses(int epoch, List<PoseItem> items) {}
    public record ShapeRequest(int epoch, UUID id, int version, long requestId) {}
    public record ShapeOffer(int epoch, UUID id, int version, long requestId, boolean compressed,
                             int rawBytes, int encodedBytes, int blocks) {}
    public record ShapeCredit(int epoch, UUID id, int version, long requestId, boolean accepted) {}
    public record ShapeChunk(int epoch, UUID id, int version, long requestId, int offset, byte[] bytes) {}
    public record ShapeUnavailable(int epoch, UUID id, int version, long requestId, UnavailableReason reason) {}
    public enum UnavailableReason { CAPTURE_LIMIT, ENCODE_LIMIT, MISSING }
    private record Transfer(int epoch, UUID id, int version, long requestId) {}
    private SubLevelPackets() {}

    public static int poseBytes(SubLevelData.Pose pose) {
        return 128 + pose.key().dimension().getBytes(StandardCharsets.UTF_8).length;
    }

    public static void writePose(FriendlyByteBuf b, SubLevelData.Pose p) {
        b.writeUUID(p.key().id()); b.writeUtf(p.key().dimension(), 256); b.writeLong(p.tick());
        b.writeDouble(p.x()); b.writeDouble(p.y()); b.writeDouble(p.z());
        b.writeFloat(p.qx()); b.writeFloat(p.qy()); b.writeFloat(p.qz()); b.writeFloat(p.qw());
        b.writeDouble(p.rx()); b.writeDouble(p.ry()); b.writeDouble(p.rz());
        b.writeFloat(p.boundingRadius()); b.writeInt(p.shapeVersion()); b.writeBoolean(p.dormant());
    }

    public static SubLevelData.Pose readPose(FriendlyByteBuf b) {
        var id = b.readUUID(); var dimension = b.readUtf(256); long tick = b.readLong();
        double x = b.readDouble(), y = b.readDouble(), z = b.readDouble();
        float qx = b.readFloat(), qy = b.readFloat(), qz = b.readFloat(), qw = b.readFloat();
        double rx = b.readDouble(), ry = b.readDouble(), rz = b.readDouble();
        float radius = b.readFloat(); int version = ColumnCodec.bounded(b.readInt(), 0, Integer.MAX_VALUE);
        double length = (double) qx*qx + (double) qy*qy + (double) qz*qz + (double) qw*qw;
        if (tick < 0 || dimension.isEmpty() || ResourceLocation.tryParse(dimension) == null
                || !ObjectWireCodec.within(x, y, z, 30_000_000) || !ObjectWireCodec.within(rx, ry, rz, 1_000_000_000)
                || !(length >= 0.9 && length <= 1.1) || !(radius >= 0 && radius <= 4096))
            throw new IllegalArgumentException("Invalid sublevel pose");
        double inv = 1.0 / Math.sqrt(length);
        return new SubLevelData.Pose(new SubLevelData.Key(id, dimension), tick, x, y, z,
                (float) (qx*inv), (float) (qy*inv), (float) (qz*inv), (float) (qw*inv), rx, ry, rz,
                radius, version, b.readBoolean());
    }

    public static void writeAdded(Added p, FriendlyByteBuf b) { b.writeInt(p.epoch()); b.writeInt(p.handle()); writePose(b, p.pose()); }
    public static Added readAdded(FriendlyByteBuf b) { return new Added(ObjectWireCodec.positiveInt(b), ObjectWireCodec.positiveInt(b), readPose(b)); }
    public static void writePoses(Poses p, FriendlyByteBuf b) {
        b.writeInt(p.epoch()); b.writeVarInt(p.items().size());
        for (var i : p.items()) { b.writeInt(i.handle()); writePose(b, i.pose()); }
    }
    public static Poses readPoses(FriendlyByteBuf b) {
        return new Poses(ObjectWireCodec.positiveInt(b),
                ObjectWireCodec.readList(b, 1, 32, buf -> new PoseItem(ObjectWireCodec.positiveInt(buf), readPose(buf))));
    }

    private static void writeTransfer(FriendlyByteBuf b, int epoch, UUID id, int version, long request) {
        b.writeInt(epoch); b.writeUUID(id); b.writeInt(version); b.writeLong(request);
    }
    private static Transfer readTransfer(FriendlyByteBuf b) {
        return new Transfer(ObjectWireCodec.positiveInt(b), b.readUUID(), ObjectWireCodec.positiveInt(b),
                ObjectWireCodec.positiveLong(b, "Invalid sublevel request identity"));
    }
    public static void writeRequest(ShapeRequest p, FriendlyByteBuf b) { writeTransfer(b, p.epoch(), p.id(), p.version(), p.requestId()); }
    public static ShapeRequest readRequest(FriendlyByteBuf b) {
        var t = readTransfer(b); return new ShapeRequest(t.epoch, t.id, t.version, t.requestId);
    }
    public static void writeOffer(ShapeOffer p, FriendlyByteBuf b) {
        writeTransfer(b, p.epoch(), p.id(), p.version(), p.requestId());
        b.writeBoolean(p.compressed()); b.writeInt(p.rawBytes()); b.writeInt(p.encodedBytes()); b.writeInt(p.blocks());
    }
    public static ShapeOffer readOffer(FriendlyByteBuf b) {
        var t = readTransfer(b); boolean compressed = b.readBoolean();
        int raw = b.readInt(), encoded = b.readInt(), blocks = b.readInt();
        validateShapeMetadata(compressed, raw, encoded, blocks);
        return new ShapeOffer(t.epoch, t.id, t.version, t.requestId, compressed, raw, encoded, blocks);
    }
    public static void validateShapeMetadata(boolean compressed, int raw, int encoded, int blocks) {
        ObjectWireCodec.validateShapeOffer(compressed, raw, encoded, blocks,
                SubLevelShapeCodec.RAW_LIMIT, SubLevelShapeCodec.MAX_BLOCKS, "Sublevel raw size mismatch");
    }
    public static void writeCredit(ShapeCredit p, FriendlyByteBuf b) {
        writeTransfer(b, p.epoch(), p.id(), p.version(), p.requestId()); b.writeBoolean(p.accepted());
    }
    public static ShapeCredit readCredit(FriendlyByteBuf b) {
        var t = readTransfer(b); return new ShapeCredit(t.epoch, t.id, t.version, t.requestId, b.readBoolean());
    }
    public static void writeChunk(ShapeChunk p, FriendlyByteBuf b) {
        writeTransfer(b, p.epoch(), p.id(), p.version(), p.requestId()); b.writeInt(p.offset()); b.writeByteArray(p.bytes());
    }
    public static ShapeChunk readChunk(FriendlyByteBuf b) {
        var t = readTransfer(b);
        int offset = ObjectWireCodec.readChunkOffset(b, SubLevelShapeCodec.RAW_LIMIT);
        byte[] bytes = ObjectWireCodec.readChunkPayload(b, offset, SubLevelShapeCodec.CHUNK_BYTES,
                SubLevelShapeCodec.RAW_LIMIT, "Invalid sublevel fragment");
        return new ShapeChunk(t.epoch, t.id, t.version, t.requestId, offset, bytes);
    }
    public static void writeUnavailable(ShapeUnavailable p, FriendlyByteBuf b) {
        writeTransfer(b, p.epoch(), p.id(), p.version(), p.requestId()); b.writeByte(p.reason().ordinal());
    }
    public static ShapeUnavailable readUnavailable(FriendlyByteBuf b) {
        var t = readTransfer(b);
        return new ShapeUnavailable(t.epoch, t.id, t.version, t.requestId, ObjectWireCodec.readEnum(b, UnavailableReason.values()));
    }
}
