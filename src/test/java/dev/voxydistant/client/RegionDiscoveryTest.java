package dev.voxydistant.client;

import me.cortex.voxy.common.world.remote.CoverageStore;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.config.DistanceBands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RegionDiscoveryTest {
    @Test void plotMaskStaysExcludedFromSummaryAndDoesNotChangeSharedFull()throws Exception{
        var bands=DistanceBands.parse(List.of("96:2"));
        long plot=RegionDiscovery.key(5,7),normal=RegionDiscovery.key(37,7);
        int slot=5+(7<<5),word=slot>>6;
        long bit=1L<<slot;
        var filtered=new RegionDiscovery(bands,(x,z)->RegionDiscovery.key(x,z)==plot);
        filtered.move(31,15,96);
        var region=filtered.regions.get(RegionDiscovery.key(0,0));
        var neighbor=filtered.regions.get(RegionDiscovery.key(1,0));
        var unfiltered=new RegionDiscovery(bands,SableBridge.NO_PLOTS);
        unfiltered.move(31,15,96);
        var full=unfiltered.regions.get(RegionDiscovery.key(0,0)).targets;
        assertNotSame(full,region.targets);
        assertSame(full,neighbor.targets,"the unmodified neighbor still uses the shared FULL mask");
        assertEquals(-1L,full[2][word]);
        assertEquals(-1L&~bit,region.targets[2][word]);

        var constructor=CoverageStore.Directory.class.getDeclaredConstructor(int.class,int.class);
        constructor.setAccessible(true);
        long[] versions=new long[1024];java.util.Arrays.fill(versions,7);
        byte[] masks=new byte[1024];java.util.Arrays.fill(masks,(byte)(1<<2));masks[slot]=0;
        for(var r:List.of(region,neighbor)){
            var directory=constructor.newInstance(0,1);
            java.util.Arrays.fill(directory.levels,(byte)2);
            System.arraycopy(versions,0,directory.versions,0,versions.length);
            filtered.local(r,directory);
            filtered.summary(r,versions,masks);
        }
        filtered.updated(plot,new CoverageStore.Stamp(0,5));
        assertEquals(0,region.needs[word]&bit);
        assertEquals(7,region.local.versions[slot]);
        assertEquals(normal,filtered.poll());
        assertNull(filtered.poll());
    }

    @Test void responseDuringPendingMoveCannotLoseRefinementOnReturn()throws Exception{
        var bands=DistanceBands.parse(List.of("8:0","16:1","128:2"));
        var scan=new RegionDiscovery(bands);
        var near=dev.voxydistant.movement.RequestShape.circle(0,0,128);
        var away=dev.voxydistant.movement.RequestShape.circle(20,0,128);
        long position=RegionDiscovery.key(-14,5);
        var constructor=CoverageStore.Directory.class.getDeclaredConstructor(int.class,int.class);constructor.setAccessible(true);
        scan.move(near);
        var region=scan.regions.get(RegionDiscovery.key(-1,0));
        scan.applyMasks(region,near,scan.buildMasks(region,near));
        var directory=constructor.newInstance(-4,20);java.util.Arrays.fill(directory.levels,(byte)2);
        scan.local(region,directory);
        scan.move(away);
        assertTrue(region.maskPending);
        scan.updated(position,new CoverageStore.Stamp(1,2));
        scan.move(near);
        if(region.maskPending)scan.applyMasks(region,near,scan.buildMasks(region,near));
        int slot=((-14)&31)|(5<<5);
        assertTrue((region.needs[slot>>6]&(1L<<slot))!=0,"coarse reply during an unapplied move must remain eligible after returning");
    }
    @Test void scanlineMasksMatchReferenceAcrossMovement(){
        var random=new java.util.Random(991);
        for(var values:List.of(List.of("32:0","64:1","96:2"),List.of("16:0","32:1","64:2"),List.of("8:0","16:1","24:2"),List.of("8:0","24:0","64:3"),List.of("64:4"))){
            var bands=DistanceBands.parse(values);var scan=new RegionDiscovery(bands);
            for(int step=-11;step<80;step++){
                dev.voxydistant.movement.RequestShape shape;
                if(step==-11)shape=new dev.voxydistant.movement.RequestShape(0,0,-Math.sqrt(.5)*7.5,Math.sqrt(.5)*7.5,-Math.sqrt(.5),Math.sqrt(.5),1,24,24);
                else if(step==-10)shape=new dev.voxydistant.movement.RequestShape(0,0,0,0,-0.7071067811865475,0.7071067811865475,0,24,24);
                else if(step<-8)shape=dev.voxydistant.movement.RequestShape.circle(step+3,3,256);
                else if(step<0){double angle=(step+8)*Math.PI/4;shape=new dev.voxydistant.movement.RequestShape(-3,-9,-2,-8,Math.cos(angle),Math.sin(angle),1,96,128).precision(step%2==0?1:.5);}
                else{double angle=random.nextDouble()*2*Math.PI;int px=random.nextInt(160)-80,pz=random.nextInt(160)-80;
                    shape=new dev.voxydistant.movement.RequestShape(px,pz,px+random.nextDouble()*4-2,pz+random.nextDouble()*4-2,Math.cos(angle),Math.sin(angle),random.nextDouble(),step==0?0:16+random.nextInt(64),96).precision(step%8==0?0:.25+random.nextDouble()*.75);}
                scan.move(shape);for(var r:scan.regions.values())if(r.maskPending)scan.applyMasks(r,shape,scan.buildMasks(r,shape));
                for(int z=shape.minZ()-1;z<=shape.maxZ()+1;z++)for(int x=shape.minX()-1;x<=shape.maxX()+1;x++){
                    var r=scan.regions.get(RegionDiscovery.key(x>>5,z>>5));int slot=(x&31)|((z&31)<<5),actual=0;
                    if(r!=null)for(int level=0;level<5;level++)if((r.targets[level][slot>>6]&(1L<<slot))!=0)actual|=1<<level;
                    assertEquals(shape.contains(x,z)?1<<shape.desired(bands,x,z):0,actual,"bands="+values+" step="+step+" x="+x+" z="+z);
                }
            }
        }
    }
    @Test void requestOrderMatchesReferenceAcrossMovementAndUpdates()throws Exception{
        var bands=DistanceBands.parse(List.of("4:0","16:1","32:2"));
        var constructor=CoverageStore.Directory.class.getDeclaredConstructor(int.class,int.class);constructor.setAccessible(true);
        var random=new java.util.Random(1199);
        for(boolean updates:new boolean[]{false,true}){
            var scan=new RegionDiscovery(bands);
            for(int step=0;step<12;step++){
                if(!updates)scan.reset();
                double angle=step*Math.PI/6;var shape=updates
                        ?new dev.voxydistant.movement.RequestShape(step-6,-3,step-5.3125,-2.5,Math.cos(angle),Math.sin(angle),.75,32,64)
                        :new dev.voxydistant.movement.RequestShape(-3,-9,-2.3125,-8.6875,Math.cos(angle),Math.sin(angle),.75,32,64);
                scan.move(shape);for(var r:scan.regions.values()){if(r.maskPending)scan.applyMasks(r,shape,scan.buildMasks(r,shape));if(r.prepare)scan.local(r,constructor.newInstance(-4,20));}
                if(updates){
                    for(int change=0;change<32;change++){
                        int x=random.nextInt(80)-40,z=random.nextInt(80)-40;long p=RegionDiscovery.key(x,z);
                        scan.updated(p,new CoverageStore.Stamp(step+1,random.nextInt(6)));if(change%4==0)scan.dirty(p);
                    }
                    for(var r:scan.regions.values()){
                        int near=0,total=0;for(int word=0;word<16;word++){total+=Long.bitCount(r.needs[word]);near+=Long.bitCount(r.needs[word]&r.urgent[word]);}
                        assertEquals(total,r.needed);assertEquals(near,r.nearNeeded);
                        long[] versions=r.local.versions.clone();byte[] masks=new byte[1024];java.util.Arrays.fill(masks,(byte)31);versions[17]++;
                        scan.summary(r,versions,masks);
                    }
                }
                java.util.Comparator<Long> comparator=(a,b)->shape.compare(RegionDiscovery.x(a),RegionDiscovery.z(a),RegionDiscovery.x(b),RegionDiscovery.z(b));
                var regionOrder=new java.util.ArrayList<>(scan.regions.values());
                regionOrder.sort(java.util.Comparator.comparingDouble(r->shape.minimumScore(r.x*32,r.z*32,r.x*32+31,r.z*32+31)));
                var ranks=new java.util.HashMap<Long,Integer>();for(int i=0;i<regionOrder.size();i++){var r=regionOrder.get(i);ranks.put(RegionDiscovery.key(r.x,r.z),i);}
                java.util.Comparator<Long> farComparator=(a,b)->{int rank=Integer.compare(ranks.get(RegionDiscovery.key(RegionDiscovery.x(a)>>5,RegionDiscovery.z(a)>>5)),ranks.get(RegionDiscovery.key(RegionDiscovery.x(b)>>5,RegionDiscovery.z(b)>>5)));return rank!=0?rank:comparator.compare(a,b);};
                var near=new java.util.TreeSet<Long>(comparator);var far=new java.util.TreeSet<Long>(farComparator);
                if(updates){for(var r:scan.regions.values())for(int word=0;word<16;word++)for(long bits=r.needs[word];bits!=0;bits&=bits-1){int slot=word*64+Long.numberOfTrailingZeros(bits);long p=RegionDiscovery.key(r.x*32+(slot&31),r.z*32+(slot>>5));((r.urgent[word]&(1L<<slot))!=0?near:far).add(p);}}
                else for(int z=shape.minZ();z<=shape.maxZ();z++)for(int x=shape.minX();x<=shape.maxX();x++)if(shape.contains(x,z))(shape.desired(bands,x,z)==0?near:far).add(RegionDiscovery.key(x,z));
                for(int i=0;i<(updates?64:512);i++){var queue=(i&3)==3?far:near;if(queue.isEmpty())queue=(i&3)==3?near:far;assertEquals(queue.pollFirst(),scan.poll(),"updates="+updates+" step="+step+" request="+i);}
            }
        }
    }
    @Test void radius1024VisitsEveryColumnOnceAndFinishesEachFarRegion()throws Exception{
        var bands=DistanceBands.parse(List.of("32:0","64:1","96:2"));var scan=new RegionDiscovery(bands);
        var shape=dev.voxydistant.movement.RequestShape.circle(0,0,1024);scan.move(shape);
        var constructor=CoverageStore.Directory.class.getDeclaredConstructor(int.class,int.class);constructor.setAccessible(true);
        for(var r:scan.regions.values()){if(r.maskPending)scan.applyMasks(r,shape,scan.buildMasks(r,shape));scan.local(r,constructor.newInstance(-4,32));}
        var seen=new java.util.BitSet(2049*2049);var completed=new java.util.HashSet<Long>();Long previous=null;int count=0;
        for(Long p;(p=scan.poll())!=null;count++){
            int x=RegionDiscovery.x(p),z=RegionDiscovery.z(p);assertTrue(shape.contains(x,z));
            int index=(z+1024)*2049+x+1024;assertFalse(seen.get(index),"duplicate column");seen.set(index);
            if(shape.desired(bands,x,z)!=0){
                long region=RegionDiscovery.key(x>>5,z>>5);
                if(previous!=null&&previous!=region){completed.add(previous);assertFalse(completed.contains(region),"far work returned to a completed region");}
                previous=region;
            }
        }
        int expected=0;for(int z=-1024;z<=1024;z++)for(int x=-1024;x<=1024;x++)if(shape.contains(x,z))expected++;
        assertEquals(3294097,expected);assertEquals(expected,count);assertEquals(expected,seen.cardinality());
    }
    @TempDir Path path;
    @Test void movementDoesNotRecheckInteriorOrIdle(){
        var bands=DistanceBands.parse(List.of("32:0","64:1","96:2"));
        var scan=new RegionDiscovery(bands);var cache=new CoverageStore(path.resolve("coverage.bin"));cache.remote(0,1,256);
        scan.move(-7,3,256);
        for(var r:scan.regions.values())scan.local(r,cache.directory(r.x,r.z,false));
        long checks=scan.checks;scan.move(-6,3,256);
        assertTrue(scan.checks-checks<100000,"one chunk move must not recheck the full disk");
        long idle=scan.checks;for(int i=0;i<10;i++)scan.busy();assertEquals(idle,scan.checks);
        cache.closeUnconfirmed();
    }
    @Test void quotaAndRevisionRefreshSurviveMovement(){
        var bands=DistanceBands.parse(List.of("32:0","64:1","96:2"));
        var scan=new RegionDiscovery(bands);var cache=new CoverageStore(path.resolve("quota.bin"));cache.remote(0,1,256);scan.move(0,0,128);
        for(var r:scan.regions.values())scan.local(r,cache.directory(r.x,r.z,false));
        int near=0,far=0;for(int i=0;i<64;i++){long p=scan.poll();if(bands.select(RegionDiscovery.x(p),RegionDiscovery.z(p),0,0)==0)near++;else far++;}
        assertEquals(48,near);assertEquals(16,far);
        for(var r:scan.regions.values()){java.util.Arrays.fill(r.urgent,0);r.nearNeeded=0;r.orderedFor=null;}
        for(int i=0;i<64;i++)assertNotNull(scan.poll(),"far queue borrows all empty near quota");
        for(var r:scan.regions.values()){System.arraycopy(r.needs,0,r.urgent,0,16);r.nearNeeded=r.needed;r.orderedFor=null;}
        for(int i=0;i<64;i++)assertNotNull(scan.poll(),"near queue borrows all empty far quota");
        var region=scan.regions.get(RegionDiscovery.key(1,0));long pos=RegionDiscovery.key(40,0);scan.updated(pos,new CoverageStore.Stamp(10,1));
        long[] versions=new long[1024];byte[] masks=new byte[1024];java.util.Arrays.fill(versions,11);java.util.Arrays.fill(masks,(byte)31);
        scan.summary(region,versions,masks);assertTrue((region.needs[0]&256)!=0);
        scan.move(1,0,128);assertTrue((region.needs[0]&256)!=0,"movement cannot erase stale-version demand");
        scan.updated(pos,new CoverageStore.Stamp(11,0));assertFalse((region.needs[0]&256)!=0);
        scan.reset();scan.summary(region,versions,masks);assertTrue(scan.regions.isEmpty());
        cache.closeUnconfirmed();
    }
}
