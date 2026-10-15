package dev.voxydistant.smoke;

import com.google.gson.JsonObject;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.io.*;
import java.util.concurrent.atomic.LongAdder;

/** Opt-in process and wire counters, independent of production debug logging. */
public final class PerformanceProbe {
    public static final LongAdder revisions=new LongAdder(),hellos=new LongAdder(),dirty=new LongAdder(),fullChunks=new LongAdder();
    public static JsonObject sample(){
        var value=new JsonObject();value.addProperty("epoch_ms",System.currentTimeMillis());value.addProperty("nano_time",System.nanoTime());
        value.addProperty("cpu_ns",((com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime());
        value.addProperty("heap_bytes",ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
        var threads=ManagementFactory.getThreadMXBean();
        var byThread=new JsonObject();
        for(long id:threads.getAllThreadIds()){var info=threads.getThreadInfo(id);if(info!=null)byThread.addProperty(id+":"+info.getThreadName(),threads.getThreadCpuTime(id));}
        value.add("threads",byThread);
        long count=0,millis=0;for(var gc:ManagementFactory.getGarbageCollectorMXBeans()){count+=gc.getCollectionCount();millis+=gc.getCollectionTime();}
        value.addProperty("gc_count",count);value.addProperty("gc_ms",millis);value.addProperty("revisions",revisions.sum());value.addProperty("hellos",hellos.sum());value.addProperty("dirty",dirty.sum());value.addProperty("full_chunks",fullChunks.sum());return value;
    }
    public static void write(String id){try{Files.writeString(LodBenchmark.OUTPUT.resolve("probe-"+id+".json"),sample().toString());}catch(IOException e){throw new UncheckedIOException(e);}}
}
