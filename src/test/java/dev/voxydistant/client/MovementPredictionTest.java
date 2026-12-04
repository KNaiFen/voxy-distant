package dev.voxydistant.client;

import dev.voxydistant.movement.*;
import dev.voxydistant.network.Protocol;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MovementPredictionTest {
    @Test void extrapolatedCentersReachBothWireEndpointsWithoutMovingTheActualChunk(){
        for(int sign:new int[]{-1,1}){
            var tracker=new MovementPrediction();var world=new Object();var config=new MovementPrediction.Settings(true,2.15,22,.5);
            double x=0,z=0;
            for(int i=0;i<=15;i++){
                x=sign*(29_999_980+i*1.1);z=-x;
                tracker.sample(world,x,z,false,config);
            }
            var shape=tracker.snapshot().shape(32,32);
            assertEquals(sign*1_875_000.0,shape.centerX());
            assertEquals(-sign*1_875_000.0,shape.centerZ());
            assertEquals((int)Math.floor(x/16),shape.playerX());
            assertEquals((int)Math.floor(z/16),shape.playerZ());
            assertEquals(sign/Math.sqrt(2),shape.directionX(),1e-9);
            assertEquals(-sign/Math.sqrt(2),shape.directionZ(),1e-9);
            assertEquals(1,shape.amount(),1e-9);
            var packet=new Protocol.Requests(1,32,10,8,12,List.of(new Protocol.Want(shape.playerX(),shape.playerZ(),0,0)),List.of(),shape);
            var wire=new FriendlyByteBuf(Unpooled.buffer());
            try {
                packet.write(wire);
                var received=Protocol.Requests.read(wire);
                assertEquals(packet.wants(),received.wants());
                assertEquals(new RequestShape(0,0,shape.centerX(),shape.centerZ(),shape.directionX(),shape.directionZ(),shape.amount(),32,32),received.shape());
                assertFalse(wire.isReadable());
            } finally {wire.release();}
        }
    }
    @Test void nonFiniteProjectionStillPublishesFiniteCenters(){
        var tracker=new MovementPrediction();var world=new Object();
        var config=new MovementPrediction.Settings(true,2.15,22,Double.POSITIVE_INFINITY);
        tracker.sample(world,64,-32,false,config);
        assertEquals(4,tracker.snapshot().centerX());
        assertEquals(-2,tracker.snapshot().centerZ());
        tracker.sample(world,65,-33,false,config);
        assertEquals(1_875_000.0,tracker.snapshot().centerX());
        assertEquals(-1_875_000.0,tracker.snapshot().centerZ());
    }
    @Test void activationStopAndActualVelocity(){
        var tracker=new MovementPrediction();var world=new Object();var config=new MovementPrediction.Settings(true,2.15,22,.5);
        tracker.sample(world,0,0,false,config);
        for(int i=1;i<=5;i++){tracker.sample(world,i*1.1,0,false,config);assertEquals(0,tracker.snapshot().amount());}
        for(int i=6;i<=15;i++)tracker.sample(world,i*1.1,0,false,config);
        assertEquals(1,tracker.snapshot().amount(),1e-9);
        double x=16.5;
        for(int i=0;i<4;i++)tracker.sample(world,x+=2.2,0,false,config);
        assertEquals((x+22)/16,tracker.snapshot().centerX(),1e-9);
        for(int i=0;i<6;i++)tracker.sample(world,x,0,false,config);
        assertEquals(0,tracker.snapshot().amount());
        tracker.sample(new Object(),2000,0,false,config);assertEquals(0,tracker.snapshot().speed());
    }
    @Test void directionalFootprintAndRectangleClassification(){
        for(int heading=0;heading<8;heading++){
            double angle=heading*Math.PI/4;var shape=new RequestShape(-8,-7,-7.5,-6.5,Math.cos(angle),Math.sin(angle),1,32,96);
            assertTrue(shape.score(shape.centerX()+48*shape.directionX(),shape.centerZ()+48*shape.directionZ())<=1024.00001);
            for(int x=-64;x<48;x+=8)for(int z=-64;z<48;z+=8){
                int relation=shape.relation(x,z,x+7,z+7);boolean all=true,any=false;
                for(int px=x;px<x+8;px++)for(int pz=z;pz<z+8;pz++){boolean inside=shape.contains(px,pz);all&=inside;any|=inside;}
                if(relation==1)assertTrue(all);if(relation==-1)assertFalse(any);
            }
        }
        var clipped=new RequestShape(0,0,1,0,1,0,1,32,32);assertFalse(clipped.contains(33,0));assertTrue(clipped.contains(32,0));
        var forward=new RequestShape(0,0,10,0,1,0,1,2048,2048);assertTrue(forward.contains(2048,0));assertFalse(forward.contains(2049,0));
        assertTrue(new RequestShape(0,0,1,0,1,0,1,24,2048).contains(36,0),"local front exceeds the old radius");
    }
    @Test void rectangleMinimumMatchesNumericalConvexSearch(){
        var random=new java.util.Random(614);
        for(int i=0;i<2000;i++){
            double angle=random.nextDouble()*2*Math.PI;
            var shape=new RequestShape(-8,-7,-7.5,-6.5,Math.cos(angle),Math.sin(angle),random.nextDouble(),32,96);
            int x=random.nextInt(160)-80,z=random.nextInt(160)-80,width=random.nextInt(32),depth=random.nextInt(32);
            double reference;
            if(shape.centerX()>=x&&shape.centerX()<=x+width&&shape.centerZ()>=z&&shape.centerZ()<=z+depth)reference=0;
            else reference=Math.min(Math.min(edgeMinimum(shape,x,z,x+width,z),edgeMinimum(shape,x,z+depth,x+width,z+depth)),Math.min(edgeMinimum(shape,x,z,x,z+depth),edgeMinimum(shape,x+width,z,x+width,z+depth)));
            assertEquals(reference,shape.minimumScore(x,z,x+width,z+depth),1e-7,"rectangle="+i);
        }
    }
    private static double edgeMinimum(RequestShape shape,int x,int z,int ex,int ez){
        double low=0,high=1;
        for(int i=0;i<100;i++){
            double a=(low*2+high)/3,b=(low+high*2)/3;
            if(shape.score(x+(ex-x)*a,z+(ez-z)*a)<shape.score(x+(ex-x)*b,z+(ez-z)*b))high=b;else low=a;
        }
        return shape.score(x+(ex-x)*(low+high)/2,z+(ez-z)*(low+high)/2);
    }
    @Test void pauseAndDisableClearMotionWithoutRepeatedRangePublication(){
        var tracker=new MovementPrediction();var world=new Object();var config=new MovementPrediction.Settings(true,2.15,22,.5);
        tracker.sample(world,0,0,false,config);
        for(int i=1;i<=15;i++)tracker.sample(world,i*1.1,0,false,config);
        tracker.sample(world,16.5,0,true,config);assertEquals(0,tracker.snapshot().amount());
        long revision=tracker.snapshot().revision();
        for(int i=0;i<20;i++)tracker.sample(world,16.5,0,true,config);
        assertEquals(revision,tracker.snapshot().revision());
        tracker.sample(world,100,0,false,config);assertEquals(0,tracker.snapshot().speed());
        tracker.sample(world,101.1,0,false,new MovementPrediction.Settings(false,2.15,22,.5));
        assertEquals(0,tracker.snapshot().amount());assertEquals(6,tracker.snapshot().centerX());
    }
}
