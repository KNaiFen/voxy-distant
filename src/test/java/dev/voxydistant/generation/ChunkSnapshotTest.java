package dev.voxydistant.generation;

import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.List;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class ChunkSnapshotTest {
    private static Unsafe allocator;

    @BeforeAll
    static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        //?}
        SharedConstants.tryDetectVersion();
        var boot = Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            boot.setBoolean(null, true);
            BuiltInRegistries.bootStrap();
        }
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        allocator = (Unsafe) unsafeField.get(null);
    }

    @Test
    void copyLightHandlesNullHomogeneousAndNonHomogeneousLayers() {
        assertNull(ChunkSnapshot.copyLight(null));
        assertNull(ChunkSnapshot.copyLight(new DataLayer(0)));

        DataLayer full1 = ChunkSnapshot.copyLight(new DataLayer(15));
        DataLayer full2 = ChunkSnapshot.copyLight(new DataLayer(15));
        assertNotNull(full1);
        assertSame(full1, full2, "homogeneous 15 must reuse shared FULL_SKY_LIGHT");
        assertTrue(full1.isDefinitelyFilledWith(15));
        assertEquals(15, full1.get(0, 0, 0));

        DataLayer uniform7 = ChunkSnapshot.copyLight(new DataLayer(7));
        assertNotNull(uniform7);
        assertTrue(uniform7.isDefinitelyHomogenous());
        assertEquals(7, uniform7.get(4, 8, 12));

        DataLayer nonUniform = new DataLayer();
        nonUniform.set(1, 2, 3, 11);
        DataLayer copied = ChunkSnapshot.copyLight(nonUniform);
        assertNotNull(copied);
        assertNotSame(nonUniform, copied);
        assertEquals(11, copied.get(1, 2, 3));
        nonUniform.set(1, 2, 3, 4);
        assertEquals(11, copied.get(1, 2, 3), "mutating source DataLayer must not affect copied snapshot");
    }

    @Test
    void captureAndCaptureForClientShareAirAndHandleBiomesProperly() throws Exception {
        var biomeRegistry = new MappedRegistry<Biome>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
        var plains = new Biome.BiomeBuilder().hasPrecipitation(true).temperature(.8f).downfall(.4f)
                .specialEffects(new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build())
                .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
        //? if >=1.21.1 {
        biomeRegistry.register(Biomes.PLAINS, plains, net.minecraft.core.RegistrationInfo.BUILT_IN);
        //?} else {
        /*biomeRegistry.register(Biomes.PLAINS, plains, com.mojang.serialization.Lifecycle.stable());
        *///?}
        biomeRegistry.freeze();
        var holder = biomeRegistry.getHolderOrThrow(Biomes.PLAINS);

        var level = (ClientLevel) allocator.allocateInstance(ClientLevel.class);
        set(Level.class, "registryAccess", level, new RegistryAccess.ImmutableRegistryAccess(List.of(biomeRegistry)));
        var dimensions = new DimensionType(OptionalLong.empty(), true, false, false, true, 1, true, false, 0, 32, 32,
                BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0,
                new DimensionType.MonsterSettings(false, false, ConstantInt.of(0), 0));
        set(Level.class, "dimensionTypeRegistration", level, Holder.direct(dimensions));
        var cache = new ClientChunkCache(level, 4);
        set(ClientLevel.class, "chunkSource", level, cache);
        var lightEngine = new LevelLightEngine(cache, true, true);
        set(ClientChunkCache.class, "lightEngine", cache, lightEngine);

        var chunk = new LevelChunk(level, new ChunkPos(2, -3));
        var airStates = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        var solidStates = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        solidStates.set(0, 0, 0, Blocks.STONE.defaultBlockState());
        var biomes = new PalettedContainer<>(biomeRegistry.asHolderIdMap(), holder, PalettedContainer.Strategy.SECTION_BIOMES);
        var sections = new LevelChunkSection[]{
                new LevelChunkSection(airStates, biomes),
                new LevelChunkSection(solidStates, biomes)
        };
        set(net.minecraft.world.level.chunk.ChunkAccess.class, "sections", chunk, sections);

        // Configure light sections: section 0 has sky=15 homogeneous, block=0; section 1 has non-uniform block light
        var skyLayer0 = new DataLayer(15);
        var blockLayer0 = new DataLayer(0);
        var blockLayer1 = new DataLayer();
        blockLayer1.set(0, 0, 0, 12);
        var skyListener = lightEngine.getLayerListener(LightLayer.SKY);
        var blockListener = lightEngine.getLayerListener(LightLayer.BLOCK);
        lightEngine.queueSectionData(LightLayer.SKY, SectionPos.of(2, 0, -3), skyLayer0);
        lightEngine.queueSectionData(LightLayer.BLOCK, SectionPos.of(2, 0, -3), blockLayer0);
        lightEngine.queueSectionData(LightLayer.BLOCK, SectionPos.of(2, 1, -3), blockLayer1);
        // Check directly if DataLayer is registered on engine; if lightEngine queues lazily, fall back to verifying queue
        if (skyListener.getDataLayerData(SectionPos.of(2, 0, -3)) == null) {
            lightEngine.retainData(new ChunkPos(2, -3), true);
            lightEngine.queueSectionData(LightLayer.SKY, SectionPos.of(2, 0, -3), skyLayer0);
            lightEngine.queueSectionData(LightLayer.BLOCK, SectionPos.of(2, 0, -3), blockLayer0);
            lightEngine.queueSectionData(LightLayer.BLOCK, SectionPos.of(2, 1, -3), blockLayer1);
            lightEngine.runLightUpdates();
        }

        // Server/general capture: air section reuses airStates, keeps biomes
        var serverAir = ChunkSnapshot.capture(level, chunk, 0, true);
        // Client capture: air section reuses airStates AND skips biome copying (biomes == null)
        var clientAir = ChunkSnapshot.captureForClient(level, chunk, 0);
        var coarseAir = ChunkSnapshot.capture(level, chunk, 0, false);

        assertSame(serverAir.blocks(), clientAir.blocks(), "air sections must share AIR_STATES");
        assertSame(serverAir.blocks(), coarseAir.blocks(), "coarse air sections must share AIR_STATES");
        assertNotNull(serverAir.biomes(), "server capture must keep biomes for air sections");
        assertNull(clientAir.biomes(), "captureForClient must skip copyBiomes on air-only sections");
        assertNull(coarseAir.biomes());
        assertNull(clientAir.blockLight(), "homogeneous 0 block light must normalize to null");
        assertSame(ChunkSnapshot.copyLight(new DataLayer(15)), clientAir.skyLight(), "homogeneous 15 sky light must share FULL_SKY_LIGHT");

        // Non-air section keeps copied blocks, biomes, and non-uniform light
        var clientSolid = ChunkSnapshot.captureForClient(level, chunk, 1);
        assertNotSame(clientAir.blocks(), clientSolid.blocks());
        assertEquals(Blocks.STONE.defaultBlockState(), clientSolid.blocks().get(0, 0, 0));
        assertNotNull(clientSolid.biomes(), "non-air section must keep copied biomes");
        assertNotNull(clientSolid.blockLight());
        assertEquals(12, clientSolid.blockLight().get(0, 0, 0));
    }

    private static void set(Class<?> owner, String name, Object target, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
