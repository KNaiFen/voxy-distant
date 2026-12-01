package dev.voxydistant.compat.mixin.create;

import com.simibubi.create.content.trains.track.ITrackBlock;
import dev.voxydistant.compat.sable.SableBridge;
import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.server.objects.StraightTrackSources;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Track state invalidation excludes lighting and unrelated block changes. */
@Pseudo
@Mixin(value = LevelChunk.class)
public abstract class TrackBlockChangeMixin {
    @Shadow @Final private Level level;
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void voxyDistant$trackChanged(BlockPos pos, BlockState state, boolean moved, CallbackInfoReturnable<BlockState> ci) {
        var old = ci.getReturnValue();
        if (level instanceof ServerLevel server && old != null && old != state
                && (old.getBlock() instanceof ITrackBlock || state.getBlock() instanceof ITrackBlock)
                && !SableBridge.isPlotChunk(server, pos.getX() >> 4, pos.getZ() >> 4))
            StraightTrackSources.invalidate(new TrackData.ChunkKey(server.dimension().location(), pos.getX() >> 4, pos.getZ() >> 4));
    }
}
