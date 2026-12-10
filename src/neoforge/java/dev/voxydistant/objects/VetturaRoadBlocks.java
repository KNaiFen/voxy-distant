package dev.voxydistant.objects;

import dev.voxydistant.platform.Platform;
import net.minecraft.core.registries.BuiltInRegistries;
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
}
