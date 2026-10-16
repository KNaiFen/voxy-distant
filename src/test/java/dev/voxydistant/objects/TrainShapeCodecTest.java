package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.create.CarriageData;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TrainShapeCodecTest {
    // Registry/model roundtrips run in the actual ModLauncher smoke environment.
    @Test void rejectsPayloadBeyondDeclaredMemoryBound(){
        var key=new CarriageData.CarriageKey(UUID.randomUUID(),1);
        assertThrows(IllegalArgumentException.class,()->TrainShapeCodec.decode(key,1,new ColumnCodec.Encoded(false,TrainShapeCodec.RAW_LIMIT+1,new byte[1]),0,0));
    }
}
