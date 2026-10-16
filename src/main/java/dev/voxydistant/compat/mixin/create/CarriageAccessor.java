package dev.voxydistant.compat.mixin.create;

import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.trains.entity.Carriage", remap = false)
public interface CarriageAccessor {
    @Accessor("serialisedEntity") CompoundTag voxyDistant$serialisedEntity();
}
