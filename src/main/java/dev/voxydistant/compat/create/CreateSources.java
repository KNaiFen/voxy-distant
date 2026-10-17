package dev.voxydistant.compat.create;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.CarriageContraption;
import com.simibubi.create.content.trains.entity.CarriageBogey;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import dev.voxydistant.compat.mixin.create.CarriageAccessor;
import dev.voxydistant.compat.mixin.create.BogeyAccessor;
import dev.voxydistant.objects.create.CarriageData.*;
import net.createmod.catnip.nbt.NBTHelper;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.fml.ModList;
import java.util.*;

/** Main-thread adapter. CTT callers enter only after their railway Future joined successfully. */
public final class CreateSources {
    private static final int WORK_PER_TICK = 256, MAX_BLOCKS = 65_536, MAX_PENDING = 2, TOTAL_BLOCKS = 262_144;
    private static final Map<CarriageKey, Source> sources = new LinkedHashMap<>();
    private static List<Pose> samples = List.of();
    private static MinecraftServer server;
    private static boolean threaded;
    private static int retainedBlocks, workLastTick, captures, rejected;
    private static long captureNanos, maxCaptureNanos, maxItemNanos, sampleNanos, maxSampleNanos;
    private static String lastSampleThread;
    private static boolean ownerThread;
    private static int captureCursor;

    private static final class Source {
        final Carriage carriage;
        Object identity;
        int revision, version, count;
        CarriageContraption live;
        CompoundTag saved;
        boolean demanded, tooLarge;
        Capture pending;
        Shape ready;
        final BogeyMetadata[] bogeys=new BogeyMetadata[2];
        Source(Carriage carriage) { this.carriage = carriage; }
    }
    private record BogeyMetadata(ResourceLocation type,ResourceLocation style,ResourceLocation size,
                                 String typeName,String styleName,String sizeName) {}

    private static final class Capture {
        final ArrayList<Block> blocks = new ArrayList<>();
        final Iterator<StructureBlockInfo> live;
        final ListTag palette, saved;
        final Map<Integer, BlockState> decoded = new HashMap<>();
        int index, unsupported;
        Capture(Source source) {
            live = source.live == null ? null : source.live.getBlocks().values().iterator();
            palette = source.saved == null ? null : source.saved.getList("Palette", Tag.TAG_COMPOUND);
            saved = source.saved == null ? null : source.saved.getList("BlockList", Tag.TAG_COMPOUND);
        }
    }

    private CreateSources() {}
    public static void register() {
        threaded = ModList.get().isLoaded("createthreadedtrains");
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener((ServerStartedEvent event) -> start(event.getServer()));
        bus.addListener((ServerStoppedEvent event) -> stop());
        bus.addListener((TickEvent.ServerTickEvent event) -> {
            if (!threaded && event.phase == TickEvent.Phase.END) afterRailTick(event.getServer());
        });
    }
    public static void start(MinecraftServer active) { stop(); server = active; TrackSources.start(active); }
    public static void stop() {
        TrackSources.stop();
        sources.clear(); samples = List.of(); server = null;
        retainedBlocks = workLastTick = captures = rejected = 0;
        captureNanos = maxCaptureNanos = maxItemNanos = sampleNanos = maxSampleNanos = 0;
        lastSampleThread = null; ownerThread = false; captureCursor = 0;
    }
    public static List<Pose> samples() { return samples; }
    public record Rider(Key parent,double x,double y,double z,float worldYOffset) {}
    public static Rider rider(ServerPlayer player){
        if(!(player.getVehicle() instanceof CarriageContraptionEntity entity)||entity.getCarriage()==null)return null;
        var contraption=entity.getContraption();if(contraption==null)return null;
        var seat=contraption.getSeatOf(player.getUUID());if(seat==null)return null;
        var carriage=entity.getCarriage();double height=player.getBoundingBox().getYsize();
        return new Rider(new Key(new CarriageKey(carriage.train.id,carriage.id),player.level().dimension().location().toString()),
                seat.getX()+.5,seat.getY()+player.getMyRidingOffset()+height-.15000000596046448,seat.getZ()+.5,(float)(.375-height));
    }
    public static void requestShape(CarriageKey key, int version) {
        var source = sources.get(key);
        if (source != null && source.identity != null && source.version == version) source.demanded = true;
    }
    public static Shape readyShape(CarriageKey key, int version) {
        var source = sources.get(key);
        return source != null && source.version == version ? source.ready : null;
    }
    public static boolean shapeTooLarge(CarriageKey key,int version){
        var source=sources.get(key);return source!=null&&source.version==version&&source.tooLarge;
    }
    public static void releaseShape(CarriageKey key) {
        var source = sources.get(key);
        if (source != null) { discard(source); source.demanded = false; }
    }
    private static void discard(Source source) {
        if (source.pending != null || source.ready != null) retainedBlocks -= source.count;
        source.pending = null; source.ready = null;
    }

    public static void afterRailTick(MinecraftServer active) {
        if (active != server) return;
        TrackSources.afterRailTick(active);
        long started = System.nanoTime();
        lastSampleThread = Thread.currentThread().getName(); ownerThread = active.isSameThread();
        var present = new HashSet<CarriageKey>();
        var poses = new ArrayList<Pose>();
        long tick = active.getTickCount();
        for (var train : Create.RAILWAYS.trains.values()) for (var carriage : train.carriages) {
            var key = new CarriageKey(train.id, carriage.id);
            present.add(key);
            var source = sources.get(key);
            if (source == null || source.carriage != carriage) {
                if (source != null) discard(source);
                source = new Source(carriage); sources.put(key, source);
            }
            var entity = carriage.anyAvailableEntity();
            var live = entity != null && entity.getContraption() instanceof CarriageContraption contraption ? contraption : null;
            var savedEntity = ((CarriageAccessor)carriage).voxyDistant$serialisedEntity();
            var savedContraption = savedEntity.getCompound("Contraption");
            var saved = live == null && savedContraption.get("Blocks") instanceof CompoundTag blocks ? blocks : null;
            Object identity = live == null ? saved : live;
            int revision = live == null ? 0 : ((ContraptionShapeAccess)live).voxyDistant$shapeRevision();
            if (source.identity != identity || source.revision != revision) {
                discard(source); source.identity = identity; source.revision = revision; source.version++;
                source.live = live; source.saved = saved;
                source.count = live != null ? live.getBlocks().size() : saved != null ? saved.getList("BlockList", Tag.TAG_COMPOUND).size() : 0;
                source.tooLarge = source.count > MAX_BLOCKS;
                source.demanded = false;
            }
            float initialYaw = entity != null ? entity.getInitialYaw()
                    : savedEntity.contains("InitialOrientation") ? NBTHelper.readEnum(savedEntity, "InitialOrientation", Direction.class).toYRot()
                    : Direction.SOUTH.toYRot();
            for (var dimension : carriage.getPresentDimensions()) {
                var dimensional = carriage.getDimensionalIfPresent(dimension);
                var anchor = dimensional.positionAnchor;
                var first = dimensional.rotationAnchors.getFirst(); var second = dimensional.rotationAnchors.getSecond();
                if (anchor == null || first == null || second == null) continue;
                var direction = first.subtract(second);
                float yaw = (float)Math.toDegrees(Math.atan2(direction.z, direction.x)) + 180;
                float pitch = (float)-Math.toDegrees(Math.atan2(direction.y, Math.sqrt(direction.x * direction.x + direction.z * direction.z)));
                var actual = dimensional.entity.get();
                var bogeys=new ArrayList<Bogey>(2);
                bogeys.add(bogey(source,0,carriage.leadingBogey(),dimension,yaw));
                if(carriage.isOnTwoBogeys())bogeys.add(bogey(source,1,carriage.trailingBogey(),dimension,yaw));
                poses.add(new Pose(new Key(key, dimension.location().toString()), tick, anchor.x, anchor.y, anchor.z, yaw, pitch, initialYaw,
                        dimensional.minAllowedLocalCoord(), dimensional.maxAllowedLocalCoord(), actual == null ? -1 : actual.getId(),
                        actual == null ? null : actual.getUUID(), source.identity == null ? 0 : source.version,carriage.bogeySpacing,List.copyOf(bogeys)));
            }
        }
        for (var iterator = sources.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            if (!present.contains(entry.getKey())) { discard(entry.getValue()); iterator.remove(); }
        }
        samples = List.copyOf(poses);
        sampleNanos = System.nanoTime() - started;
        maxSampleNanos = Math.max(maxSampleNanos, sampleNanos);
        capture();
    }

    private static Bogey bogey(Source source,int index,CarriageBogey bogey,net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,float carriageYaw){
        var access=(BogeyAccessor)bogey;var block=access.voxyDistant$type();
        var type=BuiltInRegistries.BLOCK.getKey(block);
        // Preserve an unknown style ID rather than Create's getStyle() fallback to STANDARD.
        var style=bogey.bogeyData.contains("BogeyStyle")?NBTHelper.readResourceLocation(bogey.bogeyData,"BogeyStyle"):bogey.getStyle().id;
        var size=bogey.getSize().id();
        var metadata=source.bogeys[index];
        if(metadata==null||!metadata.type().equals(type)||!metadata.style().equals(style)||!metadata.size().equals(size))
            source.bogeys[index]=metadata=new BogeyMetadata(type,style,size,type.toString(),style.toString(),size.toString());
        var points=access.voxyDistant$points();var first=points.getFirst();var second=points.getSecond();
        boolean valid=!source.carriage.train.derailed&&first.edge!=null&&second.edge!=null&&first.node1!=null&&first.node2!=null
                &&second.node1!=null&&second.node2!=null&&!first.edge.isInterDimensional()&&!second.edge.isInterDimensional()
                &&first.node1.getLocation().dimension.equals(dimension)&&second.node1.getLocation().dimension.equals(dimension);
        float yaw=90-carriageYaw,pitch=0;
        if(valid){
            boolean upsideDown=bogey.isUpsideDown();
            var direction=first.getPosition(source.carriage.train.graph,first.upsideDown!=upsideDown)
                    .subtract(second.getPosition(source.carriage.train.graph,second.upsideDown!=upsideDown));
            yaw=-(float)(Math.toDegrees(Math.atan2(direction.z,direction.x))+90);
            pitch=(float)Math.toDegrees(Math.atan2(direction.y,Math.sqrt(direction.x*direction.x+direction.z*direction.z)));
        }
        return new Bogey(metadata.typeName(),metadata.styleName(),metadata.sizeName(),bogey.isUpsideDown(),(float)block.getWheelRadius(),yaw,pitch,valid);
    }

    private static void capture() {
        long started = System.nanoTime(), deadline = started + 500_000;
        var pending = new ArrayList<Map.Entry<CarriageKey, Source>>(MAX_PENDING);
        for (var entry : sources.entrySet()) if (entry.getValue().pending != null) pending.add(entry);
        for (var entry : sources.entrySet()) {
            var source = entry.getValue();
            if (!source.demanded || source.identity == null || source.pending != null || source.ready != null) continue;
            if (source.tooLarge) { source.demanded = false; rejected++; continue; }
            if (pending.size() == MAX_PENDING || retainedBlocks + source.count > TOTAL_BLOCKS) continue;
            source.pending = new Capture(source); retainedBlocks += source.count; pending.add(entry);
        }
        int work = 0;
        while (!pending.isEmpty() && work < WORK_PER_TICK && System.nanoTime() < deadline) {
            boolean progressed = false;
            for (int attempt = 0; attempt < pending.size(); attempt++) {
                var entry = pending.get(Math.floorMod(captureCursor++, pending.size()));
                var source = entry.getValue(); var capture = source.pending;
                if (capture == null) continue;
                long itemStarted = System.nanoTime();
                if (itemStarted >= deadline) break;
                if (capture.live != null) {
                    if (capture.live.hasNext()) {
                        var block = capture.live.next();
                        var update = ((ContraptionShapeAccess)source.live).voxyDistant$updateTags().get(block.pos());
                        boolean requiresData=block.nbt()!=null&&!block.nbt().isEmpty()||update!=null&&!update.isEmpty();
                        capture.blocks.add(new Block(block.pos().asLong(),block.state(),requiresData));
                        if(requiresData)capture.unsupported++;
                    }
                } else if (capture.index < capture.saved.size()) {
                    var block = capture.saved.getCompound(capture.index);
                    int state = block.getInt("State");
                    if (!capture.decoded.containsKey(state)) {
                        capture.decoded.put(state, NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), capture.palette.getCompound(state)));
                        maxItemNanos = Math.max(maxItemNanos, System.nanoTime() - itemStarted);
                        work++; progressed = true;
                        if (work == WORK_PER_TICK) break;
                        continue;
                    }
                    boolean requiresData=!block.getCompound("Data").isEmpty()||!block.getCompound("UpdateTag").isEmpty();
                    capture.blocks.add(new Block(block.getLong("Pos"),capture.decoded.get(state),requiresData));capture.index++;
                    if(requiresData)capture.unsupported++;
                }
                work++; progressed = true;
                if (capture.live != null ? !capture.live.hasNext() : capture.index == capture.saved.size()) {
                    source.ready = new Shape(entry.getKey(), source.version, Collections.unmodifiableList(capture.blocks), capture.unsupported);
                    source.pending = null; captures++;
                }
                maxItemNanos = Math.max(maxItemNanos, System.nanoTime() - itemStarted);
                if (work == WORK_PER_TICK) break;
            }
            if (!progressed) break;
        }
        workLastTick = work;
        captureNanos = System.nanoTime() - started;
        maxCaptureNanos = Math.max(maxCaptureNanos, captureNanos);
    }

    public static Map<String, Object> diagnostics() {
        var result = new LinkedHashMap<String, Object>();
        result.put("threaded", threaded); result.put("sources", sources.size()); result.put("poses", samples);
        result.put("lastSampleThread", lastSampleThread); result.put("ownerThread", ownerThread);
        result.put("shapeUnavailable", sources.values().stream().filter(source -> source.identity == null).count());
        result.put("workLastTick", workLastTick); result.put("retainedBlocks", retainedBlocks);
        result.put("captures", captures); result.put("rejectedOversize", rejected);
        result.put("captureNanos", captureNanos); result.put("maxCaptureNanos", maxCaptureNanos); result.put("maxItemNanos", maxItemNanos);
        result.put("sampleNanos", sampleNanos); result.put("maxSampleNanos", maxSampleNanos);
        result.put("snapshotBlocks", sources.values().stream().filter(source -> source.ready != null).mapToInt(source -> source.ready.blocks().size()).sum());
        result.put("pending", sources.values().stream().filter(source -> source.pending != null).count());
        result.put("ready", sources.values().stream().filter(source -> source.ready != null).count());
        return result;
    }
}
