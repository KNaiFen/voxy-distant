package dev.voxydistant.generation;

import dev.voxydistant.movement.RequestShape;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.lang.invoke.MethodHandles;
import java.util.*;
import net.minecraft.world.level.ChunkPos;

/** Time only selection of the same 256 candidates; setup and coverage are excluded. */
public final class LocalDiscoveryCpuCheck {
    public static void main(String[] args)throws Exception {
        boolean batch=Boolean.parseBoolean(args[0]);int runs=500;
        Method take=LocalDiscovery.class.getDeclaredMethod(batch?"take":"poll",batch?new Class[]{int.class}:new Class[]{});take.setAccessible(true);
        var handle=MethodHandles.lookup().unreflect(take);
        var cpu=ManagementFactory.getThreadMXBean();cpu.setThreadCpuTimeEnabled(true);long ns=0,wall=0,checksum=0;
        for(int run=-100;run<runs;run++){
            var discovery=new LocalDiscovery();var shape=new RequestShape(-7,3,-4,5,.8,.6,.7,32,2048);discovery.move(shape,2);
            // Fill the identical candidate set without the planner's wall-clock
            // budget changing which region gets visited first during setup.
            var regionsField=LocalDiscovery.class.getDeclaredField("regions");regionsField.setAccessible(true);
            var regions=(Map<Long,?>)regionsField.get(discovery);
            int count=0;
            for(int z=-28;z<=34&&count<256;z++)for(int x=-38;x<=24&&count<256;x++)if(discovery.contains(x,z)){
                var region=regions.get(ChunkPos.asLong(x>>5,z>>5));
                var candidatesField=region.getClass().getDeclaredField("candidates");candidatesField.setAccessible(true);
                ((BitSet)candidatesField.get(region)).set((x&31)|((z&31)<<5));
                var update=region.getClass().getDeclaredField("update");update.setAccessible(true);update.setBoolean(region,false);count++;
            }
            long at=cpu.getCurrentThreadCpuTime(),clock=System.nanoTime();
            List<ChunkPos> selected;
            try {
                if(batch)selected=(List<ChunkPos>)handle.invoke(discovery,256);
                else{selected=new ArrayList<>();ChunkPos pos;while((pos=(ChunkPos)handle.invoke(discovery))!=null)selected.add(pos);}
            }catch(Throwable e){throw new AssertionError(e);}
            if(run>=0){ns+=cpu.getCurrentThreadCpuTime()-at;wall+=System.nanoTime()-clock;}
            if(selected.size()!=256||discovery.candidateCount()!=0)throw new AssertionError("Candidate loss");
            for(int i=0;i<selected.size();i++){var p=selected.get(i);if(i>0){var previous=selected.get(i-1);if(shape.compare(previous.x,previous.z,p.x,p.z)>0)throw new AssertionError("Priority order");}if(run>=0)checksum=checksum*31+p.toLong();}
        }
        System.out.printf(Locale.ROOT,"LOCAL_SELECTION batch=%s runs=%d candidates=256 cpu_ms=%.3f wall_ms=%.3f order=%d%n",batch,runs,ns/1e6,wall/1e6,checksum);
    }
}
