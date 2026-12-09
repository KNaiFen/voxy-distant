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
    private final double[] spanScratch=new double[2];
    private final long[] maskWords=new long[16];
    private RequestShape shape;
    private RequestShape rowSpansFor;
    private int firstRow;
    private int[] rowLeft,rowRight;
    private int view;
    private long sequence;
    long checks,boundaryChecks;
    private static long key(int x,int z){return ChunkPos.asLong(x,z);}
    private static boolean outsideVanilla(int x,int z,RequestShape shape,int view){
        return view<0||(long)x+31<(long)shape.playerX()-view||(long)x>(long)shape.playerX()+view
                ||(long)z+31<(long)shape.playerZ()-view||(long)z>(long)shape.playerZ()+view;
    }
    void move(RequestShape next,int nextView){
        shape=next;view=nextView;var active=new HashSet<Long>();
        if(rowSpansFor!=next){rowSpansFor=null;rowLeft=rowRight=null;}
        for(int rz=Math.floorDiv(next.minZ(),32);rz<=Math.floorDiv(next.maxZ(),32);rz++)for(int rx=Math.floorDiv(next.minX(),32);rx<=Math.floorDiv(next.maxX(),32);rx++){
            if(next.relation(rx*32,rz*32,rx*32+31,rz*32+31)<0)continue;
            long key=key(rx,rz);active.add(key);var region=regions.computeIfAbsent(key,k->new Region(rxFor(k),rzFor(k)));
            int x=rx*32,z=rz*32;
            region.update=!(region.active.cardinality()==1024&&outsideVanilla(x,z,next,view)&&next.relation(x,z,x+31,z+31)==1);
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
        if(shape==null||regions.isEmpty())return;
        long deadline=System.nanoTime()+2_000_000L;int count=candidateCount();
        var ordered=new ArrayList<>(regions.values());
        for(var r:ordered)r.minimumScore=shape.minimumScore(r.x*32,r.z*32,r.x*32+31,r.z*32+31);
        ordered.sort(Comparator.comparingLong((Region r)->r.preparedAt).thenComparingDouble(r->r.minimumScore));
        for(var region:ordered){
            if(region.update){
                int x=region.x*32,z=region.z*32;
                int relation=shape.relation(x,z,x+31,z+31);
                BitSet mask;
                if(relation==1&&outsideVanilla(x,z,shape,view)){mask=new BitSet(1024);mask.set(0,1024);}
                else mask=buildMask(x,z);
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
    BitSet buildMask(int x,int z){
        if(!supportsConvexSpan(shape)){
            var mask=new BitSet(1024);
            for(int i=0;i<1024;i++){boundaryChecks++;if(contains(x+(i&31),z+(i>>5)))mask.set(i);}
            return mask;
        }
        if(shape.radius()<=0)return new BitSet(0);
        boolean cached=ensureRowSpans();
        long x1=(long)x+31,px=shape.playerX(),pz=shape.playerZ();
        int vanillaBits=0,vzStart=32,vzEnd=-1;
        if(view>=0){
            long vx0=px-view,vx1=px+view,vz0=pz-view,vz1=pz+view;
            if(vx1>=x&&vx0<=x1&&vz1>=z&&vz0<=(long)z+31){
                vanillaBits=rowBits((int)Math.max(0L,vx0-x),(int)Math.min(31L,vx1-x));
                if(vanillaBits==-1&&vz0<=z&&vz1>=(long)z+31)return new BitSet(0);
                vzStart=(int)Math.max(0L,vz0-z);
                vzEnd=(int)Math.min(31L,vz1-z);
            }
        }
        long nonEmpty=0L;
        if(cached){
            int[] left=rowLeft,right=rowRight;
            int idx=z-firstRow,len=left.length;
            for(int row=0;row<32;row+=2,idx+=2){
                int lo=(idx>=0&&idx<len)?rowFromSpan(x,x1,left[idx],right[idx]):0;
                if(lo!=0&&row>=vzStart&&row<=vzEnd)lo&=~vanillaBits;
                int hi=(idx+1>=0&&idx+1<len)?rowFromSpan(x,x1,left[idx+1],right[idx+1]):0;
                if(hi!=0&&row+1>=vzStart&&row+1<=vzEnd)hi&=~vanillaBits;
                long word=(lo&0xFFFFFFFFL)|((long)hi<<32);
                maskWords[row>>1]=word;
                nonEmpty|=word;
            }
        }else{
            int limit=shape.limit();
            for(int row=0;row<32;row+=2){
                int lo=rowMaskDirect(x,x1,z+row,limit,px,pz);
                if(lo!=0&&row>=vzStart&&row<=vzEnd)lo&=~vanillaBits;
                int hi=rowMaskDirect(x,x1,z+row+1,limit,px,pz);
                if(hi!=0&&row+1>=vzStart&&row+1<=vzEnd)hi&=~vanillaBits;
                long word=(lo&0xFFFFFFFFL)|((long)hi<<32);
                maskWords[row>>1]=word;
                nonEmpty|=word;
            }
        }
        return nonEmpty==0L?new BitSet(0):BitSet.valueOf(maskWords);
    }
    private static int rowFromSpan(int x0,long x1,int l,int r){
        if(l>r||r<x0||l>x1)return 0;
        return rowBits(Math.max(0,l-x0),(int)Math.min(31L,r-x0));
    }
    private boolean ensureRowSpans(){
        if(rowSpansFor==shape)return rowLeft!=null;
        rowSpansFor=shape;
        long span=(long)shape.maxZ()-shape.minZ()+3L;
        if(span<=0||span>8192){rowLeft=rowRight=null;return false;}
        int count=(int)span;
        firstRow=(int)Math.max(Integer.MIN_VALUE,(long)shape.minZ()-1L);
        if(rowLeft==null||rowLeft.length<count){rowLeft=new int[count];rowRight=new int[count];}
        double limitSq=(double)shape.limit()*shape.limit();
        int radius=shape.radius(),limit=shape.limit();
        long px=shape.playerX(),pz=shape.playerZ();
        for(int i=0;i<count;i++){
            long z=(long)firstRow+i;
            if(z>Integer.MAX_VALUE){rowLeft[i]=1;rowRight[i]=0;continue;}
            computeRowSpan((int)z,i,radius,limit,limitSq,px,pz);
        }
        return true;
    }
    private void computeRowSpan(int z,int slot,int radius,int limit,double limitSq,long px,long pz){
        long dz=Math.abs((long)z-pz);
        if(dz>limit){rowLeft[slot]=1;rowRight[slot]=0;return;}
        double rem=limitSq-(double)dz*dz;
        if(rem<0||!shape.spanX(z,z,radius,spanScratch)){rowLeft[slot]=1;rowRight[slot]=0;return;}
        double reach=Math.sqrt(rem);
        long cLeft=(long)Math.floor((double)px-reach),cRight=(long)Math.ceil((double)px+reach);
        long rawLeft=Math.max(cLeft,(long)Math.floor(spanScratch[0])),rawRight=Math.min(cRight,(long)Math.ceil(spanScratch[1]));
        if(rawLeft>rawRight+2){rowLeft[slot]=1;rowRight[slot]=0;return;}
        long l=Math.max(Integer.MIN_VALUE,rawLeft),r=Math.min(Integer.MAX_VALUE,rawRight);
        if(l>r){long t=l;l=r;r=t;}
        if(shape.contains((int)l,z)){while(l>Integer.MIN_VALUE&&shape.contains((int)(l-1),z))l--;}
        else{
            long startL=l;
            while(l<=r&&!shape.contains((int)l,z))l++;
            if(l>r){
                if(startL>Integer.MIN_VALUE&&shape.contains((int)(startL-1),z)){
                    l=r=startL-1;
                    while(l>Integer.MIN_VALUE&&shape.contains((int)(l-1),z))l--;
                }else if(r<Integer.MAX_VALUE&&shape.contains((int)(r+1),z)){
                    l=r=r+1;
                }
            }
        }
        if(l<=r){
            if(shape.contains((int)r,z)){while(r<Integer.MAX_VALUE&&shape.contains((int)(r+1),z))r++;}
            else{while(l<=r&&!shape.contains((int)r,z))r--;}
        }
        if(l>r){rowLeft[slot]=1;rowRight[slot]=0;}
        else{rowLeft[slot]=(int)l;rowRight[slot]=(int)r;}
    }
    private int cachedRowMask(int x0,long x1,int z,long px,long pz){
        int idx=z-firstRow;
        if(idx<0||idx>=rowLeft.length)return 0;
        int l=rowLeft[idx],r=rowRight[idx];
        if(l>r||r<x0||l>x1)return 0;
        return clipRowMask(x0,x1,z,Math.max(x0,l),(int)Math.min(x1,r),px,pz);
    }
    private int rowMaskDirect(int x0,long x1,int z,int limit,long px,long pz){
        long dz=Math.abs((long)z-pz);
        if(dz>limit)return 0;
        double rem=(double)limit*limit-(double)dz*dz;
        if(rem<0||!shape.spanX(z,z,shape.radius(),spanScratch))return 0;
        double reach=Math.sqrt(rem);
        long cLeft=(long)Math.floor((double)px-reach),cRight=(long)Math.ceil((double)px+reach);
        long rawLeft=Math.max(cLeft,(long)Math.floor(spanScratch[0])),rawRight=Math.min(cRight,(long)Math.ceil(spanScratch[1]));
        if(rawLeft>x1+1||rawRight<x0-1||rawLeft>rawRight+2)return 0;
        int l=rawLeft<=x0?x0:(int)(rawLeft-1),r=rawRight>=x1?(int)x1:(int)(rawRight+1);
        while(l<=r&&!shape.contains(l,z))l++;
        while(l<=r&&!shape.contains(r,z))r--;
        if(l>r)return 0;
        return clipRowMask(x0,x1,z,l,r,px,pz);
    }
    private int clipRowMask(int x0,long x1,int z,int l,int r,long px,long pz){
        int bits=rowBits(l-x0,r-x0);
        if(view>=0&&Math.abs((long)z-pz)<=view){
            long vx0=px-view,vx1=px+view;
            if(vx0<=x0&&vx1>=x1)return 0;
            if(vx1>=x0&&vx0<=x1){
                int vl=(int)Math.max(0L,vx0-x0),vr=(int)Math.min(31L,vx1-x0);
                bits&=~rowBits(vl,vr);
            }
        }
        return bits;
    }
    private static int rowBits(int left,int right){return (-1<<left)&(-1>>>(31-right));}
    private static boolean supportsConvexSpan(RequestShape shape){
        if(!supportsConvexFastPath(shape)||shape.limit()<0)return false;
        if(shape.amount()==0)return true;
        double dx=shape.directionX(),dz=shape.directionZ(),err=Math.abs(dx*dx+dz*dz-1.0);
        return err==0.0||err*shape.radius()<0.1;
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
    void clear(){regions.clear();rowSpansFor=null;rowLeft=rowRight=null;}
    boolean busy(){for(var r:regions.values())if(r.update||!r.todo.isEmpty()||!r.candidates.isEmpty())return true;return false;}
}
