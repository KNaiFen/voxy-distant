package dev.voxydistant.smoke;

import com.google.gson.JsonObject;
import dev.voxydistant.client.RemoteClient;
import dev.voxydistant.compat.CoarseLodReceiver;
import dev.voxydistant.compat.VoxyBridge;
import dev.voxydistant.data.LodColumn;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkStatus;
import java.util.*;
import java.util.concurrent.*;
import me.cortex.voxy.common.world.remote.CoverageStore;

/** A real loaded, lit vanilla column must recover missing revisions without movement. */
final class MissingVersionCheck {
    private static Object field(Object target,String name)throws ReflectiveOperationException{
        var f=(target instanceof Class<?> c?c:target.getClass()).getDeclaredField(name);f.setAccessible(true);return f.get(target instanceof Class<?>?null:target);
    }
    @SuppressWarnings("unchecked") static CompletableFuture<JsonObject> run()throws ReflectiveOperationException{
        var mc=Minecraft.getInstance();Object session=field(RemoteClient.class,"session");
        if(session==null)throw new IllegalStateException("active receive session required");
        var level=mc.level;var position=mc.player.chunkPosition();int x=position.x,z=position.z;long p=position.toLong();
        var chunk=level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
        var lights=(Set<Long>)field(RemoteClient.class,"lightReady");
        if(chunk==null||!lights.contains(p))throw new IllegalStateException("fixture needs an actually loaded and lit vanilla chunk");
        var engine=(me.cortex.voxy.common.world.WorldEngine)field(session,"engine");var coverage=VoxyBridge.coverage(engine);
        var worker=(ThreadPoolExecutor)field(session,"worker");var versions=(Map<Long,Long>)field(session,"versions");
        long originalVersion=versions.getOrDefault(p,0L);if(originalVersion==0)throw new IllegalStateException("fixture requires a known revision before removing it");
        var paused=RemoteClient.class.getDeclaredField("maintenancePaused");paused.setAccessible(true);paused.setBoolean(null,true);
        int baseX=Math.floorDiv(x,8)*8,baseZ=Math.floorDiv(z,8)*8;long parent=CoverageStore.node(2,Math.floorDiv(x,8),0,Math.floorDiv(z,8));
        return CompletableFuture.runAsync(()->{
            for(int cz=baseZ;cz<baseZ+8;cz++)for(int cx=baseX;cx<baseX+8;cx++){
                int detail=cx==x&&cz==z?2:0;long[][][] sections=new long[level.getSectionsCount()][5][];
                for(var section:sections){section[detail]=new long[4096>>(detail*3)];Arrays.fill(section[detail],LodColumn.voxel(1,0,0xff,15));}
                CoarseLodReceiver.receive(engine,new LodColumn(cx,cz,level.getMinSection(),1,List.of(Blocks.AIR.defaultBlockState(),Blocks.STONE.defaultBlockState()),List.of("minecraft:plains"),sections),level.registryAccess(),true);
            }
            if(coverage.canSplit(parent))throw new AssertionError("L2 fixture must block actual parent subdivision");
            if(coverage.column(x,z,level.getMinSection(),level.getMaxSection()).level()!=2)throw new AssertionError("fixture must seed a whole L2 column");
            System.out.println("DISTANT_MISSING_VERSION_SEEDED level=2 can_split=false actual_loaded=true light_ready=true");
        },worker).thenRunAsync(()->{
            try{
                versions.remove(p);((Set<Long>)field(session,"invalid")).add(p);((Map<Long,?>)field(session,"checked")).remove(p);
                ((Set<Long>)field(session,"loadedFull")).add(p);RemoteClient.lightApplied(level,x,z);paused.setBoolean(null,false);
            }catch(ReflectiveOperationException e){throw new CompletionException(e);}
        },mc).thenCompose(unused->{
            long started=System.nanoTime();double px=mc.player.getX(),pz=mc.player.getZ();var result=new CompletableFuture<JsonObject>();
            class Poll implements Runnable {public void run(){try{
                if(mc.level!=level||field(RemoteClient.class,"session")!=session)throw new AssertionError("fixture session changed");
                if(mc.player.getX()!=px||mc.player.getZ()!=pz)throw new AssertionError("fixture moved during stationary recovery");
                var stamp=coverage.column(x,z,level.getMinSection(),level.getMaxSection());boolean split=coverage.canSplit(parent);
                long elapsed=System.nanoTime()-started;boolean recovered=versions.getOrDefault(p,0L)>0&&stamp.level()==0&&split;
                if(recovered||elapsed>=TimeUnit.SECONDS.toNanos(5)){
                    var report=new JsonObject();report.addProperty("recovered",recovered);report.addProperty("elapsed_ms",elapsed/1_000_000.0);report.addProperty("x",x);report.addProperty("z",z);report.addProperty("original_version",originalVersion);report.addProperty("version",versions.getOrDefault(p,0L));report.addProperty("coverage_level",stamp.level());report.addProperty("can_split",split);report.addProperty("actual_loaded",level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false)!=null);report.addProperty("light_ready",lights.contains(p));report.addProperty("loaded_hint",((Set<?>)field(session,"loadedFull")).contains(p));report.addProperty("pending",((Map<?,?>)field(session,"pending")).containsKey(p));
                    var node=engine.acquire(parent);try{report.addProperty("render_children",VoxyBridge.renderChildren(node)&255);}finally{node.release();}
                    System.out.println("DISTANT_MISSING_VERSION_RESULT "+report);result.complete(report);
                }else CompletableFuture.delayedExecutor(50,TimeUnit.MILLISECONDS,mc).execute(this);
            }catch(ReflectiveOperationException|RuntimeException|AssertionError e){result.completeExceptionally(e);}}}
            new Poll().run();return result;
        }).whenCompleteAsync((unused,error)->{try{paused.setBoolean(null,false);}catch(IllegalAccessException e){throw new CompletionException(e);}},mc);
    }
}
