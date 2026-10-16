package dev.voxydistant.smoke;

import com.simibubi.create.AllBlocks;
import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.*;
import com.simibubi.create.content.trains.graph.*;
import com.simibubi.create.content.trains.track.TrackMaterial;
import dev.voxydistant.compat.create.CreateSources;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import java.util.*;

/** Synthetic railway simulation fixture; does not claim real station assembly coverage. */
public final class CreateSamplingSmoke {
    private Train train;
    private Carriage carriage;
    private CarriageContraptionEntity entity;
    private int ticks, stage, version, waitUntil;
    private final java.util.List<Long> captureTimes=new ArrayList<>();
    private final java.util.List<Long> captureAllocations=new ArrayList<>();
    private long previousAllocated;
    private final com.sun.management.ThreadMXBean allocation=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
    private dev.voxydistant.objects.create.CarriageData.CarriageKey key;
    public CreateSamplingSmoke() {
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent event)->create(event.getServer()));
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ServerTickEvent event)->{
            if(event.phase==TickEvent.Phase.END&&train!=null)check(event.getServer());
        });
    }
    private void create(MinecraftServer server) {
        var level=server.overworld();for(int x=260;x<=264;x++)for(int z=-1;z<=1;z++)level.setChunkForced(x,z,true);
        var graph=new TrackGraph();
        var a=new TrackNodeLocation(4096,0,0).in(level);var b=new TrackNodeLocation(4608,0,0).in(level);
        graph.loadNode(a,TrackGraph.nextNodeId(),new Vec3(0,1,0));graph.loadNode(b,TrackGraph.nextNodeId(),new Vec3(0,1,0));
        var first=graph.locateNode(a);var second=graph.locateNode(b);var edge=new TrackEdge(first,second,null,TrackMaterial.ANDESITE);
        graph.putConnection(first,second,edge);graph.putConnection(second,first,new TrackEdge(second,first,null,TrackMaterial.ANDESITE));
        var front=new CarriageBogey(AllBlocks.SMALL_BOGEY.get(),false,new CompoundTag(),new TravellingPoint(first,second,edge,100,false),new TravellingPoint(first,second,edge,98,false));
        var rear=new CarriageBogey(AllBlocks.SMALL_BOGEY.get(),false,new CompoundTag(),new TravellingPoint(first,second,edge,92,false),new TravellingPoint(first,second,edge,90,false));
        carriage=new Carriage(front,rear,8);train=new Train(UUID.randomUUID(),UUID.randomUUID(),graph,new ArrayList<>(List.of(carriage)),List.of(),false);
        var contraption=new CarriageContraption(Direction.EAST);contraption.anchor=BlockPos.ZERO;contraption.bounds=new AABB(0,0,0,16,4,16);
        for(int i=0;i<1024;i++){var pos=new BlockPos(i%16,i/256,(i/16)%16);contraption.getBlocks().put(pos,new StructureBlockInfo(pos,Blocks.STONE.defaultBlockState(),null));}
        Create.RAILWAYS.trackNetworks.put(graph.id,graph);Create.RAILWAYS.trains.put(train.id,train);
        carriage.setContraption(level,contraption);train.speed=.05;train.targetSpeed=.05;
        entity=CarriageContraptionEntity.create(level,contraption);entity.setCarriage(carriage);carriage.getDimensional(level).entity=new java.lang.ref.WeakReference<>(entity);carriage.getDimensional(level).alignEntity(entity);level.addFreshEntity(entity);
        System.out.println("CREATE_FIXTURE_READY "+train.id);
    }
    private void check(MinecraftServer server) {
        if(!server.isSameThread())throw new AssertionError("Fixture outside owner thread");
        if(++ticks<30)return;
        var diagnosticsNow=CreateSources.diagnostics();
        if(!Boolean.TRUE.equals(diagnosticsNow.get("ownerThread")))throw new AssertionError("Sampling outside owner thread "+diagnosticsNow);
        if(Boolean.TRUE.equals(diagnosticsNow.get("threaded"))!=net.minecraftforge.fml.ModList.get().isLoaded("createthreadedtrains"))throw new AssertionError("Wrong owner path");
        if(((Number)diagnosticsNow.get("workLastTick")).intValue()>256)throw new AssertionError("Work budget exceeded");
        long allocated=allocation.getThreadAllocatedBytes(Thread.currentThread().threadId());
        if(stage==5&&((Number)diagnosticsNow.get("workLastTick")).intValue()>0){captureTimes.add(((Number)diagnosticsNow.get("captureNanos")).longValue());if(previousAllocated!=0)captureAllocations.add(allocated-previousAllocated);}
        previousAllocated=allocated;
        var samples=CreateSources.samples();if(samples.isEmpty())return;
        var pose=samples.getFirst();key=pose.key().carriage();
        if(stage==0){
            var diagnostics=CreateSources.diagnostics();System.out.println("CREATE_NO_DEMAND "+diagnostics);
            if(((Number)diagnostics.get("snapshotBlocks")).intValue()!=0)throw new AssertionError("Shape captured without demand");
            version=pose.shapeVersion();CreateSources.requestShape(key,version);stage=1;
        }else if(stage==1&&CreateSources.readyShape(key,version)!=null){
            var shape=CreateSources.readyShape(key,version);if(shape.blocks().size()!=1024)throw new AssertionError("Incomplete shape "+shape.blocks().size());
            System.out.println("CREATE_SHAPE_READY "+shape.blocks().size()+" "+CreateSources.diagnostics());
            entity.setBlock(BlockPos.ZERO,new StructureBlockInfo(BlockPos.ZERO,Blocks.GOLD_BLOCK.defaultBlockState(),null));stage=2;
        }else if(stage==2&&pose.shapeVersion()!=version){
            if(CreateSources.readyShape(key,version)!=null)throw new AssertionError("Old shape remains ready");
            System.out.println("CREATE_VERSION_INVALIDATED "+version+" -> "+pose.shapeVersion()+" "+CreateSources.diagnostics());CreateSources.releaseShape(key);
            for(int x=260;x<=264;x++)for(int z=-1;z<=1;z++)server.overworld().setChunkForced(x,z,false);stage=3;waitUntil=ticks+2;
        }
        if(stage==3&&ticks>=waitUntil){
            // The normal manageEntities path serializes and discards a carriage that left ticking chunks.
            if(!CarriageEntityHandler.isActiveChunk(server.overworld(),entity.blockPosition())&&carriage.anyAvailableEntity()!=null){entity.leftTickingChunks=true;carriage.manageEntities(server.overworld());}
            var current=CreateSources.samples().getFirst();
            if(current.entityId()==-1){version=current.shapeVersion();CreateSources.requestShape(key,version);stage=4;System.out.println("CREATE_SAVED_DEMAND "+CreateSources.diagnostics());}
        }else if(stage==4&&CreateSources.readyShape(key,version)!=null){
            if(CreateSources.readyShape(key,version).blocks().size()!=1024)throw new AssertionError("Saved shape incomplete");
            System.out.println("CREATE_SAVED_READY "+CreateSources.diagnostics());CreateSources.releaseShape(key);for(int x=260;x<=264;x++)for(int z=-1;z<=1;z++)server.overworld().setChunkForced(x,z,true);
            var large=new CarriageContraption(Direction.EAST);large.anchor=BlockPos.ZERO;large.bounds=new AABB(0,0,0,64,16,64);
            for(int i=0;i<65536;i++){var position=new BlockPos(i%64,i/4096,(i/64)%64);large.getBlocks().put(position,new StructureBlockInfo(position,Blocks.STONE.defaultBlockState(),null));}
            carriage.setContraption(server.overworld(),large);entity=CarriageContraptionEntity.create(server.overworld(),large);entity.setCarriage(carriage);carriage.getDimensional(server.overworld()).entity=new java.lang.ref.WeakReference<>(entity);carriage.getDimensional(server.overworld()).alignEntity(entity);server.overworld().addFreshEntity(entity);stage=5;version=pose.shapeVersion();waitUntil=ticks+2;previousAllocated=0;
        }else if(stage==5){
            if(ticks>=waitUntil&&pose.shapeVersion()!=version){version=pose.shapeVersion();CreateSources.requestShape(key,version);waitUntil=Integer.MAX_VALUE;}
            if(CreateSources.readyShape(key,version)!=null){
                if(CreateSources.readyShape(key,version).blocks().size()!=65536)throw new AssertionError("Large shape incomplete");
                captureTimes.sort(Long::compare);captureAllocations.sort(Long::compare);
                System.out.println("CREATE_LARGE_READY "+CreateSources.diagnostics()+" captureP95="+captureTimes.get((int)(captureTimes.size()*.95))+" captureP99="+captureTimes.get((int)(captureTimes.size()*.99))+" ownerTickAllocationP95="+captureAllocations.get((int)(captureAllocations.size()*.95)));
                CreateSources.releaseShape(key);var position=new BlockPos(64,0,0);entity.setBlock(position,new StructureBlockInfo(position,Blocks.STONE.defaultBlockState(),null));stage=6;waitUntil=ticks+3;
            }
        }else if(stage==6&&ticks>=waitUntil){
            CreateSources.requestShape(key,pose.shapeVersion());stage=7;waitUntil=ticks+3;
        }else if(stage==7&&ticks>=waitUntil){
            var d=CreateSources.diagnostics();if(((Number)d.get("snapshotBlocks")).intValue()!=0||((Number)d.get("retainedBlocks")).intValue()!=0||((Number)d.get("rejectedOversize")).intValue()==0)throw new AssertionError("Oversize not rejected "+d);
            System.out.println("CREATE_OVERSIZE_REJECTED "+d);System.out.println("CREATE_SMOKE_PASS "+d);for(int x=260;x<=264;x++)for(int z=-1;z<=1;z++)server.overworld().setChunkForced(x,z,false);Create.RAILWAYS.trains.remove(train.id);Create.RAILWAYS.trackNetworks.remove(train.graph.id);if(entity!=null)entity.discard();server.halt(false);train=null;
        }
        if(ticks>1200)throw new AssertionError("Create fixture timeout stage="+stage+" "+CreateSources.diagnostics());
    }
}
