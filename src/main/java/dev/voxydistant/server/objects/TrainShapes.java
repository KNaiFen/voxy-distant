package dev.voxydistant.server.objects;

import dev.voxydistant.compat.create.CreateSources;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.TrainShapeCodec;
import dev.voxydistant.objects.create.CarriageData;
import java.util.*;
import java.util.concurrent.*;

/** One encoder, at most two submitted jobs; all state and demand accounting belong to the server thread. */
final class TrainShapes implements AutoCloseable {
    private static final org.slf4j.Logger LOG=com.mojang.logging.LogUtils.getLogger();
    record Key(CarriageData.CarriageKey carriage, int version) {}
    static final class Entry {
        final CarriageData.Shape shape;
        Future<ColumnCodec.Encoded> future;
        ColumnCodec.Encoded encoded;
        boolean rejected;
        long lastDemand;
        Entry(CarriageData.Shape shape) { this.shape=shape; }
    }
    // Encode buffer + copied raw bytes + compression output can coexist in the worker.
    private static final long LIMIT=64L*1024*1024, RESERVATION=3L*TrainShapeCodec.RAW_LIMIT+1024*1024;
    private static final ThreadPoolExecutor WORKER=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(1),
            runnable -> {var thread=new Thread(runnable,"Voxy Train Shapes");thread.setDaemon(true);thread.setPriority(Thread.MIN_PRIORITY);return thread;},new ThreadPoolExecutor.AbortPolicy());
    private static final List<Future<ColumnCodec.Encoded>> RETIRED=new ArrayList<>(2);
    private static long retiredReserved;
    private final Map<Key,Entry> entries=new LinkedHashMap<>();
    private Set<Key> demands=Set.of();
    private long reserved;
    private int pending;
    private static void drainRetired() {
        for(var iterator=RETIRED.iterator();iterator.hasNext();){
            var future=iterator.next();if(!future.isDone())continue;
            iterator.remove();retiredReserved-=RESERVATION;
            result(future,"retired");
        }
    }
    private static ColumnCodec.Encoded result(Future<ColumnCodec.Encoded> future,Object key){
        try{return future.get();}
        catch(InterruptedException error){Thread.currentThread().interrupt();throw new IllegalStateException(error);}
        catch(CancellationException error){LOG.warn("Train shape encoding cancelled: {}",key);}
        catch(ExecutionException error){
            var cause=error.getCause();
            if(cause instanceof TrainShapeCodec.LimitException)LOG.warn("Train shape exceeds encoding limit: {}",key);
            else LOG.warn("Train shape encoding failed: {}",key,cause);
        }
        return null;
    }
    void tick(Set<Key> wanted,long tick) {
        drainRetired();
        var released=new HashSet<CarriageData.CarriageKey>();
        for(var key:demands)if(!wanted.contains(key))released.add(key.carriage());
        demands=Set.copyOf(wanted);
        for(var iterator=entries.entrySet().iterator();iterator.hasNext();) {
            var item=iterator.next();var entry=item.getValue();var key=item.getKey();
            if(demands.contains(key))entry.lastDemand=tick;
            if(entry.future!=null&&entry.future.isDone()) {
                var future=entry.future;
                entry.future=null;pending--;reserved-=RESERVATION;
                entry.encoded=result(future,key);entry.rejected=entry.encoded==null;
                if(entry.encoded!=null)reserved+=entry.encoded.bytes().length;
            }
            if(entry.future==null&&((!demands.contains(key)&&tick-entry.lastDemand>=40)
                    ||!entry.rejected&&CreateSources.readyShape(key.carriage(),key.version())!=entry.shape)) {
                if(entry.encoded!=null)reserved-=entry.encoded.bytes().length;
                iterator.remove();released.add(key.carriage());
            }
        }
        for(var key:demands) {
            CreateSources.requestShape(key.carriage(),key.version());
            if(entries.containsKey(key)||pending+RETIRED.size()==2)continue;
            var shape=CreateSources.readyShape(key.carriage(),key.version());if(shape==null)continue;
            if(reserved+retiredReserved+RESERVATION>LIMIT)for(var iterator=entries.entrySet().iterator();iterator.hasNext();){
                var cached=iterator.next();var value=cached.getValue();
                if(demands.contains(cached.getKey())||value.future!=null)continue;
                if(value.encoded!=null)reserved-=value.encoded.bytes().length;
                iterator.remove();released.add(cached.getKey().carriage());
                if(reserved+retiredReserved+RESERVATION<=LIMIT)break;
            }
            if(reserved+retiredReserved+RESERVATION>LIMIT)continue;
            var entry=new Entry(shape);entry.lastDemand=tick;
            try{entry.future=WORKER.submit(()->TrainShapeCodec.encode(shape));}
            catch(RejectedExecutionException full){break;}
            entries.put(key,entry);pending++;reserved+=RESERVATION;
        }
        for(var key:demands)released.remove(key.carriage());
        for(var key:entries.keySet())released.remove(key.carriage());
        for(var carriage:released)CreateSources.releaseShape(carriage);
    }
    Entry ready(Key key) { var entry=entries.get(key);return entry!=null&&entry.encoded!=null?entry:null; }
    dev.voxydistant.objects.TrainPackets.UnavailableReason unavailable(Key key){
        if(CreateSources.shapeTooLarge(key.carriage(),key.version()))return dev.voxydistant.objects.TrainPackets.UnavailableReason.CAPTURE_LIMIT;
        var entry=entries.get(key);return entry!=null&&entry.rejected?dev.voxydistant.objects.TrainPackets.UnavailableReason.ENCODE_LIMIT:null;
    }
    public void close(){
        drainRetired();
        demands=Set.of();reserved=0;pending=0;
        for(var item:entries.entrySet()){
            var future=item.getValue().future;
            if(future==null)continue;
            if(future.isDone())result(future,item.getKey());
            else{RETIRED.add(future);retiredReserved+=RESERVATION;}
        }
        entries.clear();
    }
    Map<String,Object> diagnostics(){return Map.of("entries",entries.size(),"pending",pending,"reservedBytes",reserved+retiredReserved,"retired",RETIRED.size(),"rejected",entries.values().stream().filter(entry->entry.rejected).count());}
}
