package dev.voxydistant.smoke;

import dev.voxydistant.data.*;
import dev.voxydistant.generation.ChunkSnapshot;
import dev.voxydistant.server.RemoteServer;
import net.minecraft.nbt.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.thread.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import java.util.*;
import java.util.concurrent.*;

/** Exercise the real vanilla pending-save queue and the production terrain refresh. */
final class SavedChunkReadCheck {
    private final MinecraftServer server;
    private final Object service;
    private final ChunkPos pos=new ChunkPos(-10016,-10016);
    private final CountDownLatch release=new CountDownLatch(1);
    private final CompletableFuture<Void> marker=new CompletableFuture<>();
    private Object work;
    private int ticks;
    private int phase;
    private long beforeMemory;
    private int beforeGeneration, beforeBackground;
    SavedChunkReadCheck(MinecraftServer server,Object service){this.server=server;this.service=service;}
    private static java.lang.reflect.Field field(Object object,String name)throws Exception{
        for(Class<?> c=object.getClass();c!=null;c=c.getSuperclass())try{var f=c.getDeclaredField(name);f.setAccessible(true);return f;}catch(NoSuchFieldException ignored){}
        throw new NoSuchFieldException(name);
    }
    private static Object get(Object object,String name)throws Exception{return field(object,name).get(object);}
    private static void set(Object object,String name,Object value)throws Exception{field(object,name).set(object,value);}
    private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    private CompoundTag chunk(String block){
        var tag=new CompoundTag();tag.putString("Status","minecraft:full");tag.putInt("xPos",pos.x);tag.putInt("zPos",pos.z);
        var section=new CompoundTag();section.putByte("Y",(byte)server.overworld().getMinSection());
        var states=new CompoundTag();var palette=new ListTag();var state=new CompoundTag();state.putString("Name",block);palette.add(state);states.put("palette",palette);section.put("block_states",states);
        var biomes=new CompoundTag();var names=new ListTag();names.add(StringTag.valueOf("minecraft:plains"));biomes.put("palette",names);section.put("biomes",biomes);
        var sections=new ListTag();sections.add(section);tag.put("sections",sections);return tag;
    }
    @SuppressWarnings("unchecked") private void beginRead(net.minecraft.server.level.ServerLevel level,long revision)throws Exception{
        var key=new RemoteServer.Key(level.dimension(),pos.x,pos.z);
        var type=Class.forName("dev.voxydistant.server.RemoteServer$Work");var ctor=type.getDeclaredConstructor(RemoteServer.Key.class,long.class);ctor.setAccessible(true);
        long bytes=level.getSectionsCount()*ChunkSnapshot.RESERVED_BYTES;work=ctor.newInstance(key,bytes);
        set(work,"stage",1);set(work,"generationSlot",true);set(work,"backgroundKind",3);set(work,"version",revision);
        var snapshots=(List<ChunkSnapshot>)get(work,"snapshots");
        snapshots.add(new ChunkSnapshot(pos.x,level.getMinSection()-1,pos.z,null,null,null,null));
        ((Map<Object,Object>)get(service,"work")).put(key,work);
        set(service,"memory",beforeMemory+bytes);set(service,"generationActive",beforeGeneration+1);set(service,"backgroundActive",beforeBackground+1);
        var submit=RemoteServer.class.getDeclaredMethod("submitSavedChunk",type,net.minecraft.server.level.ServerLevel.class);submit.setAccessible(true);submit.invoke(service,work,level);
        check(snapshots.isEmpty(),"saved read must discard earlier live sections");
    }
    @SuppressWarnings("unchecked") boolean tick()throws Exception{
        var level=server.overworld();var map=level.getChunkSource().chunkMap;
        var key=new RemoteServer.Key(level.dimension(),pos.x,pos.z);
        if(ticks++==0){
            dev.voxydistant.config.DistantConfig.SERVER_THREADS.set(1);
            map.write(pos,chunk("minecraft:gold_block"));map.flushWorker();
            Object io=get(map,"worker");var mailbox=(ProcessorMailbox<StrictQueue.IntRunnable>)get(io,"mailbox");
            var entered=new CountDownLatch(1);
            mailbox.tell(new StrictQueue.IntRunnable(0,()->{entered.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new AssertionError("IO gate timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new RuntimeException(e);}}));
            check(entered.await(5,TimeUnit.SECONDS),"IO gate entered");
            map.write(pos,chunk("minecraft:diamond_block"));
            beforeMemory=(long)get(service,"memory");beforeGeneration=(int)get(service,"generationActive");beforeBackground=(int)get(service,"backgroundActive");
            beginRead(level,123);
            ((ThreadPoolExecutor)get(service,"workers")).execute(()->marker.complete(null));
            return false;
        }
        if(ticks==4){
            try{
                check(marker.isDone(),"IO wait must not occupy conversion worker");
                check(get(work,"savedRead")!=null&&!((CompletableFuture<?>)get(work,"savedRead")).isDone(),"read remains pending behind IO gate");
                ((Map<RemoteServer.Key,Long>)get(service,"versions")).put(key,124L);
            }
            finally{release.countDown();}
        }
        if(ticks<=4)return false;
        if(((Map<?,?>)get(service,"work")).containsValue(work))return false;
        check((long)get(service,"memory")==beforeMemory,"NBT and snapshot reservations released");
        check((int)get(service,"generationActive")==beforeGeneration&&(int)get(service,"backgroundActive")==beforeBackground,"both work slots released");
        byte[] bytes=((LodDatabase)get(service,"database")).get(LodDatabase.key(level.dimension().location().toString(),pos.toLong(),1));
        if(phase++==0){
            check(bytes==null,"a revision change during IO must finish without storing");
            var pending=(it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<?>)get(map,"pendingUnloads");
            pending.put(pos.toLong(),null);
            try{beginRead(level,124);check(get(work,"savedRead")==null,"a pending unload must prevent disk read");}
            finally{pending.remove(pos.toLong());}
            beginRead(level,124);RemoteServer.chunkSaveHandoff(level,pos.toLong());
            return false;
        }
        if(phase==2){
            check(bytes==null,"a save handoff during IO must finish without storing");
            beginRead(level,124);return false;
        }
        check(bytes!=null,"current saved read stored successfully");
        var column=ColumnCodec.decode(LodDatabase.unpack(bytes));
        check(column.states().get(LodColumn.state(column.sections()[0][0][0])).is(Blocks.DIAMOND_BLOCK),"latest pending NBT must replace old disk gold");
        check(column.version()==124&&column.minY()==level.getMinSection()&&column.sections().length==level.getSectionsCount(),"only complete disk sections at the current revision");
        check(level.getChunkSource().getChunkNow(pos.x,pos.z)==null,"read never loads chunk");
        System.out.println("SAVED_CHUNK_READ_PASS pending-save visibility, idle conversion worker, unloaded chunk, snapshot reset, stale read retry, memory release");return true;
    }
}
