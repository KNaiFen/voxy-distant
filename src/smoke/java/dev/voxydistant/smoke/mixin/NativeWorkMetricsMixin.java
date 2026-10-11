package dev.voxydistant.smoke.mixin;

import dev.voxydistant.smoke.NoxyWorkMetrics;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.remote.CoverageStore;
import me.cortex.voxy.common.world.remote.RemoteLodWorld;
import me.cortex.voxy.client.core.rendering.building.BuiltSection;
import me.cortex.voxy.client.core.rendering.building.RenderDataFactory;
import me.cortex.voxy.client.core.rendering.hierachical.NodeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

public final class NativeWorkMetricsMixin {
    @Mixin(value=me.cortex.voxy.common.world.WorldUpdater.class,remap=false)
    public static class Writes {
        @Inject(method="insertSectionLvlIntoWorld",at=@At("RETURN"))
        private static void write(me.cortex.voxy.common.voxelization.VoxelizedSection source,WorldSection section,CallbackInfoReturnable<Long> ci){
            if(NoxyWorkMetrics.ENABLED){NoxyWorkMetrics.writes[section.lvl].increment();if((ci.getReturnValue()&1)!=0)NoxyWorkMetrics.changedWrites[section.lvl].increment();}
        }
    }
    @Mixin(value=CoverageStore.class,remap=false)
    public static class Coverage {
        @Inject(method="neighborMeshGeneration",at=@At("HEAD"))
        private void query(long position,int face,CallbackInfoReturnable<Long> ci){if(NoxyWorkMetrics.ENABLED)NoxyWorkMetrics.neighborQueries.increment();}
    }
    @Mixin(value=RemoteLodWorld.class,remap=false)
    public static class Occupancy {
        @Inject(method="occupancy(Lme/cortex/voxy/common/world/WorldSection;I)V",at=@At("HEAD"))
        private static void scan(WorldSection section,int children,CallbackInfo ci){if(NoxyWorkMetrics.ENABLED)NoxyWorkMetrics.occupancyChildren.add(Integer.bitCount(children));}
    }
    @Mixin(value=RenderDataFactory.class,remap=false)
    public static class Mesh {
        @Inject(method="generateMesh",at=@At("HEAD"))
        private void build(WorldSection section,CallbackInfoReturnable<BuiltSection> ci){if(NoxyWorkMetrics.ENABLED){NoxyWorkMetrics.meshBuilds.increment();var c=section.getWorldEngine().getCoverage();if(c!=null&&(c.meshGeneration(section.key)&1)!=0)NoxyWorkMetrics.buildingWrites[section.lvl].increment();}}
    }
    @Mixin(value=BuiltSection.class,remap=false)
    public static class Stamp {
        @Shadow private long generation;
        @Shadow private long[] neighborGenerations;
        @Inject(method="isCurrent",at=@At("RETURN"))
        private void invalid(CallbackInfoReturnable<Boolean> ci){
            if(!NoxyWorkMetrics.ENABLED||ci.getReturnValue())return;
            var mesh=(BuiltSection)(Object)this;
            int reason=3;
            if((generation&1)!=0)reason=0;
            else if(mesh.latestGeneration()!=generation)reason=1;
            else if(neighborGenerations!=null)for(long v:neighborGenerations)if((v&1)!=0){reason=2;break;}
            NoxyWorkMetrics.invalidReasons[reason*5+(int)(mesh.position>>>60)].increment();
        }
    }
    @Mixin(value=NodeManager.class,remap=false)
    public static class Reject {
        @Inject(method="remote$rejectOldMesh",at=@At("RETURN"))
        private void reject(BuiltSection mesh,CallbackInfoReturnable<Boolean> ci){if(NoxyWorkMetrics.ENABLED&&ci.getReturnValue())NoxyWorkMetrics.meshRejects.increment();}
    }
}
