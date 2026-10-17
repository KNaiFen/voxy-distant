package dev.voxydistant.smoke;

import com.mojang.authlib.GameProfile;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.network.ByteBudget;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.server.RemoteServer;
import dev.voxydistant.server.ObjectSendArbiter.Lane;
import dev.voxydistant.server.objects.ObjectServer;
import dev.voxydistant.objects.ObjectPackets;
import dev.voxydistant.objects.TrackPackets;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.*;
import java.util.*;
import net.minecraft.network.*;
import net.minecraft.network.protocol.*;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/** Real production sender and budgets; synthetic queued payloads and virtual monotonic time. */
public final class SenderFairnessCheck {
    public static boolean active;
    public static long now;
    private static Object field(Object object,String name)throws ReflectiveOperationException {var f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object);}
    private static void set(Object object,String name,Object value)throws ReflectiveOperationException {var f=object.getClass().getDeclaredField(name);f.setAccessible(true);f.set(object,value);}
    private static final class Peer extends Connection {
        final EmbeddedChannel embedded=new EmbeddedChannel();
        final ServerPlayer player;
        long terrainBytes;
        Peer(MinecraftServer server,int id){super(PacketFlow.SERVERBOUND);player=new ServerPlayer(server,server.overworld(),new GameProfile(new UUID(440,id),"Sender"+id));player.setPos(0,100,0);player.connection=new ServerGamePacketListenerImpl(server,this,player);}
        @Override public io.netty.channel.Channel channel(){return embedded;}
        @Override public boolean isConnected(){return true;}
        @Override public void send(Packet<?> packet){capture(packet);}
        @Override public void send(Packet<?> packet,PacketSendListener listener){capture(packet);}
        private void capture(Packet<?> packet){if(packet instanceof ClientboundCustomPayloadPacket p){var b=new FriendlyByteBuf(p.getData().duplicate());if(b.readVarInt()==2)terrainBytes+=b.readableBytes();}}
    }
    @SuppressWarnings("unchecked") public static String run(MinecraftServer server)throws Exception {
        var instance=RemoteServer.class.getDeclaredField("instance");instance.setAccessible(true);var service=instance.get(null);
        if(service==null||field(service,"world")==null)return "{\"busy\":true}";
        var sessions=(Map<UUID,Object>)field(service,"players");if(!sessions.isEmpty())throw new AssertionError("fixture requires no real players");
        double previousRate=DistantConfig.TOTAL_MBPS.get();int previousPlayer=DistantConfig.PLAYER_KBPS.get();
        var peers=new ArrayList<Peer>();var states=new ArrayList<Object>();var result=new LinkedHashMap<String,Object>();
        var budgets=new ArrayList<ByteBudget>();var saved=new ArrayList<Object[]>();
        for(String name:List.of("totalBudget","objectBudget","objectShapeBudget")){var b=(ByteBudget)field(service,name);budgets.add(b);saved.add(new Object[]{field(b,"last"),field(b,"credit")});set(b,"last",0L);set(b,"credit",0d);}
        var sessionType=Class.forName("dev.voxydistant.server.RemoteServer$Session");var sessionCtor=sessionType.getDeclaredConstructor(ServerPlayer.class);sessionCtor.setAccessible(true);
        var transferType=Class.forName("dev.voxydistant.server.RemoteServer$Transfer");var transferCtor=transferType.getDeclaredConstructor(long.class,RemoteServer.Key.class,int.class,long.class,int.class,long.class,ColumnCodec.Encoded.class);transferCtor.setAccessible(true);
        var flush=RemoteServer.class.getDeclaredMethod("flushSends",long.class);flush.setAccessible(true);
        var cancel=RemoteServer.class.getDeclaredMethod("cancel",sessionType,List.class);cancel.setAccessible(true);
        long[][] sends=new long[2][3];int[][] last=new int[2][3],gaps=new int[2][3];long id=0;
        long start=System.nanoTime(),terrainStart=(long)field(service,"sentBytes");
        var cpu=java.lang.management.ManagementFactory.getThreadMXBean();
        var allocations=(com.sun.management.ThreadMXBean)cpu;long thread=Thread.currentThread().threadId();
        long wallStart=System.nanoTime(),cpuStart=cpu.getCurrentThreadCpuTime(),allocatedStart=allocations.getThreadAllocatedBytes(thread);long[] rounds=new long[1200];
        try {
            DistantConfig.TOTAL_MBPS.set(1d);DistantConfig.PLAYER_KBPS.set(64);now=start;active=true;
            for(int i=0;i<2;i++){var peer=new Peer(server,i+1);peers.add(peer);var s=sessionCtor.newInstance(peer.player);states.add(s);set(s,"epoch",1);set(s,"radius",96);set(s,"view",2);set(s,"advertisedCapacity",32<<20);sessions.put(peer.player.getUUID(),s);}
            for(int step=0;step<1200;step++){
                long roundStart=System.nanoTime();
                now+=50_000_000L;
                for(int i=0;i<2;i++){var s=states.get(i);var queue=(Deque<Object>)field(s,"send");if(queue.isEmpty()){
                    var data=new ColumnCodec.Encoded(false,1<<20,new byte[1<<20]);var key=new RemoteServer.Key(net.minecraft.world.level.Level.OVERWORLD,20+i,20);
                    queue.add(transferCtor.newInstance(++id,key,1,Long.MAX_VALUE,1,id,data));set(s,"sendOrder",null);set(s,"bytes",(long)data.bytes().length);
                }}
                flush.invoke(service,now);
                for(int i=0;i<2;i++){var peer=peers.get(i);
                    RemoteServer.beginObjectSend(peer.player);
                    Lane owner=RemoteServer.objectBulkLane(peer.player);
                    boolean track=owner==Lane.TRACK&&RemoteServer.tryTrackSend(peer.player,65536,0);
                    boolean train=owner==Lane.TRAIN&&RemoteServer.tryObjectShapeSend(peer.player,33024,0);
                    boolean pose=RemoteServer.tryObjectSend(peer.player,256,0);
                    if(owner!=Lane.TRACK)track=RemoteServer.tryTrackSend(peer.player,65536,0);
                    if(owner!=Lane.TRAIN)train=RemoteServer.tryObjectShapeSend(peer.player,33024,0);
                    if(track)RemoteServer.tryTrackSend(peer.player,65536,0,false);
                    if(train)RemoteServer.tryObjectShapeSend(peer.player,33024,0,false);
                    if(pose)RemoteServer.tryObjectSend(peer.player,256,0,false);
                    RemoteServer.endObjectSend(peer.player);
                    boolean[] accepted={track,train,pose};
                    for(int lane=0;lane<3;lane++)if(accepted[lane]){sends[i][lane]++;gaps[i][lane]=Math.max(gaps[i][lane],step-last[i][lane]);last[i][lane]=step;}
                    var s=states.get(i);var inflight=(Map<Long,Object>)field(s,"inflight");long reserved=(long)field(s,"reserved");
                    for(var it=inflight.values().iterator();it.hasNext();){var credit=it.next();if((long)field(credit,"submitted")!=0){reserved-=(long)field(credit,"reservation");it.remove();}}
                    set(s,"reserved",reserved);
                    long objects=sends[i][0]*65536+sends[i][1]*33024+sends[i][2]*256;
                    if((long)field(s,"sent")+objects>65536*.05+(now-start)/1e9*65536)throw new AssertionError("personal budget exceeded");
                }
                long shape=0,pose=0;for(var counts:sends){shape+=counts[0]*65536+counts[1]*33024;pose+=counts[2]*256;}
                double elapsed=(now-start)/1e9;
                if((long)field(service,"sentBytes")-terrainStart+shape+pose>6250+elapsed*125000)throw new AssertionError("total budget exceeded");
                if(shape>1562.5+elapsed*31250||pose>625+elapsed*12500)throw new AssertionError("object share exceeded");
                rounds[step]=System.nanoTime()-roundStart;
            }
            long wall=System.nanoTime()-wallStart,usedCpu=cpu.getCurrentThreadCpuTime()-cpuStart,allocated=allocations.getThreadAllocatedBytes(thread)-allocatedStart;Arrays.sort(rounds);
            result.put("probePerformance",Map.of("rounds",1200,"wallMillis",wall/1e6,"cpuMillis",usedCpu/1e6,"allocatedBytes",allocated,"roundP95Micros",rounds[1139]/1e3,"roundP99Micros",rounds[1187]/1e3));
            for(int i=0;i<2;i++){var p=peers.get(i);for(int lane=0;lane<3;lane++){gaps[i][lane]=Math.max(gaps[i][lane],1200-last[i][lane]);if(sends[i][lane]<2||gaps[i][lane]>400)throw new AssertionError("starved observer="+i+" lane="+lane+" count="+sends[i][lane]+" gap="+gaps[i][lane]);}if(p.terrainBytes==0)throw new AssertionError("terrain starvation");result.put("observer"+i,Map.of("terrainBytes",p.terrainBytes,"trackPackets",sends[i][0],"trainFragments",sends[i][1],"poses",sends[i][2],"maxGapSeconds",new double[]{gaps[i][0]*.05,gaps[i][1]*.05,gaps[i][2]*.05}));}
            var peer=peers.getFirst();peer.embedded.unsafe().outboundBuffer().setUserDefinedWritability(1,false);
            RemoteServer.beginObjectSend(peer.player);
            if(RemoteServer.tryObjectSend(peer.player,256,0))throw new AssertionError("unwritable object admission");
            RemoteServer.endObjectSend(peer.player);
            for(var p:peers)RemoteServer.clearObjectSends(p.player.getUUID());
            if(!RemoteServer.objectSendDiagnostics().get("bulkOwner").equals("none"))throw new AssertionError("cancelled owner retained");
            peer.embedded.unsafe().outboundBuffer().setUserDefinedWritability(1,true);now+=10_000_000_000L;
            RemoteServer.beginObjectSend(peer.player);boolean recovered=RemoteServer.tryObjectSend(peer.player,256,0);RemoteServer.endObjectSend(peer.player);
            if(!recovered)throw new AssertionError("writable recovery failed");result.put("writableRecovery",recovered);result.put("budgetAccounting",true);
            var s=states.getFirst();var queue=(Deque<?>)field(s,"send");int before=queue.size();
            if(before>0){var t=queue.getFirst();var key=(RemoteServer.Key)field(t,"key");cancel.invoke(service,s,List.of(new Protocol.Cancel(key.x(),key.z(),(long)field(t,"requestId"))));}
            result.put("cancelQueueBefore",before);result.put("cancelQueueAfter",queue.size());
            if(before!=1||!queue.isEmpty())throw new AssertionError("cancelled terrain remained queued");
            result.put("wrapperLifecycle",wrapperLifecycle(server,peers));
            result.put("virtualSeconds",60);result.put("productionSender",true);
            return new com.google.gson.Gson().toJson(result);
        } finally {active=false;sessions.clear();for(var p:peers){RemoteServer.clearObjectSends(p.player.getUUID());p.embedded.finishAndReleaseAll();}DistantConfig.TOTAL_MBPS.set(previousRate);DistantConfig.PLAYER_KBPS.set(previousPlayer);for(int i=0;i<budgets.size();i++){set(budgets.get(i),"last",saved.get(i)[0]);set(budgets.get(i),"credit",saved.get(i)[1]);}}
    }

    @SuppressWarnings("unchecked") private static Map<String,Object> wrapperLifecycle(MinecraftServer server,List<Peer> peers)throws Exception {
        var instance=ObjectServer.class.getDeclaredField("instance");instance.setAccessible(true);var objects=instance.get(null);
        var observers=(Map<UUID,Object>)field(objects,"observers");if(!observers.isEmpty())throw new AssertionError("fixture requires no real object observers");
        var type=Class.forName("dev.voxydistant.server.objects.ObjectServer$Observer");var constructor=type.getDeclaredConstructor(ServerPlayer.class,int.class);constructor.setAccessible(true);
        var observer=constructor.newInstance(peers.getFirst().player,1);set(observer,"reset",false);observers.put(peers.getFirst().player.getUUID(),observer);
        var send=ObjectServer.class.getDeclaredMethod("send",type);send.setAccessible(true);
        var reset=ObjectServer.class.getDeclaredMethod("resetObserver",type);reset.setAccessible(true);
        var replace=ObjectServer.class.getDeclaredMethod("replace",ServerPlayer.class);replace.setAccessible(true);
        int controls=(int)field(objects,"controlLeft"),sent=(int)field(objects,"sentControls"),epoch=(int)field(objects,"nextEpoch");
        try {
            for(var p:peers){RemoteServer.clearObjectSends(p.player.getUUID());RemoteServer.beginObjectSend(p.player);RemoteServer.tryTrackSend(p.player,65536,0,false);RemoteServer.endObjectSend(p.player);}
            var peer=peers.getFirst();peer.embedded.unsafe().outboundBuffer().setUserDefinedWritability(1,false);send.invoke(objects,observer);
            if(!RemoteServer.objectSendDiagnostics().get("bulkWaiting").equals(1))throw new AssertionError("unwritable wrapper retained request or cleared other peer");
            peer.embedded.unsafe().outboundBuffer().setUserDefinedWritability(1,true);RemoteServer.clearObjectSends(peers.get(1).player.getUUID());now+=10_000_000_000L;set(objects,"controlLeft",128);set(observer,"reset",true);send.invoke(objects,observer);
            if((boolean)field(observer,"reset"))throw new AssertionError("wrapper did not recover after writable");
            RemoteServer.beginObjectSend(peer.player);RemoteServer.tryTrackSend(peer.player,65536,0,false);RemoteServer.endObjectSend(peer.player);
            ObjectServer.subscribeTracks(peer.player,new TrackPackets.Subscription((int)field(observer,"epoch"),false,0,0,0));
            if(!RemoteServer.objectSendDiagnostics().get("bulkWaiting").equals(0))throw new AssertionError("track unsubscribe retained request");
            RemoteServer.beginObjectSend(peer.player);RemoteServer.tryObjectShapeSend(peer.player,65536,0,false);RemoteServer.endObjectSend(peer.player);
            ObjectServer.subscribe(peer.player,new ObjectPackets.Subscription((int)field(observer,"epoch"),false,0,1,0));
            if(!RemoteServer.objectSendDiagnostics().get("bulkWaiting").equals(0))throw new AssertionError("object unsubscribe retained request");
            RemoteServer.beginObjectSend(peer.player);RemoteServer.tryTrackSend(peer.player,65536,0,false);RemoteServer.endObjectSend(peer.player);reset.invoke(objects,observer);
            if(!RemoteServer.objectSendDiagnostics().get("bulkWaiting").equals(0))throw new AssertionError("reset retained request");
            RemoteServer.beginObjectSend(peer.player);RemoteServer.tryTrackSend(peer.player,65536,0,false);RemoteServer.endObjectSend(peer.player);replace.invoke(objects,peer.player);
            if(!RemoteServer.objectSendDiagnostics().get("bulkWaiting").equals(0))throw new AssertionError("connection replacement retained request");
            return Map.of("unwritableClearsOnlyAffectedPeer",true,"writableRecovery",true,"trackUnsubscribe",true,"objectUnsubscribe",true,"reset",true,"connectionReplacement",true);
        } finally {for(var p:peers){observers.remove(p.player.getUUID());RemoteServer.clearObjectSends(p.player.getUUID());p.embedded.unsafe().outboundBuffer().setUserDefinedWritability(1,true);}set(objects,"controlLeft",controls);set(objects,"sentControls",sent);set(objects,"nextEpoch",epoch);}
    }
}
