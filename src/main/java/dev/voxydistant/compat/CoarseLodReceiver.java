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

/** Network column boundary. The sparse mask never causes fine levels to be manufactured. */
public final class CoarseLodReceiver {
    private static final ThreadLocal<VoxelizedSection> BUFFER=ThreadLocal.withInitial(VoxelizedSection::createEmpty);
    public static final class Batch {
        private final RemoteLodWorld.Batch nativeBatch;
        public Batch(WorldEngine world){nativeBatch=new RemoteLodWorld.Batch(world);}
        public void finish(){nativeBatch.finish();}
    }
    public static void receive(WorldEngine world,LodColumn column,RegistryAccess registries) {
        receive(world,column,registries,false);
    }
    public static void receive(WorldEngine world,LodColumn column,RegistryAccess registries,boolean authoritative) {
        receive(world,column,registries,authoritative,null);
    }
    public static void receive(WorldEngine world,LodColumn column,RegistryAccess registries,boolean authoritative,Batch batch) {
        long mapping=DebugLog.start();int min=column.minimumLevel();var mapper=world.getMapper();
        int[] states=new int[column.states().size()],biomes=new int[column.biomes().size()];
        for(int i=0;i<states.length;i++)states[i]=mapper.getIdForBlockState(column.states().get(i));
        var registry=registries.registryOrThrow(Registries.BIOME);
        for(int i=0;i<biomes.length;i++)biomes[i]=mapper.getIdForBiome(registry.getHolderOrThrow(net.minecraft.resources.ResourceKey.create(Registries.BIOME,ResourceLocation.parse(column.biomes().get(i)))));
        var coverage=VoxyBridge.coverage(world);
        DebugLog.end(CLIENT_MAP,mapping);
        synchronized(coverage) {
            var nativeBatch=batch==null?new RemoteLodWorld.Batch(world):batch.nativeBatch;
            int maxY=column.minY()+column.sections().length;
            try {
                long voxels=DebugLog.start(), publish;
                coverage.restrict(column.x(),column.z(),column.minY(),maxY,column.version(),authoritative);
                coverage.meshBegin(column.x(),column.z(),column.minY(),maxY);
                try {
                    // insertLevel reads only the level just written below; other levels may retain old data.
                    var vs=BUFFER.get();
                    for(int s=0;s<column.sections().length;s++) {
                        int y=column.minY()+s;
                        if(!coverage.accepts(column.x(),y,column.z(),column.version(),min))continue;
                        var section=column.sections()[s];
                        for(int l=min+1;l<=4;l++)if(section[l]==null)section[l]=LodColumn.reduce(section[l-1]);
                        vs.setPosition(column.x(),y,column.z());vs.lvl0NonAirCount=0;
                        boolean air=true;
                        for(int l=min;l<=4;l++) {
                            int offset=VoxelizedSection.getBaseIndexForLevel(l);
                            for(int i=0;i<section[l].length;i++) {
                                long v=section[l][i];int block=states[LodColumn.state(v)];
                                vs.section[offset+i]=me.cortex.voxy.common.world.other.FlatWaterSummary.withCode(block==0?Mapper.airWithLight(LodColumn.light(v)):Mapper.composeMappingId((byte)LodColumn.light(v),block,biomes[LodColumn.biome(v)]),dev.voxydistant.data.FlatWaterSummary.code(v));
                                if(l==min&&block!=0)air=false;
                                if(l==0&&block!=0)vs.lvl0NonAirCount++;
                            }
                        }
                        RemoteLodWorld.insertSparse(world,vs,min,column.version(),air,nativeBatch);
                    }
                    DebugLog.end(CLIENT_VOXELS,voxels);publish=DebugLog.start();
                    nativeBatch.publish();
                }finally{coverage.meshEnd(world,column.x(),column.z(),column.minY(),maxY);}
                // Native abort clears all pending nodes, including published ones.
                // Enqueue this column's saves before borrowing the batch for another column.
                nativeBatch.finish();DebugLog.end(CLIENT_PUBLISH_SAVE,publish);
            }finally{nativeBatch.abort();}
        }
    }
    private CoarseLodReceiver(){}
}
