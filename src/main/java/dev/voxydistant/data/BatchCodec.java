package dev.voxydistant.data;

import java.nio.ByteBuffer;
import java.util.List;

/** Length-delimited original column encodings, compressed as one frame. */
public final class BatchCodec {
    public static final int MAX_COLUMNS=128;
    private static final ThreadLocal<byte[]> PACKED = ThreadLocal.withInitial(() -> new byte[0]);
    public static ColumnCodec.Encoded encode(List<byte[]> columns,int compressionLevel) {
        ColumnCodec.bounded(columns.size(),1,MAX_COLUMNS);
        int length=4;for(byte[] column:columns)length=Math.addExact(length,Math.addExact(4,column.length));
        ColumnCodec.bounded(length,1,ColumnCodec.MAX_BYTES);
        byte[] raw=PACKED.get();
        if(length>ColumnCodec.RETAINED_BYTES)raw=new byte[length];
        else if(length>raw.length){raw=new byte[Integer.highestOneBit(length-1)<<1];PACKED.set(raw);}
        var buffer=ByteBuffer.wrap(raw);buffer.putInt(columns.size());
        for(byte[] column:columns)buffer.putInt(column.length).put(column);
        return ColumnCodec.compress(raw,length,compressionLevel);
    }
    private BatchCodec() {}
}
