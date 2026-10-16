package dev.voxydistant.objects.create;

import net.minecraft.world.level.block.state.BlockState;
import java.util.List;
import java.util.UUID;

/** Values copied at the railway owner's synchronization point; no Create objects escape. */
public final class CarriageData {
    private CarriageData() {}
    public record CarriageKey(UUID trainId, int carriageId) {}
    public record Key(CarriageKey carriage, String dimension) {}
    /** Independent world-axis bogey angles; list order supplies leading/trailing identity. */
    public record Bogey(String type,String style,String size,boolean upsideDown,float wheelRadius,
                        float yaw,float pitch,boolean orientationValid) {}
    /** shapeVersion zero means that no live or supported serialized shape source is available yet. */
    public record Pose(Key key, long tick, double x, double y, double z, float yaw, float pitch,
                       float initialYaw, int cutoffMin, int cutoffMax, int entityId, UUID entityUuid, int shapeVersion,
                       int bogeySpacing,List<Bogey> bogeys) {
        public Pose(Key key,long tick,double x,double y,double z,float yaw,float pitch,float initialYaw,int cutoffMin,int cutoffMax,int entityId,UUID entityUuid,int shapeVersion){
            this(key,tick,x,y,z,yaw,pitch,initialYaw,cutoffMin,cutoffMax,entityId,entityUuid,shapeVersion,0,List.of());
        }
    }
    public record Block(long pos, BlockState state, boolean requiresData) {
        public Block(long pos,BlockState state){this(pos,state,false);}
    }
    /** The producer transfers an immutable view and never writes its owned backing list again.
     * Data-dependent models are counted, never advertised as fully captured appearances. */
    public record Shape(CarriageKey key, int version, List<Block> blocks, int unsupportedDataBlocks) {}
}
