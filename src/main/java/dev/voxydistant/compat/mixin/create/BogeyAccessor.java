package dev.voxydistant.compat.mixin.create;

import com.simibubi.create.content.trains.bogey.AbstractBogeyBlock;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import net.createmod.catnip.data.Couple;
import net.createmod.catnip.animation.LerpedFloat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

@Pseudo
@Mixin(targets="com.simibubi.create.content.trains.entity.CarriageBogey",remap=false)
public interface BogeyAccessor {
    @Accessor("type") AbstractBogeyBlock<?> voxyDistant$type();
    @Accessor("points") Couple<TravellingPoint> voxyDistant$points();
    @Accessor("yaw") LerpedFloat voxyDistant$yaw();
    @Accessor("pitch") LerpedFloat voxyDistant$pitch();
    @Accessor("wheelAngle") LerpedFloat voxyDistant$wheelAngle();
}
