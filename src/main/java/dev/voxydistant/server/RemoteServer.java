package dev.voxydistant.server;

//? if >=1.21.1 {
import dev.voxydistant.objects.VetturaRoadData;
import dev.voxydistant.objects.VetturaRoadPackets;
import dev.voxydistant.objects.VetturaRoadBlocks;
import dev.voxydistant.server.objects.VetturaRoadServer;
//?}
import dev.voxydistant.DebugLog;
import static dev.voxydistant.DebugLog.Metric.*;

import com.mojang.logging.LogUtils;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.config.*;
import dev.voxydistant.data.*;
import dev.voxydistant.generation.ChunkSnapshot;
import dev.voxydistant.movement.RequestShape;
import dev.voxydistant.network.*;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.commands.Commands;
import net.minecraft.commands.CommandSourceStack;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.network.chat.Component;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/** Server-thread session ownership; workers see snapshots and immutable keys only. */
public final class RemoteServer {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static final TicketType<ChunkPos> TICKET = TicketType.create("voxy_distant_remote", Comparator.comparingLong(ChunkPos::toLong));
    private static volatile RemoteServer instance;
    private final MinecraftServer server;
    private final LinkedHashMap<UUID, Session> players = new LinkedHashMap<>();
    private final LinkedHashMap<Key, Work> work = new LinkedHashMap<>();
    private final List<Work> foregroundWork=new ArrayList<>(), backgroundWork=new ArrayList<>();
    private final List<Work> generationWaiters=new ArrayList<>();
    private int waitingGeneration;
    private final LinkedHashMap<Key, Long> dirty = new LinkedHashMap<>();
    private final Set<Key> missingChecks = new LinkedHashSet<>();
    private final Map<Key,Set<Directory>> directoriesByRegion=new HashMap<>();
    private final LinkedHashMap<Key, LodDatabase.Pending> refreshPending = new LinkedHashMap<>(), missingPending = new LinkedHashMap<>();
    private final ConcurrentHashMap<Key, Long> versions = new ConcurrentHashMap<>();
    private final RegionMetaCache regionMetaCache = new RegionMetaCache();
    private final Map<Key, Int2LongOpenHashMap> warmingRegions = new HashMap<>();
    private long databaseGeneration;
    private final Map<Key,Integer> lastChangeTick=new HashMap<>();
    private final Set<Key> lightChanges=ConcurrentHashMap.newKeySet();
    private final LinkedHashSet<Key> savedUnloads=new LinkedHashSet<>();
    private final ThreadPoolExecutor workers;
    private final ByteBudget totalBudget = new ByteBudget();
    private final ByteBudget objectBudget = new ByteBudget();
    private final ByteBudget objectShapeBudget = new ByteBudget();
    private final Map<UUID, ByteBudget> localObjectBudgets = new HashMap<>();
    private final ObjectSendArbiter objectSends = new ObjectSendArbiter();
    private final Map<UUID, ServerPlayer> objectSendPeers = new HashMap<>();
    private final LoadGovernor governor = new LoadGovernor();
    private static final long VERSION_RANGE=1L<<20;
    private final AtomicLong sequence = new AtomicLong();
    private volatile long versionLimit;
    private boolean reservingVersions;
    private int nextReservationTick;
    private final Set<Key> deferredDirty=new LinkedHashSet<>();
    private final AtomicLong dirtyWrites=new AtomicLong();
    private DirtyBatch dirtyInFlight;
    private volatile LodDatabase database;
    private String world;
    private volatile boolean stopping;
    public record TrackRead( dev.voxydistant.objects.create.TrackData.StraightChunk chunk, boolean available) {}
    public enum TrackReadAdmission { ACCEPTED, BUSY, DEFERRED, UNAVAILABLE }
    private TrackQuery trackQuery;
    //? if >=1.21.1 {
    private RoadQuery roadQuery;
    private long roadOversizeLog;
    public record RoadRead(VetturaRoadPackets.ChunkAdded packet, boolean available, boolean hasRoad) {}
    private static final class RoadQuery {
        final VetturaRoadData.ChunkKey key;
        final long version, bytes;
        final ServerLevel level;
        final LevelChunk live;
        final VetturaRoadReader.Live capture;
        final java.util.function.Consumer<RoadRead> done;
        CompletableFuture<Optional<net.minecraft.nbt.CompoundTag>> saved;
        boolean submitted, invalidated;
        RoadQuery(VetturaRoadData.ChunkKey key, long version, long bytes, ServerLevel level, LevelChunk live, java.util.function.Consumer<RoadRead> done) {
            this.key = key; this.version = version; this.bytes = bytes; this.level = level; this.live = live; this.done = done;
            this.capture = live == null ? null : new VetturaRoadReader.Live();
        }
    }
    //?}
    private long trackReadBytes, trackReads, trackStale;
    private long trackMemoryDeferrals, trackLastDeferredBytes;
    private static final class TrackQuery {
        CompletableFuture<Optional<net.minecraft.nbt.CompoundTag>> savedRead;
        boolean invalidated;
        final dev.voxydistant.objects.create.TrackData.ChunkKey key;
        final java.util.function.Consumer<TrackRead> done;
        final List<ChunkSnapshot> snapshots = new ArrayList<>();
        final long version, bytes;
        final LevelChunk live;
        final Set<Integer> unsupported;
        boolean submitted;
        int sectionCursor;
        TrackQuery(dev.voxydistant.objects.create.TrackData.ChunkKey key, long version, long bytes, LevelChunk live, Set<Integer> unsupported, java.util.function.Consumer<TrackRead> done) {
            this.key = key; this.version = version; this.bytes = bytes; this.live = live; this.unsupported = unsupported; this.done = done;
        }
    }
    private long configRevision;
    private DistanceBands parsedBands;
    private List<? extends String> bandSettings=List.of();
    private ConfigChange configChange;
    private final ConcurrentLinkedQueue<Runnable> completions=new ConcurrentLinkedQueue<>();
    private final AtomicBoolean pumpQueued=new AtomicBoolean();
    private volatile int budgetTick = Integer.MIN_VALUE;
    private volatile long budgetUsedNanos;
    private volatile boolean budgetRanThisTick;
    private record ConfigChange(ServerSettings.Snapshot before, ServerSettings.Snapshot after,
                                java.util.function.BooleanSupplier allowed, java.util.function.Consumer<String> done) {}
    private boolean reopening;
    private String configRestoreError;
    private long memory, cacheReadMemory, batchMemory, sentBytes, completed, hits, misses, transferSequence, last = System.nanoTime();
    private int cacheActive, generationActive;
    private boolean preferDirectory;
    private double cacheTokens;
    private double backgroundTokens;
    private int backgroundActive, backgroundScanTick;
    private boolean backgroundScanning;
    private byte[] refreshCursor, missingCursor;
    private long backgroundCompleted, backgroundRetried;
    private long debugAt;
    private final long started=System.nanoTime();
    private double tokens;
    private int cursor, sendCursor, ticks;
    private long sendPass;
    private String failure = "", reason = "初始化数据库";
    private final long[] sentLevels = new long[5];
    private final long[] batchFlushes=new long[4]; // full, budget, tail, tick
    private long debugHits,debugMisses,debugTicks;
    private final Map<String,Integer> debugReasons=new LinkedHashMap<>();
    private final Map<String,Integer> debugWaitTicks=new LinkedHashMap<>();
    private LoadGovernor.Settings debugThrottleSettings;
    private LoadGovernor.State debugThrottleState;
    private double debugMinTps=20,debugMaxMspt,debugMaxTickMillis;
    private long debugLastTick;
    private int debugMissing,debugStale;
    private MaintenanceTask maintenance;
    private MaintenanceTask lastMaintenance;
    private volatile boolean maintenancePaused;
    private volatile Thread maintenanceScanner;
    private volatile boolean importStorageFailed;
    private static final long IMPORT_LOG_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(10);
    private boolean exclusiveImport() { return maintenance!=null && maintenance.type==MaintenanceType.IMPORT; }
    private record ImportDimension(RegionNbtImporter parser,int minSection,int sections,
                                   net.minecraft.world.level.chunk.storage.IOWorker io,Semaphore reads) {}
    private record ImportRegion(ResourceKey<Level> dimension,Path file,int x,int z,SableBridge.ChunkPredicate plotFilter) {}

    private enum MaintenanceType { PREGEN, IMPORT }
    private static final class MaintenanceEntry {
        final Key key;
        final Path regionFile;
        final ChunkPos position;
        MaintenanceEntry(Key key) { this.key = key; this.regionFile = null; this.position = null; }
        MaintenanceEntry(Key key, Path regionFile, ChunkPos position) {
            this.key = key; this.regionFile = regionFile; this.position = position;
        }
    }
    private static final class MaintenanceTask {
        final MaintenanceType type;
        final boolean missingOnly;
        final ArrayBlockingQueue<MaintenanceEntry> queue = new ArrayBlockingQueue<>(4096);
        final ArrayDeque<MaintenanceEntry> pending = new ArrayDeque<>();
        volatile boolean scanning, cancelled, inventorying, inventoryReady, scannerReadingDb;
        volatile long scanned, queued, completed, skipped, failed, total, scanFailures, unreadable;
        volatile long expectedColumns, candidateDone, alreadyCovered;
        volatile int regionTotal, inventoriedRegions, regionsScanned;
        int radius, centerX, centerZ;
        volatile int active;
        final long started=System.nanoTime();
        long ended, version, importingAt, drainedAt, syncedAt, lastProgressLogAt;
        boolean inventoryLogged, syncLogged;
        volatile MaintenanceProgress progress = new MaintenanceProgress(started);
        volatile long importMemory;
        volatile String phase="准备", error="";
        ExecutorService importWorkers;
        Map<ResourceKey<Level>,ImportDimension> dimensions;
        int importThreads;
        long importBudget;
        final java.util.concurrent.atomic.LongAdder readNanos=new java.util.concurrent.atomic.LongAdder(), convertNanos=new java.util.concurrent.atomic.LongAdder(), encodeNanos=new java.util.concurrent.atomic.LongAdder(), writeNanos=new java.util.concurrent.atomic.LongAdder();
        ResourceKey<Level> dimension;
        Iterator<MaintenanceSupport.Coordinate> coordinates;
        CommandSourceStack source;
        MaintenanceTask(MaintenanceType type) { this(type, false); }
        MaintenanceTask(MaintenanceType type, boolean missingOnly) {
            this.type = type;
            this.missingOnly = missingOnly;
            this.inventoryReady = type != MaintenanceType.IMPORT;
        }
        String commandLabel() { return type == MaintenanceType.PREGEN ? "pregen" : (missingOnly ? "import missing" : "import"); }
        long progressDone() { return type == MaintenanceType.IMPORT ? candidateDone : completed + skipped + failed - scanFailures; }
        boolean done() { return cancelled || (!scanning && queue.isEmpty() && pending.isEmpty() && active == 0); }
        synchronized void scannedSlot() { scanned++; total++; }
        synchronized void queuedCandidate() { queued++; }
        synchronized void skipped() { skipped++; }
        synchronized void skippedCandidate() { skipped++; candidateDone++; }
        synchronized void skipCoveredRegion(int slots, int estimatedColumns) {
            scanned += slots;
            total += slots;
            skipped += slots;
            regionsScanned++;
            expectedColumns = Math.max(candidateDone, expectedColumns - estimatedColumns);
        }
        synchronized void unreadable(MaintenanceEntry entry, Exception error) {
            skipped++; unreadable++; candidateDone++;
            if (unreadable <= 3) LOG.warn("Skipping unreadable import chunk {} from {}",entry.position,entry.regionFile,error);
            if (unreadable == 3) LOG.warn("Further unreadable import chunk warnings suppressed; totals remain in stats and the final report");
        }
        synchronized void failed() { failed++; }
        synchronized void scanFailed() { failed++; scanFailures++; }
        synchronized void completed() { completed++; candidateDone++; }
        synchronized void inventoriedRegion(int missingColumns, int coveredColumns) {
            inventoriedRegions++;
            expectedColumns += missingColumns;
            alreadyCovered += coveredColumns;
        }
        synchronized void finishInventory(long nowNanos) {
            inventorying = false;
            inventoryReady = true;
            progress = new MaintenanceProgress(nowNanos);
        }
        synchronized void finishRegionScan(int estimatedColumns, int actualQueued) {
            regionsScanned++;
            expectedColumns = Math.max(candidateDone, expectedColumns + (actualQueued - estimatedColumns));
        }
        MaintenanceEntry nextPregen() {
            if (coordinates == null || !coordinates.hasNext()) return null;
            var coordinate = coordinates.next();
            return new MaintenanceEntry(new Key(dimension, centerX + coordinate.dx(), centerZ + coordinate.dz()));
        }
    }
    public record Key(ResourceKey<Level> dimension, int x, int z) {
        long pos() { return ChunkPos.asLong(x,z); }
        byte[] key(int kind) { return LodDatabase.key(dimension.location().toString(), pos(), kind); }
    }
    record DirtyBatch(Map<Key,Long> columns, List<Key> checks) {
        void mergeInto(Map<Key,Long> dirty,Set<Key> missing){
            columns.forEach((key,version)->dirty.merge(key,version,Math::max));
            missing.addAll(checks);
        }
        void write(LodDatabase db){
            var entries=new HashMap<byte[],byte[]>();
            columns.forEach((key,version)->{
                entries.put(key.key(2),ByteBuffer.allocate(8).putLong(version).array());
                entries.put(key.key(3),LodDatabase.pendingValue(version,0));
            });
            db.invalidationsAndMissing(entries,checks.stream().filter(key->!columns.containsKey(key)).map(key->key.key(4)).toList());
        }
    }
    public interface ChunkSaveAccess { boolean distant$ownsChunk(long pos); }
    private record Demand(Session session, Protocol.Want want) {}
    private record CacheWant(long version, int level, int target) {
        boolean unchanged(long storedVersion,int mask) {
            return (mask&(1<<target))!=0&&version==storedVersion&&level<=target;
        }
    }
    private static final class Work {
        final Key key; final List<Demand> demands = new ArrayList<>(); final List<ChunkSnapshot> snapshots = new ArrayList<>();
        final long bytes, started = System.nanoTime();
        long version, generationStarted; int stage, cacheMask; // 0 cache IO, 1 waiting full/light, 2 conversion, 3 encoding, 4 waiting generation capacity, 5 saved-chunk read
        String waitReason="cache";
        long waitSince=started;
        boolean ticket, cacheSlot, generationSlot, metaInvalidated;
        MaintenanceTask maintenance;
        int backgroundKind;
        long backgroundVersion;
        boolean backgroundReading, backgroundResolved, waitingForeground, savedReadInvalidated;
        CompletableFuture<Optional<net.minecraft.nbt.CompoundTag>> savedRead;
        long savedReadBytes;
        int maintenanceResult = 1; // failed until a cache hit, successful write, or skipped input
        Work(Key key, long bytes) { this.key = key; this.bytes = bytes; }
    }
    private static final class Transfer implements Comparable<Transfer> {
        final long id; final Key key; final int level, epoch; final long version,requestId; final ColumnCodec.Encoded data;
        final int scratchPerSection;
        final List<Protocol.Member> members;
        Set<Protocol.Member> cancelled;
        int offset,fragments;long firstSent; final long created = System.nanoTime();
        double score;long distance,validatedPass,validatedRevision;int priorityX,priorityZ,order;
        Transfer(long id, Key key, int level, long version, int epoch, long requestId,ColumnCodec.Encoded data) {
            this.id=id; this.key=key; this.level=level; this.version=version; this.epoch=epoch; this.requestId=requestId;this.data=data;
            this.members=List.of();scratchPerSection=37448>>(level*3);
        }
        Transfer(long id,ResourceKey<Level> dimension,int epoch,List<Protocol.Member> members,ColumnCodec.Encoded data) {
            this.id=id;this.epoch=epoch;this.members=members;this.data=data;var first=members.getFirst();
            key=new Key(dimension,first.x(),first.z());level=first.level();version=first.version();requestId=first.requestId();
            int finest=level;for(var member:members)finest=Math.min(finest,member.level());scratchPerSection=37448>>(finest*3);
        }
        long reservation(int sections) { return data.bytes().length+data.rawLength()*3L+(long)sections*scratchPerSection+(2L<<20); }
        public int compareTo(Transfer other){
            int result=Double.compare(score,other.score);if(result==0)result=Long.compare(distance,other.distance);
            if(result==0)result=Integer.compare(priorityX,other.priorityX);if(result==0)result=Integer.compare(priorityZ,other.priorityZ);
            return result==0?Integer.compare(order,other.order):result;
        }
    }
    private static final class Ready implements Comparable<Ready>{
        private final Protocol.Member member;private final byte[] raw;private final int tick;private final Key key;
        // Only the server thread updates scores while selecting a batch.
        double score;long distance;
        Ready(Protocol.Member member,byte[] raw,int tick,Key key){this.member=member;this.raw=raw;this.tick=tick;this.key=key;}
        Protocol.Member member(){return member;}byte[] raw(){return raw;}int tick(){return tick;}
        long charge(){return 4L*(raw.length+4)+1024;}
        public int compareTo(Ready other){
            int order=Double.compare(score,other.score);if(order==0)order=Long.compare(distance,other.distance);
            var a=member;var b=other.member;
            if(order==0)order=Integer.compare(a.x(),b.x());if(order==0)order=Integer.compare(a.z(),b.z());
            return order==0?Integer.compare(tick,other.tick):order;
        }
    }
    private static final class Credit {
        final long reservation,created,requestId;final Key key;final List<Protocol.Member> members;Set<Protocol.Member> cancelled;long submitted;boolean aborting;
        Credit(long reservation,long created,Transfer transfer){this.reservation=reservation;this.created=created;key=transfer.key;requestId=transfer.requestId;members=transfer.members;cancelled=transfer.cancelled;}
        long reservation(){return reservation;}
        long created(){return created;}
    }
    private static final class Directory {
        final Protocol.RegionQuery query;
        final Key region;
        Int2LongOpenHashMap changes;
        Protocol.RegionSummary summary;
        Directory(Protocol.RegionQuery query,ResourceKey<Level> dimension){
            this.query=query;region=new Key(dimension,query.x(),query.z());
        }
        void changed(int slot,long revision){
            if(summary!=null){
                if(revision>summary.versions()[slot])summary.masks()[slot]=0;
            }else{
                if(changes==null)changes=new Int2LongOpenHashMap();
                changes.put(slot,revision);
            }
        }
    }
    private static final class RegionMetaCache {
        private static final long MAX_BYTES = 1024L * 1024 * 1024;
        private static final int REGION_BYTES = 10 * 1024;
        private final LinkedHashMap<Key, Region> regions = new LinkedHashMap<>(16, .75f, true);
        private static final class Region {
            final long[] versions = new long[1024];
            final byte[] masks = new byte[1024];
        }
        private static Key region(Key key) { return new Key(key.dimension, key.x >> 5, key.z >> 5); }
        private static int slot(Key key) { return (key.x & 31) | ((key.z & 31) << 5); }
        private Region allocate(Key region) {
            var entry = regions.computeIfAbsent(region, ignored -> new Region());
            if ((long)regions.size() * REGION_BYTES > MAX_BYTES) regions.pollFirstEntry();
            return entry;
        }
        boolean hasRegion(Key region) {
            return regions.containsKey(region);
        }
        long fullVersion(Key key) {
            var entry = regions.get(region(key));
            int slot = slot(key);
            return entry != null && (entry.masks[slot] & 31) == 31 ? entry.versions[slot] : 0;
        }
        void invalidate(Key key, long revision) {
            var entry = regions.get(region(key));
            if (entry == null) return;
            int slot = slot(key);
            entry.masks[slot] = 0;
            entry.versions[slot] = Math.max(entry.versions[slot], revision);
        }
        void put(Key key, long version, int mask) {
            put(allocate(region(key)), slot(key), version, mask);
        }
        void put(Key region, long[] versions, byte[] masks, Int2LongOpenHashMap changes) {
            var entry = allocate(region);
            for (int i = 0; i < 1024; i++)
                put(entry, i, changes == null ? versions[i] : Math.max(versions[i], changes.get(i)), masks[i]);
        }
        private static void put(Region entry, int slot, long version, int mask) {
            long existing = entry.versions[slot];
            if (version < existing || (entry.masks[slot] == 0 && version <= existing)) return;
            entry.versions[slot] = version;
            entry.masks[slot] = (byte)mask;
        }
    }
    private static final class Session {
        final LinkedHashMap<Long,Directory> directories=new LinkedHashMap<>();
        final ArrayDeque<Directory> directoryReplies=new ArrayDeque<>();
        boolean directoryReading;
        dev.voxydistant.movement.RequestShape shape;
        final ServerPlayer player; final PendingRequests pending = new PendingRequests();
        final ArrayDeque<Transfer> send = new ArrayDeque<>(); final Map<Long,Credit> inflight = new HashMap<>();
        PriorityQueue<Transfer> sendOrder;
        dev.voxydistant.movement.RequestShape sendShape;int sendX,sendZ;
        final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap cancelPositions=new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap(16);
        final LinkedHashMap<Long,Ready> ready=new LinkedHashMap<>();
        boolean batching;List<Protocol.Member> encodingMembers;Set<Protocol.Member> encodingCancelled;long batchCredit,encodingBytes;int lastReadyAgedTick,lastSendAgedTick;
        final ByteBudget budget = new ByteBudget();
        final Map<Long,Long> vanilla=new HashMap<>();
        ResourceKey<Level> dimension; final int minEpoch; int epoch, radius, view, bandwidth, capacity, advertisedCapacity, active, cacheActive, generating;
        long bytes, cacheReadBytes, reserved, sent, requestTick=-1; int requestsThisTick,requestCredit;
        long payload,debugPayload,debugSent,debugAt;
        final long[] replies=new long[4];
        final Map<String,Integer> replyReasons=new LinkedHashMap<>();
        final Map<Long,Long> latestRequestIds=new HashMap<>();
        long latestRequestId;
        final Map<String,Integer> blocks=new LinkedHashMap<>();
        void blocked(String reason){if(DebugLog.enabled())blocks.merge(reason,1,Integer::sum);}
        int deficit;
        Session(ServerPlayer player) { this(player, 0); }
        Session(ServerPlayer player, int minEpoch) { this.player=player; this.dimension=player.level().dimension(); this.minEpoch=minEpoch; }
    }
    RemoteServer(MinecraftServer server,ThreadPoolExecutor workers) {
        this.server=server;
        this.workers=workers;
    }
    private void initialize() {
        resetRegionMeta();
        var path=server.getWorldPath(LevelResource.ROOT).resolve("data/voxy-distant");
        String uuid=DistantConfig.SERVER_UUID.get();
        submit(() -> {
            try {
                var digestFactory=java.security.MessageDigest.getInstance("SHA-256");
                UUID saveId=initializeDatabase(new LodDatabase(path,DistantConfig.SERVER_CACHE_MIB.get()*1048576L),System.currentTimeMillis()<<16);
                String configured=uuid.isEmpty()?saveId.toString():uuid;
                byte[] digest=digestFactory.digest((configured+":"+saveId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                String suffix=Base64.getUrlEncoder().withoutPadding().encodeToString(digest).substring(19,24);
                complete(() -> {
                    world=configured+"-"+suffix;
                    try{if(uuid.isEmpty()){DistantConfig.SERVER_UUID.set(configured);DistantConfig.SPEC.save();}}
                    finally{
                        var overworld=server.overworld();var playerList=server.getPlayerList();
                        if(overworld!=null&&playerList!=null){
                            var spawn=overworld.getSharedSpawnPos();int view=playerList.getViewDistance()+4;
                            warmRegionBox(overworld.dimension(),(spawn.getX()>>4)-view,(spawn.getX()>>4)+view,(spawn.getZ()>>4)-view,(spawn.getZ()>>4)+view);
                        }
                        for(Session s:players.values()){warmNearbyRegions(s.player);hello(s.player);}
                    }
                });
            }
            catch (java.security.NoSuchAlgorithmException e) { complete(()->fail(e)); }
            catch(RuntimeException | LinkageError e) { complete(() -> fail(e)); }
        },()->{workers.shutdown();throw new RejectedExecutionException("LOD initialization rejected");});
    }
    private void resetRegionMeta() {
        databaseGeneration++;
        regionMetaCache.regions.clear();
        warmingRegions.clear();
    }
    private void warmNearbyRegions(ServerPlayer player) {
        if(database==null||stopping||reopening||exclusiveImport()||importStorageFailed||configChange!=null)return;
        var playerList=server.getPlayerList();if(playerList==null)return;
        int view=playerList.getViewDistance()+4;var center=player.chunkPosition();
        warmRegionBox(player.level().dimension(),center.x-view,center.x+view,center.z-view,center.z+view);
    }
    private void warmRegionBox(ResourceKey<Level> dimension,int minChunkX,int maxChunkX,int minChunkZ,int maxChunkZ) {
        if(database==null||stopping||reopening||exclusiveImport()||importStorageFailed||configChange!=null)return;
        var level=server.getLevel(dimension);if(level==null)return;
        int minRx=minChunkX>>5,maxRx=maxChunkX>>5,minRz=minChunkZ>>5,maxRz=maxChunkZ>>5;
        for(int rx=minRx;rx<=maxRx;rx++)for(int rz=minRz;rz<=maxRz;rz++)warmRegion(level,dimension,rx,rz);
    }
    private void warmRegion(ServerLevel level,ResourceKey<Level> dimension,int rx,int rz) {
        var region=new Key(dimension,rx,rz);
        if(regionMetaCache.hasRegion(region)||warmingRegions.containsKey(region)||warmingRegions.size()>=8)return;
        var db=database;if(db==null)return;
        long generation=databaseGeneration;
        var plotFilter=SableBridge.plotFilter(level);
        var changes=new Int2LongOpenHashMap();
        warmingRegions.put(region,changes);
        submit(()->{
            try{
                long[] versions=new long[1024];byte[] masks=new byte[1024];
                scanRegionMeta(db,dimension,rx,rz,plotFilter,versions,masks);
                complete(()->{
                    boolean active=warmingRegions.remove(region,changes);
                    if(!active||generation!=databaseGeneration||exclusiveImport())return;
                    publishRegionMeta(region,versions,masks,changes);
                });
            }catch(RuntimeException | LinkageError e){complete(()->{warmingRegions.remove(region,changes);fail(e);});}
        },()->warmingRegions.remove(region,changes));
    }
    private UUID initializeDatabase(LodDatabase candidate,long floor){
        try {
            candidate.sync();
            UUID saveId=candidate.worldId();
            initializeVersions(candidate,floor);
            database=candidate;
            return saveId;
        } catch(RuntimeException | LinkageError failure) {
            try { candidate.close(); }
            catch(RuntimeException | LinkageError cleanup) { if(failure!=cleanup)failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
    private void initializeVersions(LodDatabase db,long floor){
        var range=db.reserveVersions(floor,VERSION_RANGE);
        sequence.set(range.start());versionLimit=range.end();
    }
    private void extendVersions(){
        if(reservingVersions||sequence.get()<versionLimit-VERSION_RANGE/4||ticks<nextReservationTick)return;
        var db=database;
        long floor=versionLimit;
        reservingVersions=submit(()->{
            try{
                var range=db.reserveVersions(floor,VERSION_RANGE);
                complete(()->{versionLimit=range.end();reservingVersions=false;});
            }catch(RuntimeException | LinkageError e){complete(()->{
                reservingVersions=false;nextReservationTick=ticks+20;fail(e);
            });}
        },()->nextReservationTick=ticks+20);
    }
    private boolean canAssignVersion(){return world!=null&&!reopening&&sequence.get()<versionLimit;}
    public static void start(MinecraftServer server) {
        DistantConfig.validate();
        validateSendMemory(server,DistantConfig.PLAYER_SEND_MIB.get(),DistantConfig.TOTAL_SEND_MIB.get(),DistantConfig.SERVER_MEMORY.get());
        int threads=DistantConfig.serverLimits().threads();
        var pool=new ThreadPoolExecutor(threads,threads,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4096),r -> {
            var t=new Thread(r,"Voxy Distant server"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); return t;
        });
        var service=new RemoteServer(server,pool);
        service.initialize();
        instance=service;
    }
    private static void validateSendMemory(MinecraftServer server,int playerMiB,int totalMiB,int snapshotMiB) {
        ServerLevel tallest=null;
        for(ServerLevel level:server.getAllLevels()) {
            if(tallest==null||level.getSectionsCount()>tallest.getSectionsCount())tallest=level;
        }
        if(tallest==null)return;
        long required=(tallest.getSectionsCount()*ChunkSnapshot.RESERVED_BYTES+1048575)/1048576;
        var dimension=tallest.dimension().location();
        if(snapshotMiB<required)
            throw new IllegalArgumentException("维度 "+dimension+" 的区块快照至少需要 "+required+" MiB 服务端工作内存");
        if(playerMiB<required||totalMiB<required)
            throw new IllegalArgumentException("维度 "+dimension+" 的缓存读取至少需要每人和全服发送内存各 "+required+" MiB");
    }
    public static void serverTick() { if (instance!=null) instance.tick(); }
    public static void playerJoined(ServerPlayer player) { if (instance!=null) instance.addPlayer(player); }
    public static void playerLeft(UUID player) { if (instance!=null) instance.removePlayer(player); }
    public static void chunkLoaded(net.minecraft.world.level.LevelAccessor level, net.minecraft.world.level.chunk.ChunkAccess chunk) {
        if (instance!=null && level instanceof ServerLevel l && chunk instanceof LevelChunk c) {
            if(SableBridge.isPlotChunk(l,c.getPos().x,c.getPos().z))return;
            instance.missingChecks.add(new Key(l.dimension(),c.getPos().x,c.getPos().z));
            dev.voxydistant.server.objects.StraightTrackSources.invalidate(new dev.voxydistant.objects.create.TrackData.ChunkKey(l.dimension().location(), c.getPos().x, c.getPos().z));
            //? if >=1.21.1 {
            VetturaRoadServer.chunkLoaded(l, c);
            //?}
        }
    }
    private void addPlayer(ServerPlayer p) {
        if(!Protocol.hasClientChannel(p))return;
        // Integrated owner's existing direct ingestion remains full precision, with no loopback transport.
        if (!server.isDedicatedServer() && server.isSingleplayerOwner(p.getGameProfile())) return;
        var previous=players.get(p.getUUID());
        int minEpoch=0;
        if(previous!=null){
            if(previous.player==p&&previous.dimension==p.level().dimension())return;
            // Reject stale in-flight requests from the replaced dimension session.
            minEpoch=Math.max(previous.minEpoch,previous.epoch);
            removePlayer(p.getUUID());
        }
        players.put(p.getUUID(),new Session(p,minEpoch));
        warmNearbyRegions(p);
        if (world!=null) hello(p);
    }
    private void hello(ServerPlayer p) {
        if(DebugLog.enabled())DebugLog.log("SERVER hello player={} world={} dimension={} bands={}",p.getUUID(),world,p.level().dimension().location(),DistantConfig.BANDS.get());
        Protocol.send(p,new Protocol.Hello(world,p.level().dimension().location().toString(),DistantConfig.SERVER_RADIUS.get(),p.level().getMinSection(),p.level().getMaxSection(),List.copyOf(DistantConfig.BANDS.get())));
        if(exclusiveImport()||importStorageFailed)Protocol.send(p,new Protocol.Maintenance(true));
    }
    private void removePlayer(UUID id) {
        objectSends.clear(id); objectSendPeers.remove(id);
        localObjectBudgets.remove(id);
        Session old=players.remove(id); if (old==null) return;
        clearDirectories(old);
        if(DebugLog.enabled())DebugLog.log("SERVER close player={} world={} dimension={} epoch={} payload_bytes={} accounted_bytes={} pending={} reserved_bytes={} queued_bytes={} blocked_attempts={} reasons={}",id,world,old.dimension.location(),old.epoch,old.payload,old.sent,old.pending.size(),old.reserved,old.bytes,old.blocks,old.replyReasons);
        for (Work w:work.values()) w.demands.removeIf(d -> {if(d.session!=old)return false;detach(w,d);return true;});
    }
    private void clearDirectories(Session s){
        for(var directory:s.directories.values())unindexDirectory(directory);
        for(var directory:s.directoryReplies)unindexDirectory(directory);
        s.directories.clear();s.directoryReplies.clear();
    }
    private void indexDirectory(Directory directory){directoriesByRegion.computeIfAbsent(directory.region,k->new LinkedHashSet<>()).add(directory);}
    private void unindexDirectory(Directory directory){
        var set=directoriesByRegion.get(directory.region);
        if(set.remove(directory)&&set.isEmpty())directoriesByRegion.remove(directory.region);
    }
    public static void requests(ServerPlayer player, Protocol.Requests request) {
        if (instance!=null && !instance.stopping) {instance.accept(player,request);instance.queuePump();}
    }
    /** Server-thread admission shared with terrain; objects can use at most 10% of the total rate. */
    public static boolean tryObjectSend(ServerPlayer player, int bytes, int bandwidthKiB) {
        return tryObjectSend(player,bytes,bandwidthKiB,true);
    }
    public static boolean tryObjectSend(ServerPlayer player, int bytes, int bandwidthKiB, boolean permitted) {
        return tryObjectSend(player,bytes,bandwidthKiB,ObjectSendArbiter.Lane.TIMELY,permitted);
    }
    /** Shape fragments share terrain's total/personal buckets and a bounded 25% aggregate share. */
    public static boolean tryObjectShapeSend(ServerPlayer player, int bytes, int bandwidthKiB) {
        return tryObjectShapeSend(player,bytes,bandwidthKiB,true);
    }
    public static boolean tryObjectShapeSend(ServerPlayer player, int bytes, int bandwidthKiB, boolean permitted) {
        return tryObjectSend(player,bytes,bandwidthKiB,ObjectSendArbiter.Lane.TRAIN,permitted);
    }
    public static boolean trySubLevelShapeSend(ServerPlayer player, int bytes, int bandwidthKiB, boolean permitted) {
        return tryObjectSend(player,bytes,bandwidthKiB,ObjectSendArbiter.Lane.SUBLEVEL,permitted);
    }
    public static boolean tryTrackSend(ServerPlayer player, int bytes, int bandwidthKiB) {
        return tryTrackSend(player,bytes,bandwidthKiB,true);
    }
    public static boolean tryTrackSend(ServerPlayer player, int bytes, int bandwidthKiB, boolean permitted) {
        return tryObjectSend(player,bytes,bandwidthKiB,ObjectSendArbiter.Lane.TRACK,permitted);
    }
    //? if >=1.21.1 {
    public static boolean tryRoadSend(ServerPlayer player, int bytes, int bandwidthKiB) {
        return tryObjectSend(player, bytes, bandwidthKiB, ObjectSendArbiter.Lane.ROAD, true);
    }
    //?}
    public static void beginObjectSend(ServerPlayer player) {
        var self = instance; if (self == null) return;
        self.objectSendPeers.put(player.getUUID(), player); self.objectSends.begin(player.getUUID());
    }
    public static void endObjectSend(ServerPlayer player) {
        var self = instance; if (self != null) self.objectSends.end(player.getUUID());
    }
    public static void clearObjectSends(UUID id) {
        var self = instance; if (self != null) { self.objectSends.clear(id); self.objectSendPeers.remove(id); }
    }
    public static void clearObjectSends(ServerPlayer player, ObjectSendArbiter.Lane lane) {
        var self = instance; if (self != null) self.objectSends.clear(player.getUUID(), lane);
    }
    public static ObjectSendArbiter.Lane objectBulkLane(ServerPlayer player) {
        var self = instance; return self == null ? null : self.objectSends.bulkLane(player.getUUID());
    }
    public static Map<String, Object> objectSendDiagnostics() {
        var self = instance; return self == null ? Map.of() : self.objectSends.diagnostics();
    }
    private static boolean tryObjectSend(ServerPlayer player, int bytes, int bandwidthKiB, ObjectSendArbiter.Lane lane, boolean permitted) {
        var self = instance;
        if (self == null || self.stopping || !player.connection.getConnection().channel().isWritable()) return false;
        long now = System.nanoTime();
        double total = DistantConfig.TOTAL_MBPS.get() * 1_000_000 / 8;
        self.totalBudget.update(now, total);
        ByteBudget share = lane == ObjectSendArbiter.Lane.TIMELY ? self.objectBudget : self.objectShapeBudget;
        double shapeRate = Math.min(1_048_576,total*.25);
        share.update(now, lane == ObjectSendArbiter.Lane.TIMELY ? Math.min(65536,total*.1) : shapeRate);
        Session terrain = self.players.get(player.getUUID());
        ByteBudget personal = terrain == null
                ? self.localObjectBudgets.computeIfAbsent(player.getUUID(), ignored -> new ByteBudget()) : terrain.budget;
        double cap = total;
        if (bandwidthKiB > 0) cap = Math.min(cap, bandwidthKiB * 1024.0);
        if (terrain != null && terrain.bandwidth > 0) cap = Math.min(cap, terrain.bandwidth * 1024.0);
        if (DistantConfig.PLAYER_KBPS.get() > 0) cap = Math.min(cap, DistantConfig.PLAYER_KBPS.get() * 1024.0);
        personal.update(now, cap);
        return self.objectSends.trySend(player.getUUID(), lane, bytes, cap, self.totalBudget, personal, share, now, shapeRate, permitted);
    }
    private void resetSessionQueues(Session s) {
        clearDirectories(s);
        s.pending.clear(); s.latestRequestIds.clear(); s.send.clear(); s.sendOrder = null; s.inflight.clear();
        s.ready.clear(); s.batchCredit = 0; s.bytes = 0; s.reserved = 0; s.active = 0;
    }
    private void accept(ServerPlayer player, Protocol.Requests r) {
        if(exclusiveImport()||importStorageFailed)return;
        Session s=players.get(player.getUUID()); if (s==null) return;
        ColumnCodec.bounded(r.radius(),0,2048); int view=acceptView(r.view(),server.getPlayerList().getViewDistance());
        ColumnCodec.bounded(r.bandwidth(),0,131072); ColumnCodec.bounded(r.capacity(),0,1<<30);
        if(!acceptEpoch(r.epoch(),s.epoch,s.minEpoch))return;
        boolean newEpoch=s.epoch!=r.epoch();
        if (newEpoch) {
            resetSessionQueues(s);
            s.latestRequestId=0;
            for (Work w:work.values()) w.demands.removeIf(d -> {if(d.session!=s)return false;detach(w,d);return true;});
            s.epoch=r.epoch();
        }
        s.radius=Math.min(r.radius(),DistantConfig.SERVER_RADIUS.get()); s.view=view;
        if(newEpoch||shouldUpdateShape(s.shape,r.shape()))s.shape=r.shape();
        s.bandwidth=r.bandwidth();s.advertisedCapacity=r.capacity();s.capacity=creditLimit(s);
        cancel(s,r.cancels());
        int requestLimit=DistantConfig.PLAYER_REQUESTS_PER_TICK.get();
        // Client and server tick boundaries need not align. Carry at most one
        // unused tick forward, keeping the configured sustained admission rate.
        if(s.requestTick!=ticks){
            s.requestCredit=s.requestTick<0?requestLimit:(int)Math.min(2L*requestLimit,s.requestCredit+(ticks-s.requestTick)*requestLimit);
            s.requestTick=ticks;s.requestsThisTick=0;
        }
        s.requestCredit=Math.min(s.requestCredit,2*requestLimit);
        if(DebugLog.enabled()&&(newEpoch||DebugLog.verbose()))DebugLog.log("SERVER request player={} epoch={} radius={} view={} wants={} advertised_credit={} effective_credit={} bandwidth_kib={}",player.getUUID(),s.epoch,s.radius,s.view,r.wants().size(),r.capacity(),s.capacity,s.bandwidth);
        // A client may enable reception after vanilla chunks arrived, or rebuild its world on Hello.
        // Replay their revisions so it can ingest the already loaded chunks into the new LOD world.
        if(newEpoch)for(var entry:s.vanilla.entrySet())if(PriorityState.inVanillaRange(ChunkPos.getX(entry.getKey()),ChunkPos.getZ(entry.getKey()),player.chunkPosition().x,player.chunkPosition().z,s.view))Protocol.send(player,new Protocol.Dirty(s.dimension.location().toString(),ChunkPos.getX(entry.getKey()),ChunkPos.getZ(entry.getKey()),entry.getValue(),true));
        int pending=-1;
        for (var want:r.wants()) {
            ColumnCodec.bounded(want.level(),0,5);
            ColumnCodec.bounded(want.desired(),0,4);
            if(DebugLog.verbose())DebugLog.log("SERVER want player={} epoch={} x={} z={} request_id={} version={} level={}",player.getUUID(),s.epoch,want.x(),want.z(),want.requestId(),want.version(),want.level());
            if(s.requestCredit==0){s.blocked("request_rate");reply(s,want,1,"request_rate");continue;}
            s.requestCredit--;s.requestsThisTick++;
            long pos=ChunkPos.asLong(want.x(),want.z());
            // Client request IDs rise across the epoch; keep the watermark after a coordinate is released.
            if(want.requestId()!=0&&want.requestId()<=s.latestRequestId)continue;
            s.latestRequestId=Math.max(s.latestRequestId,want.requestId());
            if(!DistantConfig.SERVER_ENABLED.get()){s.blocked("disabled");reply(s,want,1,"disabled");continue;}
            if(s.vanilla.containsKey(ChunkPos.asLong(want.x(),want.z()))&&PriorityState.inVanillaRange(want.x(),want.z(),player.chunkPosition().x,player.chunkPosition().z,s.view)){reply(s,want,2,"vanilla");continue;}
            if(pending<0){pending=0;for(Work active:work.values())if(active.backgroundKind==0||!active.demands.isEmpty())pending++;
                for(Session other:players.values())pending+=other.pending.size();}
            boolean queued=s.pending.containsKey(pos);
            if (!queued&&(s.pending.size()>=DistantConfig.PLAYER_REQUEST_QUEUE.get() || pending>=DistantConfig.SERVER_QUEUE.get())) {s.blocked("request_queue");reply(s,want,1,"request_queue");continue;}
            if (inRange(s,want.x(),want.z())) {s.pending.put(pos,want);s.latestRequestIds.put(pos,want.requestId());if(!queued)pending++;}
            else reply(s,want,2,"out_of_range");
        }
    }
    static boolean shouldUpdateShape(RequestShape current,RequestShape next) {
        if(current==null||next==null)return current!=next;
        double dx=next.centerX()-current.centerX(),dz=next.centerZ()-current.centerZ();
        if(dx*dx+dz*dz>=4.0)return true;
        if((current.amount()==0)!=(next.amount()==0)||Math.abs(current.amount()-next.amount())>=0.1)return true;
        return next.amount()>0&&current.directionX()*next.directionX()+current.directionZ()*next.directionZ()<0.985;
    }
    private boolean inRange(Session s,int x,int z) {
        if(SableBridge.isPlotChunk(s.player.serverLevel(),x,z))return false;
        long dx=(long)x-s.player.chunkPosition().x,dz=(long)z-s.player.chunkPosition().z;
        return s.radius>0 && withinRadius(dx,dz,s.radius) && s.player.serverLevel().getWorldBorder().isWithinBounds(new ChunkPos(x,z));
    }
    static int acceptView(int requestedView,int serverView){
        return Math.min(ColumnCodec.bounded(requestedView,0,Integer.MAX_VALUE),Math.max(0,serverView));
    }
    static boolean acceptEpoch(int epoch,int currentEpoch,int minEpoch){
        return epoch>minEpoch&&epoch>=currentEpoch;
    }
    static boolean withinRadius(long dx,long dz,int radius){
        return Math.abs(dx)<=radius&&Math.abs(dz)<=radius&&dx*dx+dz*dz<=(long)radius*radius;
    }
    // Test only: captures server packets without linking Forge's network event bus.
    static volatile java.util.function.BiConsumer<ServerPlayer, Object> packetSink;
    private static void sendPacket(ServerPlayer player, Object message) {
        var sink = packetSink;
        if (sink != null) sink.accept(player, message);
        else Protocol.send(player, message);
    }
    private void reply(Session s,Protocol.Want w,int status) {reply(s,w,status,status==0?"unchanged":status==2?"unavailable":status==3?"receive_budget":"retry");}
    private void reply(Session s,Protocol.Want w,int status,String cause) {
        s.replies[status]++;
        if(DebugLog.enabled())s.replyReasons.merge(cause,1,Integer::sum);
        if(DebugLog.verbose())DebugLog.log("SERVER reply player={} epoch={} x={} z={} request_id={} version={} level={} status={} reason={}",s.player.getUUID(),s.epoch,w.x(),w.z(),w.requestId(),w.version(),w.level(),status,cause);
        sendPacket(s.player,new Protocol.Reply(s.epoch,w.x(),w.z(),w.version(),w.level(),w.requestId(),status));
    }
    public static void receipt(ServerPlayer player,Protocol.Receipt receipt) {
        if (instance==null) return; Session s=instance.players.get(player.getUUID());
        if (s==null || s.epoch!=receipt.epoch()) return;
        Credit t=s.inflight.remove(receipt.transfer()); if(t!=null){
            s.reserved-=t.reservation();
            if(DebugLog.enabled())DebugLog.end(SERVER_CREDIT_ROUND_TRIP,t.created());
            if(DebugLog.verbose())DebugLog.log("SERVER receipt player={} epoch={} transfer={} credit_cycle_ms={} after_submit_ms={} released_bytes={} reserved_bytes={}",player.getUUID(),s.epoch,receipt.transfer(),DebugLog.millis(System.nanoTime()-t.created),t.submitted==0?-1:DebugLog.millis(System.nanoTime()-t.submitted),t.reservation,s.reserved);
            instance.queuePump();
        }
    }
    public static void markDirty(ServerLevel level,int x,int z) {
        RemoteServer self=instance;
        if (self==null || self.stopping || !level.getServer().isSameThread()) return;
        if(SableBridge.isPlotChunk(level,x,z))return;
        Key key=new Key(level.dimension(),x,z);
        if(!self.canAssignVersion()){self.deferDirty(key);return;}
        self.recordDirty(key);
    }
    private void recordDirty(Key key){
        Integer previousTick=lastChangeTick.put(key,ticks);if(previousTick!=null&&previousTick==ticks)return;
        long revision=sequence.incrementAndGet();versions.put(key,revision);dirty.put(key,revision);
        invalidateMeta(key,revision);
        directoryChanged(key,revision);
    }
    private void deferDirty(Key key) {
        deferredDirty.add(key);
        long revision=sequence.get()+1;
        invalidateMeta(key,revision);
        directoryChanged(key,revision);
    }
    private void scanRegionMeta(LodDatabase db,ResourceKey<Level> dimension,int rx,int rz,
                                SableBridge.ChunkPredicate plotFilter,long[] versions,byte[] masks){
        var entries=db.region(dimension.location().toString(),rx,rz);
        for(int i=0;i<1024;i++){
            var meta=entries[i];int x=rx*32+(i&31),z=rz*32+(i>>5);
            if(plotFilter.test(x,z))continue;
            long latest=Math.max(meta.invalid(),this.versions.getOrDefault(new Key(dimension,x,z),0L));
            versions[i]=meta.version();if(meta.mask()!=0&&meta.version()>=latest)masks[i]=(byte)meta.mask();
        }
    }
    private void publishRegionMeta(Key region,long[] versions,byte[] masks,Int2LongOpenHashMap changes){
        if(changes!=null)for(var change:changes.int2LongEntrySet())if(change.getLongValue()>versions[change.getIntKey()])masks[change.getIntKey()]=0;
        regionMetaCache.put(region,versions,masks,changes);
    }
    private void invalidateMeta(Key key,long revision) {
        regionMetaCache.invalidate(key,revision);
        if(!warmingRegions.isEmpty()){
            var warming=warmingRegions.get(new Key(key.dimension,key.x>>5,key.z>>5));
            if(warming!=null)warming.merge((key.x&31)|((key.z&31)<<5),revision,Math::max);
        }
        var active=work.get(key);
        if(active!=null)active.metaInvalidated=true;
    }
    private void directoryChanged(Key key,long revision){
        if(directoriesByRegion.isEmpty())return;
        var directories=directoriesByRegion.get(new Key(key.dimension,key.x>>5,key.z>>5));
        if(directories!=null)for(var directory:directories)directory.changed((key.x&31)|((key.z&31)<<5),revision);
    }
    private long assignRevision(Key key){
        Long known=versions.get(key);if(known!=null)return known;
        long revision=sequence.incrementAndGet();versions.put(key,revision);
        invalidateMeta(key,revision);directoryChanged(key,revision);
        return revision;
    }
    public static void vanillaSent(ServerPlayer player,int x,int z) {
        vanillaSent(player,x,z,false);
    }
    public static void vanillaChunkSent(ServerPlayer player,int x,int z) {
        vanillaSent(player,x,z,true);
    }
    private static void vanillaSent(ServerPlayer player,int x,int z,boolean reuseCache) {
        RemoteServer self=instance; if (self==null) return;
        if(SableBridge.isPlotChunk(player.serverLevel(),x,z))return;
        // Initial packets can precede login, dimension and respawn events.
        // Establish the matching Hello before publishing their revisions.
        var current=self.players.get(player.getUUID());
        if(current==null||current.player!=player||current.dimension!=player.level().dimension())self.addPlayer(player);
        if(!self.players.containsKey(player.getUUID()))return;
        Key key=new Key(player.level().dimension(),x,z);
        if(!self.canAssignVersion()){self.deferDirty(key);return;}
        // A vanilla revision must outlive the loaded chunk; otherwise pruning revives an older cache.
        Long known=self.versions.get(key);
        long version;
        if(known!=null)version=known;
        else if(reuseCache&&!self.dirty.containsKey(key)&&!self.deferredDirty.contains(key)
                &&(self.dirtyInFlight==null||!self.dirtyInFlight.columns().containsKey(key))
                &&!self.lightChanges.contains(key)&&(version=self.regionMetaCache.fullVersion(key))>0)
            self.versions.put(key,version);
        else {version=self.assignRevision(key);self.dirty.put(key,version);}
        self.players.get(player.getUUID()).vanilla.put(key.pos(),version);
        if(!self.exclusiveImport()&&!self.importStorageFailed)sendPacket(player,new Protocol.Dirty(key.dimension.location().toString(),x,z,version,true));
    }
    public static void lightDirty(ServerLevel level,int x,int z){var s=instance;if(s!=null&&!s.stopping&&!SableBridge.isPlotChunk(level,x,z))s.lightChanges.add(new Key(level.dimension(),x,z));}
    public static void revision(ServerPlayer player,Protocol.RevisionRequest request){
        var self=instance;if(self==null||self.stopping||self.exclusiveImport()||self.importStorageFailed)return;
        var s=self.players.get(player.getUUID());
        if(s==null||s.player!=player||s.dimension!=player.level().dimension()||s.epoch!=request.epoch())return;
        if(SableBridge.isPlotChunk(player.serverLevel(),request.x(),request.z())){
            Protocol.send(player,new Protocol.RevisionReply(request.epoch(),request.x(),request.z(),request.requestId(),0L));
            return;
        }
        long position=ChunkPos.asLong(request.x(),request.z());
        var source=player.serverLevel().getChunkSource();
        long version=s.vanilla.getOrDefault(position,0L);
        if(version==0&&source.chunkMap.getPlayers(new ChunkPos(request.x(),request.z()),false).contains(player)){
            var chunk=source.getChunkNow(request.x(),request.z());
            if(chunk!=null&&chunk.isLightCorrect()){
                // Only a real vanilla transmission can certify the client's snapshot.
                player.connection.send(new net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket(chunk,source.getLightEngine(),null,null));
                version=s.vanilla.getOrDefault(position,0L);
            }
        }
        if(DebugLog.verbose())DebugLog.log("SERVER revision player={} epoch={} x={} z={} request_id={} version={}",player.getUUID(),s.epoch,request.x(),request.z(),request.requestId(),version);
        Protocol.send(player,new Protocol.RevisionReply(request.epoch(),request.x(),request.z(),request.requestId(),version));
    }
    public static void chunkSaveHandoff(ServerLevel level,long pos){
        var s=instance;if(s==null||s.stopping)return;
        if(SableBridge.isPlotChunk(level,ChunkPos.getX(pos),ChunkPos.getZ(pos)))return;
        var key=new Key(level.dimension(),ChunkPos.getX(pos),ChunkPos.getZ(pos));
        s.savedUnloads.add(key);
        s.invalidateSavedRead(key);
    }
    private void invalidateSavedRead(Key key){
        var w=work.get(key);
        if(w!=null&&w.backgroundReading)w.savedReadInvalidated=true;
        var query=trackQuery;
        if(query!=null&&query.live==null&&query.key.x()==key.x&&query.key.z()==key.z
                &&query.key.dimension().equals(key.dimension.location())){
            query.invalidated=true;
            if(query.savedRead!=null)query.savedRead.cancel(false);
        }
        //? if >=1.21.1 {
        var road = roadQuery;
        if (road != null && road.live == null && road.key.x() == key.x && road.key.z() == key.z && road.key.dimension().equals(key.dimension.location())) {
            road.invalidated = true;
            if (road.saved != null) road.saved.cancel(false);
        }
        //?}
    }
    public static void chunkSaved(ServerLevel level,int x,int z){
        var s=instance;if(s==null||s.stopping)return;
        if(SableBridge.isPlotChunk(level,x,z))return;
        s.invalidateSavedRead(new Key(level.dimension(),x,z));
        dev.voxydistant.server.objects.StraightTrackSources.saved(new dev.voxydistant.objects.create.TrackData.ChunkKey(level.dimension().location(), x, z));
        //? if >=1.21.1 {
        VetturaRoadServer.saved(level, x, z);
        //?}
    }
    private void pruneSavedUnloads(){
        for(int n=Math.min(128,savedUnloads.size());n>0;n--){
            Key k=savedUnloads.removeFirst();
            var level=server.getLevel(k.dimension);
            if(SableBridge.isPlotChunk(level,k.x,k.z))versions.remove(k);
            else if(!ownsChunk(level,k.pos())&&!work.containsKey(k)&&!dirty.containsKey(k)
                    &&(dirtyInFlight==null||!dirtyInFlight.columns().containsKey(k)))versions.remove(k);
            else savedUnloads.add(k);
        }
    }
    private void tick() {
        syncBudgetTick();
        drainCompletions(Integer.MAX_VALUE);
        ticks++;
        processTrackQuery();
        //? if >=1.21.1 {
        processRoadQuery();
        //?}
        pruneSavedUnloads();
        lastChangeTick.clear();
        // Light-engine storage removal also emits updates after a chunk has unloaded.
        int lightBudget=DistantConfig.LIGHT_CHANGES_PER_TICK.get();
        for(var it=lightChanges.iterator();it.hasNext()&&lightBudget-->0;){
            Key k=it.next();it.remove();var level=server.getLevel(k.dimension);
            if(SableBridge.isPlotChunk(level,k.x,k.z))versions.remove(k);
            else if(level.getChunkSource().getChunkNow(k.x,k.z)!=null)markDirty(level,k.x,k.z);
        }
        boolean needForeground=PriorityState.hasExtra()||(governor.state()!=LoadGovernor.State.PAUSED
                &&(generationActive>0||waitingGeneration>0||!refreshPending.isEmpty()||!missingPending.isEmpty()
                        ||maintenance!=null&&maintenance.type==MaintenanceType.PREGEN));
        PriorityState.tick(server,needForeground);
        if(reopening){
            if(configRestoreError!=null)restoreConfigurationCache();
            if(maintenance!=null&&maintenance.inventoryReady)maintenance.progress.update(System.nanoTime(),maintenance.progressDone(),true);
            return;
        }
        if(database==null || world==null) {
            if(configChange!=null)advanceConfigChange();
            if(importStorageFailed&&exclusiveImport())processImport(maintenance);
            return;
        }
        if(configChange==null)extendVersions();
        for(var it=deferredDirty.iterator();canAssignVersion()&&it.hasNext();){
            var key=it.next();it.remove();recordDirty(key);
        }
        if(ticks%40==0)for(Session s:players.values())s.vanilla.keySet().removeIf(p->!PriorityState.inVanillaRange(ChunkPos.getX(p),ChunkPos.getZ(p),s.player.chunkPosition().x,s.player.chunkPosition().z,server.getPlayerList().getViewDistance()));
        if(ticks%5==0)for(Session s:players.values())warmNearbyRegions(s.player);
        if(ticks==1 || ticks%40==0) for(Session s:players.values()) if(s.radius==0) hello(s.player);
        var limits=DistantConfig.serverLimits();
        if(workers.getCorePoolSize()!=limits.threads()) {
            workers.setMaximumPoolSize(Math.max(limits.threads(),workers.getCorePoolSize())); workers.setCorePoolSize(limits.threads()); workers.setMaximumPoolSize(limits.threads());
        }
        long now=System.nanoTime(); double mspt=server.getAverageTickTimeNanos() / 1_000_000.0;
        var throttleSettings=DistantConfig.throttleSettings();
        double factor=governor.tick(now,mspt,throttleSettings);
        if(DebugLog.enabled()){
            debugMinTps=Math.min(debugMinTps,governor.tps());debugMaxMspt=Math.max(debugMaxMspt,mspt);
            if(debugLastTick!=0)debugMaxTickMillis=Math.max(debugMaxTickMillis,DebugLog.millis(now-debugLastTick));
            debugLastTick=now;
            if(!throttleSettings.equals(debugThrottleSettings)||debugThrottleState!=governor.state()){
                DebugLog.log("SERVER throttle world={} tick={} from={} to={} factor={} tps={} tick_tps={} mspt={} slow_ticks={} pause_mspt_ticks={} pause_tps_ticks={} healthy_seconds={} settings={}",world,ticks,debugThrottleState,governor.state(),factor,governor.tps(),governor.tickTps(),mspt,governor.slowTicks(),governor.pauseTicks(),governor.lowTpsTicks(),governor.healthySeconds(now),throttleSettings);
                debugThrottleSettings=throttleSettings;debugThrottleState=governor.state();
            }
        }else debugLastTick=0;
        double burst=Math.max(1,limits.perSecond()/20.0),elapsed=(now-last)/1e9;
        tokens=Math.min(burst,tokens+elapsed*limits.perSecond()*factor);
        backgroundTokens=Math.min(Math.max(1,DistantConfig.BACKGROUND_RATE.get()/20.0),
                backgroundTokens+elapsed*DistantConfig.BACKGROUND_RATE.get()*factor);
        cacheTokens=Math.min(burst,cacheTokens+elapsed*limits.perSecond());last=now;
        reason=!DistantConfig.SERVER_ENABLED.get()?"已禁用":factor==0?"TPS/MSPT 节流":PriorityState.foregroundPending()>0?"原版区块优先":players.isEmpty()?"无远景订阅":"工作中";
        if(workers.getQueue().size()>DistantConfig.SERVER_QUEUE.get())reason="保存积压";
        if(configChange!=null){
            reason="正在应用服务端配置";
            // Waiting for vanilla generation owns no database operation. Release our ticket
            // and retry after reopening instead of making a settings save wait for terrain.
            for(Work w:List.copyOf(work.values()))if(w.stage==1||w.stage==4||w.stage==5&&!w.backgroundReading){
                release(w);
                if(w.maintenance!=null){
                    var task=w.maintenance;
                    task.pending.addFirst(new MaintenanceEntry(w.key));
                    task.active--;w.maintenance=null;
                }
                finish(w,1);
            }
        }
        processWork(limits);
        schedule(limits);
        processMaintenance(limits);
        scanBackground();
        scheduleBackground(limits);
        if(exclusiveImport())reason=(maintenance.missingOnly?"独占补缺 · ":"独占导入 · ")+maintenance.phase;
        else if(importStorageFailed)reason="导入存储失败，远景服务暂停";
        if(configChange!=null){
            reason="正在应用服务端配置";
            advanceConfigChange();
            if(reopening)return;
        }
        if(configChange==null && ticks%DistantConfig.DIRTY_TICKS.get()==0) flushDirty();
        if(workers.getQueue().size()>DistantConfig.SERVER_QUEUE.get())reason="保存积压";
        schedule(limits);
        flushSends(now);
        if(DebugLog.enabled())debugReasons.merge(reason,1,Integer::sum);
        if(DebugLog.enabled()&&now-debugAt>=TimeUnit.SECONDS.toNanos(DistantConfig.DEBUG_INTERVAL.get())){
            long interval=debugAt==0?0:now-debugAt;
            int[] stages=new int[6];for(Work w:work.values())stages[w.stage]++;
            DebugLog.log("SERVER interval world={} interval_ms={} ticks={} tps={} mspt={} throttle_factor={} reason_ticks={} cache_hits={} cache_misses={} stages_cache_wait_convert_encode={} foreground_pending={} threads={} rate={} duty={} compression={} max_batch={} total_mbps={} player_kib={}",world,DebugLog.millis(interval),ticks-debugTicks,governor.tps(),mspt,factor,debugReasons,hits-debugHits,misses-debugMisses,Arrays.toString(stages),PriorityState.foregroundPending(),limits.threads(),limits.perSecond(),limits.dutyCycle(),DistantConfig.COMPRESSION_LEVEL.get(),DistantConfig.MAX_BATCH_COLUMNS.get(),DistantConfig.TOTAL_MBPS.get(),DistantConfig.PLAYER_KBPS.get());
            var waits=new LinkedHashMap<String,Integer>();var oldestWait=new LinkedHashMap<String,Double>();
            for(Work w:work.values())if(w.stage==1||w.stage==4){waits.merge(w.waitReason,1,Integer::sum);oldestWait.merge(w.waitReason,DebugLog.millis(System.nanoTime()-w.waitSince),Math::max);}
            work.values().stream().filter(w->w.stage==1||w.stage==4).sorted(Comparator.comparingLong(w->w.waitSince)).limit(4).forEach(w->{
                var level=server.getLevel(w.key.dimension);
                DebugLog.log("SERVER waiting_column dimension={} x={} z={} reason={} wait_ms={} work_ms={} generation_ms={} ticket={} snapshot_sections={} chunk_status={}",w.key.dimension.location(),w.key.x,w.key.z,w.waitReason,DebugLog.millis(now-w.waitSince),DebugLog.millis(now-w.started),w.generationStarted==0?0:DebugLog.millis(now-w.generationStarted),w.ticket,w.snapshots.size(),level.getChunkSource().getChunkDebugData(new ChunkPos(w.key.x,w.key.z)).replace('\n',' ').replaceAll("§.",""));
            });
            DebugLog.log("SERVER waits world={} current={} oldest_ms={} work_ticks={} cache_missing={} cache_stale={} min_tps={} max_mspt={} max_tick_ms={} throttle_state={} slow_ticks={} pause_mspt_ticks={} pause_tps_ticks={} healthy_seconds={} settings={}",world,waits,oldestWait,debugWaitTicks,debugMissing,debugStale,debugMinTps,debugMaxMspt,debugMaxTickMillis,governor.state(),governor.slowTicks(),governor.pauseTicks(),governor.lowTpsTicks(),governor.healthySeconds(now),throttleSettings);
            debugWaitTicks.clear();debugMissing=debugStale=0;debugMinTps=20;debugMaxMspt=debugMaxTickMillis=0;
            debugHits=hits;debugMisses=misses;debugTicks=ticks;debugReasons.clear();
            debugAt=now;
            DebugLog.log("SERVER state reason={} mspt={} tokens={} work={}/{} worker_queue={} worker_active={} main_tasks={} dirty_writes={} snapshot_bytes={} queued_payload_bytes={} sent_accounted_bytes={} cache_active={} generation_active={} cache_read_bytes={} cache_tokens={}",reason,mspt,tokens,work.size(),DistantConfig.SERVER_QUEUE.get(),workers.getQueue().size(),workers.getActiveCount(),server.getPendingTasksCount(),dirtyWrites.get(),memory,totalQueuedBytes(),sentBytes,cacheActive,generationActive,cacheReadMemory,cacheTokens);
            DebugLog.log("SERVER background pending_refresh={} pending_missing={} active={} completed={} retried={} tokens={}",refreshPending.size(),missingPending.size(),backgroundActive,backgroundCompleted,backgroundRetried,backgroundTokens);
            for(Session s:players.values())DebugLog.log("SERVER player player={} epoch={} pending={} active={} cache_active={} generation_active={} lane_limit={} send_queue={} inflight={} reserved_bytes={} effective_credit={} player_send_limit={} total_send_limit={} bandwidth_available={} total_bandwidth_available={}",s.player.getUUID(),s.epoch,s.pending.size(),s.active,s.cacheActive,s.generating,DistantConfig.PLAYER_CONCURRENCY.get(),s.send.size(),s.inflight.size(),s.reserved,s.capacity,DistantConfig.PLAYER_SEND_MIB.get()*1048576L,DistantConfig.TOTAL_SEND_MIB.get()*1048576L,s.budget.available(),totalBudget.available());
            for(Session s:players.values()){
                long duration=s.debugAt==0?0:now-s.debugAt,oldest=0;for(Credit c:s.inflight.values())oldest=Math.max(oldest,now-c.created);
                Transfer head=s.send.peek();
                DebugLog.log("SERVER player_interval player={} world={} dimension={} epoch={} interval_ms={} payload_bytes={} payload_mbps={} accounted_mbps={} ready_columns={} batching={} batch_credit={} encoding_bytes={} oldest_inflight_ms={} head_transfer={} head_offset={} head_payload_bytes={} head_age_ms={} replies_unchanged_retry_unavailable={} replies_budget={} blocked_attempts={} client_kib={}",s.player.getUUID(),world,s.dimension.location(),s.epoch,DebugLog.millis(duration),s.payload-s.debugPayload,DebugLog.mbps(s.payload-s.debugPayload,duration),DebugLog.mbps(s.sent-s.debugSent,duration),s.ready.size(),s.batching,s.batchCredit,s.encodingBytes,DebugLog.millis(oldest),head==null?0:head.id,head==null?0:head.offset,head==null?0:head.data.bytes().length,head==null?0:DebugLog.millis(now-head.created),Arrays.toString(Arrays.copyOf(s.replies,3)),s.replies[3],s.blocks,s.bandwidth);
                DebugLog.log("SERVER reply_summary player={} epoch={} reasons={}",s.player.getUUID(),s.epoch,s.replyReasons);
                s.debugAt=now;s.debugPayload=s.payload;s.debugSent=s.sent;Arrays.fill(s.replies,0);s.blocks.clear();s.replyReasons.clear();
                DebugLog.connection("SERVER",s.player.connection.getConnection(),s.player.getUUID());
            }
            DebugLog.timings("SERVER");
        }
    }
    private void complete(Runnable action){if(!stopping){completions.add(action);queuePump();}}
    private int syncBudgetTick(){
        int tick=server.getTickCount();
        if(budgetTick!=tick)synchronized(this){
            tick=server.getTickCount();
            if(budgetTick!=tick){
                budgetUsedNanos=0;budgetRanThisTick=false;budgetTick=tick;
            }
        }
        return tick;
    }
    private long pumpBudgetNanos(){
        return governor.state()!=LoadGovernor.State.NORMAL||server.getAverageTickTimeNanos() / 1_000_000.0>=DistantConfig.SLOW_MS.get()
                ?800_000L:2_000_000L;
    }
    private boolean pumpBudgetSpent(){return budgetRanThisTick&&budgetUsedNanos>=pumpBudgetNanos();}
    private void queuePump(){
        int tick=syncBudgetTick();
        if(!pumpQueued.get()&&!pumpBudgetSpent()&&pumpQueued.compareAndSet(false,true))server.tell(new net.minecraft.server.TickTask(tick,this::pump));
    }
    private void drainCompletions(int limit){
        for(int remaining=limit;remaining>0&&!pumpBudgetSpent();remaining--){
            var action=completions.poll();if(action==null)break;
            long start=System.nanoTime();
            try{action.run();}
            catch(RuntimeException | LinkageError e){fail(e);}
            finally{budgetUsedNanos+=System.nanoTime()-start;budgetRanThisTick=true;}
        }
    }
    private boolean submit(Runnable task, Runnable rejected){
        try { workers.execute(task); return true; }
        catch (RejectedExecutionException e) { rejected.run(); return false; }
    }
    private boolean submit(Runnable task,java.util.function.Consumer<Throwable> failed,Runnable rejected){
        return submit(()->{
            try{task.run();}
            catch(RuntimeException | LinkageError e){complete(()->failed.accept(e));}
        },rejected);
    }
    private void failedWork(Work work, Throwable error){
        try { finish(work,1); }
        finally { fail(error); }
    }
    // One bounded commit pass shares its scheduling and sending work with requests/receipts.
    private void pump(){
        try{
            syncBudgetTick();
            if(stopping||pumpBudgetSpent())return;
            drainCompletions(64);
            if(!pumpBudgetSpent()){
                long start=System.nanoTime();
                try {
                    schedule(DistantConfig.serverLimits());
                    flushSends(System.nanoTime());
                } finally {
                    budgetUsedNanos+=System.nanoTime()-start;budgetRanThisTick=true;
                }
            }
        }finally{
            pumpQueued.set(false);
            if(!stopping&&!completions.isEmpty())queuePump();
        }
    }
    private boolean foregroundPending(){for(Session session:players.values())if(!session.pending.isEmpty())return true;return false;}
    private boolean foregroundActive(){for(Work active:work.values())if(!active.demands.isEmpty())return true;return false;}
    private void scanBackground(){
        if(database==null||backgroundScanning||configChange!=null||exclusiveImport()||importStorageFailed
                ||!DistantConfig.SERVER_ENABLED.get()||ticks-backgroundScanTick<20)return;
        backgroundScanning=true;backgroundScanTick=ticks;
        byte[] refreshAfter=refreshCursor, missingAfter=missingCursor;
        submit(()->{
            try{
                int batch=DistantConfig.BACKGROUND_SCAN_COLUMNS_PER_PASS.get();
                var refresh=database.pending(3,refreshAfter,batch);
                var missing=database.pending(4,missingAfter,batch);
                complete(()->{
                    refreshCursor=refresh.exhausted()?null:refresh.last();
                    missingCursor=missing.exhausted()?null:missing.last();
                    var plots=new ArrayList<LodDatabase.Pending>();
                    collectPending(refresh,refreshPending,plots);
                    collectPending(missing,missingPending,plots);
                    if(plots.isEmpty())backgroundScanning=false;
                    else submit(()->{
                        try{database.discardPending(plots);complete(()->backgroundScanning=false);}
                        catch(RuntimeException | LinkageError ex){complete(()->{backgroundScanning=false;fail(ex);});}
                    },()->backgroundScanning=false);
                });
            }catch(RuntimeException | LinkageError ex){complete(()->{backgroundScanning=false;fail(ex);});}
        },()->backgroundScanning=false);
    }
    private static boolean matchesCancel(it.unimi.dsi.fastutil.longs.Long2IntMap positions,List<Protocol.Cancel> cancels,int x,int z,long requestId){
        for(int bits=positions.get(ChunkPos.asLong(x,z));bits!=0;bits&=bits-1)
            if(cancels.get(Integer.numberOfTrailingZeros(bits)).requestId()==requestId)return true;
        return false;
    }
    private static Set<Protocol.Member> cancelMembers(List<Protocol.Member> members,Set<Protocol.Member> cancelled,it.unimi.dsi.fastutil.longs.Long2IntMap positions,List<Protocol.Cancel> cancels){
        for(var m:members)if(matchesCancel(positions,cancels,m.x(),m.z(),m.requestId())){
            if(cancelled==null)cancelled=new HashSet<>();cancelled.add(m);
        }
        return cancelled;
    }
    private void cancel(Session s,List<Protocol.Cancel> cancels){
        if(cancels.isEmpty())return;
        // The protocol bounds this list to 16; bits preserve multiple request IDs per coordinate.
        var positions=s.cancelPositions;positions.clear();
        for(int i=0;i<cancels.size();i++){
            var cancel=cancels.get(i);long pos=ChunkPos.asLong(cancel.x(),cancel.z());positions.put(pos,positions.get(pos)|(1<<i));
            var pending=s.pending.get(pos);if(pending!=null&&pending.requestId()==cancel.requestId())s.pending.remove(pos);
            Key key=new Key(s.dimension,cancel.x(),cancel.z());Work active=work.get(key);
            if(active!=null)active.demands.removeIf(d->{if(d.session!=s||d.want.requestId()!=cancel.requestId())return false;detach(active,d);return true;});
            if(active!=null&&!hasConsumer(active)&&active.stage!=0&&active.stage!=2&&active.stage!=3){release(active);finish(active,-1);}
            var ready=s.ready.get(pos);if(ready!=null&&ready.member().requestId()==cancel.requestId()){s.ready.remove(pos);s.bytes-=ready.charge();}
            s.latestRequestIds.remove(pos,cancel.requestId());
        }
        if(s.encodingMembers!=null)s.encodingCancelled=cancelMembers(s.encodingMembers,s.encodingCancelled,positions,cancels);
        for(var entry:s.inflight.entrySet()){
            var credit=entry.getValue();if(credit.aborting)continue;
            boolean abort;
            if(credit.members.isEmpty())abort=matchesCancel(positions,cancels,credit.key.x,credit.key.z,credit.requestId);
            else{credit.cancelled=cancelMembers(credit.members,credit.cancelled,positions,cancels);abort=credit.cancelled!=null&&credit.cancelled.size()==credit.members.size();}
            if(abort){credit.aborting=true;Protocol.send(s.player,new Protocol.Abort(s.epoch,entry.getKey()));}
        }
        for(var it=s.send.iterator();it.hasNext();){
            Transfer transfer=it.next();var credit=s.inflight.get(transfer.id);boolean remove=false;
            if(credit!=null)remove=credit.aborting;
            else if(transfer.offset==0){
                if(transfer.members.isEmpty())remove=matchesCancel(positions,cancels,transfer.key.x,transfer.key.z,transfer.requestId);
                else{
                    transfer.cancelled=cancelMembers(transfer.members,transfer.cancelled,positions,cancels);
                    remove=transfer.cancelled!=null&&transfer.cancelled.size()==transfer.members.size();
                    if(remove)s.batchCredit-=transfer.reservation(s.player.level().getSectionsCount());
                }
            }
            if(remove){it.remove();s.bytes-=transfer.data.bytes().length;s.sendOrder=null;}
        }
    }
    private void collectPending(LodDatabase.PendingPage page, LinkedHashMap<Key,LodDatabase.Pending> target,List<LodDatabase.Pending> plots){
        for(var entry:page.entries()){
            var dimension=ResourceKey.create(Registries.DIMENSION,ResourceLocation.parse(entry.dimension()));
            var level=server.getLevel(dimension);if(level==null)continue;
            Key key=new Key(dimension,ChunkPos.getX(entry.position()),ChunkPos.getZ(entry.position()));
            if(SableBridge.isPlotChunk(level,key.x,key.z)){discardPlotPending(key);plots.add(entry);continue;}
            if(target.size()<512&&!work.containsKey(key))target.put(key,entry);
        }
    }
    private void discardPlotPending(Key key){
        refreshPending.remove(key);missingPending.remove(key);
    }
    private void scheduleBackground(DistantConfig.Limits limits){
        if(!DistantConfig.SERVER_ENABLED.get()||database==null||configChange!=null||exclusiveImport()||importStorageFailed
                ||foregroundPending()||foregroundActive()||(!reason.equals("工作中")&&!reason.equals("无远景订阅"))
                ||workers.getQueue().size()>DistantConfig.SERVER_QUEUE.get())return;
        long now=System.currentTimeMillis();
        while(backgroundTokens>=1 && tokens>=1 && backgroundActive<DistantConfig.BACKGROUND_CONCURRENCY.get()
                && generationActive<Math.max(1,limits.concurrency()-1)
                && work.size()<Math.max(1,DistantConfig.SERVER_QUEUE.get()-1)){
            LodDatabase.Pending next=null;Key key=null;
            for(var source:List.of(refreshPending,missingPending)){
                for(var entry:source.entrySet())if(entry.getValue().retryAt()<=now&&!work.containsKey(entry.getKey())){
                    key=entry.getKey();next=entry.getValue();break;
                }
                if(next!=null)break;
            }
            if(next==null)break;
            ServerLevel level=server.getLevel(key.dimension());
            if(SableBridge.isPlotChunk(level,key.x,key.z)){discardPlotPending(key);continue;}
            long bytes=level.getSectionsCount()*ChunkSnapshot.RESERVED_BYTES;
            if(memory+bytes>DistantConfig.SERVER_MEMORY.get()*1048576L)break;
            Work w=new Work(key,bytes);w.backgroundKind=next.kind();w.backgroundVersion=next.version();
            w.generationSlot=true;w.stage=0;w.version=Math.max(next.version(),versions.getOrDefault(key,0L));
            work.put(key,w);generationActive++;backgroundActive++;memory+=bytes;backgroundTokens--;
            boolean accepted=submit(()->{
                try{
                    byte[] pendingValue=database.pendingValue(w.key.key(w.backgroundKind));
                    if(pendingValue==null || ByteBuffer.wrap(pendingValue).getLong()!=w.backgroundVersion){
                        complete(()->finish(w,-1));return;
                    }
                    byte[] invalid=database.get(w.key.key(2)),stored=database.get(w.key.key(1));
                    long revision=invalid==null?0:ByteBuffer.wrap(invalid).getLong();
                    LodColumn column=stored==null?null:database.readColumn(w.key.key(1),stored,31);
                    complete(()->{
                        long latest=Math.max(revision,versions.getOrDefault(w.key,0L));
                        if(column!=null&&column.version()>=latest){
                            submit(()->{
                                try{database.resolvePending(w.key.key(1),column.version());complete(()->{
                                    w.backgroundResolved=true;
                                    if(w.demands.isEmpty())finish(w,-1);else encodeAndQueue(w,column);
                                });}catch(RuntimeException | LinkageError ex){complete(()->{failedWork(w,ex);});}
                            },()->finish(w,1));
                        }else{
                            if(!canAssignVersion()){finish(w,1);return;}
                            w.stage=1;w.version=assignRevision(w.key);
                            if(latest>w.version){w.version=latest;versions.put(w.key,latest);invalidateMeta(w.key,latest);directoryChanged(w.key,latest);}
                            w.generationStarted=0;}
                    });
                }catch(RuntimeException | LinkageError ex){complete(()->{failedWork(w,ex);});}
            },()->finish(w,1));
            if(!accepted)break;
            if(next.kind()==3)refreshPending.remove(key);else missingPending.remove(key);
        }
    }
    private void retryBackground(Work w){
        if(w.backgroundKind==0)return;
        backgroundRetried++;
        long retryAt=System.currentTimeMillis()+10_000;
        if(!stopping)submit(()->{try{database.retryPending(w.key.key(w.backgroundKind),w.backgroundVersion,retryAt);}
            catch(RuntimeException | LinkageError ex){complete(()->fail(ex));}},()->{});
        refreshCursor=missingCursor=null;
    }
    /** Dedicated static-track query: never adds a ticket or enters terrain generation. */
    public static TrackReadAdmission readTrackChunk(dev.voxydistant.objects.create.TrackData.ChunkKey key, java.util.function.Consumer<TrackRead> done) {
        var self = instance;
        if (self == null || self.stopping || self.reopening || self.configChange != null || self.exclusiveImport()
                || self.importStorageFailed || self.database == null || self.trackQuery != null
                || self.workers.getQueue().size() >= DistantConfig.SERVER_QUEUE.get()) return TrackReadAdmission.BUSY;
        var dimension = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, key.dimension());
        var level = self.server.getLevel(dimension);
        if (level == null) return TrackReadAdmission.DEFERRED;
        if (SableBridge.isPlotChunk(level,key.x(),key.z())) return TrackReadAdmission.UNAVAILABLE;
        var live = level.getChunkSource().getChunkNow(key.x(), key.z());
        if(live==null&&ownsChunk(level,ChunkPos.asLong(key.x(),key.z())))return TrackReadAdmission.DEFERRED;
        // Vanilla storage returns full NBT; the disk reservation estimates its allocation, not a hard read limit.
        long bytes = level.getSectionsCount() * ChunkSnapshot.RESERVED_BYTES + (live == null ? 32L << 20 : 0);
        if (self.memory + self.cacheReadMemory + bytes > DistantConfig.SERVER_MEMORY.get() * 1048576L) {
            self.trackMemoryDeferrals++; self.trackLastDeferredBytes = bytes;
            return TrackReadAdmission.DEFERRED;
        }
        long version = dev.voxydistant.server.objects.StraightTrackSources.revision(key);
        self.trackQuery = new TrackQuery(key, version, bytes, live, live == null ? Set.of() : StraightTrackReader.unsupported(live), done);
        self.trackReadBytes += bytes; self.memory += bytes;
        return TrackReadAdmission.ACCEPTED;
    }
    private void processTrackQuery() {
        var query = this.trackQuery;
        if (query == null || query.submitted) return;
        var dimension = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, query.key.dimension());
        var level = this.server.getLevel(dimension); var key = new Key(dimension, query.key.x(), query.key.z());
        if (query.invalidated || this.stopping || this.reopening || this.configChange != null || this.exclusiveImport() || this.importStorageFailed
                || SableBridge.isPlotChunk(level,key.x,key.z)
                || query.live==null&&ownsChunk(level,key.pos())
                || dev.voxydistant.server.objects.StraightTrackSources.revision(query.key) != query.version || level.getChunkSource().getChunkNow(key.x, key.z) != query.live) {
            finishTrackQuery(query, null); return;
        }
        if (query.live != null && query.sectionCursor < query.live.getSectionsCount()) {
            long deadline = System.nanoTime() + 500_000;
            for (int checks = 0; checks < 8 && query.sectionCursor < query.live.getSectionsCount() && System.nanoTime() < deadline; checks++) {
                int index = query.sectionCursor++; var section = query.live.getSections()[index];
                if (!StraightTrackReader.mayHaveTracks(section)) continue;
                query.snapshots.add(ChunkSnapshot.capture(level, query.live, index, false));
                break;
            }
            if (query.sectionCursor < query.live.getSectionsCount()) return;
        }
        Optional<net.minecraft.nbt.CompoundTag> saved=Optional.empty();
        if(query.live==null){
            try {
                if(query.savedRead==null)query.savedRead=level.getChunkSource().chunkMap.read(new ChunkPos(key.x,key.z));
                if(!query.savedRead.isDone())return;
                saved=query.savedRead.getNow(Optional.empty());
            } catch (RuntimeException | LinkageError e) {
                try { finishTrackQuery(query,null); } finally { fail(e); }
                return;
            }
        }
        var tagOnDisk=saved;
        query.submitted = true;
        submit(() -> {
            try {
                List<ChunkSnapshot> snapshots = query.snapshots;
                Set<Integer> savedSupported = Set.of();
                boolean available = true;
                if (query.live == null) {
                    snapshots = List.of();
                    if (tagOnDisk.isPresent()) {
                        var tag = tagOnDisk.get();
                        snapshots = RegionNbtImporter.read(level.registryAccess(), level.getMinSection(), level.getSectionsCount(), key.x, key.z, tag).orElse(List.of());
                        savedSupported = StraightTrackReader.supportedSaved(query.key, tag);
                    }
                    available = !snapshots.isEmpty();
                }
                var chunk = available ? StraightTrackReader.read(query.key, query.version, snapshots, query.unsupported, savedSupported, query.live == null) : null;
                boolean found = available;
                complete(() -> finishTrackQuery(query, new TrackRead(chunk, found)));
            } catch (RuntimeException | LinkageError error) {
                complete(() -> { try { finishTrackQuery(query,null); } finally { fail(error); } });
            }
        }, () -> finishTrackQuery(query,null));
    }
    private void finishTrackQuery(TrackQuery query, TrackRead result) {
        if (this.trackQuery != query) return;
        this.trackQuery = null; this.trackReadBytes -= query.bytes; this.memory -= query.bytes; query.snapshots.clear();
        if(query.savedRead!=null)query.savedRead.cancel(false);
        var dimension = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, query.key.dimension());
        var level = this.server.getLevel(dimension); var key = new Key(dimension, query.key.x(), query.key.z());
        if (result == null || query.invalidated || this.stopping || this.reopening || this.configChange != null || this.exclusiveImport()
                || SableBridge.isPlotChunk(level,key.x,key.z)
                || query.live==null&&ownsChunk(level,key.pos())
                || dev.voxydistant.server.objects.StraightTrackSources.revision(query.key) != query.version || level.getChunkSource().getChunkNow(key.x, key.z) != query.live) {
            this.trackStale++; query.done.accept(null); return;
        }
        this.trackReads++; query.done.accept(result);
    }
    private static boolean ownsChunk(ServerLevel level,long pos){
        return ((ChunkSaveAccess)level.getChunkSource().chunkMap).distant$ownsChunk(pos);
    }
    //? if >=1.21.1 {
    public static TrackReadAdmission readRoadChunk(VetturaRoadData.ChunkKey key, long version, java.util.function.Consumer<RoadRead> done) {
        var self = instance;
        if (self == null || self.roadQuery != null || self.roadPaused()
                || self.workers.getQueue().size() >= DistantConfig.SERVER_QUEUE.get())
            return TrackReadAdmission.BUSY;
        if (!VetturaRoadServer.current(key, version)) return TrackReadAdmission.DEFERRED;
        var level = self.server.getLevel(ResourceKey.create(Registries.DIMENSION, key.dimension()));
        if (level == null || SableBridge.isPlotChunk(level, key.x(), key.z())) return TrackReadAdmission.UNAVAILABLE;
        if (self.governor.state() == LoadGovernor.State.PAUSED) return TrackReadAdmission.DEFERRED;
        var live = level.getChunkSource().getChunkNow(key.x(), key.z());
        if (live == null && ownsChunk(level, key.pos())) return TrackReadAdmission.DEFERRED;
        long bytes = 2L * VetturaRoadData.MAX_RAW_BYTES + (live == null ? 32L << 20 : 0);
        if (self.memory + self.cacheReadMemory + bytes > DistantConfig.SERVER_MEMORY.get() * 1048576L) return TrackReadAdmission.DEFERRED;
        self.roadQuery = new RoadQuery(key, version, bytes, level, live, done);
        self.memory += bytes;
        return TrackReadAdmission.ACCEPTED;
    }
    private boolean roadPaused() { return stopping || reopening || configChange != null || exclusiveImport() || importStorageFailed; }
    private boolean roadStale(RoadQuery q) {
        return q.invalidated || roadPaused() || SableBridge.isPlotChunk(q.level, q.key.x(), q.key.z())
                || !VetturaRoadServer.current(q.key, q.version)
                || q.level.getChunkSource().getChunkNow(q.key.x(), q.key.z()) != q.live
                || q.live == null && ownsChunk(q.level, q.key.pos());
    }
    private void processRoadQuery() {
        var q = roadQuery;
        if (q == null || q.submitted) return;
        if (roadStale(q)) { finishRoadQuery(q, null); return; }
        VetturaRoadReader.Sample live = null;
        net.minecraft.nbt.CompoundTag saved = null;
        if (q.live != null) {
            if (governor.state() == LoadGovernor.State.PAUSED) { finishRoadQuery(q, null); return; }
            try {
                if (!q.capture.step(q.level, q.live)) return;
                live = q.capture.result();
            } catch (RuntimeException | LinkageError e) {
                LOG.warn("Could not capture live Vettura roads in {}", q.key, e);
                finishRoadQuery(q, new RoadRead(null, false, false)); return;
            }
        } else {
            try {
                if (q.saved == null) {
                    if (governor.state() == LoadGovernor.State.PAUSED) { finishRoadQuery(q, null); return; }
                    q.saved = q.level.getChunkSource().chunkMap.read(new ChunkPos(q.key.x(), q.key.z()));
                }
                if (!q.saved.isDone()) return;
                saved = q.saved.join().orElse(null);
            } catch (RuntimeException e) {
                LOG.warn("Could not read saved Vettura roads in {}", q.key, e);
                finishRoadQuery(q, new RoadRead(null, false, false)); return;
            }
        }
        var liveSample = live;
        var savedTag = saved;
        boolean hasSky = q.level.dimensionType().hasSkyLight();
        int minSection = q.level.getMinSection(), sectionCount = q.level.getSectionsCount();
        q.submitted = true;
        submit(() -> {
            try {
                var sample = savedTag == null ? liveSample : VetturaRoadReader.saved(q.key, savedTag, minSection, sectionCount, hasSky);
                if (sample == null || !sample.hasRoad()) {
                    complete(() -> finishRoadQuery(q, new RoadRead(null, sample != null, false)));
                    return;
                }
                var chunk = sample.chunk();
                var encoded = VetturaRoadData.compress(chunk);
                boolean oversized = encoded == null || !VetturaRoadPackets.fits(q.key, encoded.rawLength(), encoded.bytes().length);
                if (oversized) encoded = VetturaRoadData.compress(new VetturaRoadData.Chunk(
                        Math.max(1, Math.min(65536, chunk.skipped() + chunk.entries().size())), List.of()));
                var packet = new VetturaRoadPackets.ChunkAdded(1, q.key, q.version, encoded.compressed(), encoded.rawLength(), encoded.bytes());
                VetturaRoadPackets.bytes(packet);
                complete(() -> {
                    if (oversized && ticks >= roadOversizeLog) {
                        roadOversizeLog = ticks + 1200;
                        LOG.warn("Vettura road chunk {} exceeds one packet; skipped its {} appearances", q.key, chunk.entries().size());
                    }
                    finishRoadQuery(q, new RoadRead(packet, true, true));
                });
            } catch (RuntimeException | LinkageError e) {
                complete(() -> {
                    LOG.warn("Could not encode Vettura roads in {}", q.key, e);
                    finishRoadQuery(q, new RoadRead(null, false, false));
                });
            }
        }, () -> finishRoadQuery(q, null));
    }
    private void finishRoadQuery(RoadQuery q, RoadRead result) {
        if (roadQuery != q) return;
        roadQuery = null; memory -= q.bytes;
        if (q.saved != null) q.saved.cancel(false);
        q.done.accept(roadStale(q) ? null : result);
    }
    //?}
    public static Map<String, Object> trackDiagnostics() {
        var self = instance;
        return self == null ? Map.of() : Map.of("readBytes", self.trackReadBytes, "reading", self.trackQuery != null, "reads", self.trackReads, "stale", self.trackStale,
                "memoryDeferrals", self.trackMemoryDeferrals, "lastDeferredBytes", self.trackLastDeferredBytes);
    }
    private void submitSavedChunk(Work w,ServerLevel level){
        if(SableBridge.isPlotChunk(level,w.key.x,w.key.z)){finishPlotWork(w);return;}
        var chunkMap=level.getChunkSource().chunkMap;
        // A holder can leave the visible map before giving its latest NBT to storage.
        if(((ChunkSaveAccess)chunkMap).distant$ownsChunk(w.key.pos())){finish(w,1);return;}
        // Vanilla's read includes saves already handed to its IO lane.
        long bytes=32L<<20;
        if(memory+cacheReadMemory+bytes>DistantConfig.SERVER_MEMORY.get()*1048576L){finish(w,1);return;}
        w.savedReadBytes=bytes;memory+=bytes;
        w.backgroundReading=true;
        w.savedReadInvalidated=false;
        w.snapshots.clear();
        w.stage=5;
        try{w.savedRead=chunkMap.read(new ChunkPos(w.key.x,w.key.z));}
        catch(RuntimeException | LinkageError e){failedWork(w,e);}
    }
    private void processSavedChunk(Work w,ServerLevel level){
        if(w.savedRead==null||!w.savedRead.isDone())return;
        Optional<net.minecraft.nbt.CompoundTag> saved;
        try{saved=w.savedRead.getNow(Optional.empty());}
        catch(CompletionException | CancellationException ex){failedWork(w,ex);return;}
        w.savedRead=null;
        if(configChange!=null||exclusiveImport()||savedReadStale(w)){finish(w,1);return;}
        submit(()->{
            try{
                var result=saved.isEmpty()?List.<ChunkSnapshot>of():RegionNbtImporter.read(level.registryAccess(),
                        level.getMinSection(),level.getSectionsCount(),w.key.x,w.key.z,saved.get()).orElse(List.of());
                //? if >=1.21.1 {
                boolean road = VetturaRoadServer.active() && saved.isPresent() && VetturaRoadBlocks.hasSavedRoad(saved.get());
                //?}
                complete(()->{
                    if(work.get(w.key)!=w)return;
                    if(SableBridge.isPlotChunk(level,w.key.x,w.key.z)){finishPlotWork(w);return;}
                    memory-=w.savedReadBytes;w.savedReadBytes=0;
                    if(configChange!=null||exclusiveImport()||savedReadStale(w)){finish(w,1);return;}
                    //? if >=1.21.1 {
                    if (road) VetturaRoadServer.imported(level, w.key.x, w.key.z);
                    //?}
                    w.backgroundReading=false;
                    if(!w.demands.isEmpty() && w.waitingForeground){
                        w.waitingForeground=false;w.stage=1;w.snapshots.clear();return;
                    }
                    if(result.isEmpty()){finish(w,1);return;}
                    if(level.getChunkSource().getChunkNow(w.key.x,w.key.z)!=null){
                        w.stage=1;return;
                    }
                    if(((ChunkSaveAccess)level.getChunkSource().chunkMap).distant$ownsChunk(w.key.pos())){finish(w,1);return;}
                    w.snapshots.addAll(result);w.stage=2;submitConversion(w);
                });
            }catch(RuntimeException | LinkageError ex){complete(()->failedWork(w,ex));}
        },()->finish(w,1));
    }
    private boolean savedReadStale(Work w){return w.savedReadInvalidated||versions.getOrDefault(w.key,w.version)!=w.version;}
    private void schedule(DistantConfig.Limits limits) {
        if(exclusiveImport()||importStorageFailed)return;
        if(configChange!=null || database==null || !DistantConfig.SERVER_ENABLED.get())return;
        if(workers.getQueue().size()>DistantConfig.SERVER_QUEUE.get())return;
        if(limits.concurrency()==1){
            if(preferDirectory){
                if(scheduleDirectories(limits))preferDirectory=false;
                else scheduleColumns(limits);
            }else if(scheduleColumns(limits))preferDirectory=true;
            else scheduleDirectories(limits);
        }else{
            scheduleDirectories(limits);
            scheduleColumns(limits);
        }
    }
    private boolean scheduleColumns(DistantConfig.Limits limits) {
        var sessions=new ArrayList<>(players.values()); if(sessions.isEmpty())return false;
        boolean accepted=false;
        int attempts=0,idle=0;
        while(attempts++<sessions.size()*limits.concurrency() && cacheTokens>=1 && cacheActive<limits.concurrency() && work.size()<DistantConfig.SERVER_QUEUE.get()) {
            if(idle++>=sessions.size())break;
            Session s=sessions.get(Math.floorMod(cursor++,sessions.size()));
            if(s.pending.isEmpty())continue;
            if(s.cacheActive>=DistantConfig.PLAYER_CONCURRENCY.get()){s.blocked("player_cache_concurrency");continue;}
            if(s.bytes+s.encodingBytes+s.cacheReadBytes>=DistantConfig.PLAYER_SEND_MIB.get()*1048576L){s.blocked("player_send_memory");continue;}
            if(totalQueuedBytes()>=DistantConfig.TOTAL_SEND_MIB.get()*1048576L){s.blocked("total_send_memory");continue;}
            if(s.reserved>=s.capacity){s.blocked("credit");continue;}
            var center=s.player.chunkPosition();
            // Keep the existing aging turn; spatial selection scores each request only once.
            var want=s.pending.poll(s.shape,center.x,center.z,ticks%20==0);
            if(!inRange(s,want.x(),want.z())) { reply(s,want,2,"out_of_range");s.latestRequestIds.remove(ChunkPos.asLong(want.x(),want.z()),want.requestId());idle=0;continue; }
            Key key=new Key(s.dimension,want.x(),want.z()); Work existing=work.get(key);
            if(existing!=null) {
                // Encoding has already captured its recipients; defer later arrivals to the cache.
                if(existing.stage==3){s.pending.put(key.pos(),want);continue;}
                var previous=existing.demands.stream().filter(d->d.session==s).findFirst().orElse(null);
                if(previous==null&&existing.generationSlot&&s.generating>=DistantConfig.PLAYER_CONCURRENCY.get()){reply(s,want,1,"generation_capacity");s.latestRequestIds.remove(key.pos(),want.requestId());idle=0;continue;}
                if(previous==null&&existing.cacheSlot&&playerSendBytes(s)+existing.bytes>playerSendLimit()){s.pending.put(key.pos(),want);continue;}
                if(previous!=null){existing.demands.remove(previous);detach(existing,previous);}
                attach(existing,new Demand(s,want));
                if(existing.backgroundKind!=0&&existing.stage==5)existing.waitingForeground=true;
                idle=0;continue;
            }
            long bytes=s.player.level().getSectionsCount()*ChunkSnapshot.RESERVED_BYTES;
            // Cache decoding uses the existing send memory budget, never snapshot slots.
            if(!withinSendBudget(s,bytes)){s.blocked("cache_read_memory");s.pending.put(key.pos(),want);continue;}
            Work w=new Work(key,bytes);w.cacheSlot=true;cacheActive++;cacheReadMemory+=bytes;
            idle=0;
            attach(w,new Demand(s,want));work.put(key,w);cacheTokens--;
            if(!readCachedColumn(w,limits,true))break;
            accepted=true;
        }
        return accepted;
    }
    public static void regionQuery(ServerPlayer player,Protocol.RegionQuery query){
        var self=instance;if(self==null||self.stopping)return;var s=self.players.get(player.getUUID());
        if(s==null||query.epoch()!=s.epoch||s.directories.size()+s.directoryReplies.size()>=Protocol.MAX_REGION_QUERIES
                ||s.directories.containsKey(query.id())||s.directoryReplies.stream().anyMatch(d->d.query.id()==query.id()))return;
        long dx=Math.max(Math.max((long)query.x()*32-player.chunkPosition().x,(long)player.chunkPosition().x-((long)query.x()*32+31)),0),
                dz=Math.max(Math.max((long)query.z()*32-player.chunkPosition().z,(long)player.chunkPosition().z-((long)query.z()*32+31)),0);
        if(!withinRadius(dx,dz,s.radius))return;
        var directory=new Directory(query,s.dimension);s.directories.put(query.id(),directory);self.indexDirectory(directory);self.queuePump();
    }
    private int directoryCursor;
    public static void regionCancel(ServerPlayer player,Protocol.RegionCancel cancel){
        var self=instance;if(self==null)return;var s=self.players.get(player.getUUID());if(s==null||s.epoch!=cancel.epoch())return;
        for(long id:cancel.ids()){
            var directory=s.directories.remove(id);if(directory!=null)self.unindexDirectory(directory);
            for(var it=s.directoryReplies.iterator();it.hasNext();){directory=it.next();if(directory.query.id()==id){it.remove();self.unindexDirectory(directory);s.bytes-=16384;}}
        }
    }
    private boolean scheduleDirectories(DistantConfig.Limits limits){
        var sessions=new ArrayList<>(players.values());
        if(cacheActive>=Math.max(1,limits.concurrency()/2))return false;
        for(int n=0;n<sessions.size();n++){
            var s=sessions.get(Math.floorMod(directoryCursor++,sessions.size()));
            if(s.directoryReading||s.directories.isEmpty()||cacheTokens<1||cacheActive>=limits.concurrency()
                    ||s.cacheActive>=DistantConfig.PLAYER_CONCURRENCY.get()||!withinSendBudget(s,65536))continue;
            var directory=s.directories.values().iterator().next();var query=directory.query;s.directoryReading=true;cacheActive++;s.cacheActive++;cacheTokens--;
            cacheReadMemory+=65536;s.cacheReadBytes+=65536;
            var dimension=s.dimension;var db=database;long generation=databaseGeneration;
            var plotFilter=SableBridge.plotFilter(server.getLevel(dimension));
            Runnable releaseRead=()->{
                cacheActive--;s.cacheActive--;cacheReadMemory-=65536;s.cacheReadBytes-=65536;s.directoryReading=false;
            };
            return submit(()->{
                try{
                    long preparation=DebugLog.start();
                    boolean ready=db.prepareRegion(dimension.location().toString(),query.x(),query.z());
                    DebugLog.end(SERVER_DIRECTORY_PREPARE,preparation);if(!ready)DebugLog.count(SERVER_DIRECTORY_MIGRATION);
                    long directoryRead=DebugLog.start();
                    long[] versions=ready?new long[1024]:null;byte[] masks=ready?new byte[1024]:null;
                    if(ready){
                        scanRegionMeta(db,dimension,query.x(),query.z(),plotFilter,versions,masks);
                        DebugLog.end(SERVER_DIRECTORY_READ,directoryRead);
                    }
                    complete(()->{
                        releaseRead.run();
                        if(players.get(s.player.getUUID())!=s||query.epoch()!=s.epoch||s.directories.get(query.id())!=directory)return;
                        if(!ready){s.directories.remove(query.id());s.directories.put(query.id(),directory);return;}
                        s.directories.remove(query.id());
                        if(generation==databaseGeneration&&!exclusiveImport())publishRegionMeta(directory.region,versions,masks,directory.changes);
                        else if(directory.changes!=null)for(var change:directory.changes.int2LongEntrySet())if(change.getLongValue()>versions[change.getIntKey()])masks[change.getIntKey()]=0;
                        directory.changes=null;
                        directory.summary=new Protocol.RegionSummary(query.epoch(),query.id(),query.x(),query.z(),versions,masks);
                        s.directoryReplies.add(directory);s.bytes+=16384;
                    });
                }catch(RuntimeException | LinkageError e){complete(()->{
                    releaseRead.run();
                    if(s.directories.remove(query.id(),directory))unindexDirectory(directory);
                    fail(e);
                });}
            },()->{cacheTokens++;releaseRead.run();});
        }
        return false;
    }
    private static int targetLevel(Key key,Demand d,DistanceBands bands){
        var p=d.session.player.chunkPosition();
        return Math.max(d.want.desired(),bands.select(key.x,key.z,p.x,p.z));
    }
    private static boolean isUnchanged(Demand d,int level,long version,int mask){
        return (mask&(1<<level))!=0&&d.want.version()==version&&d.want.level()<=level;
    }
    private boolean readCachedColumn(Work w,DistantConfig.Limits limits,boolean speculate){
        Key key=w.key;
        var bands=distanceBands();
        var wants=speculate&&w.demands.size()>1?new ArrayList<CacheWant>(w.demands.size()):null;
        CacheWant want=null;
        int levels=0;
        for(var d:w.demands){
            int level=targetLevel(key,d,bands);
            levels|=1<<level;
            if(speculate){
                var candidate=new CacheWant(d.want.version(),d.want.level(),level);
                if(wants==null)want=candidate;else wants.add(candidate);
            }
        }
        var singleWant=want;
        int cacheMask=w.cacheMask=levels;
        boolean batch=DistantConfig.MAX_BATCH_COLUMNS.get()>1;int compression=DistantConfig.COMPRESSION_LEVEL.get();
        long queued=DebugLog.start(),generation=databaseGeneration;
        var db=database;
        return submit(()->{
                DebugLog.end(SERVER_WORKER_QUEUE,queued);
                var columnKey=key.key(1);
                long metadataStart=DebugLog.start();
                var meta=db.metadata(columnKey);
                DebugLog.end(SERVER_CACHE_METADATA,metadataStart);
                boolean current=meta.current()&&meta.version()>=versions.getOrDefault(key,0L);
                boolean skip=current&&speculate;
                if(skip){
                    if(wants==null)skip=singleWant==null||singleWant.unchanged(meta.version(),meta.mask());
                    else for(var candidate:wants)if(!candidate.unchanged(meta.version(),meta.mask())){skip=false;break;}
                }
                boolean skipped=skip;
                long timing=DebugLog.start();
                byte[] stored=current&&!skipped?db.get(columnKey):null;
                long readNanos=timing==0?0:System.nanoTime()-timing,decode=DebugLog.start();
                ColumnCodec.ExtractResult result=null;
                if(stored!=null){
                    result=ColumnCodec.extractLevels(LodDatabase.unpack(stored),cacheMask,batch,compression);
                    if(result==null){
                        LodColumn column=db.readColumn(columnKey,stored,31);
                        var encodings=new ColumnCodec.Encoded[5];
                        for(int level=0;level<5;level++)if((column.mask()&cacheMask&(1<<level))!=0){
                            if(batch){byte[] raw=ColumnCodec.encodeRaw(column,1<<level);encodings[level]=new ColumnCodec.Encoded(false,raw.length,raw);}
                            else encodings[level]=ColumnCodec.encode(column,1<<level,compression);
                        }
                        result=new ColumnCodec.ExtractResult(column.version(),column.mask(),encodings);
                    }
                }
                long decodeNanos=DebugLog.end(SERVER_CACHE_DECODE,decode);
                var extracted=result;
                long version=result==null?meta.version():result.version();
                int mask=result==null?meta.mask():result.mask(),storedBytes=stored==null?0:stored.length;
                DebugLog.end(SERVER_CACHE,timing);long ready=DebugLog.start();
                complete(() -> {
                    DebugLog.end(SERVER_COMPLETION,ready);
                    if(work.get(key)!=w)return;
                    if(generation!=databaseGeneration){finish(w,1);return;}
                    if(!hasConsumer(w)){finish(w,-1);return;}
                    long latest=Math.max(meta.invalid(),versions.getOrDefault(key,0L));
                    boolean hit=(skipped||extracted!=null)&&version>=latest;
                    if(DebugLog.verbose())DebugLog.log("SERVER cache dimension={} x={} z={} request_ids={} result={} stored_bytes={} version={} latest={} read_ms={} decode_ms={} work_ms={}",key.dimension.location(),key.x,key.z,w.demands.stream().map(d->d.want.requestId()).toList(),hit?"hit":mask==0?"missing":"stale",storedBytes,version,latest,DebugLog.millis(readNanos),DebugLog.millis(decodeNanos),DebugLog.millis(System.nanoTime()-w.started));
                    if(hit){
                        if(skipped){
                            var currentBands=distanceBands();
                            for(var it=w.demands.iterator();it.hasNext();){
                                var d=it.next();
                                if(isUnchanged(d,targetLevel(key,d,currentBands),version,mask)){
                                    reply(d.session,d.want,0);it.remove();detach(w,d);
                                }
                            }
                            if(w.demands.isEmpty()){
                                if(!w.metaInvalidated)regionMetaCache.put(key,version,mask);
                                hits++;finish(w,-1);
                            }else readCachedColumn(w,limits,false);
                        }else{
                            if(!w.metaInvalidated)regionMetaCache.put(key,version,mask);
                            hits++;encodeAndQueue(w,version,mask,null,extracted.encodings(),batch);
                        }
                        return;
                    }
                    misses++;releaseCache(w);
                    if(DebugLog.enabled()){if(mask==0)debugMissing++;else debugStale++;}
                    // Bound missing-column work separately so it cannot fill the cache lane.
                    if(!generationCapacity(w,limits)){
                        if(waitingGeneration>=Math.min(64,DistantConfig.SERVER_QUEUE.get()/4)){
                            for(Demand d:w.demands)d.session.blocked("generation_capacity");waiting(w,"generation_capacity");finish(w,1);return;
                        }
                        w.stage=4;waitingGeneration++;waiting(w,"generation_capacity");return;
                    }
                    startGeneration(w);
                });
            },e->failedWork(w,e),()->{if(speculate)cacheTokens++;finish(w,1);});
    }
    private void attach(Work w,Demand d){
        w.demands.add(d);d.session.active++;
        if(w.cacheSlot){d.session.cacheActive++;d.session.cacheReadBytes+=w.bytes;}
        if(w.generationSlot)d.session.generating++;
    }
    private void detach(Work w,Demand d){
        d.session.active--;
        if(w.cacheSlot){d.session.cacheActive--;d.session.cacheReadBytes-=w.bytes;}
        if(w.generationSlot)d.session.generating--;
        if(d.session.pending.get(w.key.pos())!=d.want)d.session.latestRequestIds.remove(w.key.pos(),d.want.requestId());
    }
    private void releaseCache(Work w){
        if(!w.cacheSlot)return;
        w.cacheSlot=false;cacheActive--;cacheReadMemory-=w.bytes;
        for(Demand d:w.demands){d.session.cacheActive--;d.session.cacheReadBytes-=w.bytes;}
    }
    private boolean generationCapacity(Work w,DistantConfig.Limits limits){
        if(generationActive>=Math.min(limits.concurrency(),Math.max(1,DistantConfig.SERVER_QUEUE.get()-1))
                ||memory+w.bytes>DistantConfig.SERVER_MEMORY.get()*1048576L)return false;
        int limit=DistantConfig.PLAYER_CONCURRENCY.get();
        for(var d:w.demands)if(d.session.generating>=limit)return false;
        return true;
    }
    private void startGeneration(Work w){
        if(w.stage==4)waitingGeneration--;
        w.generationSlot=true;generationActive++;memory+=w.bytes;
        for(Demand d:w.demands)d.session.generating++;
        w.stage=1;waiting(w,"generation_admission");
    }
    private static boolean hasConsumer(Work w){return !w.demands.isEmpty()||w.maintenance!=null||w.backgroundKind!=0;}
    private void pruneStaleDemands(Work w){
        w.demands.removeIf(d->{boolean stale=players.get(d.session.player.getUUID())!=d.session||!inRange(d.session,w.key.x,w.key.z);if(stale)detach(w,d);return stale;});
    }
    private void admitGeneration(DistantConfig.Limits limits){
        for(Work w:generationWaiters){
            pruneStaleDemands(w);
            if(w.demands.isEmpty()){finish(w,-1);continue;}
            if(generationCapacity(w,limits))startGeneration(w);
        }
        generationWaiters.clear();
    }
    private void waiting(Work w,String cause) {
        if(DebugLog.enabled())debugWaitTicks.merge(cause,1,Integer::sum);
        if(!cause.equals(w.waitReason)){
            long now=System.nanoTime();
            if(DebugLog.verbose())DebugLog.log("SERVER work_wait dimension={} x={} z={} from={} to={} previous_ms={} work_ms={} snapshot_sections={} ticket={}",w.key.dimension.location(),w.key.x,w.key.z,w.waitReason,cause,DebugLog.millis(now-w.waitSince),DebugLog.millis(now-w.started),w.snapshots.size(),w.ticket);
            w.waitReason=cause;w.waitSince=now;
        }
    }
    private void processWork(DistantConfig.Limits limits) {
        // Keep work insertion order even when cache reads finish out of order.
        for(Work w:work.values()){
            (w.demands.isEmpty()?backgroundWork:foregroundWork).add(w);
            if(w.stage==4)generationWaiters.add(w);
        }
        admitGeneration(limits);
        double snapshotMillis=governor.state()==LoadGovernor.State.NORMAL?limits.snapshotMillis():Math.min(limits.snapshotMillis(),0.5);
        long deadline=System.nanoTime()+(long)(snapshotMillis*1e6);
        processWork(foregroundWork,deadline);
        processWork(backgroundWork,deadline);
        foregroundWork.clear();backgroundWork.clear();
    }
    private void processWork(List<Work> ready,long deadline){
        int sendLimit=DistantConfig.PLAYER_SEND_MIB.get();
        for(Work w:ready){
            if(w.stage==4)continue; // Already pruned by admitGeneration.
            boolean liveStage=w.stage==1||w.stage==5;
            var level=liveStage?server.getLevel(w.key.dimension):null;
            if(liveStage&&SableBridge.isPlotChunk(level,w.key.x,w.key.z)){finishPlotWork(w);continue;}
            pruneStaleDemands(w);
            if(w.stage==5){processSavedChunk(w,level);continue;}
            if(w.stage!=1)continue;
            if(exclusiveImport()){release(w);finish(w,-1);continue;}
            var pos=new ChunkPos(w.key.x,w.key.z);
            if(w.maintenance != null && w.maintenance.cancelled) { release(w); finish(w,1); continue; }
            if(!hasConsumer(w)) { release(w);finish(w,1);continue; }
            if(w.generationStarted!=0 && System.nanoTime()-w.generationStarted>TimeUnit.SECONDS.toNanos(DistantConfig.GENERATION_TIMEOUT.get())) {
                LOG.warn("LOD work timed out: dimension={} x={} z={} wait={} wait_ms={} ticket={} snapshot_sections={} chunk_status={}",w.key.dimension.location(),w.key.x,w.key.z,w.waitReason,DebugLog.millis(System.nanoTime()-w.waitSince),w.ticket,w.snapshots.size(),level.getChunkSource().getChunkDebugData(pos).replace('\n',' ').replaceAll("§.",""));
                release(w);finish(w,1);continue;
            }
            if(w.backgroundKind==0 && w.maintenance == null){
                boolean blocked=true;
                for(var d:w.demands)if(d.session.reserved<d.session.capacity&&d.session.bytes<sendLimit*1048576L){blocked=false;break;}
                if(blocked){waiting(w,"send_backpressure");continue;}
            }
            LevelChunk chunk=level.getChunkSource().getChunkNow(pos.x,pos.z);
            if(chunk==null && w.backgroundKind!=0 && w.demands.isEmpty()){
                release(w);submitSavedChunk(w,level);continue;
            }
            if(w.generationStarted==0){
                if(chunk==null&&w.maintenance==null&&!DistantConfig.SERVER_GENERATE.get()){finish(w,2);continue;}
                if(!reason.equals("工作中") && !(w.maintenance!=null&&reason.equals("无远景订阅"))
                        && !(w.backgroundKind!=0&&reason.equals("无远景订阅"))){waiting(w,"schedule_gate:"+reason);continue;}
                if(tokens<1){waiting(w,"generation_rate");continue;}
                w.generationStarted=System.nanoTime();tokens--;
            }
            if(chunk==null && !w.ticket) {
                if(w.maintenance == null && !reason.equals("工作中")){waiting(w,"schedule_gate:"+reason);continue;}
                if((w.maintenance != null || w.backgroundKind!=0) && !reason.equals("工作中") && !reason.equals("无远景订阅")){waiting(w,"schedule_gate:"+reason);continue;}
                if(w.maintenance == null && !DistantConfig.SERVER_GENERATE.get()) { finish(w,2);continue; }
                PriorityState.add(level,pos);
                level.getChunkSource().addRegionTicket(TICKET,pos,0,pos); w.ticket=true;
            }
            if(chunk==null){waiting(w,"chunk_load_or_generate");continue;}
            if(!chunk.isLightCorrect()){waiting(w,"lighting");continue;}
            if(System.nanoTime()>=deadline){waiting(w,"snapshot_budget");continue;}
            waiting(w,"snapshot_copy");
            if(w.snapshots.isEmpty()){
                if(!canAssignVersion())continue;
                w.version=assignRevision(w.key);
            }
            if(w.version!=versions.getOrDefault(w.key,0L)) { DebugLog.count(SERVER_SNAPSHOT_RESTART);w.snapshots.clear();w.version=versions.get(w.key); }
            while(w.snapshots.size()<chunk.getSectionsCount() && System.nanoTime()<deadline) {
                w.snapshots.add(ChunkSnapshot.capture(level,chunk,w.snapshots.size(),true));
            }
            if(w.snapshots.size()==chunk.getSectionsCount()) { release(w);w.stage=2;submitConversion(w); }
        }
    }
    private void finishPlotWork(Work w){
        release(w);
        if(w.backgroundKind!=0){w.backgroundResolved=true;discardPlotPending(w.key);}
        if(w.maintenance!=null)w.maintenanceResult=2;
        finish(w,2);
    }
    private void submitConversion(Work w) {
        long generation=databaseGeneration;
        long queued=DebugLog.start();
        submit(() -> {
            try {
                DebugLog.end(SERVER_WORKER_QUEUE,queued);
                long start = System.nanoTime();
                long conversion=DebugLog.start();
                var column = ColumnConverter.convert(w.key.x, w.key.z, w.version, w.snapshots);
                DebugLog.end(SERVER_CONVERT,conversion);
                boolean stored=database.storeColumn(w.key.key(1), LodDatabase.pack(ColumnCodec.encode(column,31)),column.version(),31);
                double duty = DistantConfig.serverLimits().dutyCycle();
                if (duty < 1) {long pacing=DebugLog.start();LockSupport.parkNanos((long) ((System.nanoTime() - start) * (1 / duty - 1)));DebugLog.end(SERVER_PACE,pacing);}
                complete(() -> {
                    if(!stored){finish(w,1);return;}
                    if(work.get(w.key)==w&&generation==databaseGeneration&&!w.metaInvalidated
                            &&column.version()>=versions.getOrDefault(w.key,0L))
                        regionMetaCache.put(w.key,column.version(),column.mask());
                    if(w.backgroundKind!=0)w.backgroundResolved=true;
                    completed++;
                    if (w.maintenance != null) {
                        finishMaintenance(w, column);
                    } else encodeAndQueue(w, column);
                });
            } catch(RuntimeException | LinkageError ex) { complete(() -> { failedWork(w,ex); }); }
        },()->finish(w,1));
    }
    private void encodeAndQueue(Work w,LodColumn column) {
        encodeAndQueue(w,column.version(),column.mask(),column,null,DistantConfig.MAX_BATCH_COLUMNS.get()>1);
    }
    private void encodeAndQueue(Work w,long version,int mask,LodColumn column,ColumnCodec.Encoded[] prepared,boolean batch) {
        if(work.get(w.key)!=w)return;
        if(!hasConsumer(w)){finish(w,-1);return;}
        if(exclusiveImport()){finish(w,-1);return;}
        if(version<versions.getOrDefault(w.key,0L)) {finish(w,1);return;}
        w.stage=3;var bands=distanceBands();
        if(prepared!=null){
            releaseCache(w);
            for(Demand d:w.demands){
                int level=targetLevel(w.key,d,bands);
                if(isUnchanged(d,level,version,mask)){
                    reply(d.session,d.want,0);
                }else{
                    var data=level>=0&&level<prepared.length?prepared[level]:null;
                    if((mask&(1<<level))==0||data==null)missingEncodedLevel(w,d,level);
                    else enqueueEncodedDemand(w,version,level,d,data,batch);
                }
            }
            finish(w,-1);
            return;
        }
        var recipients=new HashMap<Integer,List<Demand>>();
        for(Demand d:w.demands) {
            int level=targetLevel(w.key,d,bands);
            if(isUnchanged(d,level,version,mask)) {
                reply(d.session,d.want,0);
            } else if((mask&(1<<level))==0)missingEncodedLevel(w,d,level);
            else recipients.computeIfAbsent(level,k -> new ArrayList<>()).add(d);
        }
        if(recipients.isEmpty()){finish(w,-1);return;}
        int compressionLevel=DistantConfig.COMPRESSION_LEVEL.get();
        long queued=DebugLog.start();
        submit(() -> {
            try {
                DebugLog.end(SERVER_WORKER_QUEUE,queued);
                long timing=DebugLog.start();
                var encodings=new HashMap<Integer,ColumnCodec.Encoded>();
                for(int level:recipients.keySet()){
                    if(batch){byte[] raw=ColumnCodec.encodeRaw(column,1<<level);encodings.put(level,new ColumnCodec.Encoded(false,raw.length,raw));}
                    else encodings.put(level,ColumnCodec.encode(column,1<<level,compressionLevel));
                }
                DebugLog.end(SERVER_ENCODE,timing);long ready=DebugLog.start();
                complete(() -> {
                    DebugLog.end(SERVER_COMPLETION,ready);
                    queueEncoded(w,version,recipients,encodings,batch);
                });
            }catch(RuntimeException | LinkageError e){complete(() -> {failedWork(w,e);});}
        },()->finish(w,1));
    }
    private void missingEncodedLevel(Work w,Demand d,int level){
        if(w.cacheMask!=0&&(w.cacheMask&(1<<level))==0){
            // The player joined or moved after the read started; keep the same request ID.
            if(players.get(d.session.player.getUUID())==d.session
                    && d.session.latestRequestIds.getOrDefault(w.key.pos(),-1L)==d.want.requestId())
                d.session.pending.put(w.key.pos(),d.want);
        }else reply(d.session,d.want,1,"missing_level");
    }
    private void queueEncoded(Work w,long version,Map<Integer,List<Demand>> recipients,Map<Integer,ColumnCodec.Encoded> encodings,boolean batch){
        if(work.get(w.key)!=w)return;
        if(version<versions.getOrDefault(w.key,0L)){finish(w,1);return;}
        releaseCache(w);
        for(var entry:recipients.entrySet())for(Demand d:entry.getValue()) {
            if(w.demands.contains(d))enqueueEncodedDemand(w,version,entry.getKey(),d,encodings.get(entry.getKey()),batch);
        }
        finish(w,-1);
    }
    private void enqueueEncodedDemand(Work w,long version,int level,Demand d,ColumnCodec.Encoded data,boolean batch){
        Session s=d.session;
        if(players.get(s.player.getUUID())!=s)return;
        var readyColumn=batch?new Ready(new Protocol.Member(w.key.x,w.key.z,version,level,d.want.requestId(),data.rawLength()),data.bytes(),ticks,w.key):null;
        long charge=batch?readyColumn.charge():data.bytes().length;
        if(!withinSendBudget(s,charge)) {reply(s,d.want,1,"send_memory");return;}
        if(batch){var previous=s.ready.put(w.key.pos(),readyColumn);if(previous!=null)s.bytes-=previous.charge();}
        else queueTransfer(s,new Transfer(++transferSequence,w.key,level,version,s.epoch,d.want.requestId(),data));s.bytes+=charge;
        if(DebugLog.verbose())DebugLog.log("SERVER queued player={} epoch={} transfer={} x={} z={} request_id={} level={} payload_bytes={} raw_bytes={} work_ms={}",s.player.getUUID(),s.epoch,transferSequence,w.key.x,w.key.z,d.want.requestId(),level,data.bytes().length,data.rawLength(),(System.nanoTime()-w.started)/1e6);
    }
    private void finish(Work w,int status) {
        if(work.get(w.key)!=w)return;
        work.remove(w.key,w);releaseCache(w);
        if(w.savedRead!=null){w.savedRead.cancel(false);w.savedRead=null;}
        if(w.stage==4)waitingGeneration--;
        memory-=w.savedReadBytes;w.savedReadBytes=0;
        if(w.generationSlot){memory-=w.bytes;generationActive--;}
        if(w.backgroundKind!=0){backgroundActive--;refreshPending.remove(w.key);missingPending.remove(w.key);
            if(w.backgroundResolved)backgroundCompleted++;else if(status>=0)retryBackground(w);}
        w.snapshots.clear();
        if (w.maintenance != null) {
            w.maintenance.active--;
            if(w.maintenanceResult==0)w.maintenance.completed();
            else if(w.maintenanceResult==2)w.maintenance.skipped();
            else w.maintenance.failed();
        }
        for(Demand d:w.demands){
            boolean latest=d.want.requestId()==d.session.latestRequestIds.getOrDefault(w.key.pos(),-1L);
            detach(w,d);
            if(status>=0 && players.get(d.session.player.getUUID())==d.session && latest)reply(d.session,d.want,status,w.waitReason);
        }
    }
    private void release(Work w) {
        if(!w.ticket)return;
        var level=server.getLevel(w.key.dimension);var pos=new ChunkPos(w.key.x,w.key.z);
        level.getChunkSource().removeRegionTicket(TICKET,pos,0,pos);PriorityState.remove(level,pos);w.ticket=false;
    }
    private void flushDirty() {
        if((dirty.isEmpty()&&missingChecks.isEmpty())||importStorageFailed)return;
        // Ordered invalidations: an older asynchronous batch must never replace a newer revision.
        if(dirtyInFlight!=null)return;
        var flushed=new LinkedHashMap<Key,Long>();int count=0;
        int dirtyLimit=DistantConfig.DIRTY_COLUMNS_PER_FLUSH.get();
        for(var it=dirty.entrySet().iterator();it.hasNext() && count++<dirtyLimit;) {
            var e=it.next();it.remove();Key k=e.getKey();long version=e.getValue();
            if(SableBridge.isPlotChunk(server.getLevel(k.dimension),k.x,k.z)){versions.remove(k,version);continue;}
            invalidateMeta(k,version);flushed.put(k,version);
        }
        var checks=new ArrayList<Key>();count=0;
        int missingLimit=DistantConfig.MISSING_CHECKS_PER_FLUSH.get();
        for(var it=missingChecks.iterator();it.hasNext()&&count++<missingLimit;){Key key=it.next();it.remove();if(!SableBridge.isPlotChunk(server.getLevel(key.dimension),key.x,key.z))checks.add(key);}
        if(flushed.isEmpty()&&checks.isEmpty())return;
        var batch=new DirtyBatch(flushed,checks);dirtyInFlight=batch;
        dirtyWrites.incrementAndGet();
        Runnable rollback=()->{batch.mergeInto(dirty,missingChecks);dirtyInFlight=null;dirtyWrites.decrementAndGet();};
        submit(() -> {
            batch.write(database);
            complete(()->{
                dirtyInFlight=null;dirtyWrites.decrementAndGet();
                for(var e:flushed.entrySet()){
                    Key k=e.getKey();var level=server.getLevel(k.dimension);
                    if(SableBridge.isPlotChunk(level,k.x,k.z)){versions.remove(k,e.getValue());continue;}
                    directoryChanged(k,e.getValue());
                    if(!exclusiveImport()&&versions.getOrDefault(k,0L)<=e.getValue())
                        for(Session s:players.values())if(s.dimension==k.dimension&&inRange(s,k.x,k.z))
                            sendPacket(s.player,new Protocol.Dirty(k.dimension.location().toString(),k.x,k.z,e.getValue(),false));
                    if(!work.containsKey(k)&&!ownsChunk(level,k.pos()))versions.remove(k,e.getValue());
                }
            });
        },e->{
            rollback.run();
            if(exclusiveImport()){importStorageFailed=true;maintenance.failed();maintenance.error=e.toString();maintenance.cancelled=true;}
            fail(e);
        },rollback);
    }
    private static long playerSendBytes(Session s){return s.bytes+s.encodingBytes+s.cacheReadBytes;}
    private static long playerSendLimit(){return DistantConfig.PLAYER_SEND_MIB.get()*1048576L;}
    private boolean withinSendBudget(Session s,long extra){
        return playerSendBytes(s)+extra<=playerSendLimit() && totalQueuedBytes()+extra<=DistantConfig.TOTAL_SEND_MIB.get()*1048576L;
    }
    private long totalQueuedBytes(){long n=batchMemory+cacheReadMemory;for(Session s:players.values())n+=s.bytes;return n;}
    private DistanceBands distanceBands(){
        var values=DistantConfig.BANDS.get();
        if(!values.equals(bandSettings)){bandSettings=List.copyOf(values);parsedBands=DistanceBands.parse(values);}
        return parsedBands;
    }
    private void flushBatch(Session s) {
        if(exclusiveImport()||importStorageFailed)return;
        if(reopening)return;
        if(s.batching||s.ready.isEmpty())return;
        int max=DistantConfig.MAX_BATCH_COLUMNS.get(),sections=s.player.level().getSectionsCount(),raw=4;
        long credit=s.capacity-s.reserved-s.batchCredit,charge=0,reservation=0;
        // Nothing can enter the receive window; leave pruning until credit is released.
        if(credit<=0||credit<s.capacity&&credit<(2L<<20)+(long)sections*(37448>>(4*3))+32){s.blocked("batch_credit");return;}
        boolean allCurrentTick=true;long totalRaw=4,maxScratch=0;
        for(var it=s.ready.values().iterator();it.hasNext();){Ready r=it.next();var m=r.member();
            if(!inRange(s,m.x(),m.z())||m.version()<versions.getOrDefault(r.key,0L)){
                it.remove();s.bytes-=r.charge();reply(s,new Protocol.Want(m.x(),m.z(),m.version(),m.level(),m.requestId()),1,"batch_stale_or_out_of_range");
            }else{
                allCurrentTick&=r.tick()==ticks;totalRaw+=4L+r.raw().length;
                maxScratch=Math.max(maxScratch,(long)sections*(37448>>(m.level()*3))+(2L<<20));
            }
        }
        if(s.ready.isEmpty())return;
        if(s.ready.size()<max&&!(s.pending.isEmpty()&&s.active==0)&&allCurrentTick
                &&totalRaw<=ColumnCodec.MAX_BYTES&&totalRaw*4+maxScratch<=credit)return;
        var members=new ArrayList<Protocol.Member>();var columns=new ArrayList<byte[]>();
        var center=s.player.chunkPosition();var ranked=new ArrayList<Ready>(s.ready.size());
        boolean age=ticks-s.lastReadyAgedTick>=20;
        var oldest=age?s.ready.firstEntry().getValue():null;
        for(Ready r:s.ready.values())if(r!=oldest){var m=r.member();r.score=priority(s,m.x(),m.z());r.distance=distance(center,m.x(),m.z());ranked.add(r);}
        var candidates=new PriorityQueue<>(ranked);Ready first=oldest!=null?oldest:candidates.peek();
        long scratch=0;
        while((oldest!=null||!candidates.isEmpty())&&members.size()<max){
            Ready r=oldest!=null?oldest:candidates.remove();oldest=null;
            int next=raw+4+r.raw().length;if(next>ColumnCodec.MAX_BYTES)continue;
            long nextScratch=Math.max(scratch,(long)sections*(37448>>(r.member().level()*3))+(2L<<20)),needed=next*4L+nextScratch;
            if(needed>credit)continue;
            scratch=nextScratch;raw=next;reservation=needed;members.add(r.member());columns.add(r.raw());charge+=r.charge();
        }
        if(columns.isEmpty()){
            if(credit==s.capacity && s.capacity>0){
                Ready r=first;var m=r.member();long held=r.charge();
                s.ready.remove(ChunkPos.asLong(m.x(),m.z()));s.bytes-=held;
                if(r.raw().length>ColumnCodec.MAX_BYTES || Protocol.reservation(0,r.raw().length,m.level(),sections)>s.capacity){
                    reply(s,new Protocol.Want(m.x(),m.z(),m.version(),m.level(),m.requestId()),3,"receive_budget");
                }else{
                    int epoch=s.epoch,compression=DistantConfig.COMPRESSION_LEVEL.get();
                    // Keep the raw column charged while a worker tests its compressed size.
                    s.batching=true;s.encodingMembers=List.of(m);s.encodingCancelled=null;
                    s.encodingBytes+=held;batchMemory+=held;
                    submit(()->{
                        try{
                            var data=ColumnCodec.compress(r.raw(),compression);
                            complete(()->{
                                var cancelled=clearBatchEncoding(s,held);
                                if(players.get(s.player.getUUID())!=s||s.epoch!=epoch)return;
                                if(cancelled!=null&&cancelled.contains(m))return;
                                var want=new Protocol.Want(m.x(),m.z(),m.version(),m.level(),m.requestId());
                                if(!inRange(s,m.x(),m.z())||m.version()<versions.getOrDefault(new Key(s.dimension,m.x(),m.z()),0L))reply(s,want,1,"single_stale_or_out_of_range");
                                else if(Protocol.reservation(data.bytes().length,data.rawLength(),m.level(),sections)>s.capacity)reply(s,want,3,"receive_budget");
                                else{queueTransfer(s,new Transfer(++transferSequence,new Key(s.dimension,m.x(),m.z()),m.level(),m.version(),epoch,m.requestId(),data));s.bytes+=data.bytes().length;}
                            });
                        }catch(RuntimeException | LinkageError e){complete(()->{
                            try { retryEncoding(s,epoch,List.of(m),held,0); } finally { fail(e); }
                        });}
                    },()->retryEncoding(s,epoch,List.of(m),held,0));
                }
                return;
            }
            s.blocked("batch_credit");return;
        }
        boolean full=columns.size()==max,limited=columns.size()<s.ready.size();
        boolean tail=s.pending.isEmpty()&&s.active==0;
        if(!full&&!limited&&!tail&&members.stream().allMatch(m->s.ready.get(ChunkPos.asLong(m.x(),m.z())).tick()==ticks))return;
        String cause=full?"full":limited?"budget":tail?"tail":"tick";
        batchFlushes[full?0:limited?1:tail?2:3]++;
        if(age&&members.contains(s.ready.firstEntry().getValue().member()))s.lastReadyAgedTick=ticks;
        for(var m:members)s.ready.remove(ChunkPos.asLong(m.x(),m.z()));
        int epoch=s.epoch,compression=DistantConfig.COMPRESSION_LEVEL.get();long held=charge,heldCredit=reservation;
        var metadata=List.copyOf(members);s.batching=true;s.encodingMembers=metadata;s.encodingCancelled=null;s.batchCredit+=heldCredit;
        s.bytes-=held;s.encodingBytes+=held;batchMemory+=held;
        if(DebugLog.verbose())DebugLog.log("SERVER batch player={} epoch={} columns={} reason={} raw_bytes={} held_bytes={} credit={}",s.player.getUUID(),epoch,columns.size(),cause,raw,held,heldCredit);
        long queued=DebugLog.start();
        submit(()->{
            try{
                DebugLog.end(SERVER_WORKER_QUEUE,queued);
                long encode=DebugLog.start();
                var data=BatchCodec.encode(columns,compression);
                long encoded=DebugLog.end(SERVER_BATCH_ENCODE,encode),ready=DebugLog.start();
                complete(()->{
                    DebugLog.end(SERVER_COMPLETION,ready);
                    var cancelled=clearBatchEncoding(s,held);
                    if(players.get(s.player.getUUID())!=s||s.epoch!=epoch)return;
                    s.batchCredit-=heldCredit;
                    if(cancelled!=null&&cancelled.size()==metadata.size())return;
                    s.bytes+=data.bytes().length;
                    var transfer=new Transfer(++transferSequence,s.dimension,epoch,metadata,data);
                    transfer.cancelled=cancelled;
                    if(DebugLog.verbose())DebugLog.log("SERVER encoded player={} epoch={} transfer={} columns={} raw_bytes={} payload_bytes={} encode_ms={}",s.player.getUUID(),epoch,transfer.id,metadata.size(),data.rawLength(),data.bytes().length,DebugLog.millis(encoded));
                    s.batchCredit+=transfer.reservation(sections);queueTransfer(s,transfer);
                });
            }catch(RuntimeException | LinkageError e){complete(()->{
                try { retryEncoding(s,epoch,metadata,held,heldCredit); } finally { fail(e); }
            });}
        },()->retryEncoding(s,epoch,metadata,held,heldCredit));
    }

    private Set<Protocol.Member> clearBatchEncoding(Session s,long held){
        var cancelled=s.encodingCancelled;
        s.batching=false;s.encodingMembers=null;s.encodingCancelled=null;
        s.encodingBytes-=held;batchMemory-=held;
        return cancelled;
    }
    private void retryEncoding(Session s,int epoch,List<Protocol.Member> members,long held,long credit){
        var cancelled=clearBatchEncoding(s,held);
        if(players.get(s.player.getUUID())!=s||s.epoch!=epoch)return;
        s.batchCredit-=credit;
        for(var m:members)if(cancelled==null||!cancelled.contains(m))
            reply(s,new Protocol.Want(m.x(),m.z(),m.version(),m.level(),m.requestId()),1,"encode_retry");
    }

    private void processMaintenance(DistantConfig.Limits limits) {
        MaintenanceTask task = maintenance;
        if(exclusiveImport()){processImport(task);return;}
        if (task == null || task.cancelled) return;
        task.progress.update(System.nanoTime(), task.completed + task.skipped + task.failed - task.scanFailures, maintenancePaused);
        if (!maintenancePaused && task.type == MaintenanceType.PREGEN) {
            while (task.pending.size() + task.active < Math.min(4096, Math.max(1, limits.concurrency() * 2))) {
                MaintenanceEntry next = task.nextPregen();
                if (next == null) { task.scanning = false; break; }
                task.pending.add(next); task.scanned++; task.queued++;
            }
        }
        while (!maintenancePaused && task.pending.size() + task.active < Math.min(4096, Math.max(1, limits.concurrency() * 2))) {
            MaintenanceEntry next = task.queue.poll();
            if (next == null) break;
            task.pending.add(next);
        }
        while (!maintenancePaused && (reason.equals("工作中") || reason.equals("无远景订阅"))
                && generationActive < Math.min(limits.concurrency(),Math.max(1,DistantConfig.SERVER_QUEUE.get()-1)) && work.size() < DistantConfig.SERVER_QUEUE.get()) {
            MaintenanceEntry entry = task.pending.poll();
            if (entry == null) break;
            if (work.containsKey(entry.key)) {
                task.pending.addLast(entry);
                break;
            }
            ServerLevel level = server.getLevel(entry.key.dimension);
            if (level == null || SableBridge.isPlotChunk(level,entry.key.x,entry.key.z)) { task.skipped(); continue; }
            long bytes = level.getSectionsCount() * ChunkSnapshot.RESERVED_BYTES;
            long budget=DistantConfig.SERVER_MEMORY.get()*1048576L;
            if(bytes>budget){task.failed();LOG.error("Maintenance snapshot budget cannot fit a column in {}",entry.key.dimension.location());continue;}
            if (memory + bytes > budget || tokens < 1) { task.pending.addFirst(entry); break; }
            Work w = new Work(entry.key, bytes); w.maintenance = task;w.generationSlot=true;w.generationStarted=System.nanoTime();generationActive++;
            work.put(entry.key, w); memory += bytes; task.active++; tokens--;
            if(!submit(() -> {
                try {
                    byte[] invalid = database.get(entry.key.key(2));
                    byte[] stored = database.get(entry.key.key(1));
                    int mask = 31;
                    LodColumn column = stored == null ? null : database.readColumn(entry.key.key(1),stored,mask);
                    long revision = invalid == null ? 0 : ByteBuffer.wrap(invalid).getLong();
                    complete(() -> {
                        long latest = Math.max(revision, versions.getOrDefault(entry.key, 0L));
                        if (column != null && column.version() >= latest) { hits++; finishMaintenance(w, column); }
                        else { misses++; w.stage = 1; }
                    });
                } catch(RuntimeException | LinkageError ex) { complete(() -> { failedWork(w,ex); }); }
            },()->{w.maintenance=null;task.active--;task.pending.addFirst(entry);tokens++;finish(w,-1);}))break;
        }
        if (task.done()) completeMaintenance(task);
    }

    private void completeMaintenance(MaintenanceTask task) {
        if (maintenance != task) return;
        lastMaintenance = task;
        maintenance = null;
        task.ended=System.nanoTime();task.phase="已结束";
        if(task.type==MaintenanceType.IMPORT){
            task.queue.clear();
            completed+=task.completed;
            for(Session s:players.values())Protocol.send(s.player,new Protocol.Maintenance(importStorageFailed||configChange!=null));
            LOG.info("IMPORT timing read_ms={} convert_ms={} encode_ms={} write_ms={} elapsed_ms={}",task.readNanos.sum()/1e6,task.convertNanos.sum()/1e6,task.encodeNanos.sum()/1e6,task.writeNanos.sum()/1e6,(task.ended-task.started)/1e6);
            LOG.info("IMPORT lifecycle prepare_ms={} drained_ms={} synced_ms={} restored_ms={}",(task.importingAt-task.started)/1e6,(task.drainedAt-task.started)/1e6,(task.syncedAt-task.started)/1e6,(task.ended-task.started)/1e6);
            if(task.unreadable!=0)LOG.warn("IMPORT skipped {} unreadable chunks",task.unreadable);
        }
        if (task.source != null && !stopping) {
            String result=task.commandLabel()+" 维护任务已结束：完成 "+task.completed+"，跳过 "+task.skipped+"，失败 "+task.failed;
            if (task.failed != 0) task.source.sendFailure(Component.literal(result+" "+task.error));
            else task.source.sendSuccess(() -> Component.literal(result), false);
        }
        task.source=null;
    }

    private void finishMaintenance(Work w, LodColumn column) {
        w.maintenanceResult=0;
        if (w.demands.isEmpty()) finish(w, -1);
        else encodeAndQueue(w, column);
    }
    private int creditLimit(Session s){return Math.min(s.advertisedCapacity,(int)Math.min(Integer.MAX_VALUE,DistantConfig.PLAYER_SEND_MIB.get()*1048576L*4));}
    private static long distance(ChunkPos center,int x,int z){long dx=(long)x-center.x,dz=(long)z-center.z;return dx*dx+dz*dz;}
    private static double priority(Session s,int x,int z){return s.shape==null?distance(s.player.chunkPosition(),x,z):s.shape.score(x,z);}
    // New arrivals change insertion-order ties; removals keep the remaining cached order.
    private static void queueTransfer(Session s,Transfer transfer){s.send.add(transfer);s.sendOrder=null;}
    private void selectTransfer(Session s){
        Transfer head=s.send.peek();if(head==null||head.offset!=0)return;
        if(s.send.size()==1){if(ticks-s.lastSendAgedTick>=20)s.lastSendAgedTick=ticks;return;}
        Transfer chosen=head;boolean age=ticks-s.lastSendAgedTick>=20;
        if(age){
            for(var candidate:s.send)if(candidate.created<chosen.created)chosen=candidate;
            s.lastSendAgedTick=ticks;s.sendOrder=null;
        }else{
            var center=s.player.chunkPosition();
            if(s.sendOrder==null||s.sendX!=center.x||s.sendZ!=center.z||!Objects.equals(s.sendShape,s.shape)){
                s.sendShape=s.shape;s.sendX=center.x;s.sendZ=center.z;
                var ranked=new ArrayList<Transfer>(s.send.size());int order=0;
                for(var candidate:s.send){
                    candidate.priorityX=candidate.key.x;candidate.priorityZ=candidate.key.z;
                    candidate.score=priority(s,candidate.priorityX,candidate.priorityZ);candidate.distance=distance(center,candidate.priorityX,candidate.priorityZ);candidate.order=order++;
                    for(int i=1;i<candidate.members.size();i++){
                        var m=candidate.members.get(i);double score=priority(s,m.x(),m.z());long distance=distance(center,m.x(),m.z());
                        int result=Double.compare(score,candidate.score);if(result==0)result=Long.compare(distance,candidate.distance);
                        if(result==0)result=Integer.compare(m.x(),candidate.priorityX);if(result==0)result=Integer.compare(m.z(),candidate.priorityZ);
                        if(result<0){candidate.score=score;candidate.distance=distance;candidate.priorityX=m.x();candidate.priorityZ=m.z();}
                    }
                    ranked.add(candidate);
                }
                s.sendOrder=new PriorityQueue<>(ranked);
            }
            chosen=s.sendOrder.peek();
        }
        if(chosen!=head){s.send.remove(chosen);s.send.addFirst(chosen);}
    }
    private void flushSends(long now) {
        if(exclusiveImport()||importStorageFailed)return;
        for (var it = objectSendPeers.entrySet().iterator(); it.hasNext();) {
            var entry = it.next(); var connection = entry.getValue().connection.getConnection();
            if (!connection.isConnected() || connection.channel() == null || !connection.channel().isWritable()) {
                objectSends.clear(entry.getKey()); it.remove();
            }
        }
        totalBudget.update(now,DistantConfig.TOTAL_MBPS.get()*1_000_000/8);
        double shapeRate = Math.min(1_048_576,DistantConfig.TOTAL_MBPS.get()*1_000_000/8*.25);
        long pass=++sendPass;
        var sessions=new ArrayList<>(players.values());int attempts=0,idle=0;
        for(Session s:sessions) {
            s.capacity=creditLimit(s);
            if(terrainWritable(s.player.connection.getConnection().channel()))flushBatch(s);
            double cap=DistantConfig.TOTAL_MBPS.get()*1_000_000/8;
            if(s.bandwidth>0)cap=Math.min(cap,s.bandwidth*1024.0);
            if(DistantConfig.PLAYER_KBPS.get()>0)cap=Math.min(cap,DistantConfig.PLAYER_KBPS.get()*1024.0);
            s.budget.update(now,cap);
        }
        while(!sessions.isEmpty() && totalBudget.available()>128 && attempts<sessions.size()*256 && idle<sessions.size()) {
            Session s=sessions.get(Math.floorMod(sendCursor++,sessions.size()));attempts++;idle++;
            var channel=s.player.connection.getConnection().channel();
            if(!terrainWritable(channel))continue;
            if(!s.directoryReplies.isEmpty()&&objectSends.terrainAvailable(s.player.getUUID(),totalBudget,s.budget,now,shapeRate)>=9236){
                var directory=s.directoryReplies.remove();s.bytes-=16384;unindexDirectory(directory);
                var summary=directory.summary;
                if(summary.epoch()==s.epoch){Protocol.send(s.player,summary);s.budget.spend(9236);totalBudget.spend(9236);sentBytes+=9236;s.sent+=9236;idle=0;}
                if(!terrainWritable(channel))continue;
            }
            selectTransfer(s);Transfer t=s.send.peek();if(t==null)continue;
            var inflightCredit=s.inflight.get(t.id);var cancelled=inflightCredit==null?t.cancelled:inflightCredit.cancelled;
            boolean stale=false;long revision=sequence.get();
            // The server owns world/session mutations; fragments in one pass share validation.
            if(t.validatedPass!=pass||t.validatedRevision!=revision){
                if(t.members.isEmpty())stale=!inRange(s,t.key.x,t.key.z)||t.version<versions.getOrDefault(t.key,0L);
                else for(var m:t.members)if((cancelled==null||!cancelled.contains(m))&&(!inRange(s,m.x(),m.z())||m.version()<versions.getOrDefault(new Key(s.dimension,m.x(),m.z()),0L))){stale=true;break;}
                t.validatedPass=pass;t.validatedRevision=revision;
            }
            if(stale||t.epoch!=s.epoch){if(DebugLog.verbose())DebugLog.log("SERVER discard player={} epoch={} transfer={} offset={} reason={}",s.player.getUUID(),t.epoch,t.id,t.offset,stale?"stale":"epoch");s.send.remove();if(s.sendOrder!=null)s.sendOrder.remove(t);s.bytes-=t.data.bytes().length;if(t.offset>0){var credit=s.inflight.get(t.id);if(credit!=null)credit.aborting=true;Protocol.send(s.player,new Protocol.Abort(t.epoch,t.id));}else if(t.members.isEmpty()){
                if(t.epoch==s.epoch)reply(s,new Protocol.Want(t.key.x,t.key.z,t.version,t.level,t.requestId),1,"transfer_stale");
            }else{s.batchCredit-=t.reservation(s.player.level().getSectionsCount());for(var m:t.members)reply(s,new Protocol.Want(m.x(),m.z(),m.version(),m.level(),m.requestId()),1,"transfer_stale");}idle=0;continue;}
            long reservation=t.reservation(s.player.level().getSectionsCount());
            // A batch already reserved before a lower limit was applied may drain on its own.
            // New single-column transfers always obey the current effective credit.
            long sendCapacity=t.members.isEmpty()?s.capacity:Math.max(s.capacity,Math.min(s.advertisedCapacity,reservation));
            if(t.offset==0 && reservation>sendCapacity && t.members.isEmpty()){
                s.send.remove();if(s.sendOrder!=null)s.sendOrder.remove(t);s.bytes-=t.data.bytes().length;
                reply(s,new Protocol.Want(t.key.x,t.key.z,t.version,t.level,t.requestId),3,"receive_budget");idle=0;continue;
            }
            if(t.offset==0 && s.reserved+reservation>sendCapacity){DebugLog.count(SERVER_CREDIT_BLOCK);s.blocked("send_credit");continue;}
            int overhead=128+(t.offset==0?t.members.size()*29:0);
            if(s.deficit<=overhead)s.deficit+=Protocol.FRAGMENT_BYTES;
            int size=Math.min(Protocol.FRAGMENT_BYTES,Math.min(s.deficit-overhead,objectSends.terrainAvailable(s.player.getUUID(),totalBudget,s.budget,now,shapeRate)-overhead));
            size=Math.min(size,t.data.bytes().length-t.offset);if(size<=0){if(s.budget.available()<=overhead){DebugLog.count(SERVER_PLAYER_BANDWIDTH_BLOCK);s.blocked("player_bandwidth");}if(totalBudget.available()<=overhead)s.blocked("total_bandwidth");continue;}
            if(t.offset==0){
                if(s.sendOrder!=null)s.sendOrder.remove();
                t.firstSent=System.nanoTime();s.reserved+=reservation;if(!t.members.isEmpty())s.batchCredit-=reservation;s.inflight.put(t.id,new Credit(reservation,t.firstSent,t));
                if(DebugLog.verbose())DebugLog.log("SERVER send_begin player={} world={} dimension={} epoch={} transfer={} columns={} payload_bytes={} raw_bytes={} queue_ms={} reservation={}",s.player.getUUID(),world,s.dimension.location(),t.epoch,t.id,t.members.isEmpty()?1:t.members.size(),t.data.bytes().length,t.data.rawLength(),DebugLog.millis(t.firstSent-t.created),reservation);
            }
            if(t.members.isEmpty())Protocol.send(s.player,new Protocol.Fragment(t.epoch,t.id,t.key.x,t.key.z,t.version,t.level,t.requestId,t.data.compressed(),t.data.rawLength(),t.data.bytes().length,t.offset,t.data.bytes(),t.offset,size));
            else Protocol.send(s.player,new Protocol.BatchFragment(t.epoch,t.id,t.data.compressed(),t.data.rawLength(),t.data.bytes().length,t.offset,t.offset==0?t.members:List.of(),t.data.bytes(),t.offset,size));
            idle=0;
            t.offset+=size;t.fragments++;s.payload+=size;s.deficit-=size+overhead;totalBudget.spend(size+overhead);s.budget.spend(size+overhead);sentBytes+=size+overhead;s.sent+=size+overhead;
            if(t.members.isEmpty())sentLevels[t.level]+=size+overhead;
            if(t.offset==t.data.bytes().length){
                var credit=s.inflight.get(t.id);if(credit!=null)credit.submitted=System.nanoTime();
                if(DebugLog.verbose())DebugLog.log("SERVER submitted player={} epoch={} transfer={} fragments={} payload_bytes={} submit_ms={}",s.player.getUUID(),t.epoch,t.id,t.fragments,t.offset,DebugLog.millis(System.nanoTime()-t.firstSent));
                s.send.remove();s.bytes-=t.data.bytes().length;
            }
            if(s.deficit>128&&!s.send.isEmpty())sendCursor--;
        }
        if(DebugLog.enabled()&&totalBudget.available()<=128&&sessions.stream().anyMatch(s->!s.send.isEmpty()))DebugLog.count(SERVER_TOTAL_BANDWIDTH_BLOCK);
        for(Session s:sessions)if(s.send.isEmpty())s.sendOrder=null;
    }
    static boolean terrainWritable(io.netty.channel.Channel channel){return channel==null||channel.isWritable();}
    private void fail(Throwable e){failure=e.toString();LOG.error("Voxy Distant server task failed: world={} work={} queued_bytes={} main_tasks={}",world,work.size(),totalQueuedBytes(),server.getPendingTasksCount(),e);}
    public static String status(){var s=instance;return s==null?"服务端未启动":String.format(Locale.ROOT,"TPS %.1f / MSPT %.1f · 原版 %d · 读缓存 %d · 生成 %d · 完成 %d · 缓存 %d/%d · 内存 %.1f MiB · 发送 %.1f MiB · 生成调度：%s%s",s.governor.tps(),s.server.getAverageTickTimeNanos() / 1_000_000.0,PriorityState.foregroundPending(),s.cacheActive,s.generationActive,s.completed,s.hits,s.hits+s.misses,s.memory/1048576.0,s.sentBytes/1048576.0,s.reason,s.failure.isEmpty()?"":" · "+s.failure);}
    private static Component statsComponent(){
        var s=instance;
        if(s==null)return ServerStatsFormatter.notStarted();
        var task=s.maintenance!=null?s.maintenance:s.lastMaintenance;
        ServerStatsFormatter.MaintenanceSnapshot maintenanceSnapshot=null;
        if(task!=null){
            boolean running=s.maintenance!=null;
            boolean isImport=task.type==MaintenanceType.IMPORT;
            long now=System.nanoTime();
            double elapsedSeconds=((task.ended==0?now:task.ended)-task.started)/1e9;
            long processed;
            long total;
            if(isImport){
                processed=task.inventoryReady?task.candidateDone:0;
                total=task.inventoryReady?Math.max(task.expectedColumns,task.candidateDone):task.expectedColumns;
            }else{
                processed=task.completed+task.skipped+task.failed-task.scanFailures;
                total=task.total;
            }
            var progress=task.progress;
            double rate=running
                    ?(isImport&&!task.inventoryReady?0.0:progress.recentRate())
                    :(isImport?task.completed/Math.max(0.001,elapsedSeconds):progress.overallRate());
            double eta=running&&(!isImport||(task.inventoryReady&&task.phase.equals("导入")))
                    ?progress.etaSeconds(total,true,s.maintenancePaused)
                    :-1.0;
            maintenanceSnapshot=new ServerStatsFormatter.MaintenanceSnapshot(
                    task.commandLabel(),
                    task.phase,
                    running,
                    s.maintenancePaused,
                    task.scanning,
                    task.inventorying,
                    !isImport||task.inventoryReady,
                    task.inventorying?task.inventoriedRegions:task.regionsScanned,
                    task.regionTotal,
                    task.scanned,
                    task.queued,
                    task.completed,
                    task.skipped,
                    task.failed,
                    processed,
                    total,
                    task.alreadyCovered,
                    task.active,
                    task.importThreads,
                    task.importMemory,
                    task.importBudget,
                    elapsedSeconds,
                    rate,
                    eta,
                    task.unreadable);
        }
        var playerSnapshots=new ArrayList<ServerStatsFormatter.PlayerSnapshot>(s.players.size());
        for(var p:s.players.values()){
            playerSnapshots.add(new ServerStatsFormatter.PlayerSnapshot(
                    p.player.getGameProfile().getName(),
                    p.active,
                    p.cacheActive,
                    p.generating,
                    p.pending.size(),
                    p.send.size(),
                    p.inflight.size(),
                    p.bytes+p.encodingBytes,
                    p.reserved,
                    p.capacity,
                    p.sent));
        }
        return ServerStatsFormatter.format(new ServerStatsFormatter.Snapshot(
                s.governor.tps(),
                s.server.getAverageTickTimeNanos() / 1_000_000.0,
                s.governor.state(),
                s.governor.factor(),
                DistantConfig.throttleSettings(),
                s.reason,
                s.failure,
                PriorityState.foregroundPending(),
                s.cacheActive,
                s.generationActive,
                s.waitingGeneration,
                s.backgroundActive,
                s.refreshPending.size(),
                s.missingPending.size(),
                s.dirtyWrites.get(),
                s.dirty.size(),
                s.missingChecks.size(),
                s.workers.getActiveCount(),
                s.workers.getCorePoolSize(),
                s.workers.getQueue().size(),
                s.work.size(),
                DistantConfig.SERVER_QUEUE.get(),
                s.completed,
                s.completed/Math.max(1.0,(System.nanoTime()-s.started)/1e9),
                s.hits,
                s.misses,
                s.memory,
                DistantConfig.SERVER_MEMORY.get()*1048576L,
                s.totalQueuedBytes(),
                DistantConfig.TOTAL_SEND_MIB.get()*1048576L,
                s.sentBytes,
                s.sentLevels.clone(),
                s.batchFlushes.clone(),
                maintenanceSnapshot,
                playerSnapshots));
    }
    public static void configuration(ServerPlayer player, Protocol.ConfigRequest request) {
        var self=instance;
        if(self==null || self.stopping)return;
        java.util.function.Consumer<String> reply=error -> {
            boolean extended = request.save() ? request.values().size() == ServerSettings.FIELDS.size()
                    : request.values().equals(ServerSettings.OBJECT_SETTINGS_REQUEST);
            var values = player.hasPermissions(2) ? ServerSettings.current().values() : List.<String>of();
            if (!extended && !values.isEmpty()) values = values.subList(0, ServerSettings.LEGACY_FIELD_COUNT);
            if(player.connection.isAcceptingMessages())Protocol.send(player,new Protocol.ConfigResult(request.id(),self.configRevision,error.isEmpty(),error,
                    values));
        };
        if(!player.hasPermissions(2)){reply.accept("权限不足：需要 OP 等级 2");return;}
        if(!request.save()){reply.accept("");return;}
        if(request.revision()!=self.configRevision){reply.accept("配置已被其他管理员修改，请重新读取后保存");return;}
        self.applyConfiguration(ServerSettings.fromWire(request.values()),()->player.hasPermissions(2)&&player.connection.isAcceptingMessages(),reply);
    }
    public static void cacheStats(ServerPlayer player) {
        var self=instance;
        if(self==null||self.stopping||self.reopening||self.configChange!=null||self.database==null)return;
        var db=self.database;
        self.submit(()->{
            try {
                var stats=db.cacheStats();
                self.complete(()->{if(player.connection.isAcceptingMessages())Protocol.send(player,new Protocol.CacheStats(stats.bytes(),stats.columns()));});
            }catch(RuntimeException | LinkageError ex){self.complete(()->self.fail(ex));}
        },()->{});
    }
    private void applyConfiguration(ServerSettings.Snapshot next,java.util.function.BooleanSupplier allowed,java.util.function.Consumer<String> done) {
        if(configChange!=null){done.accept("另一项配置正在应用，请稍后重新读取");return;}
        try{
            next.validate();
            validateSendMemory(server,(int)next.number(DistantConfig.PLAYER_SEND_MIB),(int)next.number(DistantConfig.TOTAL_SEND_MIB),(int)next.number(DistantConfig.SERVER_MEMORY));
        }catch(IllegalArgumentException ex){done.accept(ex.getMessage());return;}
        var before=ServerSettings.current();
        configChange=new ConfigChange(before,next,allowed,done);
        dev.voxydistant.server.objects.StraightTrackSources.reset();
        if(maintenance!=null&&maintenance.inventoryReady&&!maintenancePaused)
            maintenance.progress.update(System.nanoTime(),maintenance.progressDone(),false);
        maintenancePaused = true;
        if(maintenance==null&&!importStorageFailed&&next.get(DistantConfig.SERVER_CACHE_MIB).equals(before.get(DistantConfig.SERVER_CACHE_MIB)))finishConfigChange(null);
    }
    private void advanceConfigChange() {
        if(exclusiveImport() && (maintenance.scannerReadingDb || maintenance.importWorkers!=null && !maintenance.importWorkers.isTerminated()))return;
        //? if >=1.21.1 {
        if (roadQuery != null) return;
        //?}
        if(trackQuery!=null||!work.isEmpty()||dirtyWrites.get()!=0||workers.getActiveCount()!=0||!workers.getQueue().isEmpty()||batchMemory!=0||!completions.isEmpty())return;
        var change=configChange;
        if(!change.allowed.getAsBoolean()){finishConfigChange("权限已撤销或连接已断开");return;}
        if(!importStorageFailed&&change.after.get(DistantConfig.SERVER_CACHE_MIB).equals(change.before.get(DistantConfig.SERVER_CACHE_MIB))){finishConfigChange(null);return;}
        reopening=submitReopen((int)change.after.number(DistantConfig.SERVER_CACHE_MIB), error -> {
            String message="缓存重开失败："+error;
            try{reopenDatabase((int)change.before.number(DistantConfig.SERVER_CACHE_MIB));}
            catch(RuntimeException | LinkageError restore){error.addSuppressed(restore);message+="；恢复失败，远景服务已停止："+restore;}
            LOG.error("Reopening LOD storage failed",error);
            return message;
        });
    }
    private boolean submitReopen(int mib,java.util.function.Function<Throwable,String> onFailure){
        boolean accepted=submit(()->{
            String error=null;
            try{reopenDatabase(mib);}
            catch(RuntimeException | LinkageError ex){error=onFailure.apply(ex);}
            String result=error;complete(()->finishConfigChange(result));
        },()->{});
        if(accepted)resetRegionMeta();
        return accepted;
    }
    private void reopenDatabase(int mib) {
        if(database!=null){
            try{database.close();}
            catch(RuntimeException | LinkageError ex){if(!importStorageFailed)throw ex;LOG.error("Closing failed LOD storage before recovery",ex);}
            finally{database=null;}
        }
        initializeDatabase(new LodDatabase(server.getWorldPath(LevelResource.ROOT).resolve("data/voxy-distant"),mib*1048576L),
                Math.max(sequence.get(),versionLimit));
    }
    private void finishConfigChange(String error) {
        var change=configChange;
        if(error==null) {
            try{
                if(!change.allowed.getAsBoolean())throw new IllegalArgumentException("权限已撤销或连接已断开");
                DistantConfig.saveServer(change.after);
            }catch(RuntimeException | LinkageError ex){LOG.error("Applying server settings failed",ex);error="配置未应用："+ex.getMessage();
                if(reopening){
                    configRestoreError=error;
                    restoreConfigurationCache();
                    return;
                }
            }
        }
        if(maintenance!=null&&maintenance.inventoryReady)
            maintenance.progress.update(System.nanoTime(),maintenance.progressDone(),true);
        configChange=null;reopening=false;maintenancePaused=false;
        if(database!=null)importStorageFailed=false;
        if(error==null){
            failure="";
            configRevision++;
            // Equal greetings are ignored by clients, so transport-only edits preserve the session.
            for(Session s:players.values()){hello(s.player);Protocol.send(s.player,new Protocol.Maintenance(exclusiveImport()||importStorageFailed));}
            change.done.accept("");
        }else{if(database==null){failure=error;importStorageFailed=true;if(exclusiveImport())failTask(maintenance,error);}change.done.accept(error);}
    }
    private void restoreConfigurationCache(){
        String original=configRestoreError;
        if(submitReopen((int)configChange.before.number(DistantConfig.SERVER_CACHE_MIB),e->original+"；缓存恢复失败，远景服务已停止："+e))configRestoreError=null;
    }
    private static void failTask(MaintenanceTask task,String error){
        task.failed();task.error=error;task.cancelled=true;
    }
    private static Path regionPath(MinecraftServer server, ServerLevel level) {
        return DimensionType.getStorageFolder(level.dimension(), server.getWorldPath(LevelResource.ROOT)).resolve("region");
    }
    private void startPregen(CommandSourceStack source, int radius, int blockX, int blockZ) {
        if (maintenance != null) { source.sendFailure(Component.literal("已有维护任务正在运行")); return; }
        if(importStorageFailed){source.sendFailure(Component.literal("LOD 数据库不可用，请先重开缓存"));return;}
        ServerLevel level = source.getLevel() == null ? server.overworld() : source.getLevel();
        var task = new MaintenanceTask(MaintenanceType.PREGEN); task.radius = radius; task.centerX = Math.floorDiv(blockX, 16); task.centerZ = Math.floorDiv(blockZ, 16); task.dimension = level.dimension(); task.coordinates = MaintenanceSupport.circularCoordinates(radius).iterator(); task.total = MaintenanceSupport.circularCoordinateCount(radius); task.scanning=true; task.source = source;
        maintenance = task; source.sendSuccess(() -> Component.literal("已开始预生成：中心区块 " + task.centerX + "," + task.centerZ + "，半径 " + radius), false);
    }
    private void startImport(CommandSourceStack source, boolean missingOnly) {
        if (maintenance != null) { source.sendFailure(Component.literal("已有维护任务正在运行")); return; }
        if(configChange!=null||database==null){source.sendFailure(Component.literal("正在初始化或应用配置，请稍后导入"));return;}
        if(importStorageFailed){source.sendFailure(Component.literal("LOD 数据库不可用，请先重开缓存"));return;}
        var task = new MaintenanceTask(MaintenanceType.IMPORT, missingOnly); task.source = source; maintenance = task;
        resetRegionMeta();
        dev.voxydistant.server.objects.StraightTrackSources.reset();
        for(Session s:players.values()){
            Protocol.send(s.player,new Protocol.Maintenance(true));
            s.pending.clear();s.latestRequestIds.clear();
        }
        for(Work w:work.values()){for(Demand d:w.demands)detach(w,d);w.demands.clear();}
        String message = missingOnly
                ? "已进入独占补缺导入：远景服务暂停，仅导入缺失或已过期的 LOD，正在排空后台工作"
                : "已进入独占导入：远景服务暂停，正在排空后台工作";
        source.sendSuccess(() -> Component.literal(message), false);
    }
    private void processImport(MaintenanceTask task) {
        long now=System.nanoTime();
        if(task.inventoryReady)task.progress.update(now,task.candidateDone,maintenancePaused);
        if(task.phase.equals("收尾"))return;
        if(maintenancePaused)return;
        if(task.cancelled&&task.phase.equals("准备")){completeMaintenance(task);return;}
        if(task.phase.equals("准备")){
            if(!canAssignVersion())return;
            //? if >=1.21.1 {
            if (roadQuery != null) return;
            //?}
            if(trackQuery!=null||!work.isEmpty()||workers.getActiveCount()!=0||!workers.getQueue().isEmpty()||batchMemory!=0||!completions.isEmpty()||dirtyInFlight!=null)return;
            refreshPending.clear();missingPending.clear();refreshCursor=null;missingCursor=null;
            for(Session s:players.values()){
                resetSessionQueues(s);
                s.encodingBytes=0;
            }
            task.version=sequence.incrementAndGet();
            lastChangeTick.clear();
            try{server.saveEverything(false,false,true);}
            catch(RuntimeException | LinkageError ex){
                task.failed();task.error=ex.toString();task.cancelled=true;
                try{completeMaintenance(task);}finally{fail(ex);}
                return;
            }
            var dimensions=new HashMap<ResourceKey<Level>,ImportDimension>();
            for(var level:server.getAllLevels())dimensions.put(level.dimension(),new ImportDimension(
                    new RegionNbtImporter(level.registryAccess()),level.getMinSection(),level.getSectionsCount(),
                    (net.minecraft.world.level.chunk.storage.IOWorker)level.getChunkSource().chunkMap.chunkScanner(),new Semaphore(2,true)));
            task.dimensions=Map.copyOf(dimensions);task.phase="导入";task.scanning=true;task.importingAt=now;task.lastProgressLogAt=now;
            startImportScanner(task);
        }
        logImportProgress(task,now);
        if(task.importWorkers!=null){
            if(!task.importWorkers.isTerminated())return;
            task.importWorkers=null;
        }
        if(task.cancelled || !task.scanning&&task.queue.isEmpty()){
            if(task.scanning)return;
            if(task.drainedAt==0)task.drainedAt=now;
            if(!importStorageFailed){flushDirty();if(dirtyInFlight!=null||!dirty.isEmpty())return;}
            if(!task.cancelled&&!task.syncLogged){
                task.syncLogged=true;
                LOG.info(ServerStatsFormatter.formatImportSyncLog(task.missingOnly,task.completed,task.skipped,task.failed,(now-task.started)/1e9));
            }
            if(database==null){completeMaintenance(task);return;}
            if(submit(()->{
                try{database.sync();long syncedAt=System.nanoTime();complete(()->{task.syncedAt=syncedAt;completeMaintenance(task);});}
                catch(RuntimeException | LinkageError ex){complete(()->{
                    importStorageFailed=true;task.failed();task.error+=(task.error.isEmpty()?"":"; ")+ex;
                    try { completeMaintenance(task); } finally { fail(ex); }
                });}
            },()->{}))task.phase="收尾";
            return;
        }
        task.importBudget=DistantConfig.importMemory();
        long largest=task.dimensions.values().stream().mapToLong(d->2L*d.sections*ChunkSnapshot.RESERVED_BYTES).max().orElse(1);
        task.importThreads=(int)Math.min(DistantConfig.importThreads(),task.importBudget/largest);
        if(task.importThreads==0){task.failed();task.error="导入内存预算不足以容纳一个完整区块";task.cancelled=true;return;}
        task.importWorkers=Executors.newFixedThreadPool(task.importThreads,r->{var t=new Thread(r,"Voxy Distant import");t.setDaemon(true);return t;});
        try{for(int i=0;i<task.importThreads;i++)task.importWorkers.execute(()->importLoop(task));}
        catch(RuntimeException | LinkageError e){
            task.cancelled=true;task.failed();task.error=e.toString();fail(e);
        }finally{task.importWorkers.shutdown();}
    }
    private void logImportProgress(MaintenanceTask task, long now) {
        if(task.cancelled||!task.phase.equals("导入"))return;
        if(task.inventoryReady&&!task.inventoryLogged){
            if(task.expectedColumns==0||task.importThreads>0){
                task.inventoryLogged=true;
                task.lastProgressLogAt=now;
                LOG.info(ServerStatsFormatter.formatImportInventoryLog(task.missingOnly,task.regionTotal,task.expectedColumns,task.alreadyCovered,task.importThreads));
            }
            return;
        }
        if(now-task.lastProgressLogAt<IMPORT_LOG_INTERVAL_NANOS)return;
        task.lastProgressLogAt=now;
        if(task.inventorying){
            LOG.info(ServerStatsFormatter.formatImportInventoryProgressLog(task.missingOnly,task.inventoriedRegions,task.regionTotal,task.expectedColumns,task.alreadyCovered));
        }else if(task.inventoryReady){
            long total=Math.max(task.expectedColumns,task.candidateDone);
            double elapsed=(now-task.started)/1e9;
            double rate=task.progress.recentRate();
            double eta=task.progress.etaSeconds(total,true,false);
            LOG.info(ServerStatsFormatter.formatImportProgressLog(
                    task.missingOnly,task.candidateDone,total,task.regionsScanned,task.regionTotal,
                    rate,eta,elapsed,task.completed,task.skipped,task.failed));
        }
    }
    private RegionNbtImporter.Scan scanChunk(MaintenanceTask task,ImportDimension dimension,ChunkPos pos,long budget)
            throws InterruptedException,IOException {
        while(!dimension.reads.tryAcquire(50,TimeUnit.MILLISECONDS))checkImportActive(task);
        try{
            var scan=new RegionNbtImporter.Scan(budget);
            awaitImportIo(task,()->dimension.io.scanChunk(pos,scan));
            return scan;
        }finally{dimension.reads.release();}
    }
    private void checkImportActive(MaintenanceTask task){
        if(stopping||task.cancelled)throw new CancellationException("LOD import cancelled");
    }
    private void awaitImportIo(MaintenanceTask task,java.util.function.Supplier<CompletableFuture<Void>> request)
            throws InterruptedException,IOException {
        checkImportActive(task);
        var future=request.get();
        try{
            while(true){
                checkImportActive(task);
                try{future.get(50,TimeUnit.MILLISECONDS);return;}
                catch(TimeoutException e){ /* The vanilla mailbox may already be closing. */ }
                catch(ExecutionException e){throw new IOException("Vanilla chunk I/O failed",e.getCause());}
            }
        }finally{future.cancel(false);}
    }
    private void importLoop(MaintenanceTask task) {
        try{
            while(true){
                MaintenanceEntry entry;ImportDimension dimension;long bytes;
                synchronized(task){
                    while(true){
                        if(task.cancelled||maintenancePaused)return;
                        entry=task.queue.peek();
                        if(entry==null){if(!task.scanning)return;task.wait(10);continue;}
                        dimension=task.dimensions.get(entry.key.dimension);
                        bytes=2L*dimension.sections*ChunkSnapshot.RESERVED_BYTES;
                        if(task.importMemory+bytes>task.importBudget){task.wait(10);continue;}
                        task.queue.remove();task.importMemory+=bytes;task.active++;break;
                    }
                }
                try{
                    List<ChunkSnapshot> snapshots;
                    net.minecraft.nbt.CompoundTag tag;
                    long start=System.nanoTime();
                    try{
                        tag=scanChunk(task,dimension,entry.position,bytes/2).result();
                        snapshots=tag==null?List.of():dimension.parser.read(dimension.minSection,dimension.sections,entry.key.x,entry.key.z,tag).orElse(List.of());
                    }catch(CancellationException ex){if(task.cancelled||stopping)return;task.unreadable(entry,ex);continue;
                    }catch(IOException|RuntimeException ex){task.unreadable(entry,ex);continue;}
                    finally{task.readNanos.add(System.nanoTime()-start);}
                    if(snapshots.isEmpty()){task.skippedCandidate();continue;}
                    //? if >=1.21.1 {
                    if (VetturaRoadServer.active() && VetturaRoadBlocks.hasSavedRoad(tag)) {
                        var key = entry.key;
                        complete(() -> VetturaRoadServer.imported(server.getLevel(key.dimension), key.x, key.z));
                    }
                    //?}
                    start=System.nanoTime();
                    var column=ColumnConverter.convert(entry.key.x,entry.key.z,task.version,snapshots);
                    task.convertNanos.add(System.nanoTime()-start);start=System.nanoTime();
                    byte[] encoded=LodDatabase.pack(ColumnCodec.encode(column,31));
                    task.encodeNanos.add(System.nanoTime()-start);start=System.nanoTime();
                    checkImportActive(task);
                    try{
                        if(versions.getOrDefault(entry.key,0L)>task.version
                                ||!database.importColumn(entry.key.key(1),encoded,task.version,31)){
                            task.skippedCandidate();continue;
                        }
                    }
                    catch(RuntimeException | LinkageError ex){importStorageFailed=true;throw ex;}
                    task.writeNanos.add(System.nanoTime()-start);task.completed();
                }finally{synchronized(task){task.importMemory-=bytes;task.active--;task.notifyAll();}}
            }
        }catch(CancellationException ex){if(!task.cancelled&&!stopping){failTask(task,ex.toString());LOG.error("Exclusive LOD import cancelled by I/O",ex);}}
        catch(InterruptedException ex){Thread.currentThread().interrupt();if(!task.cancelled){failTask(task,ex.toString());}}
        catch(RuntimeException | LinkageError ex){failTask(task,ex.toString());LOG.error("Exclusive LOD import failed",ex);}
    }
    private void startImportScanner(MaintenanceTask task) {
        var regions=new LinkedHashMap<ResourceKey<Level>,Path>();
        var filters=new LinkedHashMap<ResourceKey<Level>,SableBridge.ChunkPredicate>();
        for(var level:server.getAllLevels()){
            regions.put(level.dimension(),regionPath(server,level));
            filters.put(level.dimension(),SableBridge.plotFilter(level));
        }
        var plotFilters=Map.copyOf(filters);
        var scanner = new Thread(() -> scanImport(task, regions, plotFilters), "Voxy Distant import scanner");
        scanner.setDaemon(true);
        scanner.setPriority(Thread.MIN_PRIORITY);
        maintenanceScanner = scanner;
        try{scanner.start();}
        catch(RuntimeException | LinkageError e){maintenanceScanner=null;task.scanning=false;task.cancelled=true;task.scanFailed();task.error=e.toString();fail(e);}
    }
    private boolean[] readRegionCoverage(MaintenanceTask task, ResourceKey<Level> dimension, int rx, int rz, boolean[] present) throws InterruptedException {
        LodDatabase.RevisionLookup liveInvalidations = (x, z) -> {
            Long rev = versions.get(new Key(dimension, x, z));
            return rev != null && rev <= task.version ? rev : 0L;
        };
        while (!task.cancelled) {
            while (maintenancePaused && !task.cancelled) Thread.sleep(25);
            if (task.cancelled) return null;
            task.scannerReadingDb = true;
            try {
                // Sequential consistency with volatile maintenancePaused prevents racing with reopenDatabase().
                if (maintenancePaused || reopening) continue;
                var db = database;
                if (db == null) return null;
                return db.regionCurrentColumns(dimension.location().toString(), rx, rz, present, liveInvalidations);
            } finally {
                task.scannerReadingDb = false;
            }
        }
        return null;
    }
    private void scanImport(MaintenanceTask task, Map<ResourceKey<Level>,Path> regions, Map<ResourceKey<Level>,SableBridge.ChunkPredicate> plotFilters) {
        try {
            var allRegions = new ArrayList<ImportRegion>();
            for (var dimension : regions.entrySet()) {
                if (task.cancelled) return;
                Path region = dimension.getValue();
                var plotFilter = plotFilters.get(dimension.getKey());
                List<Path> files;
                try {
                    // Previously submitted saves may create a region not yet visible in the directory.
                    awaitImportIo(task,()->task.dimensions.get(dimension.getKey()).io.synchronize(false));
                    if(!Files.isDirectory(region))continue;
                    try(var stream=Files.list(region)){
                        files=stream.filter(path->MaintenanceSupport.parseRegionFileName(path.getFileName().toString()).isPresent()).sorted().toList();
                    }
                } catch (IOException ex) {
                    task.scanFailed();LOG.warn("Cannot scan import directory {}",region,ex);
                    continue;
                }
                for (Path file : files) {
                    var parsed = MaintenanceSupport.parseRegionFileName(file.getFileName().toString());
                    if (parsed.isEmpty()) continue;
                    allRegions.add(new ImportRegion(dimension.getKey(),file,parsed.get().x(),parsed.get().z(),plotFilter));
                }
            }
            task.regionTotal = allRegions.size();
            task.inventorying = true;
            boolean[] present = new boolean[1024];
            int[] estimated = new int[allRegions.size()];
            for (int i = 0; i < allRegions.size(); i++) {
                while (maintenancePaused && !task.cancelled) Thread.sleep(25);
                if (task.cancelled) return;
                var region = allRegions.get(i);
                int missingCols = 0;
                int coveredCols = 0;
                try {
                    int presentCols=scanRegionPresence(task,region,present);
                    if (!task.missingOnly || presentCols == 0) {
                        missingCols = presentCols;
                    } else {
                        boolean[] covered = readRegionCoverage(task, region.dimension(), region.x(), region.z(), present);
                        if (covered == null) return;
                        for (int slot = 0; slot < 1024; slot++) {
                            if (!present[slot]) continue;
                            if (covered[slot]) coveredCols++;
                            else missingCols++;
                        }
                    }
                } catch (IOException ignored) { /* Scan pass records the failed region once. */ }
                estimated[i] = missingCols;
                task.inventoriedRegion(missingCols, coveredCols);
            }
            task.finishInventory(System.nanoTime());
            for (int i = 0; i < allRegions.size(); i++) {
                if (task.cancelled) return;
                var region = allRegions.get(i);
                if (!Files.isRegularFile(region.file())) {
                    task.scanFailed();
                    LOG.warn("Import region disappeared before scan: {}", region.file());
                    task.finishRegionScan(estimated[i], 0);
                    continue;
                }
                int actualQueued = 0;
                try {
                    int presentCols=scanRegionPresence(task,region,present);
                    boolean[] covered=null;
                    if(task.missingOnly){
                        if(presentCols==0){task.skipCoveredRegion(1024,estimated[i]);continue;}
                        covered=readRegionCoverage(task,region.dimension(),region.x(),region.z(),present);
                        if(covered==null)return;
                    }
                    for (int localZ = 0; localZ < 32; localZ++) for (int localX = 0; localX < 32; localX++) {
                        while (maintenancePaused && !task.cancelled) Thread.sleep(25);
                        if (task.cancelled) return;
                        task.scannedSlot();
                        int slot = (localZ << 5) | localX;
                        var pos = new ChunkPos(region.x() * 32 + localX, region.z() * 32 + localZ);
                        if (!present[slot] || covered != null && covered[slot]) {
                            task.skipped();
                            continue;
                        }
                        var entry = new MaintenanceEntry(new Key(region.dimension(), pos.x, pos.z), region.file(), pos);
                        while (!task.cancelled) {
                            if (!maintenancePaused && task.queue.offer(entry)) {
                                task.queuedCandidate();
                                actualQueued++;
                                break;
                            }
                            Thread.sleep(25);
                        }
                    }
                } catch (IOException ex) {
                    task.scanFailed();LOG.warn("Cannot scan import region {}", region.file(), ex);
                }
                if(!task.cancelled)task.finishRegionScan(estimated[i],actualQueued);
            }
        } catch(CancellationException ex){if(!task.cancelled&&!stopping){task.scanFailed();task.error=ex.toString();LOG.error("LOD import scan cancelled by I/O",ex);}}
        catch (InterruptedException ex) { Thread.currentThread().interrupt();if(!task.cancelled){task.scanFailed();task.error=task.error.isEmpty()?ex.toString():task.error+"; "+ex;LOG.error("LOD import scan interrupted",ex);} }
        catch(RuntimeException | LinkageError ex) {task.scanFailed();task.error=task.error.isEmpty()?ex.toString():task.error+"; "+ex;LOG.error("LOD import scan failed",ex);}
        finally {
            task.scannerReadingDb = false;
            task.inventorying = false;
            task.scanning = false;
            if (Thread.currentThread() == maintenanceScanner) maintenanceScanner = null;
        }
    }
    private int scanRegionPresence(MaintenanceTask task,ImportRegion region,boolean[] present) throws IOException,InterruptedException {
        var dimension=task.dimensions.get(region.dimension());
        int count=0;
        for(int slot=0;slot<1024;slot++){
            while(maintenancePaused&&!task.cancelled)Thread.sleep(25);
            checkImportActive(task);
            int x=region.x()*32+(slot&31),z=region.z()*32+(slot>>5);
            present[slot]=!region.plotFilter().test(x,z)&&scanChunk(task,dimension,new ChunkPos(x,z),0).present();
            if(present[slot])count++;
        }
        return count;
    }
    public static void commands(com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack> dispatcher){dispatcher.register(Commands.literal("voxydistant").requires(s -> s.hasPermission(2))
            .then(Commands.literal("stats").executes(c -> {c.getSource().sendSuccess(RemoteServer::statsComponent,false);return 1;}))
            .then(Commands.literal("import")
                    .executes(c -> { if(instance==null){c.getSource().sendFailure(Component.literal("服务端未启动"));return 0;} instance.startImport(c.getSource(),false);return 1;})
                    .then(Commands.literal("missing").executes(c -> { if(instance==null){c.getSource().sendFailure(Component.literal("服务端未启动"));return 0;} instance.startImport(c.getSource(),true);return 1;})))
            .then(Commands.literal("pregen").then(Commands.argument("radius", IntegerArgumentType.integer(1,2048)).then(Commands.argument("x", IntegerArgumentType.integer()).then(Commands.argument("z", IntegerArgumentType.integer()).executes(c -> { if(instance==null){c.getSource().sendFailure(Component.literal("服务端未启动"));return 0;} instance.startPregen(c.getSource(), IntegerArgumentType.getInteger(c,"radius"), IntegerArgumentType.getInteger(c,"x"), IntegerArgumentType.getInteger(c,"z"));return 1;})))))
            .then(Commands.literal("reload").executes(c -> {
                try{instance.applyConfiguration(DistantConfig.readServerFile(),()->true,error->{
                    if(error.isEmpty()){
                        try{DistantConfig.reloadDebug();c.getSource().sendSuccess(()->Component.literal("配置已重新读取并应用"),false);}
                        catch(RuntimeException | LinkageError ex){LOG.error("Reloading diagnostic settings failed",ex);c.getSource().sendFailure(Component.literal("服务端配置已应用；诊断配置读取失败："+ex.getMessage()));}
                    }
                    else c.getSource().sendFailure(Component.literal(error));
                });}catch(RuntimeException | LinkageError ex){LOG.error("Reloading server settings failed",ex);c.getSource().sendFailure(Component.literal("重读失败："+ex.getMessage()));return 0;}
                return 1;
            })));}
    public static void stop(MinecraftServer server,boolean worldsClosed){
        var s=instance;if(s==null||s.server!=server)return;
        s.stopping=true;instance=null;
        s.resetRegionMeta();
        var task=s.maintenance;
        if(task!=null)synchronized(task){task.cancelled=true;task.queue.clear();task.pending.clear();task.notifyAll();}
        var scanner=s.maintenanceScanner;
        var importer=task==null?null:task.importWorkers;
        for(Work w:s.work.values())if(w.savedRead!=null)w.savedRead.cancel(false);
        if(s.trackQuery!=null&&s.trackQuery.savedRead!=null)s.trackQuery.savedRead.cancel(false);
        //? if >=1.21.1 {
        if (s.roadQuery != null && s.roadQuery.saved != null) s.roadQuery.saved.cancel(false);
        //?}
        s.workers.shutdown();
        boolean interrupted=false;
        try {
            for(var pool:new ExecutorService[]{s.workers,importer})if(pool!=null)
                while(!pool.isTerminated())try { pool.awaitTermination(1,TimeUnit.SECONDS); }
                catch(InterruptedException e){interrupted=true;}
            if(scanner!=null)while(scanner.isAlive())try { scanner.join(); }
            catch(InterruptedException e){interrupted=true;}
            try {
                if(!worldsClosed)for(var w:s.work.values())s.release(w);
            } finally {
                if(s.database!=null)try {
                    for(var key:s.deferredDirty){
                        if(s.sequence.get()>=s.versionLimit)s.initializeVersions(s.database,s.versionLimit);
                        s.dirty.put(key,s.sequence.incrementAndGet());
                    }
                    if(s.dirtyInFlight!=null)s.dirtyInFlight.mergeInto(s.dirty,s.missingChecks);
                    if(!s.dirty.isEmpty()||!s.missingChecks.isEmpty())
                        new DirtyBatch(s.dirty,List.copyOf(s.missingChecks)).write(s.database);
                } finally { s.database.close(); }
            }
        } finally {
            if(interrupted)Thread.currentThread().interrupt();
            s.completions.clear();
            PriorityState.clear();
        }
    }
}
