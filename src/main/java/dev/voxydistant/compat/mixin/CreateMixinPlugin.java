package dev.voxydistant.compat.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import java.util.List;
import java.util.Set;

public final class CreateMixinPlugin implements IMixinConfigPlugin {
    public void onLoad(String mixinPackage) {}
    public String getRefMapperConfig() { return null; }
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.contains(".mixin.sable.")) return dev.voxydistant.platform.Platform.isLoading("sable");
        if (!mixinClassName.contains(".mixin.create.")) return true;
        return dev.voxydistant.platform.Platform.isLoading("create")
                && (!mixinClassName.endsWith("ThreadedTrainsMixin") || dev.voxydistant.platform.Platform.isLoading("createthreadedtrains"));
    }
    public void acceptTargets(Set<String> mine, Set<String> others) {}
    public List<String> getMixins() { return null; }
    public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
