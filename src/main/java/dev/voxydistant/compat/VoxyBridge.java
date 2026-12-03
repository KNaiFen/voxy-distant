package dev.voxydistant.compat;

import dev.voxydistant.generation.ChunkSnapshot;
import me.cortex.voxy.client.VoxyClientInstance;
import me.cortex.voxy.client.config.VoxyConfig;
import me.cortex.voxy.common.voxelization.VoxelizedSection;
import me.cortex.voxy.common.voxelization.WorldConversionFactory;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.remote.*;
import me.cortex.voxy.commonImpl.VoxyCommon;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.world.level.Level;

public final class VoxyBridge {
    private static final ThreadLocal<VoxelizedSection> BUFFER = ThreadLocal.withInitial(VoxelizedSection::createEmpty);

    public static CoverageStore coverage(WorldEngine world) {
        return world.getCoverage();
    }

    public static void attach(WorldEngine world, WorldIdentifier id) {
        var instance = (VoxyClientInstance) world.instanceIn;
        var coverage=new CoverageStore(instance.getStorageBasePath().resolve("distant-coverage").resolve(id.getWorldId()+".bin"));
        world.setCoverage(coverage);
        var hello=dev.voxydistant.client.RemoteClient.greeting();
        if(hello!=null)coverage.remote(hello.minY(),hello.maxY(),dev.voxydistant.config.DistantConfig.INDEX_MIB.get());
    }
    public static void resetRenderer(){var renderer=(me.cortex.voxy.client.core.IGetVoxyRenderSystem)net.minecraft.client.Minecraft.getInstance().levelRenderer;renderer.voxy$shutdownRenderer();renderer.voxy$createRenderer();}

    public static WorldEngine acquire(Level clientLevel) {
        var instance = VoxyCommon.getInstance();
        if (instance == null || !instance.isRunning() || !enabled()) return null;
        return instance.getOrCreate(WorldIdentifier.of(clientLevel), true);
    }

    public static int radiusChunks() { return Math.max(0, (int) (VoxyConfig.CONFIG.sectionRenderDistance * 32)); }
    // Remote reception owns its snapshots and must not depend on Voxy's automatic local ingest switch.
    public static boolean enabled() { return VoxyConfig.CONFIG.isRenderingEnabled(); }

    public static boolean backedUp(WorldEngine world) {
        return world != null && world.instanceIn != null
                && (world.instanceIn.getIngestService().getTaskCount() >= 512
                || !world.instanceIn.savingServiceRateLimiter.getAsBoolean());
    }

    private static VoxelizedSection convert(WorldEngine world,ChunkSnapshot snapshot){
        var converted=BUFFER.get().setPosition(snapshot.x(),snapshot.y(),snapshot.z());
        return WorldConversionFactory.convertAndMip(converted,world.getMapper(),snapshot.blocks(),snapshot.biomes(),snapshot.blockLight(),snapshot.skyLight());
    }
    public static void ingest(WorldEngine world,ChunkSnapshot snapshot,long revision){RemoteLodWorld.insertFull(world,convert(world,snapshot),revision);}
    public static void ingestRemote(WorldEngine world,ChunkSnapshot snapshot,long version){RemoteLodWorld.insertRemoteFull(world,convert(world,snapshot),version);}
    public static byte renderChildren(WorldSection section){return RemoteLodWorld.renderChildren(section,false);}
    public static byte renderChildrenForMesh(WorldSection section){return RemoteLodWorld.renderChildren(section,true);}
    public static void register(){
        RemoteLodHooks.handler=new RemoteLodHooks.Handler(){
            public boolean isStorageReady(){
                var mc=net.minecraft.client.Minecraft.getInstance();
                return mc.getSingleplayerServer()!=null||RemoteLodHooks.worldId!=null
                        ||!dev.voxydistant.network.Protocol.isRemotePresent(((dev.voxydistant.compat.mixin.GameModeAccessor)mc.gameMode).distant$connection().getConnection());
            }
            public void worldCreated(WorldEngine world,WorldIdentifier id){attach(world,id);}
            public void beforeShutdown(){dev.voxydistant.client.CacheIndexRebuild.shutdown();dev.voxydistant.client.RemoteClient.shutdown();dev.voxydistant.generation.GenerationController.beforeVoxyShutdown();}
            public boolean handles(WorldEngine world){return dev.voxydistant.client.RemoteClient.handles(world);}
            public boolean ingestColumn(WorldEngine world,net.minecraft.world.level.chunk.LevelChunk chunk){return dev.voxydistant.client.RemoteClient.full(world,chunk);}
            public void ingestSection(WorldEngine world,net.minecraft.world.level.chunk.LevelChunkSection section,int x,int y,int z,net.minecraft.world.level.chunk.DataLayer block,net.minecraft.world.level.chunk.DataLayer sky){dev.voxydistant.client.RemoteClient.snapshot(world,section,x,y,z,block,sky);}
        };
    }
    public static int limitShape(CoverageStore coverage,dev.voxydistant.movement.RequestShape shape,int renderRadius){
        if(fitsShape(coverage,shape,renderRadius))return shape.radius();
        int low=0,high=shape.radius();while(low<high){int mid=(low+high+1)/2;if(fitsShape(coverage,shape.radius(mid),renderRadius))low=mid;else high=mid-1;}return low;
    }
    private static boolean fitsShape(CoverageStore coverage,dev.voxydistant.movement.RequestShape shape,int renderRadius){
        int reach=Math.max(renderRadius,(int)Math.ceil(Math.hypot(shape.centerX()-shape.playerX(),shape.centerZ()-shape.playerZ())+shape.radius()*(1+.5*shape.amount())));
        return coverage.fitsFootprint(shape.playerX(),shape.playerZ(),reach,renderRadius,key->{int x=WorldEngine.getX(key)*32,z=WorldEngine.getZ(key)*32;return shape.relation(x,z,x+31,z+31)>=0;});
    }

    private VoxyBridge() {}
}
