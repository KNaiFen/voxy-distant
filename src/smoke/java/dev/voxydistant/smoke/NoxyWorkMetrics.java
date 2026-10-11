package dev.voxydistant.smoke;

import com.google.gson.JsonObject;
import java.util.concurrent.atomic.LongAdder;

/** Optional operation counts for comparing CPU work, absent from release builds. */
public final class NoxyWorkMetrics {
    public static final boolean ENABLED=Boolean.getBoolean("voxyDistant.workMetrics");
    public static final LongAdder neighborQueries=new LongAdder(),occupancyChildren=new LongAdder(),meshBuilds=new LongAdder(),meshRejects=new LongAdder();
    public static final LongAdder[] invalidReasons=new LongAdder[20],buildingWrites=new LongAdder[5];
    public static final LongAdder[] writes=new LongAdder[5],changedWrites=new LongAdder[5];
    static { for(int i=0;i<20;i++)invalidReasons[i]=new LongAdder();for(int i=0;i<5;i++){buildingWrites[i]=new LongAdder();writes[i]=new LongAdder();changedWrites[i]=new LongAdder();} }
    public static void snapshot(JsonObject state){
        state.addProperty("work_neighbor_queries",neighborQueries.sum());
        state.addProperty("work_occupancy_children",occupancyChildren.sum());
        state.addProperty("work_mesh_builds",meshBuilds.sum());
        state.addProperty("work_mesh_rejects",meshRejects.sum());
        for(int l=0;l<5;l++){
            state.addProperty("work_writes_l"+l,writes[l].sum());
            state.addProperty("work_changed_writes_l"+l,changedWrites[l].sum());
            state.addProperty("work_build_writing_l"+l,buildingWrites[l].sum());
            for(int r=0;r<4;r++)state.addProperty("work_invalid_r"+r+"_l"+l,invalidReasons[r*5+l].sum());
        }
    }
}
