package dev.voxydistant.smoke.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChestRenderer.class)
public class BeaconNativeFixtureMixin {
    private static final net.minecraft.core.BlockPos POSITION=new net.minecraft.core.BlockPos(16,302,-48);
    @Inject(method="render(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;II)V",at=@At("HEAD"))
    private void fixture(BlockEntity chest,float partial,PoseStack pose,MultiBufferSource buffers,int light,int overlay,CallbackInfo ci){
        if(Boolean.getBoolean("noxy.beaconCorePrototype")&&chest.getBlockPos().equals(POSITION))dev.voxydistant.smoke.ObjectPerformanceProbe.beaconNativeChestDraws++;
    }
}
