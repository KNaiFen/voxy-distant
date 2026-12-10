package dev.voxydistant.objects;

import dev.voxydistant.platform.Platform;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

public final class VetturaRoadBlocks {
    public static final String SHAPE_ID = "vettura:road_shape", MARKING_ID = "vettura:road_marking";
    private static final Block SHAPE = lookup(SHAPE_ID), MARKING = lookup(MARKING_ID);

    private VetturaRoadBlocks() {}

    private static Block lookup(String id) {
        return Platform.isLoaded("vettura") ? BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(id)).orElse(null) : null;
    }
    public static boolean isRoadBlock(BlockState state) { return state.getBlock() == SHAPE || state.getBlock() == MARKING; }
    public static boolean isMarking(BlockState state) { return state.getBlock() == MARKING; }
    public static boolean hasSavedRoad(CompoundTag tag) {
        if (tag == null || !tag.contains("block_entities", Tag.TAG_LIST)) return false;
        var entities = tag.getList("block_entities", Tag.TAG_COMPOUND);
        for (int i = 0; i < entities.size(); i++) {
            var id = entities.getCompound(i).getString("id");
            if (SHAPE_ID.equals(id) || MARKING_ID.equals(id)) return true;
        }
        return false;
    }
}
