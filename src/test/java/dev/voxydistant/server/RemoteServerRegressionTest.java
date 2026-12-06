package dev.voxydistant.server;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.data.LodColumn;
import dev.voxydistant.data.LodDatabase;
import dev.voxydistant.movement.RequestShape;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.server.objects.StraightTrackSources;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.lang.reflect.Field;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import dev.voxydistant.objects.create.TrackData;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import sun.misc.Unsafe;
import com.electronwill.nightconfig.core.CommentedConfig;
import dev.voxydistant.config.DistantConfig;
//? if >=1.21.1 {
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.ModList;
//?} else {
/*import net.minecraftforge.fml.ModList;
*///?}
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;

import static org.junit.jupiter.api.Assertions.*;

class RemoteServerRegressionTest {
    private static Object priorMods;
    @BeforeAll static void bootstrap() throws Exception {
        priorMods=field(ModList.class,"INSTANCE").get(null);
        var setLoaded=ModList.class.getDeclaredMethod("setLoadedMods",List.class);setLoaded.setAccessible(true);
        setLoaded.invoke(ModList.of(List.of(),List.of()),List.of());
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot=field(net.minecraft.server.Bootstrap.class,"isBootstrapped");
        if(!boot.getBoolean(null)){
            //? if >=1.21.1 {
            LoadingModList.of(List.of(),List.of(),List.of(),List.of(),Map.of());
            //?}
            boot.setBoolean(null,true);
            net.minecraft.core.registries.BuiltInRegistries.bootStrap();
        }
    }
    @AfterAll static void restoreMods() throws Exception {field(ModList.class,"INSTANCE").set(null,priorMods);}
    private static final class Fixture implements AutoCloseable {
        final ThreadPoolExecutor pool=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(1));
        final MinecraftServer server;
        final RemoteServer service;
        final List<Object> sentPackets=new ArrayList<>();
        Fixture() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            server=allocate(DedicatedServer.class);
            field(MinecraftServer.class,"levels").set(server,Map.of());
            field(net.minecraft.util.thread.BlockableEventLoop.class,"pendingRunnables").set(server,new ConcurrentLinkedQueue<>());
            RemoteServer.packetSink=(p,m)->sentPackets.add(m);
            service=new RemoteServer(server,pool);
            field(RemoteServer.class,"instance").set(null,service);
        }
        ServerLevel withLevel(FakeChunkMap map) throws Exception {
            return withLevel(map,1);
        }
        ServerLevel withLevel(FakeChunkMap map,int sections) throws Exception {
            var level=allocate(ServerLevel.class);
            var source=allocate(ServerChunkCache.class);
            field(ServerChunkCache.class,"chunkMap").set(source,map);
            field(ServerLevel.class,"chunkSource").set(level,source);
            field(Level.class,"dimension").set(level,Level.OVERWORLD);
            var dimension=new net.minecraft.world.level.dimension.DimensionType(OptionalLong.empty(),true,false,false,true,1,true,false,
                    0,16*sections,16*sections,null,null,0,null);
            field(Level.class,"dimensionTypeRegistration").set(level,net.minecraft.core.Holder.direct(dimension));
            field(Level.class,"worldBorder").set(level,new net.minecraft.world.level.border.WorldBorder());
            field(MinecraftServer.class,"levels").set(server,Map.of(Level.OVERWORLD,level));
            return level;
        }
        public void close(){try{RemoteServer.stop(server,true);}finally{RemoteServer.packetSink=null;pool.shutdownNow();}}
    }
    private static java.lang.reflect.Method method(Class<?> type,String name,Class<?>... args)throws Exception{
        var method=type.getDeclaredMethod(name,args);method.setAccessible(true);return method;
    }
    private static final class LocalConnection extends net.minecraft.network.Connection {
        LocalConnection(){super(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);}
        @Override public void send(net.minecraft.network.protocol.Packet<?> packet){}
        @Override public void send(net.minecraft.network.protocol.Packet<?> packet,net.minecraft.network.PacketSendListener listener){}
    }
    private static final class LocalListener extends net.minecraft.server.network.ServerGamePacketListenerImpl {
        private LocalListener(MinecraftServer server,net.minecraft.network.Connection connection,ServerPlayer player){
            //? if >=1.21.1 {
            super(server,connection,player,null);
            //?} else {
            /*super(server,connection,player);
            *///?}
        }
        @Override public void send(net.minecraft.network.protocol.Packet<?> packet){}
    }
    @SuppressWarnings("unchecked")
    private static Object localSession(Fixture f,ServerLevel level,ChunkPos pos)throws Exception{
        var player=allocate(ServerPlayer.class);var entity=net.minecraft.world.entity.Entity.class;
        field(entity,"level").set(player,level);
        field(entity,"chunkPosition").set(player,pos);
        field(entity,"uuid").set(player,UUID.randomUUID());
        var listener=allocate(LocalListener.class);
        //? if >=1.21.1 {
        var owner=net.minecraft.server.network.ServerCommonPacketListenerImpl.class;
        //?} else {
        /*var owner=net.minecraft.server.network.ServerGamePacketListenerImpl.class;
        *///?}
        field(owner,"connection").set(listener,new LocalConnection());
        player.connection=listener;
        var type=Class.forName(RemoteServer.class.getName()+"$Session");
        var ctor=type.getDeclaredConstructor(ServerPlayer.class,int.class);ctor.setAccessible(true);
        var session=ctor.newInstance(player,0);
        field(type,"radius").setInt(session,128);
        field(type,"capacity").setInt(session,16<<20);
        ((Map<UUID,Object>)field(RemoteServer.class,"players").get(f.service)).put(player.getUUID(),session);
        return session;
    }
    private static void enqueueWant(Object session,Protocol.Want want)throws Exception{
        var type=session.getClass();long pos=ChunkPos.asLong(want.x(),want.z());
        ((PendingRequests)field(type,"pending").get(session)).put(pos,want);
        ((Map<Long,Long>)field(type,"latestRequestIds").get(session)).put(pos,want.requestId());
    }
    private static void store(LodDatabase db,RemoteServer.Key key,long version){
        store(db,key,version,31);
    }
    private static void store(LodDatabase db,RemoteServer.Key key,long version,int mask){
        long[][][] sections=new long[1][5][];
        for(int l=0;l<5;l++)sections[0][l]=new long[4096>>(3*l)];
        var column=new LodColumn(key.x(),key.z(),0,version,List.of(net.minecraft.world.level.block.Blocks.AIR.defaultBlockState()),
                List.of("minecraft:plains"),sections);
        assertTrue(db.storeColumn(key.key(1),LodDatabase.pack(ColumnCodec.encode(column,mask)),version,mask));
    }
    @Test void shapeUpdateUsesTranslationDirectionAndAmountThresholds(){
        var current=new RequestShape(0,0,0,0,1,0,.125,96,96);
        assertFalse(RemoteServer.shouldUpdateShape(null,null));
        assertTrue(RemoteServer.shouldUpdateShape(null,current));
        assertTrue(RemoteServer.shouldUpdateShape(current,null));
        double turn=Math.toRadians(9);
        assertFalse(RemoteServer.shouldUpdateShape(current,new RequestShape(0,0,1,1,Math.cos(turn),Math.sin(turn),.22,96,96)));
        assertTrue(RemoteServer.shouldUpdateShape(current,new RequestShape(0,0,0,2,1,0,.125,96,96)));
        turn=Math.toRadians(11);
        assertTrue(RemoteServer.shouldUpdateShape(current,new RequestShape(0,0,0,0,Math.cos(turn),Math.sin(turn),.125,96,96)));
        assertTrue(RemoteServer.shouldUpdateShape(current,new RequestShape(0,0,0,0,1,0,.225,96,96)));
        var stopped=RequestShape.circle(0,0,96);
        var slow=new RequestShape(0,0,0,0,1,0,.01,96,96);
        assertTrue(RemoteServer.shouldUpdateShape(stopped,slow));
        assertTrue(RemoteServer.shouldUpdateShape(slow,stopped));
    }
    @Test void acceptRetainsTheLastShapeAcrossFlightJitterUntilThresholdOrNewEpoch()throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            var s=localSession(f,f.withLevel(null),new ChunkPos(0,0));
            var player=(ServerPlayer)field(s.getClass(),"player").get(s);
            var playerList=allocate(net.minecraft.server.dedicated.DedicatedPlayerList.class);
            field(net.minecraft.server.players.PlayerList.class,"viewDistance").setInt(playerList,12);
            field(MinecraftServer.class,"playerList").set(f.server,playerList);
            var accept=method(RemoteServer.class,"accept",ServerPlayer.class,Protocol.Requests.class);
            var shape=field(s.getClass(),"shape");
            var initial=new RequestShape(0,0,0,0,1,0,.4,96,96);
            accept.invoke(f.service,player,new Protocol.Requests(1,96,10,0,1024,List.of(),List.of(),initial));
            assertSame(initial,shape.get(s));
            for(int i=1;i<=5;i++){
                var small=new RequestShape(0,0,i/3.0,0,1,0,.4,95,96);
                accept.invoke(f.service,player,new Protocol.Requests(1,95,8,i,1024+i,List.of(),List.of(),small));
                assertSame(initial,shape.get(s));
            }
            assertEquals(95,field(s.getClass(),"radius").getInt(s));
            assertEquals(8,field(s.getClass(),"view").getInt(s));
            assertEquals(5,field(s.getClass(),"bandwidth").getInt(s));
            assertEquals(1029,field(s.getClass(),"capacity").getInt(s));
            var shifted=new RequestShape(0,0,2,0,1,0,.4,95,96);
            accept.invoke(f.service,player,new Protocol.Requests(1,95,8,5,1029,List.of(),List.of(),shifted));
            assertSame(shifted,shape.get(s));
            var newEpoch=new RequestShape(0,0,2.1,0,1,0,.4,95,96);
            accept.invoke(f.service,player,new Protocol.Requests(2,95,8,5,1029,List.of(),List.of(),newEpoch));
            assertSame(newEpoch,shape.get(s));
        }finally{loadConfig(false);}
    }
    @Test void speculativeUnchangedRechecksMovedAndNewDemandsBeforeReadingOnce(@TempDir Path path)throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            var level=f.withLevel(null);
            var db=new LodDatabase(path,8L<<20);field(RemoteServer.class,"database").set(f.service,db);
            var key=new RemoteServer.Key(Level.OVERWORLD,40,0);store(db,key,10);
            var a=localSession(f,level,new ChunkPos(0,0));var b=localSession(f,level,new ChunkPos(40,0));
            var aPlayer=(ServerPlayer)field(a.getClass(),"player").get(a);
            field(RemoteServer.class,"cacheTokens").setDouble(f.service,10);
            var schedule=method(RemoteServer.class,"scheduleColumns",DistantConfig.Limits.class);
            var limits=new DistantConfig.Limits(1,8,20,1,1);
            enqueueWant(a,new Protocol.Want(40,0,10,1,11));
            assertEquals(true,schedule.invoke(f.service,limits));
            var speculative=pendingCompletion(f.service).remove();
            assertEquals(0,field(RemoteServer.class,"hits").getLong(f.service));
            field(net.minecraft.world.entity.Entity.class,"chunkPosition").set(aPlayer,new ChunkPos(40,0));
            enqueueWant(b,new Protocol.Want(40,0,0,5,12,3));
            schedule.invoke(f.service,limits);
            speculative.run();
            assertEquals(1,field(RemoteServer.class,"cacheActive").getInt(f.service));
            pendingCompletion(f.service).remove().run();
            assertEquals(1,field(RemoteServer.class,"hits").getLong(f.service));
            assertEquals(0,field(RemoteServer.class,"cacheActive").getInt(f.service));
            for(var session:List.of(a,b)){
                var ready=(Map<?,?>)field(session.getClass(),"ready").get(session);
                assertEquals(1,ready.size());
                var entry=ready.values().iterator().next();
                var member=(Protocol.Member)field(entry.getClass(),"member").get(entry);
                assertEquals(session==a?0:3,member.level());
            }
        }finally{loadConfig(false);}
    }
    @SuppressWarnings("unchecked")
    @Test void fullVanillaStampReusesCachedVersionUntilRealDirtySurvivesPruning(@TempDir Path path)throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            var level=f.withLevel(allocate(FakeChunkMap.class));
            var db=new LodDatabase(path,8L<<20);field(RemoteServer.class,"database").set(f.service,db);
            field(RemoteServer.class,"world").set(f.service,"test");
            field(RemoteServer.class,"versionLimit").setLong(f.service,1000);
            ((java.util.concurrent.atomic.AtomicLong)field(RemoteServer.class,"sequence").get(f.service)).set(100);
            var key=new RemoteServer.Key(Level.OVERWORLD,2,3);store(db,key,10);
            var s=localSession(f,level,new ChunkPos(0,0));var player=(ServerPlayer)field(s.getClass(),"player").get(s);
            var meta=field(RemoteServer.class,"regionMetaCache").get(f.service);
            var put=method(meta.getClass(),"put",RemoteServer.Key.class,long.class,int.class);
            put.invoke(meta,key,10L,31);
            var versions=(Map<RemoteServer.Key,Long>)field(RemoteServer.class,"versions").get(f.service);
            var dirty=(Map<RemoteServer.Key,Long>)field(RemoteServer.class,"dirty").get(f.service);
            var vanilla=(Map<Long,Long>)field(s.getClass(),"vanilla").get(s);
            RemoteServer.vanillaChunkSent(player,key.x(),key.z());
            assertEquals(10L,versions.get(key));assertEquals(10L,vanilla.get(key.pos()));assertTrue(dirty.isEmpty());
            assertEquals(List.of(new Protocol.Dirty("minecraft:overworld",2,3,10L,true)),f.sentPackets);
            method(RemoteServer.class,"recordDirty",RemoteServer.Key.class).invoke(f.service,key);
            long revision=dirty.get(key);assertTrue(revision>10);
            // Represent an already running directory read trying to publish the previous observation.
            put.invoke(meta,key,10L,31);put.invoke(meta,key,revision,31);
            assertEquals(0L,method(meta.getClass(),"fullVersion",RemoteServer.Key.class).invoke(meta,key));
            method(RemoteServer.class,"flushDirty").invoke(f.service);
            pendingCompletion(f.service).remove().run();
            assertEquals(revision,db.metadata(key.key(1)).invalid());
            assertEquals(new Protocol.Dirty("minecraft:overworld",2,3,revision,false),f.sentPackets.get(1));
            RemoteServer.chunkSaveHandoff(level,key.pos());
            method(RemoteServer.class,"pruneSavedUnloads").invoke(f.service);
            assertFalse(versions.containsKey(key));
            RemoteServer.vanillaChunkSent(player,key.x(),key.z());
            assertTrue(vanilla.get(key.pos())>revision);
            assertEquals(vanilla.get(key.pos()),dirty.get(key));
            assertEquals(new Protocol.Dirty("minecraft:overworld",2,3,vanilla.get(key.pos()),true),f.sentPackets.get(2));
        }finally{loadConfig(false);}
    }
    @Test void inFlightCacheObservationCannotRefillInvalidatedOrReopenedCache(@TempDir Path path)throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            var level=f.withLevel(null);
            var db=new LodDatabase(path,8L<<20);field(RemoteServer.class,"database").set(f.service,db);
            var s=localSession(f,level,new ChunkPos(0,0));
            var meta=field(RemoteServer.class,"regionMetaCache").get(f.service);
            var full=method(meta.getClass(),"fullVersion",RemoteServer.Key.class);
            var put=method(meta.getClass(),"put",RemoteServer.Key.class,long.class,int.class);
            var schedule=method(RemoteServer.class,"scheduleColumns",DistantConfig.Limits.class);
            var limits=new DistantConfig.Limits(1,1,20,1,1);
            field(RemoteServer.class,"cacheTokens").setDouble(f.service,10);
            var key=new RemoteServer.Key(Level.OVERWORLD,1,0);store(db,key,10);
            enqueueWant(s,new Protocol.Want(1,0,0,5,11));schedule.invoke(f.service,limits);
            var inFlight=pendingCompletion(f.service).remove();
            method(RemoteServer.class,"invalidateMeta",RemoteServer.Key.class,long.class).invoke(f.service,key,10L);
            inFlight.run();assertEquals(0L,full.invoke(meta,key));
            var other=new RemoteServer.Key(Level.OVERWORLD,33,0);store(db,other,20);put.invoke(meta,key,11L,31);
            enqueueWant(s,new Protocol.Want(33,0,0,5,12));schedule.invoke(f.service,limits);
            var oldGeneration=pendingCompletion(f.service).remove();
            method(RemoteServer.class,"resetRegionMeta").invoke(f.service);
            assertEquals(0L,full.invoke(meta,key));
            oldGeneration.run();assertEquals(0L,full.invoke(meta,other));
            assertEquals(0,field(RemoteServer.class,"cacheActive").getInt(f.service));
        }finally{loadConfig(false);}
    }
    @Test void speculativeUnchangedCannotRefillAnInvalidatedUncachedRegion(@TempDir Path path)throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            var s=localSession(f,f.withLevel(null),new ChunkPos(0,0));
            var db=new LodDatabase(path,8L<<20);field(RemoteServer.class,"database").set(f.service,db);
            var key=new RemoteServer.Key(Level.OVERWORLD,1,0);store(db,key,10);
            db.put(key.key(1),new byte[]{99}); // Proves the unchanged completion never reads the body.
            var meta=field(RemoteServer.class,"regionMetaCache").get(f.service);
            var full=method(meta.getClass(),"fullVersion",RemoteServer.Key.class);
            assertTrue(((Map<?,?>)field(meta.getClass(),"regions").get(meta)).isEmpty());
            field(RemoteServer.class,"cacheTokens").setDouble(f.service,10);
            enqueueWant(s,new Protocol.Want(1,0,10,0,11));
            assertEquals(true,method(RemoteServer.class,"scheduleColumns",DistantConfig.Limits.class)
                    .invoke(f.service,new DistantConfig.Limits(1,1,20,1,1)));
            var completion=pendingCompletion(f.service).remove();
            method(RemoteServer.class,"invalidateMeta",RemoteServer.Key.class,long.class).invoke(f.service,key,10L);
            completion.run();
            assertEquals(List.of(new Protocol.Reply(0,1,0,10,0,11,0)),f.sentPackets);
            assertEquals(0L,full.invoke(meta,key));
            assertEquals(1,field(RemoteServer.class,"hits").getLong(f.service));
            assertEquals(0,field(s.getClass(),"cacheReadBytes").getLong(s));
        }finally{loadConfig(false);}
    }
    @Test void extractedCacheHitReplaysMovedRequestButRepliesForMissingLevel(@TempDir Path path)throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            DistantConfig.DEBUG.set(true);
            var s=localSession(f,f.withLevel(null),new ChunkPos(0,0));var type=s.getClass();
            var player=(ServerPlayer)field(type,"player").get(s);
            var db=new LodDatabase(path,8L<<20);field(RemoteServer.class,"database").set(f.service,db);
            var schedule=method(RemoteServer.class,"scheduleColumns",DistantConfig.Limits.class);
            var limits=new DistantConfig.Limits(1,1,20,1,1);
            field(RemoteServer.class,"cacheTokens").setDouble(f.service,10);
            var key=new RemoteServer.Key(Level.OVERWORLD,40,0);store(db,key,10);
            var want=new Protocol.Want(40,0,0,5,11);
            enqueueWant(s,want);
            assertEquals(true,schedule.invoke(f.service,limits));
            var completion=pendingCompletion(f.service).remove();
            field(net.minecraft.world.entity.Entity.class,"chunkPosition").set(player,new ChunkPos(40,0));
            completion.run();
            assertTrue(f.sentPackets.isEmpty());
            assertSame(want,((PendingRequests)field(type,"pending").get(s)).get(key.pos()));
            assertEquals(11L,((Map<?,?>)field(type,"latestRequestIds").get(s)).get(key.pos()));
            assertEquals(1,field(RemoteServer.class,"hits").getLong(f.service));
            assertEquals(0,field(type,"cacheReadBytes").getLong(s));

            assertEquals(true,schedule.invoke(f.service,limits));
            pendingCompletion(f.service).remove().run();
            var ready=((Map<?,?>)field(type,"ready").get(s)).get(key.pos());
            var member=(Protocol.Member)field(ready.getClass(),"member").get(ready);
            assertEquals(0,member.level());
            assertEquals(11L,member.requestId());
            assertEquals(2,field(RemoteServer.class,"hits").getLong(f.service));

            var missing=new RemoteServer.Key(Level.OVERWORLD,41,0);store(db,missing,20,16);
            enqueueWant(s,new Protocol.Want(41,0,0,5,12));
            assertEquals(true,schedule.invoke(f.service,limits));
            pendingCompletion(f.service).remove().run();
            assertEquals(List.of(new Protocol.Reply(0,41,0,0,5,12,1)),f.sentPackets);
            assertEquals(Map.of("missing_level",1),field(type,"replyReasons").get(s));
            assertEquals(3,field(RemoteServer.class,"hits").getLong(f.service));
            assertEquals(0,field(type,"cacheReadBytes").getLong(s));
        }finally{loadConfig(false);}
    }
    @Test void extractedCacheHitReleasesReadBudgetBeforeReadyOrTransferCharge(@TempDir Path path)throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            DistantConfig.DEBUG.set(true);
            var level=f.withLevel(null);
            var db=new LodDatabase(path,8L<<20);field(RemoteServer.class,"database").set(f.service,db);
            var key=new RemoteServer.Key(Level.OVERWORLD,1,0);store(db,key,10);
            var stored=LodDatabase.unpack(db.get(key.key(1)));
            var schedule=method(RemoteServer.class,"scheduleColumns",DistantConfig.Limits.class);
            var limits=new DistantConfig.Limits(1,1,20,1,1);
            field(RemoteServer.class,"cacheTokens").setDouble(f.service,10);
            long sendLimit=DistantConfig.PLAYER_SEND_MIB.get()*1048576L;
            long hits=0;
            for(boolean batch:new boolean[]{false,true}){
                DistantConfig.MAX_BATCH_COLUMNS.set(batch?16:1);
                var data=ColumnCodec.extractLevels(stored,16,batch,DistantConfig.COMPRESSION_LEVEL.get()).encoding(4);
                long charge=batch?4L*(data.bytes().length+4)+1024:data.bytes().length;
                var s=localSession(f,level,new ChunkPos(0,0));var type=s.getClass();
                for(int over:new int[]{1,0}){
                    enqueueWant(s,new Protocol.Want(1,0,0,5,11-over,4));
                    assertEquals(true,schedule.invoke(f.service,limits));
                    var completion=pendingCompletion(f.service).remove();
                    assertTrue(field(type,"cacheReadBytes").getLong(s)>0);
                    field(type,"bytes").setLong(s,sendLimit-charge+over);
                    completion.run();
                    assertEquals(++hits,field(RemoteServer.class,"hits").getLong(f.service));
                    assertEquals(0,field(type,"cacheReadBytes").getLong(s));
                    assertEquals(0,field(RemoteServer.class,"cacheReadMemory").getLong(f.service));
                    var ready=(Map<?,?>)field(type,"ready").get(s);
                    var sends=(Queue<?>)field(type,"send").get(s);
                    if(over!=0){
                        assertEquals(List.of(new Protocol.Reply(0,1,0,0,5,10,1)),f.sentPackets);
                        assertEquals(Map.of("send_memory",1),field(type,"replyReasons").get(s));
                        assertTrue(ready.isEmpty()&&sends.isEmpty());
                        field(type,"bytes").setLong(s,0);
                        f.sentPackets.clear();
                    }else{
                        assertTrue(f.sentPackets.isEmpty());
                        assertEquals(sendLimit,field(type,"bytes").getLong(s));
                        if(batch){
                            assertEquals(1,ready.size());assertTrue(sends.isEmpty());
                            var entry=ready.get(key.pos());
                            var member=(Protocol.Member)field(entry.getClass(),"member").get(entry);
                            assertEquals(new Protocol.Member(1,0,10,4,11,data.rawLength()),member);
                            assertArrayEquals(data.bytes(),(byte[])field(entry.getClass(),"raw").get(entry));
                        }else{
                            assertTrue(ready.isEmpty());assertEquals(1,sends.size());
                            var transfer=sends.element();
                            assertEquals(11L,field(transfer.getClass(),"requestId").getLong(transfer));
                            assertEquals(4,field(transfer.getClass(),"level").getInt(transfer));
                            assertArrayEquals(data.bytes(),((ColumnCodec.Encoded)field(transfer.getClass(),"data").get(transfer)).bytes());
                        }
                        field(type,"bytes").setLong(s,charge);
                    }
                }
            }
        }finally{loadConfig(false);}
    }
    @Test void pumpSharesTickBudgetAndDrainsControlCompletionsWithoutDatabase()throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            var tick=field(MinecraftServer.class,"tickCount");
            var complete=method(RemoteServer.class,"complete",Runnable.class);
            var pump=method(RemoteServer.class,"pump");
            var serverTick=method(RemoteServer.class,"tick");
            var done=new ArrayList<Integer>();
            var used=field(RemoteServer.class,"budgetUsedNanos");
            complete.invoke(f.service,(Runnable)()->{
                done.add(1);
                try{used.setLong(f.service,2_000_000L);}catch(IllegalAccessException ex){throw new AssertionError(ex);}
            });
            complete.invoke(f.service,(Runnable)()->done.add(2));
            assertEquals(1,f.server.getPendingTasksCount());
            pump.invoke(f.service);assertEquals(List.of(1),done);
            int queued=f.server.getPendingTasksCount();
            complete.invoke(f.service,(Runnable)()->done.add(3));
            assertEquals(queued,f.server.getPendingTasksCount());
            pump.invoke(f.service);assertEquals(List.of(1),done);
            tick.setInt(f.server,1);
            field(RemoteServer.class,"reopening").setBoolean(f.service,true);
            serverTick.invoke(f.service);assertEquals(List.of(1,2,3),done);
            tick.setInt(f.server,2);
            field(RemoteServer.class,"reopening").setBoolean(f.service,false);
            complete.invoke(f.service,(Runnable)()->done.add(4));
            serverTick.invoke(f.service);assertEquals(List.of(1,2,3,4),done);
        }finally{loadConfig(false);}
    }
    @Test void batchDefersRankingUntilAgeFullnessOrCreditRequiresIt()throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            var level=f.withLevel(null);var s=localSession(f,level,new ChunkPos(0,0));
            var type=s.getClass();
            field(type,"active").setInt(s,1);
            field(RemoteServer.class,"ticks").setInt(f.service,1);
            var key=new RemoteServer.Key(Level.OVERWORLD,1,0);
            var readyType=Class.forName(RemoteServer.class.getName()+"$Ready");
            var ctor=readyType.getDeclaredConstructor(Protocol.Member.class,byte[].class,int.class,RemoteServer.Key.class);
            ctor.setAccessible(true);
            var entry=ctor.newInstance(new Protocol.Member(1,0,10,4,11,1),new byte[]{4},1,key);
            field(readyType,"distance").setLong(entry,-1);
            ((Map<Long,Object>)field(type,"ready").get(s)).put(key.pos(),entry);
            field(type,"bytes").setLong(s,1044);
            var flush=method(RemoteServer.class,"flushBatch",type);
            flush.invoke(f.service,s);assertEquals(-1,field(readyType,"distance").getLong(entry));
            assertFalse(field(type,"batching").getBoolean(s));
            field(RemoteServer.class,"ticks").setInt(f.service,2);
            flush.invoke(f.service,s);assertEquals(1,field(readyType,"distance").getLong(entry));
            assertTrue(field(type,"batching").getBoolean(s));
            pendingCompletion(f.service).remove().run();
        }finally{loadConfig(false);}
    }
    @Test void cancelledAndStaleCacheReadsReleaseSlotsWithoutReadingInvalidBody(@TempDir Path path)throws Exception{
        loadConfig(true);
        try(var f=new Fixture()){
            var level=f.withLevel(null);
            var db=new LodDatabase(path,8L<<20);field(RemoteServer.class,"database").set(f.service,db);
            var key=new RemoteServer.Key(Level.OVERWORLD,40,0);store(db,key,10);
            var s=localSession(f,level,new ChunkPos(0,0));
            var schedule=method(RemoteServer.class,"scheduleColumns",DistantConfig.Limits.class);
            var limits=new DistantConfig.Limits(1,1,20,1,1);
            field(RemoteServer.class,"cacheTokens").setDouble(f.service,10);
            enqueueWant(s,new Protocol.Want(40,0,10,1,11));
            schedule.invoke(f.service,limits);
            var speculative=pendingCompletion(f.service).remove();
            method(RemoteServer.class,"cancel",s.getClass(),List.class).invoke(f.service,s,List.of(new Protocol.Cancel(40,0,11)));
            speculative.run();
            assertEquals(0,field(RemoteServer.class,"cacheActive").getInt(f.service));
            db.put(key.key(1),new byte[]{99}); // A stale metadata hit must never parse this body.
            db.invalidationsAndMissing(Map.of(key.key(2),ByteBuffer.allocate(8).putLong(11).array()),List.of());
            enqueueWant(s,new Protocol.Want(40,0,0,5,12));
            schedule.invoke(f.service,limits);
            pendingCompletion(f.service).remove().run();
            assertEquals(1,field(RemoteServer.class,"misses").getLong(f.service));
            assertEquals(1,field(RemoteServer.class,"generationActive").getInt(f.service));
            assertEquals(0,field(RemoteServer.class,"cacheActive").getInt(f.service));
            var workMap=(Map<?,?>)field(RemoteServer.class,"work").get(f.service);
            var active=workMap.get(key);
            method(RemoteServer.class,"finish",active.getClass(),int.class).invoke(f.service,active,1);
            assertEquals(List.of(new Protocol.Reply(0,40,0,0,5,12,1)),f.sentPackets);
            assertFalse(((Map<?,?>)field(s.getClass(),"latestRequestIds").get(s)).containsKey(key.pos()));
        }finally{loadConfig(false);}
    }
    @Test void transientDiskFailureRetriesButMissingTrackIsUnavailable(@TempDir Path path) throws Exception {
        loadConfig(true);
        StraightTrackSources.reset();
        try(var f=new Fixture()){
            var map=allocate(FakeChunkMap.class);f.withLevel(map);
            field(RemoteServer.class,"database").set(f.service,new LodDatabase(path,8L<<20));
            ((AtomicBoolean)field(RemoteServer.class,"pumpQueued").get(f.service)).set(true);
            var process=RemoteServer.class.getDeclaredMethod("processTrackQuery");process.setAccessible(true);
            var demand=StraightTrackSources.class.getDeclaredMethod("demand",UUID.class,List.class);demand.setAccessible(true);
            var tick=StraightTrackSources.class.getDeclaredMethod("tick");tick.setAccessible(true);
            var key=new TrackData.ChunkKey(Level.OVERWORLD.location(),2,3);
            demand.invoke(null,UUID.randomUUID(),List.of(key));
            map.saved=CompletableFuture.failedFuture(new IllegalStateException("transient disk error"));
            tick.invoke(null);process.invoke(f.service);
            assertEquals(1,map.reads);
            assertEquals(0,StraightTrackSources.diagnostics().get("unavailable"));
            assertEquals(0L,RemoteServer.trackDiagnostics().get("readBytes"));

            map.saved=CompletableFuture.completedFuture(Optional.empty());
            tick.invoke(null);process.invoke(f.service);
            pendingCompletion(f.service).remove().run();
            assertEquals(2,map.reads);
            assertEquals(1,StraightTrackSources.diagnostics().get("unavailable"));
            assertEquals(0L,RemoteServer.trackDiagnostics().get("readBytes"));
        }finally{StraightTrackSources.reset();loadConfig(false);}
    }

    @Test void snapshotMemoryUsesTallestDimensionAndRoundsUpWholeMiB() throws Exception {
        try(var f=new Fixture()){
            var validate=RemoteServer.class.getDeclaredMethod("validateSendMemory",MinecraftServer.class,int.class,int.class,int.class);validate.setAccessible(true);
            var standard=f.withLevel(null,32);
            validate.invoke(null,f.server,8,8,4);
            var taller=f.withLevel(null,33);
            field(Level.class,"dimension").set(taller,Level.END);
            field(MinecraftServer.class,"levels").set(f.server,Map.of(Level.OVERWORLD,standard,Level.END,taller));
            var failure=assertThrows(java.lang.reflect.InvocationTargetException.class,()->validate.invoke(null,f.server,8,8,4));
            var invalid=assertInstanceOf(IllegalArgumentException.class,failure.getCause());
            assertTrue(invalid.getMessage().contains("minecraft:the_end"));
            assertTrue(invalid.getMessage().contains("5 MiB"));
            validate.invoke(null,f.server,8,8,5);
        }
    }

    @Test void failedDatabaseOpenAndSyncReleaseHandlesBeforeRecovery(@TempDir Path path) throws Exception {
        try(var storage=net.minecraft.world.level.storage.LevelStorageSource.createDefault(path).createAccess("world");
            var f=new Fixture()){
            field(MinecraftServer.class,"storageSource").set(f.server,storage);
            var dbPath=path.resolve("world/data/voxy-distant");
            var dbField=field(RemoteServer.class,"database");
            var reopen=RemoteServer.class.getDeclaredMethod("reopenDatabase",int.class);reopen.setAccessible(true);
            java.nio.file.Files.createDirectories(dbPath.getParent());
            java.nio.file.Files.createFile(dbPath);
            assertThrows(java.lang.reflect.InvocationTargetException.class,()->reopen.invoke(f.service,8));
            assertNull(dbField.get(f.service));
            java.nio.file.Files.delete(dbPath);

            var candidate=new LodDatabase(dbPath,8L<<20);
            var id=candidate.worldId();
            var nativeField=field(LodDatabase.class,"db");
            var nativeHandle=(org.rocksdb.RocksDB)nativeField.get(candidate);
            nativeField.set(candidate,new org.rocksdb.RocksDB(nativeHandle.getNativeHandle()){
                @Override public void flushWal(boolean sync) throws org.rocksdb.RocksDBException {
                    throw new org.rocksdb.RocksDBException("test WAL failure");
                }
                @Override public void close(){nativeHandle.close();}
            });
            var initialize=RemoteServer.class.getDeclaredMethod("initializeDatabase",LodDatabase.class,long.class);initialize.setAccessible(true);
            var failure=assertThrows(java.lang.reflect.InvocationTargetException.class,()->initialize.invoke(f.service,candidate,0L)).getCause();
            assertEquals("LOD WAL flush failed",failure.getMessage());
            assertEquals("LOD WAL flush failed",failure.getSuppressed()[0].getMessage());
            assertNull(dbField.get(f.service));

            reopen.invoke(f.service,8);
            assertEquals(id,((LodDatabase)dbField.get(f.service)).worldId());
            long reserved=field(RemoteServer.class,"versionLimit").getLong(f.service);
            reopen.invoke(f.service,8);
            assertTrue(field(RemoteServer.class,"versionLimit").getLong(f.service)>reserved);
        }
    }

    @SuppressWarnings("unchecked")
    @Test void singleCacheSlotAlternatesAcceptedReadsAndFallsBackWhenPreferredIsBlocked(@TempDir Path path) throws Exception {
        loadConfig(true);
        try(var f=new Fixture()){
            var level=f.withLevel(null);
            field(RemoteServer.class,"database").set(f.service,new LodDatabase(path,8L<<20));
            ((AtomicBoolean)field(RemoteServer.class,"pumpQueued").get(f.service)).set(true);
            field(RemoteServer.class,"cacheTokens").setDouble(f.service,10);
            field(RemoteServer.class,"generationActive").setInt(f.service,1);
            var player=allocate(ServerPlayer.class);
            var entity=net.minecraft.world.entity.Entity.class;
            var id=UUID.randomUUID();
            field(entity,"level").set(player,level);
            field(entity,"chunkPosition").set(player,new ChunkPos(0,0));
            field(entity,"uuid").set(player,id);
            var sessionType=Class.forName(RemoteServer.class.getName()+"$Session");
            var constructor=sessionType.getDeclaredConstructor(ServerPlayer.class,int.class);constructor.setAccessible(true);
            var session=constructor.newInstance(player,0);
            field(sessionType,"radius").setInt(session,64);
            field(sessionType,"capacity").setInt(session,1<<20);
            ((Map<UUID,Object>)field(RemoteServer.class,"players").get(f.service)).put(id,session);
            var pending=(PendingRequests)field(sessionType,"pending").get(session);
            var reading=field(sessionType,"directoryReading");
            var reserved=field(sessionType,"reserved");
            var cacheActive=field(RemoteServer.class,"cacheActive");
            var cacheTokens=field(RemoteServer.class,"cacheTokens");
            var schedule=RemoteServer.class.getDeclaredMethod("schedule",DistantConfig.Limits.class);schedule.setAccessible(true);
            var limits=new DistantConfig.Limits(1,1,20,1,1);

            pending.put(ChunkPos.asLong(1,0),new Protocol.Want(1,0,0,0,1));
            RemoteServer.regionQuery(player,new Protocol.RegionQuery(0,1,0,0));
            schedule.invoke(f.service,limits);
            assertFalse(reading.getBoolean(session));
            assertTrue(pending.isEmpty());
            pendingCompletion(f.service).remove().run();
            assertEquals(0,cacheActive.getInt(f.service),"a cache miss releases its slot in the metadata completion");

            pending.put(ChunkPos.asLong(2,0),new Protocol.Want(2,0,0,0,2));
            var entered=new CountDownLatch(1);var blocker=new CountDownLatch(1);
            Future<?> queued=null;
            try{
                f.pool.submit(()->{entered.countDown();blocker.await();return null;});
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                queued=f.pool.submit(()->{});
                reserved.setLong(session,1<<20);
                double tokens=cacheTokens.getDouble(f.service);
                schedule.invoke(f.service,limits);
                assertFalse(reading.getBoolean(session));
                assertEquals(0,cacheActive.getInt(f.service));
                assertEquals(tokens,cacheTokens.getDouble(f.service));
            }finally{blocker.countDown();}
            queued.get(5,TimeUnit.SECONDS);
            reserved.setLong(session,0);
            schedule.invoke(f.service,limits);
            assertTrue(reading.getBoolean(session),"rejection did not spend the directory turn");
            assertFalse(pending.isEmpty());
            pendingCompletion(f.service).remove().run();

            RemoteServer.regionQuery(player,new Protocol.RegionQuery(0,2,0,0));
            reserved.setLong(session,1<<20);
            schedule.invoke(f.service,limits);
            assertTrue(reading.getBoolean(session),"foreground credit block allows a directory read");
            assertFalse(pending.isEmpty());
            pendingCompletion(f.service).remove().run();

            RemoteServer.regionQuery(player,new Protocol.RegionQuery(0,3,0,0));
            reserved.setLong(session,0);
            schedule.invoke(f.service,limits);
            assertFalse(reading.getBoolean(session),"the next accepted turn still belongs to foreground");
            assertTrue(pending.isEmpty());
            pendingCompletion(f.service).remove().run();
            assertEquals(0,cacheActive.getInt(f.service),"a cache miss has no second worker turn");

            schedule.invoke(f.service,limits);
            assertTrue(reading.getBoolean(session));
            pendingCompletion(f.service).remove().run();

            pending.put(ChunkPos.asLong(1,0),new Protocol.Want(1,0,0,0,3));
            RemoteServer.regionQuery(player,new Protocol.RegionQuery(0,4,0,0));
            schedule.invoke(f.service,limits);
            assertTrue(pending.isEmpty(),"request was attached to the existing foreground work");
            assertTrue(reading.getBoolean(session),"attaching existing work did not consume the slot");
            pendingCompletion(f.service).remove().run();
        }finally{loadConfig(false);}
    }
    private static final class FakeChunkMap extends ChunkMap implements RemoteServer.ChunkSaveAccess {
        boolean owns;
        int reads;
        CompletableFuture<Optional<CompoundTag>> saved;
        private FakeChunkMap(){super(null,null,null,null,null,null,null,null,null,null,null,0,false);}
        @Override public boolean distant$ownsChunk(long pos){return owns;}
        @Override public CompletableFuture<Optional<CompoundTag>> read(ChunkPos pos){reads++;return saved;}
    }
    private static <T> T allocate(Class<T> type) throws Exception {
        return type.cast(((Unsafe)field(Unsafe.class,"theUnsafe").get(null)).allocateInstance(type));
    }
    private static Field field(Class<?> owner,String name) throws Exception {
        var field=owner.getDeclaredField(name);field.setAccessible(true);return field;
    }

    @Test void diskTrackChecksOwnershipAtAdmissionAndReadAndDeliveryAndRetriesAfterHandoff(@TempDir Path path) throws Exception {
        loadConfig(true);
        try(var f=new Fixture()){
            var map=allocate(FakeChunkMap.class);var level=f.withLevel(map);
            field(RemoteServer.class,"database").set(f.service,new LodDatabase(path,8L<<20));
            ((AtomicBoolean)field(RemoteServer.class,"pumpQueued").get(f.service)).set(true);
            var process=RemoteServer.class.getDeclaredMethod("processTrackQuery");process.setAccessible(true);
            var results=new ArrayList<RemoteServer.TrackRead>();
            var key=new TrackData.ChunkKey(Level.OVERWORLD.location(),2,3);
            map.owns=true;
            assertEquals(RemoteServer.TrackReadAdmission.DEFERRED,RemoteServer.readTrackChunk(key,results::add));

            map.owns=false;
            assertEquals(RemoteServer.TrackReadAdmission.ACCEPTED,RemoteServer.readTrackChunk(key,results::add));
            map.owns=true;process.invoke(f.service);
            assertEquals(0,map.reads);assertNull(results.getLast());

            map.owns=false;map.saved=CompletableFuture.completedFuture(Optional.empty());
            assertEquals(RemoteServer.TrackReadAdmission.ACCEPTED,RemoteServer.readTrackChunk(key,results::add));
            process.invoke(f.service);
            map.owns=true;
            pendingCompletion(f.service).remove().run();
            assertNull(results.getLast());assertEquals(1,map.reads);

            map.owns=false;map.saved=new CompletableFuture<>();
            assertEquals(RemoteServer.TrackReadAdmission.ACCEPTED,RemoteServer.readTrackChunk(key,results::add));
            process.invoke(f.service);
            RemoteServer.chunkSaveHandoff(level,ChunkPos.asLong(key.x(),key.z()));
            process.invoke(f.service);
            assertNull(results.getLast());assertEquals(3,results.size());assertTrue(map.saved.isCancelled());
            assertEquals(0L,RemoteServer.trackDiagnostics().get("readBytes"));
        }finally{loadConfig(false);}
    }

    @Test void falseSaveDoesNotSignalAndCleanUnloadWaitsForOwnerAndDirtyWrite() throws Exception {
        try(var f=new Fixture()){
            var map=allocate(FakeChunkMap.class);var level=f.withLevel(map);
            var mixin=new dev.voxydistant.compat.mixin.ServerChunkMapMixin(){};
            var saved=mixin.getClass().getSuperclass().getDeclaredMethod("distant$saved",
                    net.minecraft.world.level.chunk.ChunkAccess.class,CallbackInfoReturnable.class);
            saved.setAccessible(true);
            assertDoesNotThrow(()->saved.invoke(mixin,null,new CallbackInfoReturnable<>("save",false,false)));
            var versions=(Map<RemoteServer.Key,Long>)field(RemoteServer.class,"versions").get(f.service);
            var key=new RemoteServer.Key(Level.OVERWORLD,2,3);versions.put(key,11L);
            var prune=RemoteServer.class.getDeclaredMethod("pruneSavedUnloads");prune.setAccessible(true);
            var inflight=field(RemoteServer.class,"dirtyInFlight");
            RemoteServer.chunkSaveHandoff(level,key.pos());
            map.owns=true;prune.invoke(f.service);assertEquals(11L,versions.get(key));
            map.owns=false;inflight.set(f.service,new RemoteServer.DirtyBatch(Map.of(key,11L),List.of()));
            prune.invoke(f.service);assertEquals(11L,versions.get(key));
            inflight.set(f.service,null);prune.invoke(f.service);assertFalse(versions.containsKey(key));
        }
    }

    @Test void linkageFailureSettlesOnOwnerAndNestedRejectionCannotStrandOtherCompletions() throws Exception {
        try(var f=new Fixture()){
            ((AtomicBoolean)field(RemoteServer.class,"pumpQueued").get(f.service)).set(true);
            var submit=RemoteServer.class.getDeclaredMethod("submit",Runnable.class,java.util.function.Consumer.class,Runnable.class);
            submit.setAccessible(true);
            var completions=(Queue<Runnable>)field(RemoteServer.class,"completions").get(f.service);
            var failed=new ArrayList<Throwable>();var rejected=new AtomicBoolean();
            var error=new LinkageError("worker linkage");
            assertEquals(true,submit.invoke(f.service,(Runnable)()->{throw error;},
                    (java.util.function.Consumer<Throwable>)failed::add,(Runnable)()->fail("first submission should fit")));
            pendingCompletion(f.service);
            assertTrue(failed.isEmpty());assertEquals(1,completions.size());
            var entered=new CountDownLatch(1);var latch=new CountDownLatch(1);
            try{
                f.pool.submit(()->{entered.countDown();latch.await();return null;});
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                f.pool.submit(()->{});
                assertEquals(false,submit.invoke(f.service,(Runnable)()->fail("full queue should reject"),
                        (java.util.function.Consumer<Throwable>)failed::add,(Runnable)()->rejected.set(true)));
                assertTrue(rejected.get());
                completions.remove().run();
                assertEquals(List.of(error),failed);assertTrue(completions.isEmpty());
            }finally{latch.countDown();}
        }
    }
    @SuppressWarnings("unchecked")
    private static Queue<Runnable> pendingCompletion(RemoteServer service) throws Exception {
        var queue=(Queue<Runnable>)field(RemoteServer.class,"completions").get(service);
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(queue.isEmpty()&&System.nanoTime()-end<0)Thread.sleep(5);
        assertFalse(queue.isEmpty(),"worker did not publish a completion");
        return queue;
    }

    @Test void stoppedFallbackDrainsDatabaseBeforeCloseAndRestoresInterrupt(@TempDir Path path) throws Exception {
        try(var f=new Fixture()){
            var db=new LodDatabase(path,8L<<20);
            field(RemoteServer.class,"database").set(f.service,db);
            var entered=new CountDownLatch(1);var write=new CountDownLatch(1);
            var version=ByteBuffer.allocate(8).putLong(67).array();
            byte[] key=LodDatabase.key("minecraft:overworld",0,2);
            var writer=f.pool.submit(()->{entered.countDown();write.await();db.invalidationsAndMissing(Map.of(key,version),List.of());return null;});
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            var restored=new AtomicBoolean();
            var result=new FutureTask<>(()->{Thread.currentThread().interrupt();RemoteServer.stop(f.server,true);restored.set(Thread.currentThread().isInterrupted());return null;});
            var stopper=new Thread(result);stopper.start();
            try{
                assertThrows(TimeoutException.class,()->result.get(100,TimeUnit.MILLISECONDS));
                assertThrows(IllegalStateException.class,()->{try(var ignored=new LodDatabase(path,8L<<20)){}});
            }finally{write.countDown();}
            result.get(5,TimeUnit.SECONDS);writer.get(5,TimeUnit.SECONDS);
            assertTrue(restored.get());
            try(var reopened=new LodDatabase(path,8L<<20)){assertEquals(67,ByteBuffer.wrap(reopened.get(key)).getLong());}
        }
    }

    @Test void stoppingAndStoppedAreIdempotentAndOtherServerIsIgnored(@TempDir Path path) throws Exception {
        try(var f=new Fixture()){
            field(RemoteServer.class,"database").set(f.service,new LodDatabase(path,8L<<20));
            RemoteServer.stop(null,true);
            assertFalse(f.pool.isShutdown());
            RemoteServer.stop(f.server,false);
            RemoteServer.stop(f.server,true);
            assertTrue(f.pool.isTerminated());
            try(var ignored=new LodDatabase(path,8L<<20)){}
        }
    }

    @Test void fullQueueRollsBackDirtyAndMissingChecks() throws Exception {
        try(var f=new Fixture()){
            var entered=new CountDownLatch(1);var blocker=new CountDownLatch(1);
            try {
                f.pool.submit(()->{entered.countDown();blocker.await();return null;});
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                f.pool.submit(()->{});
                loadConfig(true);
                var dirty=field(RemoteServer.class,"dirty");var checks=field(RemoteServer.class,"missingChecks");
                var key=new RemoteServer.Key(Level.OVERWORLD,2,3);
                var check=new RemoteServer.Key(Level.OVERWORLD,3,4);
                ((Map<RemoteServer.Key,Long>)dirty.get(f.service)).put(key,57L);
                ((Set<RemoteServer.Key>)checks.get(f.service)).add(check);
                var flush=RemoteServer.class.getDeclaredMethod("flushDirty");flush.setAccessible(true);flush.invoke(f.service);
                assertEquals(Map.of(key,57L),dirty.get(f.service));assertEquals(Set.of(check),checks.get(f.service));
                assertNull(field(RemoteServer.class,"dirtyInFlight").get(f.service));
                assertEquals(0,((java.util.concurrent.atomic.AtomicLong)field(RemoteServer.class,"dirtyWrites").get(f.service)).get());
            } finally {blocker.countDown();loadConfig(false);}
        }
    }

    @Test void importIoWaitIsCancellableAndStoppedFallbackDoesNotNeedVanillaTick() throws Exception {
        for(boolean shutdown:List.of(false,true))try(var f=new Fixture()){
            var type=Class.forName(RemoteServer.class.getName()+"$MaintenanceType");
            var taskType=Class.forName(RemoteServer.class.getName()+"$MaintenanceTask");
            var ctor=taskType.getDeclaredConstructor(type,boolean.class);ctor.setAccessible(true);
            var task=ctor.newInstance(type.getEnumConstants()[1],false);
            field(RemoteServer.class,"maintenance").set(f.service,task);
            var vanilla=new CompletableFuture<Void>();var waiting=new CountDownLatch(1);
            var await=RemoteServer.class.getDeclaredMethod("awaitImportIo",taskType,java.util.function.Supplier.class);
            await.setAccessible(true);
            var result=f.pool.submit(()->{
                var error=assertThrows(java.lang.reflect.InvocationTargetException.class,()->await.invoke(f.service,task,
                        (java.util.function.Supplier<CompletableFuture<Void>>)()->{waiting.countDown();return vanilla;}));
                assertInstanceOf(CancellationException.class,error.getCause());
                return null;
            });
            assertTrue(waiting.await(5,TimeUnit.SECONDS));
            if(shutdown)RemoteServer.stop(f.server,true);
            else field(taskType,"cancelled").setBoolean(task,true);
            result.get(5,TimeUnit.SECONDS);
            assertTrue(vanilla.isCancelled());
        }
    }
    private static void loadConfig(boolean load) throws Exception {
        var config=CommentedConfig.inMemory();
        //? if >=1.21.1 {
        DistantConfig.SPEC.correct(config);
        var ctor=Class.forName("net.neoforged.fml.config.LoadedConfig").getDeclaredConstructor(CommentedConfig.class,Path.class,ModConfig.class);
        ctor.setAccessible(true);
        DistantConfig.SPEC.acceptConfig(load?(IConfigSpec.ILoadedConfig)ctor.newInstance(config,null,null):null);
        //?} else {
        /*DistantConfig.SPEC.setConfig(load?config:null);
        *///?}
    }
    @Test void regionDistanceRejectsFarCoordinatesBeforeSquaring() {
        assertFalse(RemoteServer.withinRadius(1L << 32, 0, 2048));
        assertFalse(RemoteServer.withinRadius(1L << 36, -(1L << 36), 2048));
        assertTrue(RemoteServer.withinRadius(3, 4, 5));
        assertFalse(RemoteServer.withinRadius(4, 4, 5));
    }

    @Test void finalInvalidationsKeepHighestRevisionAndUnconfirmedMissingChecks(@TempDir Path path) {
        var updated = new RemoteServer.Key(Level.OVERWORLD, 0, 0);
        var unconfirmed = new RemoteServer.Key(Level.OVERWORLD, 1, 0);
        var missing = new RemoteServer.Key(Level.OVERWORLD, 2, 0);
        var dirty = new LinkedHashMap<>(Map.of(updated, 12L));
        var checks = new LinkedHashSet<RemoteServer.Key>();
        var inFlight = new RemoteServer.DirtyBatch(Map.of(updated, 10L, unconfirmed, 11L), List.of(unconfirmed, missing));
        inFlight.mergeInto(dirty, checks);
        try (var db = new LodDatabase(path, 8L << 20)) {
            new RemoteServer.DirtyBatch(dirty, List.copyOf(checks)).write(db);
        }
        try (var db = new LodDatabase(path, 8L << 20)) {
            assertEquals(12, ByteBuffer.wrap(db.get(updated.key(2))).getLong());
            assertEquals(12, ByteBuffer.wrap(db.pendingValue(updated.key(3))).getLong());
            assertEquals(11, ByteBuffer.wrap(db.pendingValue(unconfirmed.key(3))).getLong());
            assertNull(db.pendingValue(unconfirmed.key(4)));
            assertNotNull(db.pendingValue(missing.key(4)));
        }
    }

    @Test void terrainSubmissionFollowsChannelWritability() {
        var channel = new EmbeddedChannel();
        try {
            assertTrue(RemoteServer.terrainWritable(null));
            assertTrue(RemoteServer.terrainWritable(channel));
            channel.unsafe().outboundBuffer().setUserDefinedWritability(1, false);
            assertFalse(RemoteServer.terrainWritable(channel));
            channel.unsafe().outboundBuffer().setUserDefinedWritability(1, true);
            assertTrue(RemoteServer.terrainWritable(channel));
        } finally { channel.finishAndReleaseAll(); }
    }

    @Test void replacedDimensionSessionRejectsPreviousEpochs() {
        assertFalse(RemoteServer.acceptEpoch(2, 0, 2));
        assertFalse(RemoteServer.acceptEpoch(1, 0, 2));
        assertTrue(RemoteServer.acceptEpoch(3, 0, 2));
        assertTrue(RemoteServer.acceptEpoch(3, 3, 2));
        assertFalse(RemoteServer.acceptEpoch(2, 3, 2));
        assertTrue(RemoteServer.acceptEpoch(1, 0, 0));
    }

    private static final class FakeChunkCache extends ServerChunkCache {
        int lookups;
        private FakeChunkCache(){super(null,null,null,null,null,null,0,0,false,null,null,null);}
        @Override public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int x,int z){lookups++;return null;}
    }
    @Test void priorityStateSkipsIdleForegroundScanAndResumesWhenNeeded() throws Exception {
        PriorityState.clear();
        try(var f=new Fixture()){
            var level=f.withLevel(null);
            var cache=allocate(FakeChunkCache.class);
            field(ServerLevel.class,"chunkSource").set(level,cache);
            field(ServerLevel.class,"server").set(level,f.server);
            var player=allocate(ServerPlayer.class);
            field(net.minecraft.world.entity.Entity.class,"level").set(player,level);
            field(net.minecraft.world.entity.Entity.class,"chunkPosition").set(player,new ChunkPos(0,0));
            var list=List.of(player);
            field(ServerLevel.class,"players").set(level,list);
            var playerList=allocate(net.minecraft.server.dedicated.DedicatedPlayerList.class);
            field(net.minecraft.server.players.PlayerList.class,"viewDistance").setInt(playerList,2);
            field(net.minecraft.server.players.PlayerList.class,"players").set(playerList,list);
            field(net.minecraft.server.players.PlayerList.class,"playersView").set(playerList,list);
            field(MinecraftServer.class,"playerList").set(f.server,playerList);
            PriorityState.Context[] attached=new PriorityState.Context[1];
            PriorityState.attach(level,c->attached[0]=c);
            var context=attached[0];
            assertFalse(PriorityState.hasExtra());

            // Idle: skip scan and avoid view publication even when player moves.
            PriorityState.tick(f.server,false);
            assertEquals(0,cache.lookups);
            assertEquals(0,PriorityState.foregroundPending());
            assertEquals(0L,context.view.revision());
            field(net.minecraft.world.entity.Entity.class,"chunkPosition").set(player,new ChunkPos(3,4));
            PriorityState.tick(f.server,false);
            assertEquals(0,cache.lookups);
            assertEquals(0L,context.view.revision());

            // Active scan without extra tickets scans chunks but suppresses unnecessary view publishes.
            PriorityState.tick(f.server,true);
            assertTrue(cache.lookups>0);
            assertTrue(PriorityState.foregroundPending()>0);
            assertEquals(0L,context.view.revision());
            field(net.minecraft.world.entity.Entity.class,"chunkPosition").set(player,new ChunkPos(5,6));
            PriorityState.tick(f.server,true);
            assertEquals(0L,context.view.revision());

            // Adding an extra ticket refreshes player positions and publishes; movement now publishes too.
            PriorityState.add(level,new ChunkPos(20,20));
            assertTrue(PriorityState.hasExtra());
            long revAfterAdd=context.view.revision();
            assertTrue(revAfterAdd>0);
            assertEquals(1,context.view.foreground().size());
            assertEquals(5,context.view.foreground().getFirst().x());
            assertEquals(6,context.view.foreground().getFirst().z());
            field(net.minecraft.world.entity.Entity.class,"chunkPosition").set(player,new ChunkPos(7,8));
            PriorityState.tick(f.server,true);
            assertTrue(context.view.revision()>revAfterAdd);

            // Returning to idle clears pending state and stops scanning.
            PriorityState.remove(level,new ChunkPos(20,20));
            assertFalse(PriorityState.hasExtra());
            int lookupsBeforeIdle=cache.lookups;
            PriorityState.tick(f.server,false);
            assertEquals(0,PriorityState.foregroundPending());
            assertEquals(lookupsBeforeIdle,cache.lookups);
        }finally{PriorityState.clear();}
    }

    @SuppressWarnings("unchecked")
    @Test void lightStorageFilterSuppressesLoadNotificationsButKeepsRealAndSkyFillChanges() throws Exception {
        try(var f=new Fixture()){
            var level=f.withLevel(null);
            var lightChanges=(Set<RemoteServer.Key>)field(RemoteServer.class,"lightChanges").get(f.service);
            var tracker=new dev.voxydistant.compat.LightStorageChanges.Tracker();
            var serverLight=new dev.voxydistant.compat.mixin.ServerLightMixin(){};
            field(dev.voxydistant.compat.mixin.ServerLightMixin.class,"level").set(serverLight,level);
            var onLight=method(dev.voxydistant.compat.mixin.ServerLightMixin.class,"distant$light",
                    net.minecraft.world.level.LightLayer.class,net.minecraft.core.SectionPos.class,
                    org.spongepowered.asm.mixin.injection.callback.CallbackInfo.class);
            var ci=new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("test",false);
            var observedTag=new net.minecraft.core.SectionPos[1];
            java.util.function.BiConsumer<net.minecraft.world.level.LightLayer,net.minecraft.core.SectionPos> dispatch=(layer,section)->{
                boolean load=tracker.isLoadNotification(true,section);
                if(load)dev.voxydistant.compat.LightStorageChanges.LOAD_NOTIFICATION.set(section);
                try{
                    observedTag[0]=dev.voxydistant.compat.LightStorageChanges.LOAD_NOTIFICATION.get();
                    onLight.invoke(serverLight,layer,section,ci);
                }catch(Exception ex){throw new AssertionError(ex);}
                finally{if(load)dev.voxydistant.compat.LightStorageChanges.LOAD_NOTIFICATION.set(null);}
            };

            // A: Untouched section during swapSectionMap is tagged as a load notification and suppressed.
            var loadPos=net.minecraft.core.SectionPos.of(4,1,5);
            dispatch.accept(net.minecraft.world.level.LightLayer.SKY,loadPos);
            assertSame(loadPos,observedTag[0]);
            assertNull(dev.voxydistant.compat.LightStorageChanges.LOAD_NOTIFICATION.get());
            assertTrue(lightChanges.isEmpty());

            // B: Non-server light storage is never treated as a server load notification.
            assertFalse(tracker.isLoadNotification(false,loadPos));

            // C: Real light value change marks the section and its border neighbors; clear resets afterward.
            long borderBlock=net.minecraft.core.BlockPos.asLong(4*16,1*16,5*16);
            tracker.recordBlock(borderBlock);
            var neighborPos=net.minecraft.core.SectionPos.of(3,1,5);
            dispatch.accept(net.minecraft.world.level.LightLayer.BLOCK,loadPos);
            assertNull(observedTag[0]);
            dispatch.accept(net.minecraft.world.level.LightLayer.BLOCK,neighborPos);
            assertNull(observedTag[0]);
            assertTrue(lightChanges.contains(new RemoteServer.Key(Level.OVERWORLD,4,5)));
            assertTrue(lightChanges.contains(new RemoteServer.Key(Level.OVERWORLD,3,5)));
            tracker.clear();
            lightChanges.clear();
            dispatch.accept(net.minecraft.world.level.LightLayer.BLOCK,loadPos);
            assertSame(loadPos,observedTag[0]);
            assertTrue(lightChanges.isEmpty());

            // D: SkyLightEngine.setLightEnabled DataLayer.fill(15) path via recordSection marks section + neighbors.
            var fillPos=net.minecraft.core.SectionPos.of(10,2,11);
            var fillNeighbor=net.minecraft.core.SectionPos.of(11,2,11);
            tracker.recordSection(fillPos.asLong());
            dispatch.accept(net.minecraft.world.level.LightLayer.SKY,fillPos);
            assertNull(observedTag[0]);
            dispatch.accept(net.minecraft.world.level.LightLayer.SKY,fillNeighbor);
            assertNull(observedTag[0]);
            assertTrue(lightChanges.contains(new RemoteServer.Key(Level.OVERWORLD,10,11)));
            assertTrue(lightChanges.contains(new RemoteServer.Key(Level.OVERWORLD,11,11)));
            tracker.clear();
            lightChanges.clear();

            // E: Direct/third-party onLightUpdate without swapSectionMap still marks dirty (fail-safe).
            var directPos=net.minecraft.core.SectionPos.of(20,0,21);
            onLight.invoke(serverLight,net.minecraft.world.level.LightLayer.BLOCK,directPos,ci);
            assertTrue(lightChanges.contains(new RemoteServer.Key(Level.OVERWORLD,20,21)));
        }finally{dev.voxydistant.compat.LightStorageChanges.LOAD_NOTIFICATION.remove();}
    }

    @SuppressWarnings("unchecked")
    @Test void vanillaSendMixinUnwrapsBundlePacketsAndRegionWarmingRespectsInvalidation(@TempDir Path path) throws Exception {
        loadConfig(true);
        try(var f=new Fixture()){
            var level=f.withLevel(null);
            var db=new LodDatabase(path,8L<<20);field(RemoteServer.class,"database").set(f.service,db);
            field(RemoteServer.class,"world").set(f.service,"test");
            field(RemoteServer.class,"versionLimit").setLong(f.service,1000);
            var cleanKey=new RemoteServer.Key(Level.OVERWORLD,2,3);
            var dirtyKey=new RemoteServer.Key(Level.OVERWORLD,4,5);
            store(db,cleanKey,10);store(db,dirtyKey,10);
            var warm=method(RemoteServer.class,"warmRegion",ServerLevel.class,net.minecraft.resources.ResourceKey.class,int.class,int.class);
            warm.invoke(f.service,level,Level.OVERWORLD,0,0);
            var completion=pendingCompletion(f.service).remove();
            // Simulate a live edit to dirtyKey while region warming is in flight.
            method(RemoteServer.class,"invalidateMeta",RemoteServer.Key.class,long.class).invoke(f.service,dirtyKey,25L);
            completion.run();
            var meta=field(RemoteServer.class,"regionMetaCache").get(f.service);
            var full=method(meta.getClass(),"fullVersion",RemoteServer.Key.class);
            assertEquals(10L,full.invoke(meta,cleanKey));
            assertEquals(0L,full.invoke(meta,dirtyKey));

            // Verify BundlePacket wrapping (NeoForge LevelChunkAuxiliaryLightManager.sendLightDataTo) is unwrapped.
            var s=localSession(f,level,new ChunkPos(0,0));
            var player=(ServerPlayer)field(s.getClass(),"player").get(s);
            var chunkPacket=allocate(net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket.class);
            field(net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket.class,"x").setInt(chunkPacket,2);
            field(net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket.class,"z").setInt(chunkPacket,3);
            var bundle=new net.minecraft.network.protocol.game.ClientboundBundlePacket(List.of(chunkPacket));
            var stamp=method(dev.voxydistant.compat.mixin.VanillaSendMixin.class,"distant$stampPacket",ServerPlayer.class,net.minecraft.network.protocol.Packet.class);
            stamp.invoke(null,player,bundle);
            var vanilla=(Map<Long,Long>)field(s.getClass(),"vanilla").get(s);
            var dirty=(Map<RemoteServer.Key,Long>)field(RemoteServer.class,"dirty").get(f.service);
            assertEquals(10L,vanilla.get(cleanKey.pos()));
            assertTrue(dirty.isEmpty());
            assertEquals(List.of(new Protocol.Dirty("minecraft:overworld",2,3,10L,true)),f.sentPackets);
        }finally{loadConfig(false);}
    }

    @Test void highClientViewDistanceClampsToServerViewDistance() {
        assertEquals(10, RemoteServer.acceptView(109, 10));
        assertEquals(10, RemoteServer.acceptView(Integer.MAX_VALUE, 10));
        assertEquals(8, RemoteServer.acceptView(8, 10));
        assertEquals(0, RemoteServer.acceptView(0, 10));
        assertThrows(IllegalArgumentException.class, () -> RemoteServer.acceptView(-1, 10));
    }
}
