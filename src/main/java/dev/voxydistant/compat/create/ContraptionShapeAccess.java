package dev.voxydistant.compat.create;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import java.util.Map;

public interface ContraptionShapeAccess {
    int voxyDistant$shapeRevision();
    void voxyDistant$shapeChanged();
    Map<BlockPos, CompoundTag> voxyDistant$updateTags();
}
