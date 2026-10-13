package dev.voxydistant.smoke;

import dev.voxydistant.data.*;
import com.google.gson.GsonBuilder;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import org.rocksdb.*;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartedEvent;

/** Real pregenerated cache samples, measured separately from socket benchmarks. */
public final class CacheCodecCheck {
    public CacheCodecCheck(){MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e)->{
        new Thread(()->{
            try{run();if(Boolean.getBoolean("voxyDistant.templateBenchmark"))DiagnosticTemplateCheck.run();System.out.println("DISTANT_CACHE_CODEC_PASS");}
            catch(Exception|AssertionError ex){throw new IllegalStateException("Cache codec check failed",ex);}
            finally{e.getServer().halt(false);}
        },"Cache codec verification").start();
    });}
    private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static void run()throws Exception{
        var oldEntries=new ArrayList<byte[]>();var newEntries=new ArrayList<byte[]>();var columns=new ArrayList<LodColumn>();
        RocksDB.loadLibrary();
        String path=System.getProperty("voxyDistant.cacheCodecCheck");
        try(var options=new Options();var db=RocksDB.openReadOnly(options,path);var it=db.newIterator()){
            int n=0;
            for(it.seek(new byte[]{1});it.isValid()&&it.key()[0]==1;it.next())if(n++%401==0){
                byte[] before=it.value();var column=ColumnCodec.decode(LodDatabase.unpack(before));byte[] after=LodCacheCodec.encode(column);
                oldEntries.add(before);newEntries.add(after);columns.add(column);
                var decoded=LodCacheCodec.decode(after,31);
                check(decoded.version()==column.version()&&decoded.x()==column.x()&&decoded.z()==column.z(),"full cache metadata");
                for(int s=0;s<column.sections().length;s++)for(int l=0;l<5;l++)for(int i=0;i<column.sections()[s][l].length;i++){
                    long a=column.sections()[s][l][i],b=decoded.sections()[s][l][i];
                    check(column.states().get(LodColumn.state(a)).equals(decoded.states().get(LodColumn.state(b)))&&column.biomes().get(LodColumn.biome(a)).equals(decoded.biomes().get(LodColumn.biome(b)))&&(a>>>40)==(b>>>40),"full cache semantics");
                }
                for(int l=0;l<5;l++)for(boolean batch:new boolean[]{true,false}){
                    var a=LodCacheCodec.prepare(before,1<<l,batch,1);var b=LodCacheCodec.prepare(after,1<<l,batch,1);
                    check(a.version()==b.version()&&a.mask()==b.mask(),"prepared metadata");
                    check(Arrays.equals(ColumnCodec.uncompress(a.levels().get(l)),ColumnCodec.uncompress(b.levels().get(l))),"wire bytes L"+l);
                }
                for(int mask=1;mask<32;mask++)check(LodCacheCodec.prepare(after,mask,true,1).levels().size()==Integer.bitCount(mask),"mixed mask");
                for(byte[] invalid:new byte[][]{Arrays.copyOf(after,45),Arrays.copyOf(after,after.length-1),Arrays.copyOf(after,after.length+1)}){
                    try{LodCacheCodec.prepare(invalid,4,true,1);throw new AssertionError("invalid envelope accepted");}catch(IllegalArgumentException expected){}
                }
            }
            it.status();
        }
        // Boundary samples include maximum protocol height, all-AIR light, and opacity.
        var states=List.of(net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        var biomes=List.of("minecraft:plains","minecraft:desert");
        for(int height:new int[]{1,36,256}){
            long[][][] data=new long[height][5][];
            for(int s=0;s<height;s++)for(int l=0;l<5;l++){data[s][l]=new long[4096>>(l*3)];Arrays.fill(data[s][l],LodColumn.voxel(s%2,s%2,(s*17)&255,s%16));}
            var column=new LodColumn(-99,71,-128,123,states,biomes,data);byte[] stored=LodCacheCodec.encode(column);
            for(int l=0;l<5;l++)check(Arrays.equals(ColumnCodec.encodeRaw(column,1<<l),ColumnCodec.uncompress(LodCacheCodec.prepare(stored,1<<l,true,1).levels().get(l))),"height/AIR/light/opacity boundary");
            byte[] broken=stored.clone();broken[17]^=1;
            try{LodCacheCodec.prepare(broken,4,true,1);throw new AssertionError("inconsistent header accepted");}catch(IllegalArgumentException expected){}
        }
        var thread=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();long id=Thread.currentThread().threadId();
        var results=new LinkedHashMap<String,Object>();results.put("columns",columns.size());results.put("old_bytes",oldEntries.stream().mapToLong(a->a.length).sum());results.put("new_bytes",newEntries.stream().mapToLong(a->a.length).sum());
        var timings=new ArrayList<Map<String,Object>>();long checksum=0;
        for(int round=0;round<8;round++)for(int op=0;op<7;op++)for(int step=0;step<2;step++){
            boolean layered=(step^(round&1))!=0;long time=System.nanoTime(),cpu=thread.getCurrentThreadCpuTime(),allocated=thread.getThreadAllocatedBytes(id);
            for(int i=0;i<columns.size();i++){
                if(op==6)checksum+=LodCacheCodec.decode((layered?newEntries:oldEntries).get(i),31).sections().length;
                else if(op==5)checksum+=(layered?LodCacheCodec.encode(columns.get(i)):LodDatabase.pack(ColumnCodec.encode(columns.get(i),31))).length;
                else checksum+=LodCacheCodec.prepare((layered?newEntries:oldEntries).get(i),1<<op,true,1).levels().get(op).bytes().length;
            }
            if(round>=2)timings.add(Map.of("round",round,"operation",op==6?"full_decode":op==5?"store":"L"+op,"layered",layered,"wall_ns",System.nanoTime()-time,"cpu_ns",thread.getCurrentThreadCpuTime()-cpu,"allocated_bytes",thread.getThreadAllocatedBytes(id)-allocated));
        }
        results.put("timings",timings);results.put("checksum",checksum);
        Files.writeString(LodBenchmark.OUTPUT.resolve("cache-codec.json"),new GsonBuilder().setPrettyPrinting().create().toJson(results));
        String migrate=System.getProperty("voxyDistant.layeredCacheOutput");
        if(migrate!=null){
            var output=Path.of(migrate);Files.createDirectories(output);
            try(var options=new Options();var source=RocksDB.openReadOnly(options,path);var target=new LodDatabase(output.resolve("new"),64L<<20);var beforeDb=new LodDatabase(output.resolve("old"),64L<<20);var it=source.newIterator()){
                long count=0,before=0,after=0,started=System.nanoTime();
                for(it.seekToFirst();it.isValid();it.next()){
                    if(it.key()[0]!=1){target.put(it.key(),it.value());beforeDb.put(it.key(),it.value());continue;}
                    byte[] stored=it.value();var column=ColumnCodec.decode(LodDatabase.unpack(stored));byte[] encoded=LodCacheCodec.encode(column);
                    target.storeColumn(it.key(),encoded,column.version(),31);beforeDb.storeColumn(it.key(),stored,column.version(),31);before+=stored.length;after+=encoded.length;count++;
                    if(count%32768==0)System.out.println("LAYERED_CACHE_COLUMNS "+count);
                }
                it.status();target.sync();beforeDb.sync();
                Files.writeString(LodBenchmark.OUTPUT.resolve("cache-conversion.json"),"{\"columns\":"+count+",\"old_bytes\":"+before+",\"new_bytes\":"+after+",\"seconds\":"+(System.nanoTime()-started)/1e9+"}");
            }
            try(var options=new Options();var old=RocksDB.open(options,output.resolve("old").toString());var current=RocksDB.open(options,output.resolve("new").toString())){old.compactRange();current.compactRange();}
            long oldDisk,newDisk;
            try(var files=Files.walk(output.resolve("old"))){oldDisk=files.filter(Files::isRegularFile).mapToLong(p->{try{return Files.size(p);}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}}).sum();}
            try(var files=Files.walk(output.resolve("new"))){newDisk=files.filter(Files::isRegularFile).mapToLong(p->{try{return Files.size(p);}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}}).sum();}
            Files.writeString(LodBenchmark.OUTPUT.resolve("cache-disk.json"),"{\"old_disk_bytes\":"+oldDisk+",\"new_disk_bytes\":"+newDisk+"}");
        }
    }
}
