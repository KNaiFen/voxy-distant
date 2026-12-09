package dev.voxydistant.generation;

import me.cortex.voxy.common.world.remote.CoverageStore;

import dev.voxydistant.movement.RequestShape;
import net.minecraft.world.level.ChunkPos;
import java.util.*;
import java.util.function.BiPredicate;

/** Owned by the serial background planner; no live world access. */
final class LocalDiscovery {
    private static final class Region {
        final int x,z;BitSet active=new BitSet(1024),todo=new BitSet(1024),candidates=new BitSet(1024),full;boolean update=true;long preparedAt;double minimumScore;
        Region(int x,int z){this.x=x;this.z=z;}
    }
    private static final class RowCursor implements Comparable<RowCursor> {
        final Region region;
        final int baseX,z,row;
        final double splitX;
        int bits,col;
        double score,actual;
        RowCursor(Region region,int row,int bits,double splitX,RequestShape shape){
            this.region=region;this.baseX=region.x*32;this.z=region.z*32+row;this.row=row;this.bits=bits;this.splitX=splitX;
            selectBest(shape);
        }
        boolean advance(RequestShape shape){
            bits&=~(1<<col);
            if(bits==0)return false;
            selectBest(shape);
            return true;
        }
        private void selectBest(RequestShape shape){
            int split=(int)Math.max(0,Math.min(32,Math.floor(splitX)-baseX+1));
            int left=split==32?bits:bits&((1<<split)-1),right=split==32?0:bits&(-1<<split);
            int a=31-Integer.numberOfLeadingZeros(left),b=Integer.numberOfTrailingZeros(right);
            col=left==0?b:right==0?a:shape.compare(baseX+a,z,baseX+b,z)<=0?a:b;
            score=shape.score(baseX+col,z);actual=shape.actualDistance(baseX+col,z);
        }
        int x(){return baseX+col;}
        int slot(){return (row<<5)|col;}
        @Override public int compareTo(RowCursor other){
            int order=Double.compare(score,other.score);
            if(order==0)order=Double.compare(actual,other.actual);
            if(order==0)order=Integer.compare(x(),other.x());
            return order==0?Integer.compare(z,other.z):order;
        }
    }
    private final Map<Long,Region> regions=new LinkedHashMap<>();
    private RequestShape shape;
    private int view;
    private long sequence;
    long checks,boundaryChecks;
    private static long key(int x,int z){return ChunkPos.asLong(x,z);}
    void move(RequestShape next,int nextView){
        shape=next;view=nextView;var active=new HashSet<Long>();
        for(int rz=Math.floorDiv(next.minZ(),32);rz<=Math.floorDiv(next.maxZ(),32);rz++)for(int rx=Math.floorDiv(next.minX(),32);rx<=Math.floorDiv(next.maxX(),32);rx++){
            if(next.relation(rx*32,rz*32,rx*32+31,rz*32+31)<0)continue;
            long key=key(rx,rz);active.add(key);var region=regions.computeIfAbsent(key,k->new Region(rxFor(k),rzFor(k)));
            int x=rx*32,z=rz*32;boolean outside=x+31<next.playerX()-view||x>next.playerX()+view||z+31<next.playerZ()-view||z>next.playerZ()+view;
            region.update=!(region.active.cardinality()==1024&&outside&&next.relation(x,z,x+31,z+31)==1);
        }
        regions.keySet().retainAll(active);
    }
    private static int rxFor(long key){return ChunkPos.getX(key);}
    private static int rzFor(long key){return ChunkPos.getZ(key);}
    boolean contains(int x,int z){return shape!=null&&shape.contains(x,z)&&Math.max(Math.abs((long)x-shape.playerX()),Math.abs((long)z-shape.playerZ()))>view;}
    void coverage(int rx,int rz,me.cortex.voxy.common.world.remote.CoverageStore.Directory directory){
        var region=regions.get(key(rx,rz));if(region==null)return;
        region.full=new BitSet(1024);
        for(int i=0;i<1024;i++)if(directory.levels[i]==0)region.full.set(i);
        region.todo.andNot(region.full);region.candidates.andNot(region.full);
    }
    void step(int budget,int capacity,BiPredicate<Integer,Integer> prepare,BiPredicate<Integer,Integer> missing){
        long deadline=System.nanoTime()+2_000_000L;int count=candidateCount();
        var ordered=new ArrayList<>(regions.values());
        for(var r:ordered)r.minimumScore=shape.minimumScore(r.x*32,r.z*32,r.x*32+31,r.z*32+31);
        ordered.sort(Comparator.comparingLong((Region r)->r.preparedAt).thenComparingDouble(r->r.minimumScore));
        for(var region:ordered){
            if(region.update){
                var mask=new BitSet(1024);int x=region.x*32,z=region.z*32;
                int relation=shape.relation(x,z,x+31,z+31);
                boolean outsideVanilla=x+31<shape.playerX()-view||x>shape.playerX()+view||z+31<shape.playerZ()-view||z>shape.playerZ()+view;
                if(relation==1&&outsideVanilla)mask.set(0,1024);
                else for(int i=0;i<1024;i++){boundaryChecks++;if(contains(x+(i&31),z+(i>>5)))mask.set(i);}
                var added=(BitSet)mask.clone();added.andNot(region.active);region.todo.and(mask);region.todo.or(added);region.candidates.and(mask);region.active=mask;region.update=false;region.preparedAt=++sequence;
                // Re-entered columns may have finished generating since the previous directory read.
                if(!added.isEmpty())region.full=null;
                if(region.full!=null)region.todo.andNot(region.full);
                if(System.nanoTime()>=deadline)return;
            }
            if(region.todo.isEmpty())continue;
            if(region.full==null&&!prepare.test(region.x,region.z))continue;
            for(int slot=region.todo.nextSetBit(0);slot>=0&&budget>0&&count<capacity;slot=region.todo.nextSetBit(slot+1)){
                region.todo.clear(slot);budget--;checks++;int x=region.x*32+(slot&31),z=region.z*32+(slot>>5);
                if(contains(x,z)&&missing.test(x,z)){region.candidates.set(slot);count++;}
                if(System.nanoTime()>=deadline)return;
            }
            if(budget==0)return;
        }
    }
    int candidateCount(){int count=0;for(var r:regions.values())count+=r.candidates.cardinality();return count;}
    private static boolean supportsConvexFastPath(RequestShape shape){
        double a=shape.amount();
        if(!Double.isFinite(a)||a<0||a>=2||!Double.isFinite(shape.centerX())||!Double.isFinite(shape.centerZ()))return false;
        if(a==0)return true;
        double dx=shape.directionX(),dz=shape.directionZ();
        return Double.isFinite(dx)&&Double.isFinite(dz)&&Math.abs(dx*dx+dz*dz-1.0)<1e-4;
    }
    List<ChunkPos> take(int limit){
        if(limit<=0||shape==null)return List.of();
        if(!supportsConvexFastPath(shape))return takeFallback(limit);
        var ready=new ArrayList<Region>();
        for(var r:regions.values())if(!r.update&&!r.candidates.isEmpty()){
            r.minimumScore=shape.minimumScore(r.x*32,r.z*32,r.x*32+31,r.z*32+31);
            ready.add(r);
        }
        if(ready.isEmpty())return List.of();
        ready.sort(Comparator.comparingDouble(r->r.minimumScore));
        var heap=new PriorityQueue<RowCursor>();
        var selected=new ArrayList<ChunkPos>(Math.min(limit,256));
        int nextRegion=0;
        while(selected.size()<limit){
            while(nextRegion<ready.size()&&(heap.isEmpty()||ready.get(nextRegion).minimumScore<=heap.peek().score+1e-9)){
                var r=ready.get(nextRegion++);
                long[] words=r.candidates.toLongArray();
                for(int w=0;w<words.length;w++){
                    long word=words[w];if(word==0)continue;
                    int lo=(int)word,hi=(int)(word>>>32);
                    int baseRow=w<<1;
                    if(lo!=0)heap.add(new RowCursor(r,baseRow,lo,shape.minimumX(r.z*32+baseRow),shape));
                    if(hi!=0)heap.add(new RowCursor(r,baseRow+1,hi,shape.minimumX(r.z*32+baseRow+1),shape));
                }
            }
            if(heap.isEmpty())break;
            var best=heap.poll();
            best.region.candidates.clear(best.slot());
            selected.add(new ChunkPos(best.x(),best.z));
            if(best.advance(shape))heap.add(best);
        }
        return selected;
    }
    private List<ChunkPos> takeFallback(int limit){
        var selected=new ArrayList<ChunkPos>();
        for(var r:regions.values())if(!r.update)for(int i=r.candidates.nextSetBit(0);i>=0;i=r.candidates.nextSetBit(i+1))
            selected.add(new ChunkPos(r.x*32+(i&31),r.z*32+(i>>5)));
        selected.sort((a,b)->shape.compare(a.x,a.z,b.x,b.z));
        if(selected.size()>limit)selected.subList(limit,selected.size()).clear();
        for(var pos:selected)regions.get(key(pos.x>>5,pos.z>>5)).candidates.clear((pos.x&31)|((pos.z&31)<<5));
        return selected;
    }
    void retry(ChunkPos pos){var r=regions.get(key(pos.x>>5,pos.z>>5));if(r!=null)r.todo.set((pos.x&31)|((pos.z&31)<<5));}
    void clear(){regions.clear();}
    boolean busy(){for(var r:regions.values())if(r.update||!r.todo.isEmpty()||!r.candidates.isEmpty())return true;return false;}
}
