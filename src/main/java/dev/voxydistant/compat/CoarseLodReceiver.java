package dev.voxydistant.compat;

import dev.voxydistant.data.LodColumn;
import dev.voxydistant.DebugLog;
import static dev.voxydistant.DebugLog.Metric.*;
import me.cortex.voxy.common.voxelization.VoxelizedSection;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.common.world.remote.RemoteLodWorld;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.function.BooleanSupplier;

/** Network column boundary. The sparse mask never causes fine levels to be manufactured. */
public final class CoarseLodReceiver {
    private static final ThreadLocal<Scratch> BUFFER=ThreadLocal.withInitial(Scratch::new);
    private static final class Scratch {
        final VoxelizedSection voxels=VoxelizedSection.createEmpty();
        final long[][] reduced={null,new long[512],new long[64],new long[8],new long[1]};
        final Object2IntOpenHashMap<String> biomeIds=new Object2IntOpenHashMap<>();
        Mapper mapper;
        RegistryAccess registries;
    }
    public static final class Batch {
        private final RemoteLodWorld.Batch nativeBatch;
        public Batch(WorldEngine world){nativeBatch=new RemoteLodWorld.Batch(world);}
        public void flushIfFull(){nativeBatch.flushIfFull();}
        public void finish(){nativeBatch.finish();}
    }
    public static void receive(WorldEngine world,LodColumn column,RegistryAccess registries) {
        receive(world,column,registries,false);
    }
    public static void receive(WorldEngine world,LodColumn column,RegistryAccess registries,boolean authoritative) {
        receive(world,column,registries,authoritative,null);
    }
    public static void receive(WorldEngine world,LodColumn column,RegistryAccess registries,boolean authoritative,Batch batch) {
        receive(world,column,registries,authoritative,batch,null,null);
    }
    /** Prepare mappings on the receive lane, then recheck ownership with the coverage lock held. */
    public static boolean receive(WorldEngine world,LodColumn column,RegistryAccess registries,boolean authoritative,Batch batch,
                                  BooleanSupplier current,DebugLog.ReceiveTrace trace) {
        var prepared=prepare(world,column,registries);
        var coverage=VoxyBridge.coverage(world);
        long lock=trace==null?0:System.nanoTime();
        synchronized(coverage) {
            if(trace!=null){
                trace.lockWait+=System.nanoTime()-lock;
                DebugLog.end(CLIENT_COVERAGE_LOCK,DebugLog.enabled()?lock:0);
            }
            return applyPrepared(world,prepared,authoritative,batch,current,trace,false);
        }
    }

    public record PreparedColumn(LodColumn column,int[] states,int[] biomes) {}

    public static PreparedColumn prepare(WorldEngine world,LodColumn column,RegistryAccess registries) {
        long mapping=DebugLog.start();var mapper=world.getMapper();
        var scratch=BUFFER.get();
        if(scratch.mapper!=mapper||scratch.registries!=registries){
            scratch.mapper=mapper;scratch.registries=registries;scratch.biomeIds.clear();
        }
        int[] states=new int[column.states().size()],biomes=new int[column.biomes().size()];
        for(int i=0;i<states.length;i++)states[i]=mapper.getIdForBlockState(column.states().get(i));
        var registry=registries.registryOrThrow(Registries.BIOME);
        for(int i=0;i<biomes.length;i++){
            String name=column.biomes().get(i);
            int id=scratch.biomeIds.getOrDefault(name,-1);
            if(id==-1){
                id=mapper.getIdForBiome(registry.getHolderOrThrow(net.minecraft.resources.ResourceKey.create(Registries.BIOME,ResourceLocation.parse(name))));
                if(scratch.biomeIds.size()==4096)scratch.biomeIds.clear();
                scratch.biomeIds.put(name,id);
            }
            biomes[i]=id;
        }
        DebugLog.end(CLIENT_MAP,mapping);
        return new PreparedColumn(column,states,biomes);
    }

    /** Caller holds the world's coverage lock. A borrowed batch can retain saves after publication. */
    public static boolean applyPrepared(WorldEngine world,PreparedColumn prepared,boolean authoritative,Batch batch,
                                        BooleanSupplier current,DebugLog.ReceiveTrace trace,boolean deferSave) {
        if(current!=null&&!current.getAsBoolean())return false;
        long apply=trace==null?0:DebugLog.start();
        var coverage=VoxyBridge.coverage(world);var scratch=BUFFER.get();
        var column=prepared.column();int min=column.minimumLevel(),maxY=column.minY()+column.sections().length;
        var states=prepared.states();var biomes=prepared.biomes();
        if(trace!=null){
            int conflicts=coverage.conflicts(column.x(),column.z(),column.minY(),maxY,column.version());
            if(conflicts>0){
                DebugLog.count(CLIENT_OLD_VERSION_REPLACED);
                if(DebugLog.verbose())DebugLog.log("CLIENT authoritative_replace x={} z={} reply_version={} newer_sections={}",column.x(),column.z(),column.version(),conflicts);
            }
        }
        var nativeBatch=batch==null?new RemoteLodWorld.Batch(world):batch.nativeBatch;
        boolean published=false;
        long publish;
        try {
            long voxels=DebugLog.start();
            coverage.restrict(column.x(),column.z(),column.minY(),maxY,column.version(),authoritative);
            coverage.meshBegin(column.x(),column.z(),column.minY(),maxY);
            try {
                // insertLevel reads only the level just written below; other levels may retain old data.
                var vs=scratch.voxels;
                for(int s=0;s<column.sections().length;s++) {
                    int y=column.minY()+s;
                    if(!coverage.accepts(column.x(),y,column.z(),column.version(),min))continue;
                    var section=column.sections()[s];
                    vs.setPosition(column.x(),y,column.z());vs.lvl0NonAirCount=0;
                    boolean air=true;
                    long[] values=section[min];
                    for(int l=min;l<=4;l++) {
                        if(l>min){
                            if(section[l]!=null)values=section[l];
                            else{LodColumn.reduceInto(values,scratch.reduced[l]);values=scratch.reduced[l];}
                        }
                        int offset=VoxelizedSection.getBaseIndexForLevel(l);
                        if(values.length==0)continue;
                        long prevV=values[0]^1L,prevMapped=0L;
                        boolean prevNonAir=false;
                        long[] target=vs.section;
                        for(int i=0;i<values.length;i++) {
                            long v=values[i];
                            if(v!=prevV){
                                prevV=v;
                                int block=states[LodColumn.state(v)];
                                prevNonAir=block!=0;
                                prevMapped=me.cortex.voxy.common.world.other.FlatWaterSummary.withCode(
                                        prevNonAir?Mapper.composeMappingId((byte)LodColumn.light(v),block,biomes[LodColumn.biome(v)]):Mapper.airWithLight(LodColumn.light(v)),
                                        dev.voxydistant.data.FlatWaterSummary.code(v));
                            }
                            target[offset+i]=prevMapped;
                            if(prevNonAir){
                                if(l==min)air=false;
                                if(l==0)vs.lvl0NonAirCount++;
                            }
                        }
                    }
                    RemoteLodWorld.insertSparse(world,vs,min,column.version(),air,nativeBatch);
                }
                DebugLog.end(CLIENT_VOXELS,voxels);publish=DebugLog.start();
                nativeBatch.publish();
            }finally{coverage.meshEnd(world,column.x(),column.z(),column.minY(),maxY);}
            published=true;
        }finally{if(!published)nativeBatch.abort();}
        if(!deferSave||batch==null){
            try{nativeBatch.finish();}
            catch(RuntimeException|Error e){nativeBatch.abort();throw e;}
        }
        DebugLog.end(CLIENT_PUBLISH_SAVE,publish);
        if(trace!=null){trace.apply+=DebugLog.end(CLIENT_APPLY,apply);trace.applied++;}
        return true;
    }
    private CoarseLodReceiver(){}
}
