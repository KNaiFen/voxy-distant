package dev.voxydistant.generation;

import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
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
    private static final DataLayer FULL_SKY_LIGHT = new DataLayer(15);
    private static volatile PalettedContainer<BlockState> airStates;

    private static PalettedContainer<BlockState> airStates() {
        var cached = airStates;
        if (cached == null) {
            cached = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(),
                    PalettedContainer.Strategy.SECTION_STATES);
            airStates = cached;
        }
        return cached;
    }

    public static DataLayer copyLight(DataLayer layer) {
        if (layer == null) return null;
        if (layer.isDefinitelyHomogenous()) {
            int value = layer.get(0, 0, 0);
            if (value == 0) return null;
            if (value == 15) return FULL_SKY_LIGHT;
            return new DataLayer(value);
        }
        return layer.copy();
    }

    public static ChunkSnapshot capture(Level level, ChunkAccess chunk, int index, boolean full) {
        return capture(level, chunk, index, full, true);
    }

    public static ChunkSnapshot captureForClient(Level level, ChunkAccess chunk, int index) {
        return capture(level, chunk, index, true, false);
    }

    private static ChunkSnapshot capture(Level level, ChunkAccess chunk, int index, boolean full, boolean copyAirBiomes) {
        var section = chunk.getSections()[index];
        int x = chunk.getPos().x, y = chunk.getMinSection() + index, z = chunk.getPos().z;
        boolean onlyAir = section.hasOnlyAir();
        var blocks = onlyAir ? airStates() : section.getStates().copy();
        if (!full) return new ChunkSnapshot(x, y, z, blocks, null, null, null);
        var light = level.getLightEngine();
        var pos = SectionPos.of(x, y, z);
        var block = copyLight(light.getLayerListener(LightLayer.BLOCK).getDataLayerData(pos));
        var sky = copyLight(light.getLayerListener(LightLayer.SKY).getDataLayerData(pos));
        var biomes = !copyAirBiomes && onlyAir ? null : copyBiomes(section.getBiomes());
        return new ChunkSnapshot(x, y, z, blocks, biomes, block, sky);
    }

    public static PalettedContainerRO<Holder<Biome>> copyBiomes(PalettedContainerRO<Holder<Biome>> source) {
        if(source instanceof PalettedContainer<Holder<Biome>> palette)return palette.copy();
        var copy=source.recreate();
        for(int y=0;y<4;y++)for(int z=0;z<4;z++)for(int x=0;x<4;x++)copy.getAndSetUnchecked(x,y,z,source.get(x,y,z));
        return copy;
    }
}
