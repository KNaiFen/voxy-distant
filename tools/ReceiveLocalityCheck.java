package dev.voxydistant.client;

import dev.voxydistant.config.DistanceBands;
import dev.voxydistant.movement.RequestShape;
import me.cortex.voxy.common.world.remote.CoverageStore;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Export a bounded portion of the real radius-1024 request order for storage replay. */
public final class ReceiveLocalityCheck {
    public static void main(String[] args)throws Exception {
        var bands=DistanceBands.parse(List.of("32:0","64:1","96:2"));
        var scan=new RegionDiscovery(bands);var shape=RequestShape.circle(0,0,1024);scan.move(shape);
        var constructor=CoverageStore.Directory.class.getDeclaredConstructor(int.class,int.class);constructor.setAccessible(true);
        for(var region:scan.regions.values()){if(region.maskPending)scan.applyMasks(region,shape,scan.buildMasks(region,shape));scan.local(region,constructor.newInstance(-4,32));}
        int inner=Integer.parseInt(args[1]),outer=Integer.parseInt(args[2]),count=0;
        try(var output=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(args[0]))))){
            for(Long p;(p=scan.poll())!=null;){int x=RegionDiscovery.x(p),z=RegionDiscovery.z(p);long distance=(long)x*x+(long)z*z;if(distance>=(long)inner*inner&&distance<(long)outer*outer){output.writeInt(x);output.writeInt(z);count++;}}
        }
        System.out.println("ORDER_EXPORTED inner="+inner+" outer="+outer+" count="+count);
    }
}
