package dev.voxydistant.compat.sable;

import com.mojang.logging.LogUtils;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData.BlockEntityTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.HashSet;
import java.util.Set;

public final class SableVisualTags {
    private static final Set<String> DYNAMIC = Set.of("Angle", "PrevAngle", "RotationSpeed", "Speed", "LastTick", "TickCount");
    private static final Set<Class<?>> WARNED = new HashSet<>();

    private SableVisualTags() {}

    static CompoundTag updateTag(BlockEntity entity) {
        try {
            //? if >=1.21.1 {
            return entity.getUpdateTag(entity.getLevel().registryAccess());
            //?} else {
            /*return entity.getUpdateTag();
            *///?}
        } catch (RuntimeException e) {
            if (WARNED.add(entity.getClass())) LogUtils.getLogger().warn("Could not capture Sable update tag for {}", entity.getType(), e);
            return null;
        }
    }

    public static BlockEntityTag bounded(int x, int y, int z, CompoundTag tag, SubLevelShapeCodec.TagBudget budget) {
        if (budget.full() || tag == null || tag.isEmpty()) return null;
        try {
            if (budget.add(SubLevelShapeCodec.tagBytes(tag).length)) return new BlockEntityTag(x, y, z, tag.copy());
        } catch (SubLevelShapeCodec.LimitException ignored) { /* Oversized tags are omitted independently of the shape. */ }
        return null;
    }

    public static int hash(Tag tag) {
        if (tag instanceof CompoundTag compound) {
            int hash = 0;
            for (String key : compound.getAllKeys()) {
                Tag value = compound.get(key);
                if (value instanceof NumericTag && DYNAMIC.contains(key)) continue;
                hash += key.hashCode() ^ hash(value);
            }
            return hash;
        }
        if (tag instanceof ListTag list) {
            int hash = 1;
            for (Tag value : list) hash = 31 * hash + hash(value);
            return hash;
        }
        return tag == null ? 0 : tag.hashCode();
    }
}
