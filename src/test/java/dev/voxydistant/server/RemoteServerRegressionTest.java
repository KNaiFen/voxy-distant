package dev.voxydistant.server;

import dev.voxydistant.data.LodDatabase;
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
        Fixture() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            server=allocate(DedicatedServer.class);
            field(MinecraftServer.class,"levels").set(server,Map.of());
            service=new RemoteServer(server,pool);
            field(RemoteServer.class,"instance").set(null,service);
        }
        ServerLevel withLevel(FakeChunkMap map) throws Exception {
            var level=allocate(ServerLevel.class);
            var source=allocate(ServerChunkCache.class);
            field(ServerChunkCache.class,"chunkMap").set(source,map);
            field(ServerLevel.class,"chunkSource").set(level,source);
            field(Level.class,"dimension").set(level,Level.OVERWORLD);
            var dimension=new net.minecraft.world.level.dimension.DimensionType(OptionalLong.empty(),true,false,false,true,1,true,false,
                    0,16,16,null,null,0,null);
            field(Level.class,"dimensionTypeRegistration").set(level,net.minecraft.core.Holder.direct(dimension));
            field(MinecraftServer.class,"levels").set(server,Map.of(Level.OVERWORLD,level));
            return level;
        }
        public void close(){try{RemoteServer.stop(server,true);}finally{pool.shutdownNow();}}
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
            var latch=new CountDownLatch(1);
            f.pool.submit(()->{latch.await();return null;});f.pool.submit(()->{});
            try{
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
            var blocker=new CountDownLatch(1);
            f.pool.submit(()->{blocker.await();return null;});f.pool.submit(()->{});
            try {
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

    @Test void highClientViewDistanceClampsToServerViewDistance() {
        assertEquals(10, RemoteServer.acceptView(109, 10));
        assertEquals(10, RemoteServer.acceptView(Integer.MAX_VALUE, 10));
        assertEquals(8, RemoteServer.acceptView(8, 10));
        assertEquals(0, RemoteServer.acceptView(0, 10));
        assertThrows(IllegalArgumentException.class, () -> RemoteServer.acceptView(-1, 10));
    }
}
