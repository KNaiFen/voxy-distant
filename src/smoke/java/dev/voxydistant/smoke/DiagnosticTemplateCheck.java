package dev.voxydistant.smoke;

import java.lang.management.ManagementFactory;
import java.util.*;
import java.nio.file.*;
import dev.voxydistant.DiagnosticLog;
import com.google.gson.Gson;

/** The same Log4j sink, alternating callers, including its bounded-queue pressure. */
public final class DiagnosticTemplateCheck {
    public static void run()throws Exception{
        var thread=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();long id=Thread.currentThread().threadId();
        var result=new ArrayList<Map<String,Object>>();
        var templates=List.of("BENCH column epoch={} transfer={} x={} z={} request_id={} level={} version={} latest={} raw_bytes={} applied={}",
                "BENCH cache dimension={} x={} z={} request_ids={} result={} stored_bytes={} version={} latest={} read_ms={} decode_ms={} work_ms={}");
        Object[][] values={{1,2,-12,33,42,2,99,99,600,true},{"minecraft:overworld",-12,33,List.of(42),"hit",10000,99,99,.5,.1,1.2}};
        for(int round=0;round<8;round++)for(int step=0;step<2;step++){
            boolean current=(step^(round&1))!=0;
            var async=(org.apache.logging.log4j.core.appender.AsyncAppender)((org.apache.logging.log4j.core.LoggerContext)org.apache.logging.log4j.LogManager.getContext(false)).getConfiguration().getAppender("VoxyDiagnosticAsync");
            if(async!=null){while(async.getQueueRemainingCapacity()!=2048)Thread.sleep(1);Thread.sleep(50);}
            long allocated=thread.getThreadAllocatedBytes(id),cpu=thread.getCurrentThreadCpuTime(),time=System.nanoTime();
            for(int i=0;i<12000;i++){int n=i&1;if(current)DiagnosticLog.event("diagnostics",templates.get(n),values[n]);else ReferenceDiagnosticLog.event("diagnostics",templates.get(n),values[n]);}
            result.add(Map.of("round",round,"current",current,"events",12000,"wall_ns",System.nanoTime()-time,"cpu_ns",thread.getCurrentThreadCpuTime()-cpu,"allocated_bytes",thread.getThreadAllocatedBytes(id)-allocated));
        }
        Files.writeString(LodBenchmark.OUTPUT.resolve("diagnostic-template.json"),new Gson().toJson(result));
    }
}
