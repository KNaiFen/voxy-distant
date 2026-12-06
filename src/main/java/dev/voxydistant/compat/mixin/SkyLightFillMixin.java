package dev.voxydistant.compat.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.voxydistant.compat.LightStorageChanges;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SkyLightEngine.class)
public abstract class SkyLightFillMixin<M extends DataLayerStorageMap<M>,S extends LayerLightSectionStorage<M>> extends LightEngine<M,S> {
    protected SkyLightFillMixin(LightChunkGetter source,S storage){super(source,storage);}

    @Inject(method="setLightEnabled",at=@At(value="INVOKE",shift=At.Shift.AFTER,
            target="Lnet/minecraft/world/level/chunk/DataLayer;fill(I)V"))
    private void distant$afterFill(ChunkPos pos,boolean enabled,CallbackInfo ci,@Local(index=10) int y){
        ((LightStorageChanges)storage).distant$filled(SectionPos.asLong(pos.x,y,pos.z));
    }
}
