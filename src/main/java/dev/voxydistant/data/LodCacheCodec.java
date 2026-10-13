package dev.voxydistant.data;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import net.minecraft.world.level.block.state.BlockState;

/** Disk-only envelope with independently compressed, directly reusable level payloads. */
public final class LodCacheCodec {
    private static final int HEADER=46; // tag, existing 25-byte column header, five lengths
    public record Prepared(long version,int mask,Map<Integer,ColumnCodec.Encoded> levels){}
    public static byte[] encode(LodColumn column){
        var entries=new ColumnCodec.Encoded[5];
        int bytes=HEADER;
        for(int l=0;l<5;l++){entries[l]=ColumnCodec.encode(column,1<<l);bytes+=5+entries[l].bytes().length;}
        if(bytes>ColumnCodec.MAX_BYTES)throw new IllegalArgumentException("LOD cache exceeds memory bound");
        var out=ByteBuffer.allocate(bytes).put((byte)2).putInt(1).putInt(column.x()).putInt(column.z()).putInt(column.minY()).putLong(column.version()).put((byte)31);
        for(var entry:entries)out.putInt(entry.bytes().length+5);
        for(var entry:entries)out.put(LodDatabase.pack(entry));
        return out.array();
    }
    public static boolean layered(byte[] stored){return stored[0]==2;}
    public static ColumnCodec.Encoded entry(byte[] stored,int level){
        if(stored.length>ColumnCodec.MAX_BYTES)throw new IllegalArgumentException("LOD cache exceeds memory bound");
        var in=ByteBuffer.wrap(stored);
        if(stored.length<HEADER||in.getInt(1)!=1||(in.get(25)&255)!=31)throw new IllegalArgumentException("Invalid layered LOD header");
        int offset=HEADER;
        for(int l=0;l<5;l++){
            int length=ColumnCodec.bounded(in.getInt(26+l*4),5,ColumnCodec.MAX_BYTES+5);
            if((long)offset+length>stored.length)throw new IllegalArgumentException("Truncated layered LOD entry");
            offset+=length;
        }
        if(offset!=stored.length)throw new IllegalArgumentException("Trailing layered LOD bytes");
        offset=HEADER;for(int l=0;l<level;l++)offset+=in.getInt(26+l*4);
        int length=in.getInt(26+level*4);in.position(offset);
        int compression=in.get()&255;if(compression>1)throw new IllegalArgumentException("Invalid LOD compression flag");
        int raw=ColumnCodec.bounded(in.getInt(),1,ColumnCodec.MAX_BYTES);byte[] payload=new byte[length-5];in.get(payload);
        return new ColumnCodec.Encoded(compression!=0,raw,payload);
    }
    /** Legacy records still use the validated decoder; new coarse records avoid full decoding. */
    public static Prepared prepare(byte[] stored,int wantedMask,boolean batch,int compression){
        var levels=new HashMap<Integer,ColumnCodec.Encoded>();
        if(!layered(stored)){
            var column=ColumnCodec.decodeLevels(LodDatabase.unpack(stored),wantedMask);
            for(int l=0;l<5;l++)if((column.mask()&(1<<l))!=0)levels.put(l,encode(column,l,batch,compression));
            return new Prepared(column.version(),column.mask(),levels);
        }
        for(int l=0;l<5;l++)if((wantedMask&(1<<l))!=0){
            var encoded=entry(stored,l);
            byte[] raw=ColumnCodec.uncompress(encoded);validateHeader(stored,raw,l);
            levels.put(l,batch?new ColumnCodec.Encoded(false,raw.length,raw):compression==1?encoded:ColumnCodec.compress(raw,compression));
        }
        return new Prepared(ByteBuffer.wrap(stored).getLong(17),wantedMask,levels);
    }
    private static void validateHeader(byte[] stored,byte[] raw,int level){
        if(raw.length<25||!java.util.Arrays.equals(stored,1,25,raw,0,24)||(raw[24]&255)!=(1<<level))throw new IllegalArgumentException("Layered LOD metadata mismatch");
    }
    /** Full readers merge palette IDs from the independent levels; voxel semantics stay exact. */
    public static LodColumn decode(byte[] stored,int wantedMask){
        if(!layered(stored))return ColumnCodec.decodeLevels(LodDatabase.unpack(stored),wantedMask);
        var states=new LinkedHashMap<BlockState,Integer>();var biomes=new LinkedHashMap<String,Integer>();
        LodColumn first=null;long[][][] sections=null;
        for(int l=0;l<5;l++)if((wantedMask&(1<<l))!=0){
            byte[] raw=ColumnCodec.uncompress(entry(stored,l));validateHeader(stored,raw,l);
            var column=ColumnCodec.decodeRaw(raw,1<<l);
            if(first==null){first=column;sections=new long[column.sections().length][5][];}
            else if(column.x()!=first.x()||column.z()!=first.z()||column.minY()!=first.minY()||column.version()!=first.version()||column.sections().length!=sections.length)throw new IllegalArgumentException("Layered LOD metadata mismatch");
            int[] stateIds=new int[column.states().size()],biomeIds=new int[column.biomes().size()];
            for(int i=0;i<stateIds.length;i++)stateIds[i]=states.computeIfAbsent(column.states().get(i),k->states.size());
            for(int i=0;i<biomeIds.length;i++)biomeIds[i]=biomes.computeIfAbsent(column.biomes().get(i),k->biomes.size());
            for(int s=0;s<sections.length;s++){
                var values=column.sections()[s][l];sections[s][l]=values;
                for(int i=0;i<values.length;i++){long v=values[i];values[i]=LodColumn.voxel(stateIds[LodColumn.state(v)],biomeIds[LodColumn.biome(v)],LodColumn.light(v),(int)(v>>>48)&15);}
            }
        }
        return new LodColumn(first.x(),first.z(),first.minY(),first.version(),new ArrayList<>(states.keySet()),new ArrayList<>(biomes.keySet()),sections);
    }
    private static ColumnCodec.Encoded encode(LodColumn column,int level,boolean batch,int compression){
        byte[] raw=ColumnCodec.encodeRaw(column,1<<level);return batch?new ColumnCodec.Encoded(false,raw.length,raw):ColumnCodec.compress(raw,compression);
    }
    private LodCacheCodec(){}
}
