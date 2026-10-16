package dev.voxydistant.server.objects;

import dev.voxydistant.compat.create.CreateSources;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.TrainShapeCodec;
import dev.voxydistant.objects.create.CarriageData;
import java.util.*;
import java.util.concurrent.*;

/** One encoder, at most two submitted jobs; all state and demand accounting belong to the server thread. */
final class TrainShapes implements AutoCloseable {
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
    void tick(Set<Key> wanted,long tick) {
        for(var iterator=RETIRED.iterator();iterator.hasNext();){
            var future=iterator.next();if(!future.isDone())continue;
            try{future.get();}
            catch(InterruptedException error){Thread.currentThread().interrupt();throw new IllegalStateException(error);}
            catch(ExecutionException error){
                if(!(error.getCause() instanceof TrainShapeCodec.LimitException))throw new IllegalStateException("Retired train shape encoding failed",error.getCause());
            }
            iterator.remove();retiredReserved-=RESERVATION;
        }
        var released=new HashSet<CarriageData.CarriageKey>();
        for(var key:demands)if(!wanted.contains(key))released.add(key.carriage());
        demands=Set.copyOf(wanted);
        for(var iterator=entries.entrySet().iterator();iterator.hasNext();) {
            var item=iterator.next();var entry=item.getValue();var key=item.getKey();
            if(demands.contains(key))entry.lastDemand=tick;
            if(entry.future!=null&&entry.future.isDone()) {
                try { entry.encoded=entry.future.get(); }
                catch(InterruptedException error){Thread.currentThread().interrupt();throw new IllegalStateException(error);}
                catch(ExecutionException error){
                    if(error.getCause() instanceof TrainShapeCodec.LimitException)entry.rejected=true;
                    else throw new IllegalStateException("Train shape encoding failed",error.getCause());
                }
                entry.future=null;pending--;reserved-=RESERVATION;if(entry.encoded!=null)reserved+=entry.encoded.bytes().length;
            }
            if(entry.future==null&&((!demands.contains(key)&&tick-entry.lastDemand>=40)||CreateSources.readyShape(key.carriage(),key.version())!=entry.shape)) {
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
            var entry=new Entry(shape);entry.lastDemand=tick;entry.future=WORKER.submit(()->TrainShapeCodec.encode(shape));
            entries.put(key,entry);pending++;reserved+=RESERVATION;
        }
        for(var key:demands)released.remove(key.carriage());
        for(var key:entries.keySet())released.remove(key.carriage());
        for(var carriage:released)CreateSources.releaseShape(carriage);
    }
    Entry ready(Key key) { var entry=entries.get(key);return entry!=null&&entry.future==null&&!entry.rejected?entry:null; }
    dev.voxydistant.objects.TrainPackets.UnavailableReason unavailable(Key key){
        if(CreateSources.shapeTooLarge(key.carriage(),key.version()))return dev.voxydistant.objects.TrainPackets.UnavailableReason.CAPTURE_LIMIT;
        var entry=entries.get(key);return entry!=null&&entry.rejected?dev.voxydistant.objects.TrainPackets.UnavailableReason.ENCODE_LIMIT:null;
    }
    public void close(){
        for(var entry:entries.values())if(entry.future!=null){RETIRED.add(entry.future);retiredReserved+=RESERVATION;}
        entries.clear();demands=Set.of();reserved=0;pending=0;
    }
    Map<String,Object> diagnostics(){return Map.of("entries",entries.size(),"pending",pending,"reservedBytes",reserved+retiredReserved,"retired",RETIRED.size(),"rejected",entries.values().stream().filter(entry->entry.rejected).count());}
}
