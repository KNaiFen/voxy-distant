package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.create.CarriageData;
import net.minecraft.network.FriendlyByteBuf;
import java.util.*;

/** Train controls and independently credited shape fragments on the object session. */
public final class TrainPackets {
    public record Added(int epoch, int handle, CarriageData.Pose pose) {}
    public record PoseItem(int handle, CarriageData.Pose pose) {}
    public record Poses(int epoch, List<PoseItem> items) {}
    public record ShapeRequest(int epoch, CarriageData.CarriageKey key, int version, long requestId) {}
    public record ShapeOffer(int epoch, CarriageData.CarriageKey key, int version, long requestId, boolean compressed,
                             int rawBytes, int encodedBytes, int blocks, int unsupportedDataBlocks) {}
    public record ShapeCredit(int epoch, CarriageData.CarriageKey key, int version, long requestId, boolean accepted) {}
    public record ShapeChunk(int epoch, CarriageData.CarriageKey key, int version, long requestId, int offset, byte[] bytes) {}
    public enum UnavailableReason { CAPTURE_LIMIT, ENCODE_LIMIT }
    public record ShapeUnavailable(int epoch, CarriageData.CarriageKey key, int version, long requestId, UnavailableReason reason) {}
    private record Transfer(int epoch, CarriageData.CarriageKey key, int version, long requestId) {}
    private TrainPackets() {}
    /** Includes the channel discriminator and conservative transport framing. */
    public static int poseBytes(CarriageData.Pose pose) {
        int bytes=136 + pose.key().dimension().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        for(var bogey:pose.bogeys())bytes+=24+bogey.type().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                +bogey.style().getBytes(java.nio.charset.StandardCharsets.UTF_8).length+bogey.size().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        return bytes;
    }
    private static void key(FriendlyByteBuf b, CarriageData.CarriageKey k) { b.writeUUID(k.trainId()); b.writeInt(k.carriageId()); }
    private static CarriageData.CarriageKey key(FriendlyByteBuf b) { return new CarriageData.CarriageKey(b.readUUID(), ObjectWireCodec.positiveInt(b)); }
    private static void pose(FriendlyByteBuf b, CarriageData.Pose p) {
        key(b, p.key().carriage()); b.writeUtf(p.key().dimension(), 256); b.writeLong(p.tick());
        b.writeDouble(p.x()); b.writeDouble(p.y()); b.writeDouble(p.z()); b.writeFloat(p.yaw()); b.writeFloat(p.pitch()); b.writeFloat(p.initialYaw());
        b.writeInt(p.cutoffMin()); b.writeInt(p.cutoffMax()); b.writeInt(p.entityId());
        b.writeBoolean(p.entityUuid() != null); if (p.entityUuid() != null) b.writeUUID(p.entityUuid()); b.writeInt(p.shapeVersion());
        b.writeInt(p.bogeySpacing());b.writeByte(p.bogeys().size());
        for(var bogey:p.bogeys()){
            b.writeUtf(bogey.type(),256);b.writeUtf(bogey.style(),256);b.writeUtf(bogey.size(),256);b.writeBoolean(bogey.upsideDown());
            b.writeFloat(bogey.wheelRadius());b.writeFloat(bogey.yaw());b.writeFloat(bogey.pitch());b.writeBoolean(bogey.orientationValid());
        }
    }
    private static CarriageData.Pose pose(FriendlyByteBuf b) {
        var k = key(b); var dimension = b.readUtf(256); var tick = b.readLong();
        double x = b.readDouble(), y = b.readDouble(), z = b.readDouble();
        float yaw = b.readFloat(), pitch = b.readFloat(), initial = b.readFloat();
        if (tick < 0 || !ObjectWireCodec.within(x, y, z, 30_000_000) || !ObjectWireCodec.allFinite(yaw, pitch, initial))
            throw new IllegalArgumentException("Invalid train pose");
        int min = b.readInt(), max = b.readInt(), entity = ColumnCodec.bounded(b.readInt(), -1, Integer.MAX_VALUE);
        UUID uuid = b.readBoolean() ? b.readUUID() : null;
        if ((entity == -1) != (uuid == null)) throw new IllegalArgumentException("Train entity identity mismatch");
        int version=ColumnCodec.bounded(b.readInt(),0,Integer.MAX_VALUE),spacing=ColumnCodec.bounded(b.readInt(),0,65536),count=ColumnCodec.bounded(b.readUnsignedByte(),0,2);
        var bogeys=new ArrayList<CarriageData.Bogey>(count);
        for(int i=0;i<count;i++){
            String type=b.readUtf(256),style=b.readUtf(256),size=b.readUtf(256);boolean upsideDown=b.readBoolean();
            float radius=b.readFloat(),by=b.readFloat(),bp=b.readFloat();boolean valid=b.readBoolean();
            if(!Float.isFinite(radius)||radius<=0||radius>16||!Float.isFinite(by)||!Float.isFinite(bp))throw new IllegalArgumentException("Invalid bogey pose");
            bogeys.add(new CarriageData.Bogey(type,style,size,upsideDown,radius,by,bp,valid));
        }
        return new CarriageData.Pose(new CarriageData.Key(k, dimension), tick, x, y, z, yaw, pitch, initial, min, max, entity, uuid,version,spacing,List.copyOf(bogeys));
    }
    public static void writeAdded(Added p, FriendlyByteBuf b) { b.writeInt(p.epoch()); b.writeInt(p.handle()); pose(b, p.pose()); }
    public static Added readAdded(FriendlyByteBuf b) { return new Added(ObjectWireCodec.positiveInt(b), ObjectWireCodec.positiveInt(b), pose(b)); }
    public static void writePoses(Poses p, FriendlyByteBuf b) { b.writeInt(p.epoch()); b.writeVarInt(p.items().size()); for (var i : p.items()) { b.writeInt(i.handle()); pose(b, i.pose()); } }
    public static Poses readPoses(FriendlyByteBuf b) {
        return new Poses(ObjectWireCodec.positiveInt(b),
                ObjectWireCodec.readList(b, 1, 32, buf -> new PoseItem(ObjectWireCodec.positiveInt(buf), pose(buf))));
    }
    private static void writeTransfer(FriendlyByteBuf b, int epoch, CarriageData.CarriageKey key, int version, long requestId) {
        b.writeInt(epoch); key(b, key); b.writeInt(version); b.writeLong(requestId);
    }
    private static Transfer readTransfer(FriendlyByteBuf b) {
        return new Transfer(ObjectWireCodec.positiveInt(b), key(b), ObjectWireCodec.positiveInt(b),
                ObjectWireCodec.positiveLong(b, "Invalid shape request identity"));
    }
    public static void writeRequest(ShapeRequest p, FriendlyByteBuf b) { writeTransfer(b, p.epoch(), p.key(), p.version(), p.requestId()); }
    public static ShapeRequest readRequest(FriendlyByteBuf b) { var t = readTransfer(b); return new ShapeRequest(t.epoch, t.key, t.version, t.requestId); }
    public static void writeOffer(ShapeOffer p, FriendlyByteBuf b) {
        writeTransfer(b, p.epoch(), p.key(), p.version(), p.requestId()); b.writeBoolean(p.compressed()); b.writeInt(p.rawBytes()); b.writeInt(p.encodedBytes()); b.writeInt(p.blocks()); b.writeInt(p.unsupportedDataBlocks());
    }
    public static ShapeOffer readOffer(FriendlyByteBuf b) {
        var t = readTransfer(b); boolean compressed = b.readBoolean();
        int raw = b.readInt(), encoded = b.readInt(), blocks = b.readInt(), unsupported = b.readInt();
        ObjectWireCodec.validateShapeOffer(compressed, raw, encoded, blocks, TrainShapeCodec.RAW_LIMIT, 65536, "Train raw size mismatch");
        ColumnCodec.bounded(unsupported, 0, blocks);
        return new ShapeOffer(t.epoch,t.key,t.version,t.requestId,compressed,raw,encoded,blocks,unsupported);
    }
    public static void writeCredit(ShapeCredit p, FriendlyByteBuf b) { writeTransfer(b, p.epoch(), p.key(), p.version(), p.requestId()); b.writeBoolean(p.accepted()); }
    public static ShapeCredit readCredit(FriendlyByteBuf b) { var t = readTransfer(b); return new ShapeCredit(t.epoch,t.key,t.version,t.requestId,b.readBoolean()); }
    public static void writeChunk(ShapeChunk p, FriendlyByteBuf b) { writeTransfer(b, p.epoch(), p.key(), p.version(), p.requestId()); b.writeInt(p.offset()); b.writeByteArray(p.bytes()); }
    public static ShapeChunk readChunk(FriendlyByteBuf b) {
        var t = readTransfer(b); int offset = ObjectWireCodec.readChunkOffset(b, TrainShapeCodec.RAW_LIMIT);
        byte[] bytes = ObjectWireCodec.readChunkPayload(b, offset, TrainShapeCodec.CHUNK_BYTES, TrainShapeCodec.RAW_LIMIT, "Invalid train fragment");
        return new ShapeChunk(t.epoch,t.key,t.version,t.requestId,offset,bytes);
    }
    public static void writeUnavailable(ShapeUnavailable p,FriendlyByteBuf b){writeTransfer(b,p.epoch(),p.key(),p.version(),p.requestId());b.writeByte(p.reason().ordinal());}
    public static ShapeUnavailable readUnavailable(FriendlyByteBuf b){var t=readTransfer(b);return new ShapeUnavailable(t.epoch,t.key,t.version,t.requestId,ObjectWireCodec.readEnum(b,UnavailableReason.values()));}
}
