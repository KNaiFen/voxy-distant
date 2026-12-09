package dev.voxydistant.generation;

import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/** Owned copies; no Level, Chunk, or mutable light-engine references cross threads. */
public record ChunkSnapshot(int x, int y, int z, PalettedContainer<BlockState> blocks,
                            PalettedContainerRO<Holder<Biome>> biomes, DataLayer blockLight, DataLayer skyLight) {
    // Includes worst-case copied palettes, backing arrays, light arrays and object overhead.
    public static final long RESERVED_BYTES = 128 * 1024;

    public static ChunkSnapshot capture(Level level, ChunkAccess chunk, int index, boolean full) {
        var section = chunk.getSections()[index];
        int x = chunk.getPos().x, y = chunk.getMinSection() + index, z = chunk.getPos().z;
        if (!full) return new ChunkSnapshot(x, y, z, section.getStates().copy(), null, null, null);
        var light = level.getLightEngine();
        var pos = SectionPos.of(x, y, z);
        var block = light.getLayerListener(LightLayer.BLOCK).getDataLayerData(pos);
        var sky = light.getLayerListener(LightLayer.SKY).getDataLayerData(pos);
        return new ChunkSnapshot(x, y, z, section.getStates().copy(), copyBiomes(section.getBiomes()),
                block == null ? null : block.copy(), sky == null ? null : sky.copy());
    }

    public static PalettedContainerRO<Holder<Biome>> copyBiomes(PalettedContainerRO<Holder<Biome>> source) {
        if(source instanceof PalettedContainer<Holder<Biome>> palette)return palette.copy();
        var copy=source.recreate();
        for(int y=0;y<4;y++)for(int z=0;z<4;z++)for(int x=0;x<4;x++)copy.getAndSetUnchecked(x,y,z,source.get(x,y,z));
        return copy;
    }
}
