package dev.voxydistant.compat.mixin.create;

import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import dev.voxydistant.compat.create.ContraptionShapeAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.trains.entity.CarriageContraptionEntity", remap = false)
public abstract class CarriageBlockMixin {
    @Inject(method = "setBlock", at = @At("RETURN"))
    private void voxyDistant$changed(CallbackInfo ci) {
        var carriage = ((CarriageContraptionEntity)(Object)this).getCarriage();
        if (carriage != null) carriage.forEachPresentEntity(entity -> {
            if (entity.getContraption() instanceof ContraptionShapeAccess access) access.voxyDistant$shapeChanged();
        });
    }
}
