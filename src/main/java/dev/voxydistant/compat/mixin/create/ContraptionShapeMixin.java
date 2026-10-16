package dev.voxydistant.compat.mixin.create;

import dev.voxydistant.compat.create.ContraptionShapeAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.Map;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.contraptions.Contraption", remap = false)
public abstract class ContraptionShapeMixin implements ContraptionShapeAccess {
    @Unique private int voxyDistant$revision;
    public int voxyDistant$shapeRevision() { return voxyDistant$revision; }
    public void voxyDistant$shapeChanged() { voxyDistant$revision++; }
    @Accessor("updateTags") public abstract Map<BlockPos, CompoundTag> voxyDistant$updateTags();
    @Inject(method = {"addBlock", "readBlocksCompound", "translateMultiblockControllers"}, at = @At("RETURN"))
    private void voxyDistant$changed(CallbackInfo ci) { voxyDistant$shapeChanged(); }
}
