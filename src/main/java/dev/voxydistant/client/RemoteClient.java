package dev.voxydistant.client;

import me.cortex.voxy.common.world.remote.CoverageStore;

import com.mojang.logging.LogUtils;
import dev.voxydistant.DebugLog;
import static dev.voxydistant.DebugLog.Metric.*;
import dev.voxydistant.compat.*;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.config.*;
import dev.voxydistant.data.*;
import dev.voxydistant.generation.*;
import dev.voxydistant.network.Protocol;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import me.cortex.voxy.client.VoxyClientInstance;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.*;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.nio.file.Files;
import java.io.IOException;
import java.io.UncheckedIOException;

/** One background lane owns reception and requests; main-thread hooks only publish intent and capture vanilla data. */
public final class RemoteClient {
    private static final org.slf4j.Logger LOG=LogUtils.getLogger();
    private static volatile Session session;
    private static volatile Protocol.Hello greeting;
    private static final java.util.concurrent.atomic.AtomicInteger sequence=new java.util.concurrent.atomic.AtomicInteger();
    private static final List<Session> retired=new ArrayList<>();
    private static volatile String failure="";
    private static volatile boolean maintenancePaused;
    private static Connection cacheConnection;
    private static net.minecraft.client.multiplayer.ClientLevel lightLevel;
    private static final LongOpenHashSet lightReady=new LongOpenHashSet();
    private static long cacheBytes=-1,cacheColumns=-1,lastCacheRequest;
    private static volatile String localCacheStatus="本机缓存：查询中…";
    private static long lastLocalCacheRequest;
    private static String localCacheWorld;
    private static CompletableFuture<?> localCacheTask;
    public static void maintenance(Protocol.Maintenance message) {
        Session s=session;
        if(maintenancePaused==message.paused())return;
        maintenancePaused=message.paused();
        if(s!=null)s.receive(()->{try{maintenance(s,message.paused());}catch(RuntimeException e){failed(s,e);}});
    }
    private static void clearAssemblies(Session s){
        for(var a:s.assemblies.values())s.memory.addAndGet(-a.reservation);s.assemblies.clear();
        for(var a:s.batchAssemblies.values())s.memory.addAndGet(-a.reservation);s.batchAssemblies.clear();
        s.discardedBatches.clear();
    }
    private static void resetTransferState(Session s){
        s.saves.finish();
        clearDecodeScratch(s);
        s.epoch=sequence.incrementAndGet();s.pending.clear();s.checked.clear();s.invalid.clear();s.retries.clear();s.fullRetry.clear();s.budgetInsufficient.clear();
        synchronized(s.assemblies){clearAssemblies(s);}
        s.discovery.reset();s.regionQueries.clear();
    }
    private static void maintenance(Session s,boolean paused){
        if(s.closed||s.failed.get())return;
        s.generation++;s.x=Integer.MIN_VALUE;
        resetTransferState(s);
        if(!paused)s.fullRetry.addAll(s.versions.keySet());
    }
    public static void indexRebuilt(WorldEngine world){
        Session s=session;
        if(s!=null&&s.engine==world)s.receive(()->{if(!s.closed){s.checked.clear();s.x=Integer.MIN_VALUE;s.discovery.reset();s.regionQueries.clear();}});
    }
    private static final int INITIAL_VERSION_LIMIT=4096;
    // Network Dirty packets can arrive before the main thread starts a session.
    private static final LinkedHashMap<Long,Long> initialVersions=new LinkedHashMap<>(16,.75f,true);
    private static final class Assembly {
        final Protocol.Fragment header;final byte[] bytes;final long reservation;final DebugLog.ReceiveTrace trace;int offset;
        Assembly(Protocol.Fragment f,long reservation){header=f;bytes=f.bytes().length==f.totalLength()?f.bytes():new byte[f.totalLength()];this.reservation=reservation;trace=new DebugLog.ReceiveTrace(f.epoch(),f.transfer());}
    }
    private static final class BatchAssembly {
        final Protocol.BatchFragment header;final byte[] bytes;final long reservation;final DebugLog.ReceiveTrace trace;int offset;
        long lastProgress;
        BatchAssembly(Protocol.BatchFragment f,long reservation){header=f;bytes=f.bytes().length==f.totalLength()?f.bytes():new byte[f.totalLength()];this.reservation=reservation;trace=new DebugLog.ReceiveTrace(f.epoch(),f.transfer());}
    }
    private static final class DiscardedBatch {
        final int totalLength;int offset;
        DiscardedBatch(int totalLength,int offset){this.totalLength=totalLength;this.offset=offset;}
    }
    private static final class Pending {
        private final long started,id;private final int desired,generation;
        private CoverageStore.Stamp before=new CoverageStore.Stamp(0,5);
        private long dirtyBefore;
        private boolean sent,receiving,applying,revision;
        private long lastProgress,transfer;
        Pending(long started,int desired,int generation,long id){this.started=started;this.lastProgress=started;this.desired=desired;this.generation=generation;this.id=id;}
        long started(){return started;}int desired(){return desired;}int generation(){return generation;}long id(){return id;}
    }
    private static final class Session {
        final WorldEngine engine;final net.minecraft.client.multiplayer.ClientLevel level;final Protocol.Hello hello;final net.minecraft.core.RegistryAccess registries;
        final CoarseLodReceiver.Batch saves;
        // Vanilla snapshots must not consume credit already advertised to the server.
        final long receiveLimit=DistantConfig.RECEIVE_MIB.get()*1048576L;
        final long snapshotLimit=Math.min(32L<<20,receiveLimit/4);
        final int networkCapacity=(int)(receiveLimit-snapshotLimit);
        final int workerQueueCapacity=Math.max(2048,(int)Math.min(16384L,(Math.max(0L,networkCapacity)/(long)Protocol.FRAGMENT_BYTES)*2L+512L));
        volatile Thread workerThread;
        final CountDownLatch workerStopped=new CountDownLatch(1);
        final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(workerQueueCapacity),r->{
            var t=new Thread(()->{
                try{r.run();}
                finally{if(Thread.currentThread()==workerThread)finishOnTermination();}
            },"Voxy Distant receive");
            t.setDaemon(true);t.setPriority(Thread.MIN_PRIORITY);this.workerThread=t;return t;
        });
        final AtomicLong memory=new AtomicLong();final ConcurrentHashMap<Long,Long> versions=new ConcurrentHashMap<>();
        final AtomicLong snapshotMemory=new AtomicLong();
        final Long2ObjectOpenHashMap<Assembly> assemblies=new Long2ObjectOpenHashMap<>();
        final Map<Long,BatchAssembly> batchAssemblies=new Long2ObjectOpenHashMap<>(); // guarded by assemblies
        final Map<Long,DiscardedBatch> discardedBatches=new LinkedHashMap<>(64,0.75f,true); // guarded by assemblies
        long discardedWarningAt=System.nanoTime()-TimeUnit.SECONDS.toNanos(5);
        final Map<Long,Pending> pending=new ConcurrentHashMap<>();
        final Set<Long> loadedFull=ConcurrentHashMap.newKeySet();
        final Long2IntOpenHashMap checked=new Long2IntOpenHashMap(4096);
        final LongLinkedOpenHashSet invalid=new LongLinkedOpenHashSet();
        final Map<Long,Integer> budgetInsufficient=new ConcurrentHashMap<>();
        final RetryQueue retries=new RetryQueue();
        final Set<Long> fullRetry=ConcurrentHashMap.newKeySet();
        final Set<Long> vanillaDirty=ConcurrentHashMap.newKeySet();
        final ConcurrentHashMap<Long,DirtyUpdate> pendingRemoteDirty=new ConcurrentHashMap<>();
        final AtomicBoolean dirtyDrainQueued=new AtomicBoolean();
        final Set<Long> captureRequested=ConcurrentHashMap.newKeySet(),unloaded=ConcurrentHashMap.newKeySet();
        final LinkedHashMap<Long,Integer> captures=new LinkedHashMap<>();
        final Set<Long> sectionCaptures=new LongLinkedOpenHashSet();
        final Long2ObjectOpenHashMap<LongLinkedOpenHashSet> waitingLightSections=new Long2ObjectOpenHashMap<>();
        int vanillaCheckX,vanillaCheckZ,vanillaView=-1;
        long lastCaptureAt;
        boolean captureThrottled;
        final ConcurrentHashMap<Long,ChunkSnapshot> latestSnapshots=new ConcurrentHashMap<>();
        final AtomicReference<Frame> frame=new AtomicReference<>();
        final AtomicBoolean tickQueued=new AtomicBoolean();
        final AtomicBoolean failed=new AtomicBoolean();
        Frame input;
        volatile boolean scanning;
        volatile int invalidCount,retryCount;
        volatile String receiveSpeed="接收速度：初始化中…",indexStatus="覆盖索引：初始化中…";
        final DistanceBands bands;volatile int epoch=sequence.incrementAndGet();volatile boolean closed;
        final RegionDiscovery discovery;
        final SableBridge.ChunkPredicate plotFilter;
        dev.voxydistant.movement.RequestShape shape;
        long movementRevision=-1;
        final Long2ObjectLinkedOpenHashMap<RegionRequest> regionQueries=new Long2ObjectLinkedOpenHashMap<>();
        ColumnCodec.Scratch[] decodeScratch;
        int directoryTick=-1;
        int x=Integer.MIN_VALUE,z,ticks,generation,requestBudget,preempted,indexMiB=DistantConfig.INDEX_MIB.get(),lastPressureTick=-200;
        volatile int view,radius,requestedRadius;volatile long applied,received;long requestSequence,regionSequence;
        boolean refillQueued;
        long paceDebt,paceAt;
        long debugAt,requestIdleAt;String requestState="initializing";
        long rateAt,rateBytes,rateColumns;double receiveKiBPerSecond,receiveColumnsPerSecond;
        long debugReceived,debugApplied,debugTicks;
        final Map<String,Integer> requestStates=new LinkedHashMap<>();
        final Map<String,Integer> requestBlocks=new LinkedHashMap<>(),retryReasons=new LinkedHashMap<>();
        Session(WorldEngine engine,net.minecraft.client.multiplayer.ClientLevel level,Protocol.Hello hello,DistanceBands bands){this.engine=engine;this.level=level;this.hello=hello;this.bands=bands;saves=new CoarseLodReceiver.Batch(engine);registries=level.registryAccess();plotFilter=SableBridge.plotFilter(level);discovery=new RegionDiscovery(bands,plotFilter);checked.defaultReturnValue(5);}
        private void finishOnTermination(){
            if(!worker.isShutdown()||worker.getPoolSize()!=0)return;
            // Finish outside the executor lock, even if shutdownNow removed queued tasks.
            try{saves.finish();}
            finally{
                clearDecodeScratch(this);
                pending.clear();pendingRemoteDirty.clear();clearAssemblies(this);
                try{
                    var coverage=VoxyBridge.coverage(engine);
                    synchronized(coverage){
                        Session owner=session;
                        if(owner==null||owner.engine!=engine)coverage.local();
                    }
                }finally{try{engine.releaseRef();}finally{workerStopped.countDown();}}
            }
        }
        boolean offer(Runnable task){try{worker.execute(task);return true;}catch(RejectedExecutionException e){return false;}}
        void receive(Runnable task){
            if(closed||failed.get())return;
            if(!offer(task)&&!closed)failed(this,new RejectedExecutionException("LOD receive worker queue is full"));
        }
    }
    private record Frame(int x,int z,int view,int requested,int renderRadius){}
    private record DirtyUpdate(Protocol.Dirty dirty,long previous){}
    private static void rememberDiscarded(Session s,long transfer,DiscardedBatch batch){
        // A discarded transfer still holds server credit until its last fragment or Abort.
        s.discardedBatches.put(transfer,batch);
        if(s.discardedBatches.size()>512){
            var oldest=s.discardedBatches.keySet().iterator();long evicted=oldest.next();oldest.remove();
            long now=System.nanoTime();
            if(now-s.discardedWarningAt>=TimeUnit.SECONDS.toNanos(5)){
                s.discardedWarningAt=now;LOG.warn("Voxy Distant discarded batch limit reached: epoch={} transfer={}",s.epoch,evicted);
            }
            sendToServer(s,new Protocol.Receipt(s.epoch,evicted));
        }
    }
    public static String worldId(){var hello=greeting;return hello==null?null:hello.world();}
    public static Protocol.Hello greeting(){return greeting;}
    public static void hello(Protocol.Hello hello) {
        ColumnCodec.bounded(hello.radius(),1,2048);ColumnCodec.bounded(hello.minY(),-256,255);ColumnCodec.bounded(hello.maxY(),hello.minY()+1,256);
        if(greeting!=null&&greeting.equals(hello)&&session!=null)return;
        boolean changed=!hello.world().equals(me.cortex.voxy.common.world.remote.RemoteLodHooks.worldId);
        close();
        synchronized(initialVersions){
            if(greeting==null||changed||!greeting.dimension().equals(hello.dimension()))initialVersions.clear();
            greeting=hello;
        }
        me.cortex.voxy.common.world.remote.RemoteLodHooks.worldId=hello.world();
        if(DebugLog.enabled())DebugLog.log("CLIENT hello world={} dimension={} radius={} bands={}",hello.world(),hello.dimension(),hello.radius(),hello.bands());
        if(changed&&Minecraft.getInstance().level!=null){
            var renderer=(me.cortex.voxy.client.core.IGetVoxyRenderSystem)Minecraft.getInstance().levelRenderer;
            renderer.voxy$shutdownRenderer();
            me.cortex.voxy.commonImpl.VoxyCommon.shutdownInstance();
            if(me.cortex.voxy.client.ClientSessionEvents.inSession&&me.cortex.voxy.client.config.VoxyConfig.CONFIG.enabled){
                me.cortex.voxy.commonImpl.VoxyCommon.createInstance();
            }
            renderer.voxy$createRenderer();
        }
    }
    public static void tick() {
        me.cortex.voxy.common.world.remote.RemoteLodDiagnostics.configure(DebugLog.enabled(),DebugLog.verbose(),DebugLog.mesh(),DistantConfig.DEBUG_INTERVAL.get());
        me.cortex.voxy.common.world.remote.RemoteLodHooks.radiusSquared=renderRadiusSquared();
        retired.removeIf(s->s.workerStopped.getCount()==0);
        var mc=Minecraft.getInstance();
        var connection=mc.getConnection()==null?null:mc.getConnection().getConnection();
        if(connection!=cacheConnection){cacheConnection=connection;cacheBytes=-1;cacheColumns=-1;lastCacheRequest=0;}
        if(lightLevel!=mc.level){lightLevel=mc.level;lightReady.clear();}
        if(mc.level==null||mc.player==null){
            close();
            synchronized(initialVersions){greeting=null;initialVersions.clear();}
            me.cortex.voxy.common.world.remote.RemoteLodHooks.worldId=null;maintenancePaused=false;return;
        }
        boolean receiving=DistantConfig.RECEIVE.get();
        if(!receiving)synchronized(initialVersions){initialVersions.clear();}
        if(session!=null&&session.level!=mc.level)close();
        if(greeting==null)return;
        if(maintenancePaused&&mc.player.tickCount%20==0)mc.gui.setOverlayMessage(net.minecraft.network.chat.Component.literal("服务端正在导入远景"),false);
        if(!mc.level.dimension().location().toString().equals(greeting.dimension()))return;
        if(!receiving||!VoxyBridge.enabled()){
            if(session!=null){var old=session;try{sendToServer(old,new Protocol.Requests(old.epoch,0,old.view,DistantConfig.DOWNLOAD_KBPS.get(),old.networkCapacity,List.of()));}finally{close();}}
            return;
        }
        if(session==null){
            try{DistantConfig.validateReceiveMemory(mc.level.getSectionsCount(),DistantConfig.RECEIVE_MIB.get());}
            catch(IllegalArgumentException ex){failure=ex.getMessage();if(mc.player.tickCount%100==0)mc.gui.setOverlayMessage(net.minecraft.network.chat.Component.literal(failure),false);return;}
            Protocol.Hello hello=greeting;
            DistanceBands bands;
            try{bands=DistanceBands.parse(hello.bands());}
            catch(IllegalArgumentException ex){failure=ex.getMessage();return;}
            WorldEngine engine=VoxyBridge.acquire(mc.level);if(engine==null)return;
            var created=createSession(engine,mc.level,hello,bands);
            var coverage=VoxyBridge.coverage(engine);
            synchronized(coverage){
                synchronized(initialVersions){
                    initialVersions.keySet().removeIf(p->created.plotFilter.test(ChunkPos.getX(p),ChunkPos.getZ(p)));
                    created.versions.putAll(initialVersions);created.fullRetry.addAll(initialVersions.keySet());created.fullRetry.addAll(lightReady);created.loadedFull.addAll(lightReady);initialVersions.clear();
                    // Queue initialization before publishing the session to network handlers.
                    created.worker.execute(()->{try{configureCoverage(created,created.indexMiB);}catch(RuntimeException e){failed(created,e);}});
                    session=created;
                }
            }
        }
        Session s=session;
        if(!s.budgetInsufficient.isEmpty()&&mc.player.tickCount%100==0)mc.gui.setOverlayMessage(net.minecraft.network.chat.Component.literal("远景列超出接收信用；请增大接收缓冲后重连，或提高服务端单人发送内存"),false);
        if(s.radius<s.requestedRadius&&mc.player.tickCount%100==0)mc.gui.setOverlayMessage(net.minecraft.network.chat.Component.literal("索引预算不足：实际远景 "+s.radius+" / "+s.requestedRadius+" 区块；详情见 VD 设置"),false);
        var position=mc.player.chunkPosition();
        int view=effectiveView(mc.options.getEffectiveRenderDistance());
        checkVanillaColumns(s,position.x,position.z,view);
        tickCapture(s,System.nanoTime());
        int receiveRadius=DistantConfig.RECEIVE_RADIUS.get(),renderRadius=VoxyBridge.radiusChunks();
        s.frame.set(new Frame(position.x,position.z,view,Math.min(s.hello.radius(),receiveRadius>0?receiveRadius:renderRadius),renderRadius));
        if(s.tickQueued.compareAndSet(false,true)&&!s.offer(()->{
            var input=s.frame.getAndSet(null);s.tickQueued.set(false);if(s.closed||input==null)return;
            try{tick(s,input);}catch(RuntimeException e){failed(s,e);}
        }))s.tickQueued.set(false);
    }
    static int effectiveView(int renderDistance){
        return Math.max(0,Math.min(64,renderDistance));
    }
    // The caller transfers one acquired reference to a successfully constructed session.
    static Session createSession(WorldEngine engine,net.minecraft.client.multiplayer.ClientLevel level,Protocol.Hello hello,DistanceBands bands){
        try{return new Session(engine,level,hello,bands);}
        catch(Throwable t){engine.releaseRef();throw t;}
    }
    private static boolean ownsCoverage(Session s){
        return session==s&&!s.closed&&!s.failed.get()&&DistantConfig.RECEIVE.get();
    }
    private static boolean configureCoverage(Session s,int indexMiB){
        var coverage=VoxyBridge.coverage(s.engine);
        synchronized(coverage){
            if(!ownsCoverage(s))return false;
            coverage.remote(s.hello.minY(),s.hello.maxY(),indexMiB);
            // Close detaches the hooks without waiting for a worker holding coverage.
            if(!ownsCoverage(s)){coverage.local();return false;}
            s.indexMiB=indexMiB;
            return true;
        }
    }
    private static void tick(Session s,Frame input){
        if(!ownsCoverage(s))return;
        s.input=input;s.ticks++;
        drainRemoteDirty(s);
        for(long p:s.vanillaDirty)if(s.vanillaDirty.remove(p))dirty(s,new Protocol.Dirty(s.hello.dimension(),ChunkPos.getX(p),ChunkPos.getZ(p),s.versions.getOrDefault(p,0L),true),p,0);
        for(long p:s.unloaded)if(s.unloaded.remove(p))requeueUnloaded(s,p);
        long rateNow=System.nanoTime();
        if(s.rateAt==0){s.rateAt=rateNow;s.rateBytes=s.received;s.rateColumns=s.applied;}
        else if(rateNow-s.rateAt>=TimeUnit.SECONDS.toNanos(1)){
            double seconds=(rateNow-s.rateAt)/1e9;
            s.receiveKiBPerSecond=(s.received-s.rateBytes)/1024.0/seconds;
            s.receiveColumnsPerSecond=(s.applied-s.rateColumns)/seconds;
            s.rateAt=rateNow;s.rateBytes=s.received;s.rateColumns=s.applied;
            s.receiveSpeed=String.format(Locale.ROOT,"接收速度 %.1f KiB/s · %.1f 列/秒 · 目录 %d 区域 · 核验中 %d · 待确认 %d",s.receiveKiBPerSecond,s.receiveColumnsPerSecond,s.discovery.regions.size(),s.regionQueries.size(),s.pending.size());
            var usage=VoxyBridge.coverage(s.engine).usage();s.indexStatus=String.format(Locale.ROOT,"覆盖索引 %d/%d 页 · %.0f%% · %.1f/%d MiB",usage.pages(),usage.limit(),100.0*usage.pages()/usage.limit(),usage.pages()*400000.0/1048576,DistantConfig.INDEX_MIB.get());
        }
        if(DebugLog.enabled())s.requestStates.merge(s.requestState,1,Integer::sum);
        if(DebugLog.enabled()&&System.nanoTime()-s.debugAt>=TimeUnit.SECONDS.toNanos(DistantConfig.DEBUG_INTERVAL.get())){
            long now=System.nanoTime();
            if(s.debugAt!=0)DebugLog.log("CLIENT interval world={} dimension={} epoch={} interval_ms={} payload_bytes={} payload_mbps={} applied_columns={} client_ticks={} request_state_ticks={}",s.hello.world(),s.hello.dimension(),s.epoch,DebugLog.millis(now-s.debugAt),s.received-s.debugReceived,DebugLog.mbps(s.received-s.debugReceived,now-s.debugAt),s.applied-s.debugApplied,s.ticks-s.debugTicks,s.requestStates);
            s.debugAt=now;s.debugReceived=s.received;s.debugApplied=s.applied;s.debugTicks=s.ticks;s.requestStates.clear();
            DebugLog.log("CLIENT state epoch={} center={},{} radius={} bands={} applied={} received_payload_bytes={} reserved_bytes={} receive_limit={} snapshot_bytes={} snapshot_limit={} advertised_credit={} pending={}/{} invalid={} full_retry={} worker_queue={} worker_active={} discovering={} request_state={}",s.epoch,s.x,s.z,s.radius,s.hello.bands(),s.applied,s.received,s.memory.get(),s.receiveLimit,s.snapshotMemory.get(),s.snapshotLimit,s.networkCapacity,s.pending.size(),DistantConfig.REQUEST_WINDOW.get(),s.invalid.size(),s.fullRetry.size(),s.worker.getQueue().size(),s.worker.getActiveCount(),s.discovery.busy(),s.requestState);
            DebugLog.log("CLIENT request_summary epoch={} blocked_attempts={} retry_reasons={} budget_remaining={} per_tick={}",s.epoch,s.requestBlocks,s.retryReasons,s.requestBudget,DistantConfig.REQUEST_COLUMNS_PER_TICK.get());s.requestBlocks.clear();s.retryReasons.clear();
            var directories=coverageUsage(s);DebugLog.log("CLIENT directory prepared={} boundary_checks={} column_checks={} reads={} migrations={} queries={}",s.discovery.prepared,s.discovery.boundaryChecks,s.discovery.checks,directories.reads(),directories.migrations(),s.regionQueries.size());
            DebugLog.timings("CLIENT");me.cortex.voxy.common.world.remote.RemoteLodDiagnostics.timings();
            long oldest=0;for(var requested:s.pending.values())oldest=Math.max(oldest,now-requested.started());
            synchronized(s.assemblies){DebugLog.log("CLIENT pipeline world={} dimension={} epoch={} partial_columns={} partial_batches={} oldest_request_ms={} ingest_jobs={} saving_jobs={} download_kib={} duty={} retry_cooldown={}",s.hello.world(),s.hello.dimension(),s.epoch,s.assemblies.size(),s.batchAssemblies.size(),DebugLog.millis(oldest),s.engine.instanceIn.getIngestService().getTaskCount(),s.engine.instanceIn.getSavingTaskCount(),DistantConfig.DOWNLOAD_KBPS.get(),DistantConfig.RECEIVE_DUTY.get(),s.retries.size());}
            for(var retry:s.retries.oldest(4))DebugLog.log("CLIENT retry_wait epoch={} x={} z={} desired={} attempts={} urgent={} remaining_ms={}",s.epoch,ChunkPos.getX(retry.position()),ChunkPos.getZ(retry.position()),retry.desired(),retry.attempts(),retry.urgent(),DebugLog.millis(Math.max(0,retry.due()-now)));
        }
        s.scanning=s.discovery.busy();s.invalidCount=s.invalid.size();s.retryCount=s.retries.size();
        if(s.ticks%20==0){
            s.saves.finish();
            long timing=DebugLog.start();VoxyBridge.coverage(s.engine).checkpointIfDue(s.engine.storage::flush);DebugLog.end(CLIENT_CHECKPOINT,timing);
        }
        if(maintenancePaused)return;
        int x=input.x(),z=input.z(),view=input.view(),requested=input.requested();
        boolean teleport=s.x!=Integer.MIN_VALUE&&(Math.abs((long)x-s.x)>32||Math.abs((long)z-s.z)>32);
        if(!teleport)for(long p:s.fullRetry){
            if(s.closed)return;
            if(s.fullRetry.remove(p)&&!s.plotFilter.test(ChunkPos.getX(p),ChunkPos.getZ(p))){if(s.loadedFull.contains(p)&&s.versions.getOrDefault(p,0L)!=0)s.captureRequested.add(p);else s.invalid.add(p);}
        }
        int indexMiB=DistantConfig.INDEX_MIB.get();
        boolean indexChanged=s.indexMiB!=indexMiB;
        if(indexChanged&&!configureCoverage(s,indexMiB))return;
        var coverage=VoxyBridge.coverage(s.engine);
        var motion=dev.voxydistant.movement.MovementPrediction.CLIENT.snapshot();
        if(motion.world()!=s.level)return;
        boolean pressure=coverage.pressure();
        if(pressure)s.lastPressureTick=s.ticks;
        int radius=pressure?coverage.stepDown(requested,x,z)
                :s.x!=x||s.z!=z||s.requestedRadius!=requested||indexChanged||s.radius<requested&&s.ticks-s.lastPressureTick>=200&&s.ticks%20==0
                ?coverage.limitRadius(requested,x,z):s.radius;
        s.requestedRadius=requested;
        if((motion.amount()!=0||motion.centerX()!=motion.x()||motion.centerZ()!=motion.z())&&(s.movementRevision!=motion.revision()||radius!=s.radius||indexChanged))radius=Math.min(radius,VoxyBridge.limitShape(coverage,motion.shape(radius,s.hello.radius()),Math.min(radius,input.renderRadius())));
        if(s.x==Integer.MIN_VALUE||s.shape==null||teleport||s.radius!=radius||s.view!=view||s.movementRevision!=motion.revision()) {
            if(DebugLog.enabled())DebugLog.log("CLIENT move epoch={} from_x={} from_z={} x={} z={} generation={} radius={} view={}",s.epoch,s.x,s.z,x,z,s.generation+1,radius,view);
            s.x=x;s.z=z;s.radius=radius;s.view=view;s.generation++;s.preempted=0;
            if(teleport)resetTransferState(s);
            s.movementRevision=motion.revision();s.shape=motion.shape(radius,s.hello.radius()).precision(requested==0?1:(double)radius/requested);s.discovery.move(s.shape);
            var regionCancels=new ArrayList<Long>();for(var it=s.regionQueries.long2ObjectEntrySet().fastIterator();it.hasNext();){var entry=it.next();var r=entry.getValue().region();if(s.discovery.regions.get(RegionDiscovery.key(r.x,r.z))!=r){regionCancels.add(entry.getLongKey());it.remove();}}
            if(!regionCancels.isEmpty())sendToServer(s,new Protocol.RegionCancel(s.epoch,List.copyOf(regionCancels)));
            if(DebugLog.verbose()&&!regionCancels.isEmpty())DebugLog.log("CLIENT region_cancel count={}",regionCancels.size());
            var cancels=new ArrayList<Protocol.Cancel>();for(var entry:s.pending.entrySet()){var request=entry.getValue();long p=entry.getKey();if(!inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p)))synchronized(request){if(!request.receiving&&!request.applying&&s.pending.remove(p,request))cancels.add(new Protocol.Cancel(ChunkPos.getX(p),ChunkPos.getZ(p),request.id()));}}
            sendCancels(s,cancels);
            s.checked.keySet().removeIf((long p)->!inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p)));
            // A prediction turn can exclude chunks that vanilla still keeps loaded.
            // Keep their revisions so local L0 captures remain eligible when they come back into view.
            s.versions.keySet().removeIf(p->!inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p))&&!s.pending.containsKey(p)&&!s.loadedFull.contains(p));
            s.invalid.removeIf((long p)->!inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p)));
            s.budgetInsufficient.keySet().removeIf(p->!inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p)));
            s.retries.moved(p->inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p)),p->desired(s,p),p->urgent(s,p),System.nanoTime());
            send(s,List.of());
            synchronized(coverage){if(ownsCoverage(s))coverage.active(x,z,radius);}
        }
        sendCancels(s,expireRequests(s,System.nanoTime()));
        s.requestBudget=DistantConfig.REQUEST_COLUMNS_PER_TICK.get();
        discoverRegions(s);
        requestMore(s);
    }
    public static void requestCacheStats() {
        if(cacheConnection==null||!cacheConnection.isConnected()||!Protocol.isRemotePresent(cacheConnection))return;
        long now=System.nanoTime();
        if(lastCacheRequest!=0&&now-lastCacheRequest<TimeUnit.SECONDS.toNanos(5))return;
        lastCacheRequest=now;
        Protocol.sendToServer(new Protocol.CacheStatsRequest());
    }
    public static void cacheStats(Connection source,Protocol.CacheStats stats) {
        if(source!=cacheConnection)return;
        cacheBytes=stats.bytes();cacheColumns=stats.columns();
    }
    public static String cacheStatus() {
        if(cacheConnection==null)return "服务器缓存：未连接";
        if(!Protocol.isRemotePresent(cacheConnection))return "服务器缓存：未安装兼容扩展";
        return cacheColumns<0?(cacheBytes<0?"服务器缓存：查询中…":String.format(Locale.ROOT,"服务器缓存 %.1f MiB · 列数统计中…",cacheBytes/1048576.0)):String.format(Locale.ROOT,"服务器缓存 %.1f MiB · %,d 列",cacheBytes/1048576.0,cacheColumns);
    }
    public static String receiveSpeed() {
        Session s=session;
        return s==null?"接收速度：无会话":s.receiveSpeed;
    }
    public static String indexStatus(){
        Session s=session;
        if(s==null)return "覆盖索引：无远景会话";
        return s.indexStatus;
    }
    public static String radiusStatus(){
        Session s=session;
        if(s==null)return "远景范围：无远景会话";
        return "远景 接收 "+s.radius+" / 请求 "+s.requestedRadius+" · 显示 "+Math.min(s.radius,VoxyBridge.radiusChunks())+" 区块"
                +(s.radius<s.requestedRadius?" · 索引预算不足":"");
    }
    public static void requestLocalCacheStats(){
        Session s=session;
        if(s==null){localCacheWorld=null;localCacheStatus="本机缓存：无远景会话";return;}
        var base=((VoxyClientInstance)s.engine.instanceIn).getStorageBasePath().resolve(WorldIdentifier.of(s.level).getWorldId());
        String world=base.toString();
        if(!world.equals(localCacheWorld)){localCacheWorld=world;lastLocalCacheRequest=0;localCacheStatus="本机缓存：查询中…";}
        long now=System.nanoTime();
        if(localCacheTask!=null&&!localCacheTask.isDone()||lastLocalCacheRequest!=0&&now-lastLocalCacheRequest<TimeUnit.SECONDS.toNanos(60))return;
        lastLocalCacheRequest=now;
        s.engine.acquireRef();
        localCacheTask=CompletableFuture.runAsync(()->{
            try{
                long bytes;
                try(var files=Files.walk(base.resolve("storage"))){bytes=files.filter(Files::isRegularFile).mapToLong(path->{
                    try{return Files.size(path);}catch(IOException e){throw new UncheckedIOException(e);}
                }).sum();}
                var columns=new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
                s.engine.storage.iteratePositions(-1,key->columns.add(((long)WorldEngine.getLevel(key)<<48)
                        |((long)(WorldEngine.getX(key)&0xffffff)<<24)|(WorldEngine.getZ(key)&0xffffff)));
                if(session==s)localCacheStatus=String.format(Locale.ROOT,"本机 Voxy 缓存 %.1f MiB · %,d LOD 列（含各层）",bytes/1048576.0,columns.size());
            }catch(IOException|RuntimeException e){
                LOG.error("Voxy Distant local cache statistics failed",e);
                if(session==s)localCacheStatus="本机缓存：统计失败（见 latest.log）";
            }finally{s.engine.releaseRef();}
        });
    }
    public static String localCacheStatus(){return localCacheStatus;}
    private record RegionRequest(RegionDiscovery.Region region,long sent){}
    private static CoverageStore.DirectoryUsage coverageUsage(Session s){return VoxyBridge.coverage(s.engine).directoryUsage();}
    private static void discoverRegions(Session s){
        long now=System.nanoTime();
        List<Long> expired=null;
        for(var it=s.regionQueries.long2ObjectEntrySet().fastIterator();it.hasNext();){
            var q=it.next();if(now-q.getValue().sent()<=TimeUnit.SECONDS.toNanos(30))continue;
            var region=q.getValue().region();region.queried=false;region.query=true;
            if(expired==null)expired=new ArrayList<>();
            expired.add(q.getLongKey());it.remove();
        }
        if(expired!=null)sendToServer(s,new Protocol.RegionCancel(s.epoch,expired));
        while(s.regionQueries.size()<DistantConfig.REGION_QUERY_WINDOW.get()){var region=s.discovery.nextQuery();if(region==null)break;long id=++s.regionSequence;s.regionQueries.put(id,new RegionRequest(region,now));sendToServer(s,new Protocol.RegionQuery(s.epoch,id,region.x,region.z));}
        if(s.directoryTick==s.ticks||s.worker.getQueue().size()>=256)return;
        var tasks=new ArrayList<RegionDiscovery.Region>();
        for(var r:s.discovery.regions.values())if(r.maskPending||r.prepare&&!r.migrate)tasks.add(r);
        if(tasks.isEmpty())for(var r:s.discovery.regions.values())if(r.prepare)tasks.add(r);
        if(tasks.isEmpty())return;
        tasks.sort(Comparator.comparingLong((RegionDiscovery.Region r)->r.preparedAt).thenComparingDouble(r->r.minimum));
        if(tasks.size()>8)tasks.subList(8,tasks.size()).clear();
        s.directoryTick=s.ticks;var footprint=s.shape;
        long started=DebugLog.start(),deadline=System.nanoTime()+2_000_000L;
        for(var region:tasks){
            if(s.closed)break;
            if(region.maskPending)s.discovery.applyMasks(region,footprint,s.discovery.buildMasks(region,footprint));
            if(region.prepare){
                var directory=VoxyBridge.coverage(s.engine).directory(region.x,region.z,region.migrate);
                if(directory!=null)for(int i=0;i<1024;i++){long p=ChunkPos.asLong(region.x*32+(i&31),region.z*32+(i>>5));if(s.versions.getOrDefault(p,0L)>directory.versions[i])directory.levels[i]=5;}
                s.discovery.local(region,directory);
            }
            if(System.nanoTime()>=deadline)break;
        }
        DebugLog.end(CLIENT_INDEX,started);
    }
    public static void regionSummary(Protocol.RegionSummary summary){
        Session s=session;if(s!=null)s.receive(()->{try{regionSummary(s,summary);}catch(RuntimeException e){failed(s,e);}});
    }
    private static void regionSummary(Session s,Protocol.RegionSummary summary){
        if(s.closed||s.epoch!=summary.epoch())return;
        var query=s.regionQueries.remove(summary.id());if(query==null)return;var region=query.region();
        if(s.discovery.regions.get(RegionDiscovery.key(region.x,region.z))!=region)return;
        if(region.x!=summary.x()||region.z!=summary.z())throw new IllegalArgumentException("Mismatched region summary");
        for(int i=0;i<1024;i++){long p=ChunkPos.asLong(region.x*32+(i&31),region.z*32+(i>>5));if(!inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p)))continue;if(s.versions.getOrDefault(p,0L)>summary.versions()[i])summary.masks()[i]=0;
            int target=desired(s,p);
            if((summary.masks()[i]&(1<<target))!=0&&region.local!=null&&region.local.versions[i]==summary.versions()[i]&&region.local.levels[i]<=target)s.checked.put(p,(int)region.local.levels[i]);else s.checked.remove(p);}
        s.discovery.summary(region,summary.versions(),summary.masks());refill(s);
    }
    private static void requestMore(Session s) {
        if(session!=s||s.closed||maintenancePaused||s.radius==0||VoxyBridge.coverage(s.engine).overBudget())return;
        int window=DistantConfig.REQUEST_WINDOW.get();
        s.requestState=s.worker.getQueue().size()>=s.workerQueueCapacity/2?"worker_queue":s.pending.size()>=window&&(!s.discovery.busy()||s.preempted>=16)?"request_window":s.requestBudget==0?"request_rate":s.memory.get()>s.receiveLimit*3/4?"receive_memory":VoxyBridge.backedUp(s.engine)?"voxy_backlog":"scanning";
        if(!s.requestState.equals("scanning")){if(DebugLog.enabled())s.requestBlocks.merge(s.requestState,1,Integer::sum);switch(s.requestState){case "request_window"->DebugLog.count(CLIENT_REQUEST_WINDOW);case "receive_memory"->DebugLog.count(CLIENT_REQUEST_MEMORY);case "voxy_backlog"->DebugLog.count(CLIENT_REQUEST_BACKLOG);}return;}
        int batch=Math.min(64,Math.min(s.requestBudget,Math.max(0,window-s.pending.size())+(!s.discovery.busy()?0:Math.max(0,16-s.preempted))));
        if(batch==0){s.requestState="request_window";return;}
        var positions=new LongLinkedOpenHashSet(batch);
        var cancels=new ArrayList<Protocol.Cancel>();
        // Repairs leave room for newly discovered gaps.
        int retryLimit=s.pending.size()>=window?0:!s.discovery.busy()?batch:Math.min(batch/2,window-s.pending.size());
        int refillBudget=256;
        for(var it=s.invalid.iterator();it.hasNext()&&positions.size()<retryLimit&&refillBudget-->0;){long p=it.nextLong();it.remove();Integer blocked=s.budgetInsufficient.get(p);if(blocked!=null&&desired(s,p)<=blocked)continue;s.budgetInsufficient.remove(p);if(inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p))&&!s.pending.containsKey(p)&&!s.retries.scheduled(p))positions.add(p);}
        long retryNow=System.nanoTime();
        for(int i=0;i<batch&&positions.size()<retryLimit;i++){
            Long boxed=s.retries.poll(retryNow);if(boxed==null)break;
            long p=boxed;
            if(!inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p))){s.retries.remove(p);continue;}
            if(!s.pending.containsKey(p))positions.add(p);
        }
        int candidateBudget=256;
        while(positions.size()<batch&&candidateBudget-->0){
            Long boxed=s.discovery.poll();if(boxed==null)break;
            long p=boxed;
            if(s.plotFilter.test(ChunkPos.getX(p),ChunkPos.getZ(p)))continue;
            if(s.pending.containsKey(p)||s.retries.scheduled(p)||s.checked.get(p)<=desired(s,p))continue;
            Integer blocked=s.budgetInsufficient.get(p);if(blocked!=null&&desired(s,p)<=blocked)continue;
            // Late vanilla packets can leave this hint set after the chunk moved out of view.
            // Let main-thread capture verify it before suppressing a discovered remote gap.
            if(s.loadedFull.contains(p)&&s.versions.getOrDefault(p,0L)!=0){s.fullRetry.add(p);continue;}
            if(s.pending.size()+positions.size()>=window){var cancel=preempt(s,p,positions);if(cancel==null){s.invalid.add(p);break;}cancels.add(cancel);}
            positions.add(p);
        }
        for(var it=positions.iterator();it.hasNext();){long p=it.nextLong();if(s.loadedFull.contains(p)&&s.versions.getOrDefault(p,0L)!=0){s.fullRetry.add(p);s.retries.remove(p);it.remove();}}
        if(positions.isEmpty()){if(!cancels.isEmpty())send(s,List.of(),cancels);s.requestState=!s.discovery.busy()?"directory_complete":"directory_pending";return;}
        s.requestBudget-=positions.size();
        DebugLog.end(CLIENT_REQUEST_IDLE,s.requestIdleAt);s.requestIdleAt=0;
        s.requestState="index_lookup";
        DebugLog.count(CLIENT_REQUEST_BATCH);
        long now=System.nanoTime();long[] ids=new long[positions.size()];int posIndex=0;for(var it=positions.iterator();it.hasNext();){long p=it.nextLong();long id=++s.requestSequence;s.pending.put(p,new Pending(now,desired(s,p),s.generation,id));ids[posIndex++]=id;}int epoch=s.epoch;
        long timing=DebugLog.start();var wants=new ArrayList<Protocol.Want>(positions.size());var index=VoxyBridge.coverage(s.engine);
        var revisions=new ArrayList<Protocol.RevisionRequest>();
        posIndex=0;
        for(var it=positions.iterator();it.hasNext();){long p=it.nextLong();long id=ids[posIndex++];int cx=ChunkPos.getX(p),cz=ChunkPos.getZ(p);var stamp=index.directoryColumn(cx,cz);var pending=s.pending.get(p);
            if(s.loadedFull.contains(p)&&s.versions.getOrDefault(p,0L)==0){
                pending.revision=true;pending.before=stamp;pending.sent=true;
                revisions.add(new Protocol.RevisionRequest(epoch,cx,cz,pending.id()));
            }else wants.add(new Protocol.Want(cx,cz,stamp.version(),stamp.level(),id,pending.desired()));
        }
        for(var w:wants){long p=ChunkPos.asLong(w.x(),w.z());var request=s.pending.get(p);request.before=new CoverageStore.Stamp(w.version(),w.level());request.dirtyBefore=s.versions.getOrDefault(p,0L);request.lastProgress=System.nanoTime();request.sent=true;if(w.level()<5&&w.version()>=request.dirtyBefore)s.checked.put(p,w.level());}
        if(DebugLog.verbose())for(var w:wants)DebugLog.log("CLIENT want epoch={} generation={} x={} z={} request_id={} version={} level={} desired={}",s.epoch,s.generation,w.x(),w.z(),w.requestId(),w.version(),w.level(),desired(s,ChunkPos.asLong(w.x(),w.z())));
        if(s.epoch==epoch){send(s,wants,cancels);for(var revision:revisions){
            if(DebugLog.verbose())DebugLog.log("CLIENT revision_request epoch={} x={} z={} request_id={}",epoch,revision.x(),revision.z(),revision.requestId());
            sendToServer(s,revision);
        }}DebugLog.end(CLIENT_INDEX,timing);
    }
    private static void refill(Session s){
        if(s.refillQueued)return;
        s.refillQueued=true;
        if(!s.offer(()->{s.refillQueued=false;try{requestMore(s);}catch(RuntimeException e){failed(s,e);}}))s.refillQueued=false;
    }
    private static Protocol.Cancel preempt(Session s,long candidate,LongSet positions){
        if(s.preempted>=16)return null;
        int cx=ChunkPos.getX(candidate),cz=ChunkPos.getZ(candidate);
        long distance=(long)(cx-s.x)*(cx-s.x)+(long)(cz-s.z)*(cz-s.z),farthest=distance;Long victim=null;
        for(var entry:s.pending.entrySet()){
            long old=entry.getKey();if(entry.getValue().receiving||positions.contains(old))continue;
            long dx=(long)ChunkPos.getX(old)-s.x,dz=(long)ChunkPos.getZ(old)-s.z,d=dx*dx+dz*dz;
            if(d>farthest){farthest=d;victim=old;}
        }
        if(victim==null||Math.sqrt(farthest)-Math.sqrt(distance)<8)return null;
        var removed=s.pending.get(victim);
        synchronized(removed){if(removed.receiving)return null;s.pending.remove(victim,removed);}
        retry(s,victim,"preempted");s.preempted++;
        return new Protocol.Cancel(ChunkPos.getX(victim),ChunkPos.getZ(victim),removed.id());
    }
    private static boolean inRange(Session s,int x,int z){if(s.plotFilter.test(x,z))return false;int px=s.input==null?s.x:s.input.x(),pz=s.input==null?s.z:s.input.z();long dx=(long)x-px,dz=(long)z-pz;return s.shape!=null&&s.shape.contains(x,z)&&dx*dx+dz*dz<=(long)s.hello.radius()*s.hello.radius();}
    private static void requeueUnloaded(Session s,long p){
        s.checked.remove(p);s.retries.remove(p);
        if(inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p)))s.invalid.add(p);
    }
    private static int desired(Session s,long p){int px=s.input==null?s.x:s.input.x(),pz=s.input==null?s.z:s.input.z(),x=ChunkPos.getX(p),z=ChunkPos.getZ(p),allowed=s.bands.select(x,z,px,pz);return s.shape==null?allowed:Math.max(s.shape.desired(s.bands,x,z),allowed);}
    private static boolean urgent(Session s,long p){
        int target=desired(s,p),known=s.checked.get(p);return target==s.bands.levels()[0]||known<5&&known>target;
    }
    private static void retry(Session s,long p,String reason){
        if(!inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p))){s.retries.remove(p);return;}
        var retry=s.retries.failed(p,desired(s,p),urgent(s,p),System.nanoTime());
        if(DebugLog.enabled())s.retryReasons.merge(reason,1,Integer::sum);
        if(DebugLog.verbose())DebugLog.log("CLIENT retry epoch={} x={} z={} reason={} desired={} attempts={} urgent={} delay_ms={} due_epoch_ms={}",s.epoch,ChunkPos.getX(p),ChunkPos.getZ(p),reason,retry.desired(),retry.attempts(),retry.urgent(),DebugLog.millis(retry.due()-System.nanoTime()),System.currentTimeMillis()+TimeUnit.NANOSECONDS.toMillis(Math.max(0,retry.due()-System.nanoTime())));
    }
    /** Called on the apply lane so the stamp reflects accepted voxels, not just packet metadata. */
    private static void completed(Session s,int epoch,long p,long requestId,long responseVersion,String source){
            if(session!=s||s.epoch!=epoch||!currentRequest(s,p,requestId))return;
            int x=ChunkPos.getX(p),z=ChunkPos.getZ(p);
            if(s.plotFilter.test(x,z)){
                s.pending.remove(p);s.checked.remove(p);s.invalid.remove(p);s.retries.remove(p);refill(s);
                return;
            }
            var stamp=VoxyBridge.coverage(s.engine).column(x,z,s.hello.minY(),s.hello.maxY());
            var requested=s.pending.remove(p);
            int target=desired(s,p);
            long dirtyVersion=s.versions.getOrDefault(p,0L),latest=Math.max(responseVersion,dirtyVersion);
            boolean current=stamp.version()>=latest;
            s.discovery.updated(p,current?stamp:new CoverageStore.Stamp(0,5));
            if(current&&stamp.level()<5)s.checked.put(p,stamp.level());else s.checked.remove(p);
            boolean refine=inRange(s,ChunkPos.getX(p),ChunkPos.getZ(p))&&(!current||stamp.level()>target);
            boolean progressed=stamp.version()!=requested.before.version()||stamp.level()<requested.before.level();
            boolean wake=progressed||dirtyVersion>requested.dirtyBefore||target<requested.desired();
            if(refine){DebugLog.count(CLIENT_REFINE);if(wake){s.retries.remove(p);s.invalid.add(p);}
                else{s.invalid.remove(p);retry(s,p,"no_progress");DebugLog.count(CLIENT_NO_PROGRESS);}}
            else{s.invalid.remove(p);s.retries.remove(p);}
            if(DebugLog.verbose())DebugLog.log("CLIENT complete epoch={} generation={} request_generation={} request_desired={} x={} z={} request_id={} source={} version={} latest={} level={} desired={} refine={} reason={}",epoch,s.generation,requested.generation(),requested.desired(),ChunkPos.getX(p),ChunkPos.getZ(p),requestId,source,stamp.version(),latest,stamp.level(),target,refine,!current?"newer_version":stamp.level()>target?wake?"precision":"no_progress":"satisfied");
            refill(s);
    }
    private static boolean currentRequest(Session s,long p,long requestId){var pending=s.pending.get(p);return pending!=null&&pending.id()==requestId;}
    private static void failedRequest(Session s,int epoch,int x,int z,long id){
        if(session!=s||s.epoch!=epoch)return;
        long p=ChunkPos.asLong(x,z);
        var pending=s.pending.get(p);
        if(pending!=null&&pending.id()==id)s.pending.remove(p,pending);
    }
    private static List<Protocol.Cancel> expireRequests(Session s,long now){
        var cancels=new ArrayList<Protocol.Cancel>();
        synchronized(s.assemblies){
            var cancelledTransfers=new LongOpenHashSet();
            for(var entry:s.pending.entrySet()){
                long p=entry.getKey();var request=entry.getValue();
                if(!request.sent||request.applying)continue;
                var batch=request.receiving?getBatchAssembly(s,request.transfer):null;
                long progress=batch==null?request.lastProgress:batch.lastProgress;
                if(now-progress<=TimeUnit.SECONDS.toNanos(request.receiving?120:30))continue;
                synchronized(request){if(request.applying||!s.pending.remove(p,request))continue;}
                if(request.receiving&&(s.assemblies.containsKey(request.transfer)||hasBatchAssembly(s,request.transfer)))cancelledTransfers.add(request.transfer);
                if(DebugLog.enabled())DebugLog.log("CLIENT request_timeout epoch={} x={} z={} request_id={} phase={}",s.epoch,ChunkPos.getX(p),ChunkPos.getZ(p),request.id(),request.receiving?"transfer_idle":"waiting_reply");
                retry(s,p,request.receiving?"transfer_idle":"waiting_reply");
                cancels.add(new Protocol.Cancel(ChunkPos.getX(p),ChunkPos.getZ(p),request.id()));
            }
            for(var it=cancelledTransfers.iterator();it.hasNext();){
                long transfer=it.nextLong();
                for(var other:s.pending.entrySet())if(other.getValue().receiving&&other.getValue().transfer==transfer&&!other.getValue().applying&&s.pending.remove(other.getKey(),other.getValue())){
                    retry(s,other.getKey(),"transfer_idle");
                    cancels.add(new Protocol.Cancel(ChunkPos.getX(other.getKey()),ChunkPos.getZ(other.getKey()),other.getValue().id()));
                }
                var single=s.assemblies.remove(transfer);if(single!=null)s.memory.addAndGet(-single.reservation);
                var batch=removeBatchAssembly(s,transfer);if(batch!=null){s.memory.addAndGet(-batch.reservation);rememberDiscarded(s,transfer,new DiscardedBatch(batch.bytes.length,batch.offset));}
            }
        }
        return cancels;
    }
    private static BatchAssembly getBatchAssembly(Session s,long transfer){
        return s.batchAssemblies instanceof Long2ObjectOpenHashMap<BatchAssembly> fast?fast.get(transfer):s.batchAssemblies.get(transfer);
    }
    private static boolean hasBatchAssembly(Session s,long transfer){
        return s.batchAssemblies instanceof Long2ObjectOpenHashMap<BatchAssembly> fast?fast.containsKey(transfer):s.batchAssemblies.containsKey(transfer);
    }
    private static void putBatchAssembly(Session s,long transfer,BatchAssembly assembly){
        if(s.batchAssemblies instanceof Long2ObjectOpenHashMap<BatchAssembly> fast)fast.put(transfer,assembly);
        else s.batchAssemblies.put(transfer,assembly);
    }
    private static BatchAssembly removeBatchAssembly(Session s,long transfer){
        return s.batchAssemblies instanceof Long2ObjectOpenHashMap<BatchAssembly> fast?fast.remove(transfer):s.batchAssemblies.remove(transfer);
    }
    private static ColumnCodec.Scratch decodeScratch(Session s,int slot){
        var pool=s.decodeScratch;
        if(pool==null)pool=s.decodeScratch=new ColumnCodec.Scratch[APPLY_BATCH_COLUMNS];
        var scratch=pool[slot];
        if(scratch==null)scratch=pool[slot]=new ColumnCodec.Scratch();
        return scratch;
    }
    private static void clearDecodeScratch(Session s){
        var pool=s.decodeScratch;
        if(pool==null)return;
        for(int i=0;i<pool.length;i++){
            if(pool[i]!=null){pool[i].clear();pool[i]=null;}
        }
        s.decodeScratch=null;
    }
    private static void sendCancels(Session s,List<Protocol.Cancel> cancels){
        for(int i=0;i<cancels.size();i+=16)send(s,List.of(),cancels.subList(i,Math.min(i+16,cancels.size())));
    }
    private static void send(Session s,List<Protocol.Want> wants){send(s,wants,List.of());}
    private static void send(Session s,List<Protocol.Want> wants,List<Protocol.Cancel> cancels){if(session==s&&!s.closed&&!maintenancePaused){
        if(DebugLog.verbose())DebugLog.log("CLIENT request world={} dimension={} epoch={} wants={} cancels={} pending={} credit={} bandwidth_kib={}",s.hello.world(),s.hello.dimension(),s.epoch,wants.size(),cancels.size(),s.pending.size(),s.networkCapacity,DistantConfig.DOWNLOAD_KBPS.get());
        int px=s.input==null?s.x:s.input.x(),pz=s.input==null?s.z:s.input.z();
        int envelope=s.shape==null||s.radius==0?s.radius:Math.min(s.hello.radius(),(int)Math.ceil(Math.hypot(s.shape.centerX()-px,s.shape.centerZ()-pz)+s.radius*(1+.5*s.shape.amount())));
        if(s.radius>0)for(var entry:s.pending.entrySet())if(entry.getValue().receiving){long p=entry.getKey();envelope=Math.min(s.hello.radius(),Math.max(envelope,(int)Math.ceil(Math.sqrt((double)(ChunkPos.getX(p)-px)*(ChunkPos.getX(p)-px)+(double)(ChunkPos.getZ(p)-pz)*(ChunkPos.getZ(p)-pz)))));}
        sendToServer(s,new Protocol.Requests(s.epoch,envelope,s.view,DistantConfig.DOWNLOAD_KBPS.get(),s.networkCapacity,wants,cancels,s.shape));
    }}
    private static void sendToServer(Session s,Object message){
        if(s.closed)return;
        var mc=Minecraft.getInstance();var listener=mc==null?null:mc.getConnection();
        if(listener==null||!listener.getConnection().isConnected())return;
        try{Protocol.sendToServer(message);}
        catch(NullPointerException|IllegalStateException e){
            if(!s.closed&&mc.getConnection()==listener&&listener.getConnection().isConnected())throw e;
        }
    }
    private static long reserve(Session s,Protocol.Fragment f){return Protocol.reservation(f.totalLength(),f.rawLength(),f.level(),s.hello.maxY()-s.hello.minY());}
    private static void validateColumn(Session s,LodColumn column,int x,int z,long version,int level,long transfer,long requestId){
        if(column.x()!=x||column.z()!=z||column.version()!=version||column.minimumLevel()!=level||column.minY()!=s.hello.minY()||column.sections().length!=s.hello.maxY()-s.hello.minY())
            throw new IllegalArgumentException("LOD column metadata mismatch: dimension="+s.hello.dimension()+" epoch="+s.epoch+" transfer="+transfer+" request_id="+requestId
                    +" expected=[x="+x+",z="+z+",version="+version+",level="+level+",minY="+s.hello.minY()+",sections="+(s.hello.maxY()-s.hello.minY())+"]"
                    +" actual=[x="+column.x()+",z="+column.z()+",version="+column.version()+",level="+column.minimumLevel()+",minY="+column.minY()+",sections="+column.sections().length+"]");
    }
    private static boolean canApply(Session s,int epoch,long p,long requestId,long version){
        return ownsCoverage(s)&&s.epoch==epoch&&currentRequest(s,p,requestId)&&!s.loadedFull.contains(p)&&version>=s.versions.getOrDefault(p,0L);
    }
    private static void checkFragmentBounds(int totalLength,int rawLength,int offset,int length,String message){
        ColumnCodec.bounded(totalLength,1,ColumnCodec.MAX_BYTES);ColumnCodec.bounded(rawLength,1,ColumnCodec.MAX_BYTES);
        ColumnCodec.bounded(offset,0,totalLength);if(length==0||length>totalLength-offset)throw new IllegalArgumentException(message);
    }
    public static void fragment(Protocol.Fragment f) {
        Session s=session;if(s==null||s.closed||f.epoch()!=s.epoch){if(DebugLog.verbose())DebugLog.log("CLIENT discard epoch={} transfer={} reason=inactive_epoch",f.epoch(),f.transfer());return;}
        long queued=DebugLog.start();s.receive(()->{DebugLog.end(CLIENT_RECEIVE_QUEUE,queued);fragment(s,f);});
    }
    private static void fragment(Session s,Protocol.Fragment f){
        if(s.closed||f.epoch()!=s.epoch)return;
        try {
            boolean plot=s.plotFilter.test(f.x(),f.z());
            ColumnCodec.bounded(f.level(),0,4);checkFragmentBounds(f.totalLength(),f.rawLength(),f.offset(),f.bytes().length,"Invalid fragment range");
            Assembly complete;
            synchronized(s.assemblies) {
                Assembly a=s.assemblies.get(f.transfer());
                if(a==null){if(f.offset()!=0||!plot&&!currentRequest(s,ChunkPos.asLong(f.x(),f.z()),f.requestId()))return;long reservation=reserve(s,f);if(s.memory.addAndGet(reservation)>s.receiveLimit){s.memory.addAndGet(-reservation);throw new IllegalArgumentException("Receive credit exceeded");}a=new Assembly(f,reservation);s.assemblies.put(f.transfer(),a);}
                var h=a.header;if(a.offset!=f.offset()||h.x()!=f.x()||h.z()!=f.z()||h.level()!=f.level()||h.version()!=f.version()||h.totalLength()!=f.totalLength()||h.rawLength()!=f.rawLength()||h.compressed()!=f.compressed())throw new IllegalArgumentException("Inconsistent LOD fragments");
                if(a.bytes!=f.bytes())System.arraycopy(f.bytes(),0,a.bytes,a.offset,f.bytes().length);
                a.offset+=f.bytes().length;s.received+=f.bytes().length;
                var pending=s.pending.get(ChunkPos.asLong(h.x(),h.z()));if(pending!=null&&pending.id()==h.requestId())synchronized(pending){pending.receiving=true;pending.transfer=f.transfer();pending.lastProgress=System.nanoTime();if(a.offset==a.bytes.length)pending.applying=true;}
                a.trace.fragment(f.offset(),f.bytes().length,f.totalLength(),f.rawLength(),1);
                if(a.offset!=a.bytes.length)return;s.assemblies.remove(f.transfer());complete=a;
            }
            {
                long started=System.nanoTime();String result="discarded";try {
                    if(s.closed||s.epoch!=f.epoch())return;
                    long position=ChunkPos.asLong(f.x(),f.z());
                    if(plot||!canApply(s,f.epoch(),position,f.requestId(),f.version())){completed(s,f.epoch(),position,f.requestId(),f.version(),"column");return;}
                    long decode=DebugLog.start();var column=ColumnCodec.decode(new ColumnCodec.Encoded(f.compressed(),f.rawLength(),complete.bytes));complete.trace.decode+=DebugLog.end(CLIENT_DECODE,decode);
                    validateColumn(s,column,f.x(),f.z(),f.version(),f.level(),f.transfer(),f.requestId());
                    boolean applied=CoarseLodReceiver.receive(s.engine,column,s.registries,true,s.saves,
                            ()->canApply(s,f.epoch(),position,f.requestId(),column.version()),complete.trace);
                    if(applied)s.applied++;
                    result="ok";
                    if(DebugLog.verbose())DebugLog.log("CLIENT column epoch={} transfer={} x={} z={} request_id={} level={} version={} latest={} payload_bytes={} raw_bytes={} reservation={} applied={}",s.epoch,f.transfer(),f.x(),f.z(),f.requestId(),f.level(),f.version(),s.versions.getOrDefault(position,0L),complete.bytes.length,f.rawLength(),complete.reservation,applied);
                    completed(s,f.epoch(),position,f.requestId(),f.version(),"column");
                }catch(RuntimeException e){result="failed";failedRequest(s,f.epoch(),f.x(),f.z(),f.requestId());failed(s,e);}
                finally{long paced=System.nanoTime();pace(s,started+complete.trace.lockWait);complete.trace.applied(started,paced,result);s.memory.addAndGet(-complete.reservation);if(session==s&&s.epoch==f.epoch()){complete.trace.receipt();sendToServer(s,new Protocol.Receipt(f.epoch(),f.transfer()));}}
            }
        }catch(RuntimeException e){failed(s,e);}
    }
    public static void reply(Protocol.Reply r){
        Session s=session;if(s!=null)s.receive(()->{try{reply(s,r);}catch(RuntimeException e){failed(s,e);}});
    }
    private static void reply(Session s,Protocol.Reply r){
        if(s.closed||r.epoch()!=s.epoch)return;
        if(DebugLog.verbose())DebugLog.log("CLIENT reply epoch={} x={} z={} request_id={} version={} level={} status={}",r.epoch(),r.x(),r.z(),r.requestId(),r.version(),r.level(),r.status());
        long p=ChunkPos.asLong(r.x(),r.z());
        if(!currentRequest(s,p,r.requestId()))return;
        if(r.status()==0){var request=s.pending.get(p);request.applying=true;completed(s,r.epoch(),p,r.requestId(),r.version(),"unchanged");return;}
        s.pending.remove(p);
        if(r.status()==3){
            if(r.version()<s.versions.getOrDefault(p,0L)){s.invalid.add(p);s.retries.remove(p);refill(s);return;}
            if(desired(s,p)>r.level()){s.invalid.add(p);s.retries.remove(p);refill(s);return;}
            s.budgetInsufficient.put(p,r.level());s.invalid.remove(p);s.retries.remove(p);
            refill(s);return;
        }
        if(r.status()==2&&s.loadedFull.contains(p)){s.fullRetry.add(p);s.retries.remove(p);}
        else retry(s,p,r.status()==1?"server_retry":"unavailable");
        refill(s);
    }
    private static final int APPLY_BATCH_COLUMNS=16,APPLY_BATCH_BYTES=4*1024*1024;
    public static void batchFragment(Protocol.BatchFragment f) {
        Session s=session;if(s==null||s.closed||f.epoch()!=s.epoch){if(DebugLog.verbose())DebugLog.log("CLIENT discard epoch={} transfer={} reason=inactive_epoch",f.epoch(),f.transfer());return;}
        long queued=DebugLog.start();s.receive(()->{DebugLog.end(CLIENT_RECEIVE_QUEUE,queued);batchFragment(s,f);});
    }
    private static void batchFragment(Session s,Protocol.BatchFragment f){
        if(s.closed||s.failed.get()||f.epoch()!=s.epoch)return;
        try {
            checkFragmentBounds(f.totalLength(),f.rawLength(),f.offset(),f.bytes().length,"Invalid batch fragment range");
            BatchAssembly complete;
            synchronized(s.assemblies){
                if(s.closed||s.epoch!=f.epoch())return;
                DiscardedBatch discarded=s.discardedBatches.get(f.transfer());
                if(discarded!=null){
                    if(discarded.totalLength!=f.totalLength()||discarded.offset!=f.offset())throw new IllegalArgumentException("Inconsistent discarded batch fragments");
                    discarded.offset+=f.bytes().length;
                    if(discarded.offset==discarded.totalLength){s.discardedBatches.remove(f.transfer());sendToServer(s,new Protocol.Receipt(f.epoch(),f.transfer()));}
                    return;
                }
                BatchAssembly a=getBatchAssembly(s,f.transfer());
                if(a==null){
                    if(f.offset()!=0)return;
                    if(f.members().stream().noneMatch(m->currentRequest(s,ChunkPos.asLong(m.x(),m.z()),m.requestId()))){
                        int offset=f.bytes().length;
                        if(offset==f.totalLength())sendToServer(s,new Protocol.Receipt(f.epoch(),f.transfer()));
                        else rememberDiscarded(s,f.transfer(),new DiscardedBatch(f.totalLength(),offset));
                        return;
                    }
                    ColumnCodec.bounded(f.members().size(),1,BatchCodec.MAX_COLUMNS);long raw=4;var positions=new LongOpenHashSet(f.members().size());
                    for(var m:f.members()){
                        ColumnCodec.bounded(m.level(),0,4);ColumnCodec.bounded(m.rawLength(),1,ColumnCodec.MAX_BYTES);raw+=4L+m.rawLength();
                        if(!positions.add(ChunkPos.asLong(m.x(),m.z())))throw new IllegalArgumentException("Duplicate batch column");
                    }
                    if(raw!=f.rawLength())throw new IllegalArgumentException("Batch raw length mismatch");
                    long reservation=Protocol.batchReservation(f.totalLength(),f.rawLength(),f.members(),s.hello.maxY()-s.hello.minY());
                    if(s.memory.addAndGet(reservation)>s.receiveLimit){s.memory.addAndGet(-reservation);throw new IllegalArgumentException("Receive batch credit exceeded");}
                    a=new BatchAssembly(f,reservation);putBatchAssembly(s,f.transfer(),a);
                }
                var h=a.header;if(a.offset!=f.offset()||h.totalLength()!=f.totalLength()||h.rawLength()!=f.rawLength()||h.compressed()!=f.compressed())throw new IllegalArgumentException("Inconsistent batch fragments");
                if(a.bytes!=f.bytes())System.arraycopy(f.bytes(),0,a.bytes,a.offset,f.bytes().length);
                a.offset+=f.bytes().length;s.received+=f.bytes().length;
                a.lastProgress=System.nanoTime();
                boolean first=f.offset()==0,last=a.offset==a.bytes.length;
                if(first||last)for(var m:h.members()){
                    var pending=s.pending.get(ChunkPos.asLong(m.x(),m.z()));
                    if(pending!=null&&pending.id()==m.requestId())synchronized(pending){
                        if(first){pending.receiving=true;pending.transfer=f.transfer();pending.lastProgress=a.lastProgress;}
                        if(last)pending.applying=true;
                    }
                }
                a.trace.fragment(f.offset(),f.bytes().length,f.totalLength(),f.rawLength(),a.header.members().size());
                if(a.offset!=a.bytes.length)return;removeBatchAssembly(s,f.transfer());complete=a;
            }
            {
                long started=System.nanoTime();String result="discarded";
                try{
                    if(s.closed||s.epoch!=f.epoch())return;
                    long decode=DebugLog.start();byte[] raw=ColumnCodec.decompressUnowned(new ColumnCodec.Encoded(f.compressed(),f.rawLength(),complete.bytes));
                    var buffer=java.nio.ByteBuffer.wrap(raw,0,f.rawLength());var members=complete.header.members();
                    if(buffer.getInt()!=members.size())throw new IllegalArgumentException("Batch column count mismatch");
                    // Validate the whole frame before preparing or applying any column.
                    int[] offsets=new int[members.size()];
                    for(int i=0;i<offsets.length;i++){
                        int length=members.get(i).rawLength();
                        if(buffer.remaining()<4||buffer.getInt()!=length||buffer.remaining()<length)throw new IllegalArgumentException("Invalid batch column length");
                        offsets[i]=buffer.position();buffer.position(offsets[i]+length);
                    }
                    if(buffer.hasRemaining())throw new IllegalArgumentException("Trailing batch bytes");
                    complete.trace.decode+=DebugLog.end(CLIENT_DECODE,decode);
                    var coverage=VoxyBridge.coverage(s.engine);
                    var prepared=new CoarseLodReceiver.PreparedColumn[Math.min(members.size(),APPLY_BATCH_COLUMNS)];
                    for(int start=0,end;start<offsets.length;start=end){
                        int preparedBytes=0;
                        boolean needsCoverage=false;
                        // Finish decoding and mapping the microbatch before publishing any of its columns.
                        for(end=start;end<offsets.length&&end-start<prepared.length;end++){
                            if(s.closed||s.epoch!=f.epoch())return;
                            var m=members.get(end);long p=ChunkPos.asLong(m.x(),m.z());
                            if(!s.plotFilter.test(m.x(),m.z())&&canApply(s,f.epoch(),p,m.requestId(),m.version())){
                                if(preparedBytes!=0&&preparedBytes+m.rawLength()>APPLY_BATCH_BYTES)break;
                                var scratch=decodeScratch(s,end-start);
                                decode=DebugLog.start();var column=ColumnCodec.decodeRawInto(raw,offsets[end],m.rawLength(),31,scratch);complete.trace.decode+=DebugLog.end(CLIENT_DECODE,decode);
                                validateColumn(s,column,m.x(),m.z(),m.version(),m.level(),f.transfer(),m.requestId());
                                prepared[end-start]=CoarseLodReceiver.prepare(s.engine,column,s.registries);
                                preparedBytes+=m.rawLength();
                            }else if(!currentRequest(s,p,m.requestId()))continue;
                            needsCoverage=true;
                        }
                        if(!needsCoverage)continue;
                        long lock=System.nanoTime();
                        synchronized(coverage){
                            complete.trace.lockWait+=System.nanoTime()-lock;
                            DebugLog.end(CLIENT_COVERAGE_LOCK,DebugLog.enabled()?lock:0);
                            for(int i=start;i<end;i++){
                                if(s.closed||s.epoch!=f.epoch())return;
                                var m=members.get(i);long p=ChunkPos.asLong(m.x(),m.z());
                                var column=prepared[i-start];
                                if(column!=null){
                                    prepared[i-start]=null;
                                    boolean applied=CoarseLodReceiver.applyPrepared(s.engine,column,true,s.saves,
                                            ()->canApply(s,f.epoch(),p,m.requestId(),column.column().version()),complete.trace,true);
                                    if(applied)s.applied++;
                                    if(DebugLog.verbose())DebugLog.log("CLIENT column epoch={} transfer={} x={} z={} request_id={} level={} version={} latest={} raw_bytes={} applied={}",f.epoch(),f.transfer(),m.x(),m.z(),m.requestId(),m.level(),m.version(),s.versions.getOrDefault(p,0L),m.rawLength(),applied);
                                }
                                completed(s,f.epoch(),p,m.requestId(),m.version(),"batch");
                            }
                            s.saves.flushIfFull();
                        }
                    }
                    result="ok";
                }catch(RuntimeException e){
                    result="failed";
                    for(var member:complete.header.members())failedRequest(s,f.epoch(),member.x(),member.z(),member.requestId());
                    failBatch(s,e);
                }
                finally{long paced=System.nanoTime();pace(s,started+complete.trace.lockWait);complete.trace.applied(started,paced,result);s.memory.addAndGet(-complete.reservation);if(session==s&&s.epoch==f.epoch()){complete.trace.receipt();sendToServer(s,new Protocol.Receipt(f.epoch(),f.transfer()));}}
            }
        }catch(RuntimeException e){failBatch(s,e);}
    }
    private static void failBatch(Session s,RuntimeException e){
        try{s.saves.finish();}
        catch(RuntimeException sup){e.addSuppressed(sup);}
        failed(s,e);
    }
    public static void abort(Protocol.Abort a){Session s=session;if(s!=null)s.receive(()->{try{abort(s,a);}catch(RuntimeException e){failed(s,e);}});}
    private static void invalidateAbortedRequest(Session s,int x,int z,long requestId){
        long p=ChunkPos.asLong(x,z);
        if(currentRequest(s,p,requestId)){s.pending.remove(p);s.invalid.add(p);}
    }
    private static void abort(Session s,Protocol.Abort a){
        if(s.closed||s.epoch!=a.epoch())return;
        synchronized(s.assemblies){
            s.discardedBatches.remove(a.transfer());
            Assembly removed=s.assemblies.remove(a.transfer());
            if(removed!=null){s.memory.addAndGet(-removed.reservation);invalidateAbortedRequest(s,removed.header.x(),removed.header.z(),removed.header.requestId());}
            BatchAssembly batch=removeBatchAssembly(s,a.transfer());
            if(batch!=null){s.memory.addAndGet(-batch.reservation);for(var m:batch.header.members())invalidateAbortedRequest(s,m.x(),m.z(),m.requestId());}
        }
        sendToServer(s,new Protocol.Receipt(a.epoch(),a.transfer()));
    }
    public static void dirty(Protocol.Dirty d) {
        if(!DistantConfig.RECEIVE.get()){synchronized(initialVersions){initialVersions.clear();}return;}
        var hello=greeting;if(hello==null||!hello.dimension().equals(d.dimension())){
            if(DebugLog.verbose())DebugLog.log("CLIENT revision_discard dimension={} x={} z={} version={} reason=inactive_dimension",d.dimension(),d.x(),d.z(),d.version());
            return;
        }
        Session s=session;if(s!=null&&s.closed)return;
        if(s==null){
            var mc=Minecraft.getInstance();var level=mc==null?null:mc.level;
            if(level!=null&&level.dimension().location().toString().equals(d.dimension())&&SableBridge.isPlotChunk(level,d.x(),d.z()))return;
        }
        if(DebugLog.verbose())DebugLog.log("CLIENT revision dimension={} x={} z={} version={} vanilla={}",d.dimension(),d.x(),d.z(),d.version(),d.vanilla());
        long pos=ChunkPos.asLong(d.x(),d.z());
        if(s==null)synchronized(initialVersions){
            if(!DistantConfig.RECEIVE.get()){initialVersions.clear();return;}
            if(greeting!=hello)return;
            s=session;
            if(s==null){
                initialVersions.merge(pos,d.version(),Math::max);
                if(initialVersions.size()>INITIAL_VERSION_LIMIT)initialVersions.pollFirstEntry();
                return;
            }
        }
        if(!ownsCoverage(s)||s.hello!=hello||s.plotFilter.test(d.x(),d.z()))return;
        long previous=s.versions.getOrDefault(pos,0L);s.versions.merge(pos,d.version(),Math::max);
        if(!s.latestSnapshots.isEmpty())invalidateSnapshots(s,d.x(),d.z());
        if(d.vanilla())s.vanillaDirty.add(pos);
        else{
            // Preserve a revision advance even if a duplicate or an older notification follows it.
            s.pendingRemoteDirty.merge(pos,new DirtyUpdate(d,previous),(a,b)->new DirtyUpdate(
                    a.dirty().version()>=b.dirty().version()?a.dirty():b.dirty(),Math.min(a.previous(),b.previous())));
            queueRemoteDirty(s);
        }
    }
    private static void queueRemoteDirty(Session s){
        if(s.closed||s.failed.get()||!s.dirtyDrainQueued.compareAndSet(false,true))return;
        if(!s.offer(()->{
            try{drainRemoteDirty(s);}catch(RuntimeException e){failed(s,e);}
            finally{
                s.dirtyDrainQueued.set(false);
                if(!s.pendingRemoteDirty.isEmpty())queueRemoteDirty(s);
            }
        }))s.dirtyDrainQueued.set(false); // The next tick can drain updates even when the queue is full.
    }
    private static void drainRemoteDirty(Session s){
        for(long pos:s.pendingRemoteDirty.keySet()){
            if(s.closed)return;
            var update=s.pendingRemoteDirty.remove(pos);
            dirty(s,update.dirty(),pos,update.previous());
        }
    }
    /** Main-thread reply, ordered after the vanilla packets whose revision it confirms. */
    public static void revision(Protocol.RevisionReply reply){
        Session s=session;if(s==null||s.closed||s.epoch!=reply.epoch())return;
        long p=ChunkPos.asLong(reply.x(),reply.z());var pending=s.pending.get(p);
        if(pending==null||!pending.revision||pending.id()!=reply.requestId())return;
        if(SableBridge.isPlotChunk(s.level,reply.x(),reply.z())){
            s.receive(()->{if(!s.closed&&s.epoch==reply.epoch()&&s.pending.remove(p,pending))refill(s);});
            return;
        }
        boolean loaded=s.level.getChunkSource().getChunk(reply.x(),reply.z(),ChunkStatus.FULL,false)!=null;
        if(loaded&&reply.version()!=0)dirty(new Protocol.Dirty(s.hello.dimension(),reply.x(),reply.z(),reply.version(),true));
        if(!loaded)evictMissingVanilla(s,p);
        if(DebugLog.verbose())DebugLog.log("CLIENT revision_reply epoch={} x={} z={} request_id={} version={} loaded={}",reply.epoch(),reply.x(),reply.z(),reply.requestId(),reply.version(),loaded);
        s.receive(()->{try{
            if(s.closed||s.epoch!=reply.epoch()||!s.pending.remove(p,pending))return;
            if(!loaded){s.unloaded.remove(p);requeueUnloaded(s,p);}
            else if(reply.version()!=0){s.retries.remove(p);s.fullRetry.add(p);}
            else retry(s,p,"revision_unavailable");
            refill(s);
        }catch(RuntimeException e){failed(s,e);}});
    }
    private static void dirty(Session s,Protocol.Dirty d,long pos,long previous){
        if(s.closed||s.plotFilter.test(d.x(),d.z()))return;
        s.checked.remove(pos);s.retries.remove(pos);if(d.version()>previous)s.budgetInsufficient.remove(pos);if(!d.vanilla())s.invalid.add(pos);
        // A revision applies to the whole column, even when vanilla changed only one section.
        // Recapture loaded columns after the following vanilla packet has run on the main thread.
        s.fullRetry.add(pos);
        // Keep the existing render hierarchy while requiring a fresh revision for cache hits.
        var coverage=VoxyBridge.coverage(s.engine);
        synchronized(coverage){
            if(!ownsCoverage(s))return;
            coverage.restrict(d.x(),d.z(),s.hello.minY(),s.hello.maxY(),d.version());
            // A delayed directory reply must compare against the restricted column, not its old cached stamp.
            s.discovery.updated(pos,coverage.directoryColumn(d.x(),d.z()));
        }
    }
    public static boolean handles(WorldEngine world){Session s=session;return s!=null&&s.engine==world&&ownsCoverage(s);}
    public static float renderRadiusSquared(){Session s=session;if(s==null||!ownsCoverage(s))return -1;float blocks=Math.min(s.radius,VoxyBridge.radiusChunks())*16f;return blocks*blocks;}
    public static void lightPending(net.minecraft.client.multiplayer.ClientLevel level,int x,int z){
        if(SableBridge.isPlotChunk(level,x,z))return;
        if(lightLevel!=level){lightLevel=level;lightReady.clear();}
        lightReady.remove(ChunkPos.asLong(x,z));
        Session s=session;if(s!=null&&s.level==level)invalidateSnapshots(s,x,z);
    }
    public static void chunkUpdated(net.minecraft.client.multiplayer.ClientLevel level,int x,int z){
        Session s=session;
        if(s==null||s.closed||s.level!=level||s.plotFilter.test(x,z))return;
        long p=ChunkPos.asLong(x,z);
        if(level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false)!=null)s.loadedFull.add(p);
        else if(s.loadedFull.contains(p))evictMissingVanilla(s,p);
    }
    public static void lightApplied(net.minecraft.client.multiplayer.ClientLevel level,int x,int z){
        if(SableBridge.isPlotChunk(level,x,z))return;
        if(lightLevel!=level){lightLevel=level;lightReady.clear();}
        long p=ChunkPos.asLong(x,z);
        Session s=session;
        if(level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false)==null){
            if(s!=null&&s.level==level&&!s.closed&&s.loadedFull.contains(p))evictMissingVanilla(s,p);
            return;
        }
        lightReady.add(p);
        if(s!=null&&s.level==level&&!s.closed){
            s.loadedFull.add(p);invalidateSnapshots(s,x,z);s.captures.put(p,0);
            var waiting=s.waitingLightSections.remove(p);
            if(waiting!=null){
                if(s.sectionCaptures instanceof LongLinkedOpenHashSet fast)fast.addAll(waiting);
                else s.sectionCaptures.addAll(waiting);
            }
        }
    }
    public static void unload(LevelChunk chunk){
        if(SableBridge.isPlotChunk(chunk))return;
        long p=chunk.getPos().toLong();
        if(chunk.getLevel()==lightLevel)lightReady.remove(p);
        Session s=session;
        if(s==null){
            var mc=Minecraft.getInstance();
            if(mc!=null&&chunk.getLevel()==mc.level)synchronized(initialVersions){
                if(greeting!=null&&greeting.dimension().equals(chunk.getLevel().dimension().location().toString()))initialVersions.remove(p);
            }
            return;
        }
        if(s.closed||chunk.getLevel()!=s.level)return;
        evictMissingVanilla(s,p);
    }
    private static void evictMissingVanilla(Session s,long p){
        s.loadedFull.remove(p);
        if(lightLevel==s.level)lightReady.remove(p);
        s.captures.remove(p);s.captureRequested.remove(p);s.fullRetry.remove(p);s.waitingLightSections.remove(p);
        invalidateSnapshots(s,ChunkPos.getX(p),ChunkPos.getZ(p));
        s.unloaded.add(p);
    }
    private static void checkVanillaColumns(Session s,int x,int z,int view){
        boolean check=s.vanillaView<0||view<s.vanillaView||Math.abs((long)x-s.vanillaCheckX)>4||Math.abs((long)z-s.vanillaCheckZ)>4;
        s.vanillaView=view;
        if(!check)return;
        s.vanillaCheckX=x;s.vanillaCheckZ=z;
        // The vanilla cache also retains padding outside the effective render distance.
        var cache=s.level.getChunkSource();
        for(long p:s.loadedFull)if(cache.getChunk(ChunkPos.getX(p),ChunkPos.getZ(p),ChunkStatus.FULL,false)==null)evictMissingVanilla(s,p);
    }
    public static boolean full(WorldEngine world,LevelChunk chunk) {
        if(SableBridge.isPlotChunk(chunk))return true;
        Session s=session;if(s==null||s.engine!=world||!ownsCoverage(s))return false;
        if(maintenancePaused)return true;
        long p=chunk.getPos().toLong();s.loadedFull.add(p);
        if(s.captures.putIfAbsent(p,0)==null)invalidateSnapshots(s,chunk.getPos().x,chunk.getPos().z);return true;
    }
    public static void snapshot(WorldEngine world,LevelChunkSection section,int x,int y,int z,DataLayer block,DataLayer sky) {
        if(maintenancePaused)return;
        Session s=session;if(s==null||s.engine!=world||!ownsCoverage(s)||SableBridge.isPlotChunk(s.level,x,z))return;
        long key=SectionPos.asLong(x,y,z);
        s.latestSnapshots.remove(key);
        if(s.sectionCaptures instanceof LongLinkedOpenHashSet fast)fast.add(key);
        else s.sectionCaptures.add(key);
    }
    private static int captureSectionEntry(Session s,long key){
        int x=SectionPos.x(key),y=SectionPos.y(key),z=SectionPos.z(key);long p=ChunkPos.asLong(x,z);
        if(SableBridge.isPlotChunk(s.level,x,z))return 0;
        var chunk=s.level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
        if(chunk==null){evictMissingVanilla(s,p);return 0;}
        if(!lightReady.contains(p)){
            DebugLog.count(CLIENT_SNAPSHOT_WAIT_LIGHT);
            var waiting=s.waitingLightSections.get(p);
            if(waiting==null){waiting=new LongLinkedOpenHashSet();s.waitingLightSections.put(p,waiting);}
            waiting.add(key);
            return 0;
        }
        if(s.latestSnapshots.containsKey(key))return 2;
        return capture(s,chunk,y)?0:1;
    }
    static void tickCapture(Session s,long now){
        if(!s.captureThrottled||now-s.lastCaptureAt>=TimeUnit.MILLISECONDS.toNanos(25)){
            if(!s.captures.isEmpty()||!s.sectionCaptures.isEmpty()||!s.captureRequested.isEmpty()){
                s.lastCaptureAt=now;
                s.captureThrottled=true;
            }
            capture(s);
        }
    }
    private static void capture(Session s){
        if(maintenancePaused)return;
        if(VoxyBridge.backedUp(s.engine)){DebugLog.count(CLIENT_REQUEST_BACKLOG);return;}
        long deadline=System.nanoTime()+500_000L;
        for(long p:s.captureRequested){if(System.nanoTime()>=deadline)break;if(s.captureRequested.remove(p))s.captures.put(p,0);}
        if(s.worker.getQueue().size()>=256||s.snapshotMemory.get()+ChunkSnapshot.RESERVED_BYTES>s.snapshotLimit)return;
        if(s.sectionCaptures instanceof LongLinkedOpenHashSet fast){
            for(var it=fast.iterator();it.hasNext()&&System.nanoTime()<deadline;){
                int outcome=captureSectionEntry(s,it.nextLong());
                if(outcome==1)return;
                if(outcome==0)it.remove();
            }
        }else{
            for(var it=s.sectionCaptures.iterator();it.hasNext()&&System.nanoTime()<deadline;){
                int outcome=captureSectionEntry(s,it.next());
                if(outcome==1)return;
                if(outcome==0)it.remove();
            }
        }
        for(var it=s.captures.entrySet().iterator();it.hasNext()&&System.nanoTime()<deadline;){
            var entry=it.next();long p=entry.getKey();int x=ChunkPos.getX(p),z=ChunkPos.getZ(p);
            if(SableBridge.isPlotChunk(s.level,x,z)){it.remove();continue;}
            var chunk=s.level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
            if(chunk==null){it.remove();evictMissingVanilla(s,p);continue;}
            if(!lightReady.contains(p)){DebugLog.count(CLIENT_SNAPSHOT_WAIT_LIGHT);it.remove();continue;}
            if(s.versions.getOrDefault(p,0L)==0){s.fullRetry.add(p);DebugLog.count(CLIENT_SNAPSHOT_WAIT_VERSION);it.remove();continue;}
            int section=entry.getValue();
            while(section<chunk.getSectionsCount()&&System.nanoTime()<deadline){
                int y=chunk.getMinSection()+section;
                if(s.latestSnapshots.containsKey(SectionPos.asLong(x,y,z)))break;
                if(!capture(s,chunk,y))return;
                entry.setValue(++section);
            }
            if(section==chunk.getSectionsCount())it.remove();
        }
    }
    private static boolean capture(Session s,LevelChunk chunk,int y){
        if(VoxyBridge.backedUp(s.engine)){DebugLog.count(CLIENT_REQUEST_BACKLOG);return false;}
        int x=chunk.getPos().x,z=chunk.getPos().z;long p=chunk.getPos().toLong(),key=SectionPos.asLong(x,y,z),version=s.versions.getOrDefault(p,0L);
        if(version==0){s.fullRetry.add(p);DebugLog.count(CLIENT_SNAPSHOT_WAIT_VERSION);return true;}
        if(s.worker.getQueue().size()>=256)return false;
        long bytes=ChunkSnapshot.RESERVED_BYTES;
        if(s.snapshotMemory.addAndGet(bytes)>s.snapshotLimit){s.snapshotMemory.addAndGet(-bytes);return false;}s.memory.addAndGet(bytes);
        var snapshot=ChunkSnapshot.captureForClient(s.level,chunk,y-chunk.getMinSection());int epoch=s.epoch;
        // Retire only a queued predecessor after the new immutable capture exists.
        DebugLog.count(CLIENT_SNAPSHOT_CAPTURE);s.latestSnapshots.put(key,snapshot);
        if(!s.offer(()->{
            long started=0;try{synchronized(VoxyBridge.coverage(s.engine)){if(ownsCoverage(s)&&s.epoch==epoch&&version>=s.versions.getOrDefault(p,0L)){if(s.latestSnapshots.get(key)==snapshot){started=System.nanoTime();VoxyBridge.ingestRemote(s.engine,snapshot,version);var stamp=VoxyBridge.coverage(s.engine).directoryColumn(x,z);s.discovery.updated(p,stamp.version()>=s.versions.getOrDefault(p,0L)?stamp:new CoverageStore.Stamp(0,5));}else DebugLog.count(CLIENT_SNAPSHOT_SUPERSEDED);}}}
            catch(RuntimeException e){failed(s,e);}finally{s.latestSnapshots.remove(key,snapshot);if(started!=0)pace(s,started);s.memory.addAndGet(-bytes);s.snapshotMemory.addAndGet(-bytes);}
        })){
            s.latestSnapshots.remove(key,snapshot);
            s.memory.addAndGet(-bytes);s.snapshotMemory.addAndGet(-bytes);return false;
        }
        return true;
    }
    private static void invalidateSnapshots(Session s,int x,int z){
        for(int y=s.hello.minY();y<s.hello.maxY();y++)s.latestSnapshots.remove(SectionPos.asLong(x,y,z));
    }
    private static void pace(Session s,long started){
        double duty=DistantConfig.RECEIVE_DUTY.get();long now=System.nanoTime();
        if(duty==1||s.closed){s.paceDebt=0;s.paceAt=now;return;}
        // Callers exclude coverage-lock waits; that blocked time also pays pending rest.
        // Idle time pays pending rest; retain oversleep credit for the next work.
        if(s.paceAt!=0&&s.paceDebt>0)s.paceDebt=Math.max(0,s.paceDebt-(started-s.paceAt));
        s.paceDebt+=(long)((now-started)*(1/duty-1));
        // Windows sub-millisecond parks can each cost a full scheduler interval.
        if(s.paceDebt>=1_000_000L){
            long timing=DebugLog.start(),parked=System.nanoTime();
            long remaining=s.paceDebt;
            while(remaining>=1_000_000L&&!s.closed&&!Thread.currentThread().isInterrupted()){
                LockSupport.parkNanos(remaining);
                remaining=s.paceDebt-(System.nanoTime()-parked);
            }
            s.paceDebt-=System.nanoTime()-parked;DebugLog.end(CLIENT_PACE,timing);
        }
        s.paceAt=System.nanoTime();
    }
    private static void failed(Session s,RuntimeException e){
        if(s.closed||!s.failed.compareAndSet(false,true))return;
        failure=e.toString();LOG.error("Voxy Distant receive failed: world={} dimension={} epoch={} pending={} reserved_bytes={} worker_queue={} request_state={}",s.hello.world(),s.hello.dimension(),s.epoch,s.pending.size(),s.memory.get(),s.worker.getQueue().size(),s.requestState,e);
        Minecraft.getInstance().execute(()->{if(session==s){sendToServer(s,new Protocol.Requests(sequence.incrementAndGet(),0,s.view,DistantConfig.DOWNLOAD_KBPS.get(),s.networkCapacity,List.of()));close();greeting=null;}});
    }
    public static String status(){
        if(maintenancePaused)return "服务端正在导入远景";
        Session s=session;
        if(s==null){
            if(!failure.isEmpty())return failure;
            if(!DistantConfig.RECEIVE.get())return "服务端远景接收已关闭";
            if(greeting!=null&&!VoxyBridge.enabled())return "等待开启 Voxy 渲染";
            return "无服务端远景会话";
        }
        return String.format(Locale.ROOT,"接收 %d 列 · %.1f MiB · 缓冲 %.1f MiB · 请求 %d%s",s.applied,s.received/1048576.0,s.memory.get()/1048576.0,s.pending.size(),s.budgetInsufficient.isEmpty()?"":" · 信用不足 "+s.budgetInsufficient.size()+" 列");
    }
    public static void close(){
        Session s=session;if(s==null)return;
        s.closed=true;session=null;me.cortex.voxy.common.world.remote.RemoteLodHooks.radiusSquared=-1;
        s.waitingLightSections.clear();
        retired.add(s);
        // Start a worker even if the session closed before processing its first task.
        s.worker.getQueue().clear();s.worker.prestartCoreThread();
        s.worker.shutdown();LockSupport.unpark(s.workerThread);
        try{
            if(DebugLog.enabled()){
                DebugLog.log("CLIENT close world={} dimension={} epoch={} applied={} payload_bytes={} pending={} reserved_bytes={} worker_queue={}",s.hello.world(),s.hello.dimension(),s.epoch,s.applied,s.received,s.pending.size(),s.memory.get(),s.worker.getQueue().size());
                DebugLog.timings("CLIENT");me.cortex.voxy.common.world.remote.RemoteLodDiagnostics.timings();
            }
        }catch(RuntimeException e){LOG.warn("Voxy Distant close diagnostics failed",e);}
    }
    public static void shutdown(){shutdown(10_000,1_000);}
    static void shutdown(long gracefulMillis,long forcedMillis){
        close();
        for(Session s:retired)LockSupport.unpark(s.workerThread);
        try{
            if(!awaitWorkers(gracefulMillis)){
                LOG.warn("Voxy Distant receive worker shutdown timed out; interrupting remaining workers");
                interruptWorkers();
                awaitWorkers(forcedMillis);
            }
        }catch(InterruptedException e){
            interruptWorkers();
            Thread.currentThread().interrupt();
        }finally{retired.removeIf(s->s.workerStopped.getCount()==0);}
    }
    private static boolean awaitWorkers(long timeoutMillis)throws InterruptedException{
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        for(Session s:retired)while(s.workerStopped.getCount()!=0){
            long remaining=deadline-System.nanoTime();if(remaining<=0)return false;
            LockSupport.unpark(s.workerThread);
            s.workerStopped.await(Math.min(remaining,TimeUnit.MILLISECONDS.toNanos(50)),TimeUnit.NANOSECONDS);
        }
        return true;
    }
    private static void interruptWorkers(){
        for(Session s:retired)if(s.workerStopped.getCount()!=0){s.worker.shutdownNow();LockSupport.unpark(s.workerThread);}
    }
    private RemoteClient(){}
}
