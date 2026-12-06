package dev.voxydistant.smoke.mixin;

import dev.voxydistant.compat.CoarseLodReceiver;
import dev.voxydistant.DebugLog;
import dev.voxydistant.smoke.LodMetrics;
import me.cortex.voxy.common.world.WorldEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.function.BooleanSupplier;

@Mixin(value=CoarseLodReceiver.class,remap=false)
public class ReceiveMetricsMixin {
    @Inject(method="applyPrepared",at=@At("HEAD"))
    private static void start(WorldEngine engine,CoarseLodReceiver.PreparedColumn prepared,boolean authoritative,CoarseLodReceiver.Batch batch,BooleanSupplier current,DebugLog.ReceiveTrace trace,boolean deferSave,CallbackInfoReturnable<Boolean> ci){LodMetrics.begin(2);}
    @Inject(method="applyPrepared",at=@At("RETURN"))
    private static void end(WorldEngine engine,CoarseLodReceiver.PreparedColumn prepared,boolean authoritative,CoarseLodReceiver.Batch batch,BooleanSupplier current,DebugLog.ReceiveTrace trace,boolean deferSave,CallbackInfoReturnable<Boolean> ci){if(ci.getReturnValueZ())LodMetrics.end(2,prepared.column().minimumLevel(),0,0);}
}
