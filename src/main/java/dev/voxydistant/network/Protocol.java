package dev.voxydistant.network;

import dev.voxydistant.client.RemoteClient;
import dev.voxydistant.DebugLog;
import dev.voxydistant.server.RemoteServer;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.movement.RequestShape;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.network.Connection;

public final class Protocol {
    public static final int FRAGMENT_BYTES = 32768;
    public static final int MAX_REGION_QUERIES = 32;
    public static long reservation(int total,int raw,int level,int sections){return total+raw*3L+(long)sections*(37448>>(level*3))+(2L<<20);}
    public static long batchReservation(int total,int raw,List<Member> members,int sections){
        // The receive worker expands and applies one member at a time.
        long scratch=0;for(Member m:members)scratch=Math.max(scratch,(long)sections*(37448>>(m.level()*3))+(2L<<20));
        return total+raw*3L+scratch;
    }
    public static final PacketTransport TRANSPORT = new PacketTransport(ResourceLocation.fromNamespaceAndPath("voxy_distant", "lod"), "20");
    public record Context(Connection connection, ServerPlayer sender, Consumer<Runnable> work) {
        public void enqueueWork(Runnable action) { work.accept(action); }
    }
    public record Hello(String world,String dimension, int radius, int minY, int maxY, List<String> bands) {}
    public record Maintenance(boolean paused) {}
    public record Want(int x, int z, long version, int level, long requestId,int desired) {
        public Want(int x,int z,long version,int level,long requestId){this(x,z,version,level,requestId,0);}
        public Want(int x,int z,long version,int level){this(x,z,version,level,0);}
    }
    public record Cancel(int x,int z,long requestId) {}
    public record Requests(int epoch, int radius, int view, int bandwidth, int capacity, List<Want> wants,List<Cancel> cancels,RequestShape shape) {
        public Requests(int epoch,int radius,int view,int bandwidth,int capacity,List<Want> wants,List<Cancel> cancels){this(epoch,radius,view,bandwidth,capacity,wants,cancels,null);}
        public Requests(int epoch,int radius,int view,int bandwidth,int capacity,List<Want> wants){this(epoch,radius,view,bandwidth,capacity,wants,List.of());}
        public void write(FriendlyByteBuf b) {
            b.writeInt(epoch); b.writeVarInt(radius); b.writeVarInt(view); b.writeVarInt(bandwidth); b.writeVarInt(capacity);
            b.writeVarInt(wants.size()); for (var w : wants) { b.writeInt(w.x); b.writeInt(w.z); b.writeLong(w.version); b.writeByte(w.level); b.writeLong(w.requestId);b.writeByte(w.desired); }
            b.writeVarInt(cancels.size()); for(var cancel:cancels){b.writeInt(cancel.x);b.writeInt(cancel.z);b.writeLong(cancel.requestId);}
            b.writeBoolean(shape!=null);if(shape!=null){b.writeDouble(shape.centerX());b.writeDouble(shape.centerZ());b.writeDouble(shape.directionX());b.writeDouble(shape.directionZ());b.writeDouble(shape.amount());}
        }
        public static Requests read(FriendlyByteBuf b) {
            int epoch = b.readInt(), radius = b.readVarInt(), view = b.readVarInt(), bandwidth = b.readVarInt(), capacity = b.readVarInt();
            int count = ColumnCodec.bounded(b.readVarInt(), 0, 64); var wants = new ArrayList<Want>(count);
            for (int i = 0; i < count; i++) wants.add(new Want(b.readInt(), b.readInt(), b.readLong(), b.readUnsignedByte(),b.readLong(),ColumnCodec.bounded(b.readUnsignedByte(),0,4)));
            int cancelled=ColumnCodec.bounded(b.readVarInt(),0,16);var cancels=new ArrayList<Cancel>(cancelled);
            for(int i=0;i<cancelled;i++)cancels.add(new Cancel(b.readInt(),b.readInt(),b.readLong()));
            RequestShape shape=null;
            if(b.readBoolean()){
                double x=b.readDouble(),z=b.readDouble(),dx=b.readDouble(),dz=b.readDouble(),amount=b.readDouble();
                if(!Double.isFinite(x)||!Double.isFinite(z)||Math.abs(x)>RequestShape.MAX_CENTER||Math.abs(z)>RequestShape.MAX_CENTER
                        ||!Double.isFinite(dx)||!Double.isFinite(dz)||Math.abs(dx*dx+dz*dz-1)>1e-6||!Double.isFinite(amount)||amount<0||amount>1)
                    throw new IllegalArgumentException("Invalid request shape");
                shape=new RequestShape(0,0,x,z,dx,dz,amount,radius,radius);
            }
            return new Requests(epoch, radius, view, bandwidth, capacity, List.copyOf(wants),List.copyOf(cancels),shape);
        }
    }
    public record Fragment(int epoch, long transfer, int x, int z, long version, int level, long requestId, boolean compressed,
                           int rawLength, int totalLength, int offset, byte[] bytes,int payloadOffset,int payloadLength) {
        public Fragment(int epoch,long transfer,int x,int z,long version,int level,long requestId,boolean compressed,int rawLength,int totalLength,int offset,byte[] bytes){this(epoch,transfer,x,z,version,level,requestId,compressed,rawLength,totalLength,offset,bytes,0,bytes.length);}
    }
    public record Reply(int epoch, int x, int z, long version, int level, long requestId, int status) { // 0 current, 1 retry, 2 unavailable, 3 receive budget too small
        public Reply(int epoch,int x,int z,long version,int level,int status){this(epoch,x,z,version,level,0,status);}
    }
    public record Member(int x,int z,long version,int level,long requestId,int rawLength) {
        public Member(int x,int z,long version,int level,int rawLength){this(x,z,version,level,0,rawLength);}
    }
    public record BatchFragment(int epoch,long transfer,boolean compressed,int rawLength,int totalLength,int offset,List<Member> members,byte[] bytes,int payloadOffset,int payloadLength) {
        public BatchFragment(int epoch,long transfer,boolean compressed,int rawLength,int totalLength,int offset,List<Member> members,byte[] bytes){this(epoch,transfer,compressed,rawLength,totalLength,offset,members,bytes,0,bytes.length);}
    }
    public record Receipt(int epoch, long transfer) {}
    public record Abort(int epoch,long transfer) {}
    public record Dirty(String dimension,int x, int z, long version, boolean vanilla) {}
    public record RevisionRequest(int epoch,int x,int z,long requestId) {}
    public record RevisionReply(int epoch,int x,int z,long requestId,long version) {}
    public record ConfigRequest(long id,boolean save,long revision,List<String> values) {}
    public record ConfigResult(long id,long revision,boolean success,String message,List<String> values) {}
    public record CacheStatsRequest() {}
    public record CacheStats(long bytes,long columns) {}
    public record RegionQuery(int epoch,long id,int x,int z) {}
    public record RegionSummary(int epoch,long id,int x,int z,long[] versions,byte[] masks) {}
    public record RegionCancel(int epoch,List<Long> ids) {}

    public static void register() {
        TRANSPORT.register(16,RevisionRequest.class,(m,b)->{b.writeInt(m.epoch);b.writeInt(m.x);b.writeInt(m.z);b.writeLong(m.requestId);},b->new RevisionRequest(b.readInt(),b.readInt(),b.readInt(),b.readLong()),(m,c)->{c.enqueueWork(()->RemoteServer.revision(c.sender(),m));},false);
        TRANSPORT.register(17,RevisionReply.class,(m,b)->{b.writeInt(m.epoch);b.writeInt(m.x);b.writeInt(m.z);b.writeLong(m.requestId);b.writeLong(m.version);},b->new RevisionReply(b.readInt(),b.readInt(),b.readInt(),b.readLong(),b.readLong()),(m,c)->c.enqueueWork(()->RemoteClient.revision(m)),true);
        TRANSPORT.register(15,RegionCancel.class,(m,b)->{b.writeInt(m.epoch);b.writeVarInt(m.ids.size());m.ids.forEach(b::writeLong);},b->{int epoch=b.readInt(),count=ColumnCodec.bounded(b.readVarInt(),0,MAX_REGION_QUERIES);var ids=new ArrayList<Long>();for(int i=0;i<count;i++)ids.add(b.readLong());return new RegionCancel(epoch,List.copyOf(ids));},(m,c)->{c.enqueueWork(()->RemoteServer.regionCancel(c.sender(),m));},false);
        TRANSPORT.register(13,RegionQuery.class,(m,b)->{b.writeInt(m.epoch);b.writeLong(m.id);b.writeInt(m.x);b.writeInt(m.z);},
                b->new RegionQuery(b.readInt(),b.readLong(),b.readInt(),b.readInt()),(m,c)->{c.enqueueWork(()->RemoteServer.regionQuery(c.sender(),m));},false);
        TRANSPORT.register(14,RegionSummary.class,Protocol::writeRegion,Protocol::readRegion,
                (m,c)->RemoteClient.regionSummary(m),true);
        TRANSPORT.register(10, Maintenance.class, (m,b)->b.writeBoolean(m.paused), b->new Maintenance(b.readBoolean()),
                (m,c)->RemoteClient.maintenance(m), true);
        TRANSPORT.register(0, Hello.class, (m,b) -> {
            b.writeUtf(m.world,70);b.writeUtf(m.dimension,256); b.writeVarInt(m.radius); b.writeInt(m.minY); b.writeInt(m.maxY);
            b.writeVarInt(m.bands.size()); m.bands.forEach(s -> b.writeUtf(s, 32));
        }, b -> {
            var id = b.readUtf(70);String dimension=b.readUtf(256); int radius = b.readVarInt(), min = b.readInt(), max = b.readInt();
            if(!id.matches("[A-Za-z0-9_-]{1,64}-[A-Za-z0-9_-]{5}"))throw new IllegalArgumentException("Invalid server map identity");
            int count = ColumnCodec.bounded(b.readVarInt(), 1, 32); var bands = new ArrayList<String>();
            for (int i = 0; i < count; i++) bands.add(b.readUtf(32)); return new Hello(id,dimension, radius, min, max, bands);
        }, (m,c) -> c.enqueueWork(() -> RemoteClient.hello(m)), true);
        TRANSPORT.register(1, Requests.class, Requests::write, Requests::read,
                (m,c) -> { long queued=DebugLog.start();c.enqueueWork(() -> {DebugLog.end(DebugLog.Metric.SERVER_REQUEST_CONTROL,queued);RemoteServer.requests(c.sender(),m);}); }, false);
        TRANSPORT.register(2, Fragment.class, Protocol::writeFragment, b -> new Fragment(b.readInt(),b.readLong(),b.readInt(),b.readInt(),b.readLong(),b.readUnsignedByte(),b.readLong(),b.readBoolean(),
                b.readInt(),b.readInt(),b.readInt(),b.readByteArray(FRAGMENT_BYTES)), (m,c) -> {
            // Queue only; decoding and applying happen in the bounded client worker.
            RemoteClient.fragment(m);
        }, true);
        TRANSPORT.register(3, Reply.class, (m,b) -> { b.writeInt(m.epoch); b.writeInt(m.x); b.writeInt(m.z); b.writeLong(m.version); b.writeByte(m.level); b.writeLong(m.requestId);b.writeByte(m.status); },
                b -> new Reply(b.readInt(),b.readInt(),b.readInt(),b.readLong(),b.readUnsignedByte(),b.readLong(),b.readUnsignedByte()),
                (m,c) -> RemoteClient.reply(m), true);
        TRANSPORT.register(4, Receipt.class, (m,b) -> { b.writeInt(m.epoch); b.writeLong(m.transfer); }, b -> new Receipt(b.readInt(),b.readLong()),
                (m,c) -> { long queued=DebugLog.start();c.enqueueWork(() -> {DebugLog.end(DebugLog.Metric.SERVER_RECEIPT_CONTROL,queued);RemoteServer.receipt(c.sender(),m);}); }, false);
        TRANSPORT.register(5, Dirty.class, (m,b) -> {b.writeUtf(m.dimension,256); b.writeInt(m.x); b.writeInt(m.z); b.writeLong(m.version); b.writeBoolean(m.vanilla); },
                b -> new Dirty(b.readUtf(256),b.readInt(),b.readInt(),b.readLong(),b.readBoolean()), (m,c) -> {
                    // Vanilla revision intent stays ordered with the following vanilla packet.
                    // The hook only invalidates snapshots and publishes work to the receive lane.
                    if(m.vanilla())c.enqueueWork(()->RemoteClient.dirty(m));else RemoteClient.dirty(m);
                }, true);
        TRANSPORT.register(6,Abort.class,(m,b)->{b.writeInt(m.epoch);b.writeLong(m.transfer);},b->new Abort(b.readInt(),b.readLong()),(m,c)->RemoteClient.abort(m),true);
        TRANSPORT.register(7,BatchFragment.class,Protocol::writeBatch,Protocol::readBatch,(m,c)->{
            RemoteClient.batchFragment(m);
        },true);
        TRANSPORT.register(8,ConfigRequest.class,Protocol::writeConfigRequest,Protocol::readConfigRequest,(m,c)->{
            c.enqueueWork(()->RemoteServer.configuration(c.sender(),m));
        },false);
        TRANSPORT.register(9,ConfigResult.class,(m,b)->{
            b.writeLong(m.id);b.writeLong(m.revision);b.writeBoolean(m.success);b.writeUtf(m.message,2048);writeSettings(b,m.values);
        },b->new ConfigResult(b.readLong(),b.readLong(),b.readBoolean(),b.readUtf(2048),readSettings(b)),
            (m,c)->{c.enqueueWork(()->dev.voxydistant.client.ServerConfigScreen.result(c.connection(),m));},true);
        TRANSPORT.register(11,CacheStatsRequest.class,(m,b)->{},b->new CacheStatsRequest(),(m,c)->{
            c.enqueueWork(()->RemoteServer.cacheStats(c.sender()));
        },false);
        TRANSPORT.register(12,CacheStats.class,(m,b)->{b.writeLong(m.bytes);b.writeLong(m.columns);},
                b->new CacheStats(b.readLong(),b.readLong()),
                (m,c)->{c.enqueueWork(()->RemoteClient.cacheStats(c.connection(),m));},true);
    }
    public static void writeFragment(Fragment m,FriendlyByteBuf b) {
            b.writeInt(m.epoch); b.writeLong(m.transfer); b.writeInt(m.x); b.writeInt(m.z); b.writeLong(m.version); b.writeByte(m.level);
            b.writeLong(m.requestId);b.writeBoolean(m.compressed); b.writeInt(m.rawLength); b.writeInt(m.totalLength); b.writeInt(m.offset); b.writeVarInt(m.payloadLength);b.writeBytes(m.bytes,m.payloadOffset,m.payloadLength);
    }
    public static void writeRegion(RegionSummary m,FriendlyByteBuf b){
        b.writeInt(m.epoch);b.writeLong(m.id);b.writeInt(m.x);b.writeInt(m.z);
        for(int i=0;i<1024;i++){b.writeLong(m.versions[i]);b.writeByte(m.masks[i]);}
    }
    public static RegionSummary readRegion(FriendlyByteBuf b){
        int epoch=b.readInt();long id=b.readLong();int x=b.readInt(),z=b.readInt();long[] versions=new long[1024];byte[] masks=new byte[1024];
        for(int i=0;i<1024;i++){versions[i]=b.readLong();masks[i]=(byte)ColumnCodec.bounded(b.readUnsignedByte(),0,31);}
        return new RegionSummary(epoch,id,x,z,versions,masks);
    }
    public static void writeConfigRequest(ConfigRequest m,FriendlyByteBuf b){b.writeLong(m.id);b.writeBoolean(m.save);b.writeLong(m.revision);writeSettings(b,m.values);}
    public static ConfigRequest readConfigRequest(FriendlyByteBuf b){return new ConfigRequest(b.readLong(),b.readBoolean(),b.readLong(),readSettings(b));}
    private static void writeSettings(FriendlyByteBuf b,List<String> values){b.writeVarInt(values.size());for(String value:values)b.writeUtf(value,1024);}
    private static List<String> readSettings(FriendlyByteBuf b){int size=ColumnCodec.bounded(b.readVarInt(),0,dev.voxydistant.config.ServerSettings.FIELDS.size());var values=new ArrayList<String>(size);for(int i=0;i<size;i++)values.add(b.readUtf(1024));return List.copyOf(values);}
    public static void writeBatch(BatchFragment m,FriendlyByteBuf b) {
        b.writeInt(m.epoch);b.writeLong(m.transfer);b.writeBoolean(m.compressed);b.writeInt(m.rawLength);b.writeInt(m.totalLength);b.writeInt(m.offset);
        if(m.offset==0){b.writeVarInt(m.members.size());for(Member c:m.members){b.writeInt(c.x);b.writeInt(c.z);b.writeLong(c.version);b.writeByte(c.level);b.writeLong(c.requestId);b.writeInt(c.rawLength);}}
        b.writeVarInt(m.payloadLength);b.writeBytes(m.bytes,m.payloadOffset,m.payloadLength);
    }
    public static BatchFragment readBatch(FriendlyByteBuf b) {
        int epoch=b.readInt();long transfer=b.readLong();boolean compressed=b.readBoolean();int raw=b.readInt(),total=b.readInt(),offset=b.readInt();
        List<Member> members=List.of();
        if(offset==0){
            var first=new Member[ColumnCodec.bounded(b.readVarInt(),1,128)];
            for(int i=0;i<first.length;i++)first[i]=new Member(b.readInt(),b.readInt(),b.readLong(),ColumnCodec.bounded(b.readUnsignedByte(),0,4),b.readLong(),ColumnCodec.bounded(b.readInt(),1,ColumnCodec.MAX_BYTES));
            members=Collections.unmodifiableList(Arrays.asList(first));
        }
        return new BatchFragment(epoch,transfer,compressed,raw,total,offset,members,b.readByteArray(FRAGMENT_BYTES));
    }
    public static boolean isRemotePresent(Connection connection) { return TRANSPORT.isRemotePresent(connection); }
    public static boolean hasClientChannel(ServerPlayer player) { return TRANSPORT.hasClientChannel(player); }
    public static void sendToServer(Object message) { TRANSPORT.sendToServer(message); }
    public static void send(ServerPlayer player, Object message) { TRANSPORT.send(player, message); }
    private Protocol() {}
}
