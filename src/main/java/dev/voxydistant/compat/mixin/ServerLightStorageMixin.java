package dev.voxydistant.compat.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.voxydistant.compat.LightStorageChanges;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LayerLightSectionStorage.class)
public abstract class ServerLightStorageMixin implements LightStorageChanges {
    @Shadow @Final protected LightChunkGetter chunkSource;
    @Shadow protected abstract int getStoredLevel(long block);
    @Shadow protected abstract void markSectionAndNeighborsAsAffected(long section);
    @Unique private final LightStorageChanges.Tracker distant$tracker = new LightStorageChanges.Tracker();

    @Inject(method="setStoredLevel",at=@At("HEAD"))
    private void distant$recordChange(long block,int value,CallbackInfo ci){
        if(chunkSource instanceof ServerChunkCache&&getStoredLevel(block)!=value)distant$tracker.recordBlock(block);
    }

    @Override public void distant$filled(long section){
        if(!(chunkSource instanceof ServerChunkCache))return;
        distant$tracker.recordSection(section);
        markSectionAndNeighborsAsAffected(section);
    }

    @WrapOperation(method="swapSectionMap",at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/chunk/LightChunkGetter;onLightUpdate(Lnet/minecraft/world/level/LightLayer;Lnet/minecraft/core/SectionPos;)V"))
    private void distant$dispatch(LightChunkGetter source,LightLayer layer,SectionPos section,Operation<Void> original){
        if(!distant$tracker.isLoadNotification(source instanceof ServerChunkCache,section)){
            original.call(source,layer,section);
            return;
        }
        LightStorageChanges.LOAD_NOTIFICATION.set(section);
        try{original.call(source,layer,section);}
        finally{LightStorageChanges.LOAD_NOTIFICATION.set(null);}
    }

    @Inject(method="swapSectionMap",at=@At("RETURN"))
    private void distant$clearChanges(CallbackInfo ci){
        distant$tracker.clear();
    }
}
