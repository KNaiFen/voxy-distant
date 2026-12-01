package dev.voxydistant.compat.mixin;

import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderType.CompositeState.class)
public interface RenderTypeStateAccessor {
    @Accessor("textureState") RenderStateShard.EmptyTextureStateShard voxyDistant$textureState();
    @Accessor("transparencyState") RenderStateShard.TransparencyStateShard voxyDistant$transparencyState();
}
