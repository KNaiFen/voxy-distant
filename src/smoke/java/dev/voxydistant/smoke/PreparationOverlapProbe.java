package dev.voxydistant.smoke;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.util.Arrays;

/** In-memory observations of the three existing owner preparation entries. Smoke only. */
public final class PreparationOverlapProbe {
    public static final boolean ENABLED=Boolean.getBoolean("voxyDistant.preparationOverlap");
    private static final long[][] rows=new long[ENABLED?131072:0][12];
    private static final long[] elapsed=new long[3],calls=new long[3],started=new long[3];
    private static final int[] depth=new int[3];
    private static int size,dropped;
    private static long frame;
    private static long modelItemMax,modelDriverMax;
    private static int terrainQueued,modelQueued;
    private static boolean recording,inFrame;
    public static void frameHead(){
        if(!ENABLED||!recording)return;
        Arrays.fill(elapsed,0);Arrays.fill(calls,0);Arrays.fill(depth,0);modelItemMax=modelDriverMax=0;terrainQueued=modelQueued=0;inFrame=true;frame++;
    }
    public static void begin(int category){
        if(!inFrame)return;
        if(depth[category]++==0){started[category]=System.nanoTime();calls[category]++;}
    }
    public static void end(int category){
        if(!inFrame)return;
        if(--depth[category]==0)elapsed[category]+=System.nanoTime()-started[category];
    }
    public static void terrain(long nanos){if(inFrame){elapsed[1]+=nanos;calls[1]++;}}
    public static void modelItem(long nanos,long driver){if(inFrame){modelItemMax=Math.max(modelItemMax,nanos);modelDriverMax=Math.max(modelDriverMax,driver);}}
    public static void queued(int category,int count){if(inFrame){if(category==1)terrainQueued=Math.max(terrainQueued,count);else modelQueued=Math.max(modelQueued,count);}}
    public static void frameTail(){
        if(!inFrame)return;
        inFrame=false;
        for(int value:depth)if(value!=0)throw new IllegalStateException("Unbalanced preparation observation");
        if(size==rows.length){dropped++;return;}
        long[] row=rows[size++];row[0]=frame;row[1]=System.nanoTime();
        for(int i=0;i<3;i++){row[2+i]=elapsed[i];row[5+i]=calls[i];}
        row[8]=modelItemMax;row[9]=modelDriverMax;row[10]=terrainQueued;row[11]=modelQueued;
    }
    public static JsonObject command(JsonObject request){
        if(!ENABLED)throw new IllegalStateException("Preparation overlap probe disabled");
        String action=request.get("action").getAsString();
        if(action.equals("start")){size=dropped=0;recording=true;}
        else if(action.equals("stop"))recording=false;
        else throw new IllegalArgumentException(action);
        var result=new JsonObject();result.addProperty("recording",recording);result.addProperty("dropped",dropped);
        result.addProperty("scope","GameRenderer frame; non-overlapping object capture/upload, complete terrain publication and model upload elapsed ns; ordinary drawing excluded");
        result.add("columns",new Gson().toJsonTree(new String[]{"frame","nanoTime","objectNs","terrainNs","modelNs","objectCalls","terrainCalls","modelCalls","modelItemMaxNs","modelDriverMaxNs","terrainPublishedPending","modelQueuePendingAtEntry"}));
        if(!recording)result.add("rows",new Gson().toJsonTree(Arrays.copyOf(rows,size)));
        return result;
    }
}
