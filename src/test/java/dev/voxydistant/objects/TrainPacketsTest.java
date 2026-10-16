package dev.voxydistant.objects;

import dev.voxydistant.objects.create.CarriageData;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class TrainPacketsTest {
    private static final CarriageData.CarriageKey KEY=new CarriageData.CarriageKey(UUID.randomUUID(),1);
    private static final CarriageData.Pose POSE=new CarriageData.Pose(new CarriageData.Key(KEY,"minecraft:overworld"),100,1,64,2,90,-30,180,Integer.MIN_VALUE,Integer.MAX_VALUE,-1,null,1);
    private static <T>T roundtrip(T packet,BiConsumer<T,FriendlyByteBuf> writer,Function<FriendlyByteBuf,T> reader){
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        try{writer.accept(packet,buf);T result=reader.apply(buf);assertFalse(buf.isReadable());return result;}finally{buf.release();}
    }
    @Test void trainControlsAndCreditedFragmentsRoundtrip(){
        var added=new TrainPackets.Added(1,2,POSE);assertEquals(added,roundtrip(added,TrainPackets::writeAdded,TrainPackets::readAdded));
        var poses=new TrainPackets.Poses(1,Collections.nCopies(32,new TrainPackets.PoseItem(2,POSE)));
        assertEquals(poses,roundtrip(poses,TrainPackets::writePoses,TrainPackets::readPoses));
        var offer=new TrainPackets.ShapeOffer(1,KEY,1,1L,true,10000,1000,1024,0);assertEquals(offer,roundtrip(offer,TrainPackets::writeOffer,TrainPackets::readOffer));
        var request=new TrainPackets.ShapeRequest(1,KEY,1,1L);assertEquals(request,roundtrip(request,TrainPackets::writeRequest,TrainPackets::readRequest));
        var credit=new TrainPackets.ShapeCredit(1,KEY,1,1L,true);assertEquals(credit,roundtrip(credit,TrainPackets::writeCredit,TrainPackets::readCredit));
        var chunk=new TrainPackets.ShapeChunk(1,KEY,1,1L,8192,new byte[8192]);
        var actual=roundtrip(chunk,TrainPackets::writeChunk,TrainPackets::readChunk);assertArrayEquals(chunk.bytes(),actual.bytes());assertEquals(8192,actual.offset());
    }
    @Test void rejectsOversizedBatchAndFragmentAndInconsistentOffer(){
        assertThrows(IllegalArgumentException.class,()->roundtrip(new TrainPackets.Poses(1,Collections.nCopies(33,new TrainPackets.PoseItem(1,POSE))),TrainPackets::writePoses,TrainPackets::readPoses));
        assertThrows(RuntimeException.class,()->roundtrip(new TrainPackets.ShapeChunk(1,KEY,1,1L,0,new byte[8193]),TrainPackets::writeChunk,TrainPackets::readChunk));
        assertThrows(IllegalArgumentException.class,()->roundtrip(new TrainPackets.ShapeOffer(1,KEY,1,1L,false,100,99,1,0),TrainPackets::writeOffer,TrainPackets::readOffer));
        assertThrows(IllegalArgumentException.class,()->roundtrip(new TrainPackets.ShapeOffer(1,KEY,1,1L,false,100,100,1,2),TrainPackets::writeOffer,TrainPackets::readOffer));
    }
    @Test void rejectsInvalidIdentityAndNonfinitePose(){
        assertThrows(IllegalArgumentException.class,()->roundtrip(new TrainPackets.ShapeRequest(1,KEY,1,0),TrainPackets::writeRequest,TrainPackets::readRequest));
        var invalid=new CarriageData.Pose(POSE.key(),1,Double.NaN,0,0,0,0,0,0,1,-1,null,1);
        assertThrows(IllegalArgumentException.class,()->roundtrip(new TrainPackets.Added(1,1,invalid),TrainPackets::writeAdded,TrainPackets::readAdded));
        var identity=new CarriageData.Pose(POSE.key(),1,0,0,0,0,0,0,0,1,42,null,1);
        assertThrows(IllegalArgumentException.class,()->roundtrip(new TrainPackets.Added(1,1,identity),TrainPackets::writeAdded,TrainPackets::readAdded));
    }
}
