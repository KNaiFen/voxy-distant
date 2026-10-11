package dev.voxydistant.generation;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/** Owned copies; no Level, Chunk, or mutable light-engine references cross threads. */
public record ChunkSnapshot(int x, int y, int z, PalettedContainer<BlockState> blocks,
                            PalettedContainerRO<Holder<Biome>> biomes, DataLayer blockLight, DataLayer skyLight) {
    // Includes worst-case copied palettes, backing arrays, light arrays and object overhead.
    public static final long RESERVED_BYTES = 128 * 1024;

    public static PalettedContainerRO<Holder<Biome>> copyBiomes(PalettedContainerRO<Holder<Biome>> source) {
        if(source instanceof PalettedContainer<Holder<Biome>> palette)return palette.copy();
        var copy=source.recreate();
        for(int y=0;y<4;y++)for(int z=0;z<4;z++)for(int x=0;x<4;x++)copy.getAndSetUnchecked(x,y,z,source.get(x,y,z));
        return copy;
    }
}
