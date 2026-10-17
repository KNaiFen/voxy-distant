package dev.voxydistant.objects.create;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.state.BlockState;
import java.util.List;

/** Immutable curve values copied at the railway owner's synchronization point. */
public final class TrackData {
    private TrackData() {}
    public record CurveKey(ResourceLocation dimension, long first, long second) {}
    public record ChunkKey(ResourceLocation dimension, int x, int z) {}
    /** x | z<<4 | (worldY+2048)<<8. */
    public record Block(int packedLocal, BlockState state) {}
    public record StraightChunk(ChunkKey key, long version, List<Block> blocks, int unsupported) {}
    public record Curve(CurveKey key, long version, ResourceLocation material,
                        Vec3 start1, Vec3 start2, Vec3 axis1, Vec3 axis2, Vec3 normal1, Vec3 normal2,
                        boolean firstIsPrimary, boolean girder, boolean hasSmoothing, int smoothing1, int smoothing2,
                        boolean unsupportedCasing) {}
}
