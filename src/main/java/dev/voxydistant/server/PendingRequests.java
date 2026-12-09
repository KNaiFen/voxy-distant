package dev.voxydistant.server;

import dev.voxydistant.movement.RequestShape;
import dev.voxydistant.network.Protocol;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Server-owned requests: insertion order for aging, cached scores for spatial selection. */
final class PendingRequests extends LinkedHashMap<Long,Protocol.Want> {
    private record Ranked(Protocol.Want want,double score,long distance) implements Comparable<Ranked> {
        public int compareTo(Ranked other){
            int order=Double.compare(score,other.score);
            if(order==0)order=Long.compare(distance,other.distance);
            if(order==0)order=Integer.compare(want.x(),other.want.x());
            return order==0?Integer.compare(want.z(),other.want.z()):order;
        }
    }
    private PriorityQueue<Ranked> order;
    private RequestShape shape;
    private int x,z;

    @Override public Protocol.Want put(Long position,Protocol.Want want){
        var previous=super.put(position,want);
        if(order!=null){if(previous!=null)order=null;else order.add(rank(want));}
        return previous;
    }
    @Override public Protocol.Want putIfAbsent(Long position,Protocol.Want want){order=null;return super.putIfAbsent(position,want);}
    @Override public void putAll(java.util.Map<? extends Long,? extends Protocol.Want> values){order=null;super.putAll(values);}
    @Override public Protocol.Want remove(Object position){order=null;return super.remove(position);}
    @Override public boolean remove(Object position,Object want){boolean removed=super.remove(position,want);if(removed)order=null;return removed;}
    @Override public Protocol.Want replace(Long position,Protocol.Want want){order=null;return super.replace(position,want);}
    @Override public boolean replace(Long position,Protocol.Want previous,Protocol.Want want){boolean replaced=super.replace(position,previous,want);if(replaced)order=null;return replaced;}
    @Override public void replaceAll(BiFunction<? super Long,? super Protocol.Want,? extends Protocol.Want> function){order=null;super.replaceAll(function);}
    @Override public Protocol.Want computeIfAbsent(Long position,Function<? super Long,? extends Protocol.Want> function){order=null;return super.computeIfAbsent(position,function);}
    @Override public Protocol.Want computeIfPresent(Long position,BiFunction<? super Long,? super Protocol.Want,? extends Protocol.Want> function){order=null;return super.computeIfPresent(position,function);}
    @Override public Protocol.Want compute(Long position,BiFunction<? super Long,? super Protocol.Want,? extends Protocol.Want> function){order=null;return super.compute(position,function);}
    @Override public Protocol.Want merge(Long position,Protocol.Want want,BiFunction<? super Protocol.Want,? super Protocol.Want,? extends Protocol.Want> function){order=null;return super.merge(position,want,function);}
    @Override public void clear(){super.clear();order=null;shape=null;}
    private Ranked rank(Protocol.Want want){
        long dx=(long)want.x()-x,dz=(long)want.z()-z,distance=dx*dx+dz*dz;
        return new Ranked(want,shape==null?distance:shape.score(want.x(),want.z()),distance);
    }
    Protocol.Want poll(RequestShape next,int px,int pz,boolean oldest){
        if(isEmpty())return null;
        Protocol.Want want;
        if(oldest)want=firstEntry().getValue();
        else{
            if(order==null||order.size()>size()*2+64||x!=px||z!=pz||!Objects.equals(shape,next)){
                shape=next;x=px;z=pz;
                var ranked=new java.util.ArrayList<Ranked>(size());for(var candidate:values())ranked.add(rank(candidate));
                order=new PriorityQueue<>(ranked);
            }
            while(true){want=order.remove().want();if(get(position(want))==want)break;}
        }
        super.remove(position(want));return want;
    }
    private static long position(Protocol.Want want){return (want.x()&0xffffffffL)|((long)want.z()<<32);}
}
