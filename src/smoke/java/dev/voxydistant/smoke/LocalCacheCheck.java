package dev.voxydistant.smoke;

import me.cortex.voxy.common.world.remote.CoverageStore;

import dev.voxydistant.compat.*;
import dev.voxydistant.generation.GenerationController;
import dev.voxydistant.movement.RequestShape;
import me.cortex.voxy.common.config.section.SectionStorage;
import me.cortex.voxy.common.world.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;

/** Real local scheduler with a persisted index and no renderer to warm its pages. */
final class LocalCacheCheck {
    static void run(ServerLevel level)throws Exception{
        check(level,false,false);
        check(level,true,true);
        check(level.getServer().getLevel(Level.NETHER),true,false);
        System.out.println("LOCAL_COLD_CACHE_PASS");
    }
    private static void check(ServerLevel level,boolean missing,boolean legacy)throws Exception{
        Path root=Files.createTempDirectory(LodBenchmark.OUTPUT,"local-cache-check-");
        var path=root.resolve("coverage");var first=new CoverageStore(path);
        for(int z=-8;z<=8;z++)for(int x=-8;x<=8;x++)for(int y=level.getMinSection();y<level.getMaxSection();y++){
            if(missing&&z==0&&(x==-8||x==8&&y==level.getMaxSection()-1))continue;
            first.markFull(x,y,z,true);
        }
        first.saveAfterWorldClosed();
        if(legacy)try(var options=new org.rocksdb.Options();var db=org.rocksdb.RocksDB.open(options,root.resolve("coverage.rocksdb").toString())){
            for(int rz=-1;rz<=0;rz++)for(int rx=-1;rx<=0;rx++)for(int py=Math.floorDiv(level.getMinSection(),32);py<=Math.floorDiv(level.getMaxSection()-1,32);py++)
                db.delete(ByteBuffer.allocate(9).put((byte)4).putLong(CoverageStore.node(4,rx,py,rz)).array());
        }
        var coverage=new CoverageStore(path);
        var storage=new SectionStorage(){
            public int loadSection(WorldSection section){return 1;}
            public void saveSection(WorldSection section){}
            public void putIdMapping(int id,ByteBuffer bytes){}
            public it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<byte[]> getIdMappingsData(){return new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();}
            public void flush(){}public void close(){}public void iteratePositions(int lod,java.util.function.LongConsumer callback){}
        };
        var engine=new WorldEngine(storage);engine.setCoverage(coverage);
        var type=Class.forName("dev.voxydistant.generation.GenerationController$Session");
        var ctor=type.getDeclaredConstructor(ServerLevel.class,WorldEngine.class);ctor.setAccessible(true);
        Object session=ctor.newInstance(level,engine);move(session,RequestShape.circle(0,0,8),false);
        var refill=type.getDeclaredMethod("refill",int.class);refill.setAccessible(true);
        try{
            var expected=missing?Set.of(new ChunkPos(-8,0),new ChunkPos(8,0)):Set.<ChunkPos>of();
            // Holding the exact coverage monitor used by saving must never block
            // the server's refill. Background work is allowed to wait for it.
            var held=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
            final var lockedCoverage=coverage;
            var blocker=new Thread(()->{synchronized(lockedCoverage){held.countDown();try{release.await();}catch(InterruptedException e){throw new RuntimeException(e);}}});blocker.start();held.await();
            var watchdog=java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
            var timeout=watchdog.schedule(release::countDown,2,java.util.concurrent.TimeUnit.SECONDS);
            long before=System.nanoTime();
            try{refill.invoke(session,256);}finally{release.countDown();blocker.join();timeout.cancel(false);watchdog.shutdown();}
            if(System.nanoTime()-before>500_000_000L)throw new AssertionError("Server refill waited for coverage monitor");
            var found=scan(session,refill);
            System.out.println("LOCAL_COLD_CACHE dimension="+level.dimension().location()+" legacy="+legacy+" candidates="+found+" renderPages="+coverage.usage().pages()+" migrations="+coverage.directoryUsage().migrations());
            if(!found.equals(expected))throw new AssertionError("Incorrect local coverage candidates: "+found+" expected: "+expected);
            if(coverage.usage().pages()!=0)throw new AssertionError("Directory lookup loaded render pages");
            if(coverage.remote())throw new AssertionError("Local coverage switched to remote mode");
            if(legacy&&coverage.directoryUsage().migrations()==0)throw new AssertionError("Legacy pages were not migrated");
            if(missing){
                for(var pos:expected)for(int y=level.getMinSection();y<level.getMaxSection();y++)coverage.markFull(pos.x,y,pos.z,true);
                coverage.saveAfterWorldClosed();coverage=new CoverageStore(path);coverage.height(level.getMinSection(),level.getMaxSection());
                engine.setCoverage(coverage);
                move(session,RequestShape.circle(8,0,8),false);scan(session,refill);
                move(session,RequestShape.circle(0,0,8),false);
                if(!scan(session,refill).isEmpty())throw new AssertionError("Re-entered full columns were scheduled again");
                move(session,RequestShape.circle(0,0,8),true);
                if(!scan(session,refill).isEmpty())throw new AssertionError("Cleared discovery did not restore persisted coverage");
                if(coverage.usage().pages()!=0)throw new AssertionError("Re-entering loaded render pages");
                System.out.println("LOCAL_COLD_CACHE_REENTRY_PASS dimension="+level.dimension().location());
            }
        }finally{
            var close=type.getDeclaredMethod("close");close.setAccessible(true);close.invoke(session);
            var workers=type.getDeclaredField("workers");workers.setAccessible(true);
            if(!((java.util.concurrent.ExecutorService)workers.get(session)).awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("Directory workers did not stop");
            engine.free();
            try(var paths=Files.walk(root)){for(var p:paths.sorted(java.util.Comparator.reverseOrder()).toList())Files.delete(p);}
        }
    }
    private static java.lang.reflect.Field field(Object session,String name)throws Exception{var f=session.getClass().getDeclaredField(name);f.setAccessible(true);return f;}
    private static void move(Object session,RequestShape shape,boolean reset)throws Exception{
        field(session,"shape").set(session,shape);field(session,"view").setInt(session,2);field(session,"discoveryChanged").setBoolean(session,true);field(session,"discoveryReset").setBoolean(session,reset);
    }
    private static Set<ChunkPos> scan(Object session,java.lang.reflect.Method refill)throws Exception{
        var busy=field(session,"discoveryBusy");var task=field(session,"discoveryTask");var changed=field(session,"discoveryChanged");
        var candidates=(ArrayDeque<ChunkPos>)field(session,"candidates").get(session);
        var found=new HashSet<ChunkPos>();long deadline=System.nanoTime()+10_000_000_000L;
        while((busy.getBoolean(session)||task.get(session)!=null||changed.getBoolean(session))&&System.nanoTime()<deadline){
            refill.invoke(session,256);ChunkPos pos;
            while((pos=candidates.pollFirst())!=null)if(!found.add(pos))throw new AssertionError("Duplicate local candidate: "+pos);
            Thread.sleep(2);
        }
        if(busy.getBoolean(session)||task.get(session)!=null||changed.getBoolean(session))throw new AssertionError("Local discovery did not finish");
        return found;
    }
}
