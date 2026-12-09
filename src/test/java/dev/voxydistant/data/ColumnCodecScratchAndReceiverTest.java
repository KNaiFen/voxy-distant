package dev.voxydistant.data;

import dev.voxydistant.compat.CoarseLodReceiver;
import dev.voxydistant.compat.VoxyBridge;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.cortex.voxy.common.config.section.SectionStorage;
import me.cortex.voxy.common.voxelization.VoxelizedSection;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.common.world.remote.CoverageStore;
import me.cortex.voxy.common.world.remote.RemoteLodWorld;
import net.minecraft.SharedConstants;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
//? if >=1.21.1 {
import net.neoforged.fml.loading.FMLPaths;
//?} else {
/*import net.minecraftforge.fml.loading.FMLPaths;
*///?}

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongConsumer;

import static org.junit.jupiter.api.Assertions.*;

class ColumnCodecScratchAndReceiverTest {
    @TempDir Path directory;
    @TempDir static Path configDirectory;
    private static Path previousConfigDir;

    @BeforeAll
    static void bootstrap() throws Exception {
        Field configPath = FMLPaths.class.getDeclaredField("absolutePath");
        configPath.setAccessible(true);
        previousConfigDir = (Path) configPath.get(FMLPaths.CONFIGDIR);
        configPath.set(FMLPaths.CONFIGDIR, configDirectory);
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
    }

    @AfterAll
    static void restoreConfigDir() throws Exception {
        Field configPath = FMLPaths.class.getDeclaredField("absolutePath");
        configPath.setAccessible(true);
        configPath.set(FMLPaths.CONFIGDIR, previousConfigDir);
    }

    @Test
    void decodeRawIntoMatchesDecodeRawAcrossMultiSectionMasksPalettesAndReuse() {
        var air = Blocks.AIR.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        var water = Blocks.WATER.defaultBlockState();
        var log = Blocks.OAK_LOG.defaultBlockState();
        var glass = Blocks.GLASS.defaultBlockState();

        // Column A: 4 sections, mix of paletteSize == 1 and > 1, sparse mask 21 (L0, L2, L4)
        var secA = new long[4][5][];
        secA[0][0] = new long[4096];
        Arrays.fill(secA[0][0], FlatWaterSummary.withCode(LodColumn.voxel(1, 0, 0xf0, 15), 0)); // paletteSize == 1
        secA[0][2] = new long[64];
        for (int i = 0; i < 64; i++) {
            secA[0][2][i] = FlatWaterSummary.withCode(LodColumn.voxel(i % 4, i % 2, (i * 7) & 255, i & 15), i % 6);
        }
        secA[0][4] = new long[]{FlatWaterSummary.withCode(LodColumn.voxel(2, 1, 0x3c, 0), 3)}; // paletteSize == 1
        secA[1][0] = new long[4096];
        for (int i = 0; i < 4096; i++) {
            secA[1][0][i] = FlatWaterSummary.withCode(LodColumn.voxel((i / 31) % 4, (i / 17) % 2, i & 255, (i * 3) & 15), i % 3);
        }
        secA[1][2] = new long[64];
        Arrays.fill(secA[1][2], LodColumn.voxel(0, 1, 0x0f, 0));
        secA[1][4] = new long[]{LodColumn.voxel(3, 0, 0x22, 15)};
        secA[2][0] = new long[4096];
        Arrays.fill(secA[2][0], LodColumn.voxel(0, 0, 0, 0));
        secA[2][2] = new long[64];
        Arrays.fill(secA[2][2], LodColumn.voxel(0, 0, 0, 0));
        secA[2][4] = new long[]{LodColumn.voxel(0, 0, 0, 0)};
        secA[3][0] = new long[4096];
        for (int i = 0; i < 4096; i++) secA[3][0][i] = LodColumn.voxel(i % 3, i % 2, 0x55, 4);
        secA[3][2] = new long[64];
        for (int i = 0; i < 64; i++) secA[3][2][i] = LodColumn.voxel(i % 2, 0, 0x11, 2);
        secA[3][4] = new long[]{LodColumn.voxel(1, 0, 0x88, 8)};
        var colA = new LodColumn(-12, 34, -2, 111L, List.of(air, stone, water, log), List.of("minecraft:plains", "minecraft:desert"), secA);
        byte[] rawA = ColumnCodec.encodeRaw(colA, 21);

        // Column B: 2 sections, all 5 levels, different palette and minY
        var secB = new long[2][5][];
        for (int s = 0; s < 2; s++) {
            for (int l = 0; l < 5; l++) {
                int len = 4096 >> (l * 3);
                secB[s][l] = new long[len];
                if (s == 0 && l == 0) {
                    Arrays.fill(secB[s][l], LodColumn.voxel(1, 0, 0x44, 0));
                } else {
                    for (int i = 0; i < len; i++) {
                        secB[s][l][i] = FlatWaterSummary.withCode(LodColumn.voxel((i + s + l) % 2, 0, (i * 5) & 255, (i + l) & 15), i % ((1 << l) + 2));
                    }
                }
            }
        }
        var colB = new LodColumn(5, -7, 0, 222L, List.of(air, glass), List.of("minecraft:forest"), secB);
        byte[] rawB = ColumnCodec.encodeRaw(colB, 31);

        var scratch = new ColumnCodec.Scratch();
        for (int wantedMask : new int[]{31, 21, 5, 1, 16, 0}) {
            assertScratchMatchesDecodeRaw(rawA, 5, wantedMask, scratch);
            assertScratchMatchesDecodeRaw(rawB, 9, wantedMask, scratch);
        }

        // Clearing scratch drops retained buffers and still allows subsequent reuse cleanly.
        scratch.clear();
        var colAfterClear = assertScratchMatchesDecodeRaw(rawA, 3, 21, scratch);
        assertThrows(UnsupportedOperationException.class, () -> colAfterClear.states().add(stone));
        assertThrows(UnsupportedOperationException.class, () -> colAfterClear.biomes().add("minecraft:ocean"));
    }

    private static LodColumn assertScratchMatchesDecodeRaw(byte[] raw, int offset, int wantedMask, ColumnCodec.Scratch scratch) {
        byte[] padded = new byte[offset + raw.length + 7];
        System.arraycopy(raw, 0, padded, offset, raw.length);
        LodColumn expected = ColumnCodec.decodeRaw(padded, offset, raw.length, wantedMask);
        LodColumn actual = ColumnCodec.decodeRawInto(padded, offset, raw.length, wantedMask, scratch);

        assertEquals(expected.x(), actual.x());
        assertEquals(expected.z(), actual.z());
        assertEquals(expected.minY(), actual.minY());
        assertEquals(expected.version(), actual.version());
        assertEquals(expected.mask(), actual.mask());
        assertEquals(expected.states(), actual.states());
        assertEquals(expected.biomes(), actual.biomes());
        assertEquals(expected.sections().length, actual.sections().length);
        for (int s = 0; s < expected.sections().length; s++) {
            for (int l = 0; l < 5; l++) {
                if (expected.sections()[s][l] == null) {
                    assertNull(actual.sections()[s][l], "expected null at s=" + s + " l=" + l + " wantedMask=" + wantedMask);
                } else {
                    assertArrayEquals(expected.sections()[s][l], actual.sections()[s][l],
                            "voxel mismatch at s=" + s + " l=" + l + " wantedMask=" + wantedMask);
                }
            }
        }
        return actual;
    }

    @Test
    void decodeRawIntoMatchesDecodeRawExceptionTypesOnMalformedInputs() {
        var air = Blocks.AIR.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        var sec = new long[1][5][];
        sec[0][0] = new long[4096];
        for (int i = 0; i < 4096; i++) sec[0][0][i] = LodColumn.voxel(i % 2, 0, i & 255, 0);
        byte[] valid = ColumnCodec.encodeRaw(new LodColumn(1, 2, 0, 9L, List.of(air, stone), List.of("minecraft:plains"), sec), 1);

        var scratch = new ColumnCodec.Scratch();
        // Out-of-bounds slice
        assertSameException(() -> ColumnCodec.decodeRaw(valid, 1, valid.length, 1),
                () -> ColumnCodec.decodeRawInto(valid, 1, valid.length, 1, scratch));
        // Truncated
        assertSameException(() -> ColumnCodec.decodeRaw(valid, 0, valid.length - 1, 1),
                () -> ColumnCodec.decodeRawInto(valid, 0, valid.length - 1, 1, scratch));
        // Trailing bytes
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        assertSameException(() -> ColumnCodec.decodeRaw(trailing, 0, trailing.length, 1),
                () -> ColumnCodec.decodeRawInto(trailing, 0, trailing.length, 1, scratch));
        // Invalid schema
        byte[] badSchema = valid.clone();
        ByteBuffer.wrap(badSchema).putInt(4);
        assertSameException(() -> ColumnCodec.decodeRaw(badSchema, 0, badSchema.length, 1),
                () -> ColumnCodec.decodeRawInto(badSchema, 0, badSchema.length, 1, scratch));
        // Invalid mask
        byte[] badMask = valid.clone();
        badMask[24] = 0;
        assertSameException(() -> ColumnCodec.decodeRaw(badMask, 0, badMask.length, 1),
                () -> ColumnCodec.decodeRawInto(badMask, 0, badMask.length, 1, scratch));
        // Non-air palette zero
        var buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            buf.writeInt(3); buf.writeInt(0); buf.writeInt(0); buf.writeInt(0); buf.writeLong(1L); buf.writeByte(16);
            buf.writeVarInt(1); buf.writeNbt(net.minecraft.nbt.NbtUtils.writeBlockState(stone));
            buf.writeVarInt(1); buf.writeUtf("minecraft:plains", 256);
            buf.writeVarInt(1); buf.writeVarInt(1); buf.writeVarInt(0); buf.writeVarInt(0); buf.writeByte(0); buf.writeByte(0); buf.writeByte(0);
            byte[] badZero = new byte[buf.readableBytes()];
            buf.readBytes(badZero);
            assertSameException(() -> ColumnCodec.decodeRaw(badZero, 0, badZero.length, 16),
                    () -> ColumnCodec.decodeRawInto(badZero, 0, badZero.length, 16, scratch));
        } finally { buf.release(); }

        // Scratch remains healthy and uncorrupted after malformed calls
        assertScratchMatchesDecodeRaw(valid, 0, 31, scratch);
    }

    private static void assertSameException(Runnable expected, Runnable actual) {
        Throwable t1 = assertThrows(Throwable.class, expected::run);
        Throwable t2 = assertThrows(Throwable.class, actual::run);
        assertEquals(t1.getClass(), t2.getClass());
    }

    @Test
    void coarseLodReceiverApplyPreparedRunLengthCacheMatchesExactVoxelMapping() throws Exception {
        var engine = new WorldEngine(new SectionStorage() {
            public int loadSection(WorldSection section) { return 1; }
            public void saveSection(WorldSection section) {}
            public void putIdMapping(int id, ByteBuffer bytes) {}
            public Int2ObjectOpenHashMap<byte[]> getIdMappingsData() { return new Int2ObjectOpenHashMap<>(); }
            public void flush() {}
            public void close() {}
            public void iteratePositions(int level, LongConsumer callback) {}
        });
        var coverage = new CoverageStore(directory.resolve("coverage.bin"));
        coverage.remote(0, 2, 256);
        engine.setCoverage(coverage);
        engine.setSaveCallback((w, sec, nb, acq) -> { sec.setNotDirty(); return true; });
        try {
            var registries = biomeRegistry();

            var air = Blocks.AIR.defaultBlockState();
            var stone = Blocks.STONE.defaultBlockState();
            var water = Blocks.WATER.defaultBlockState();
            var sections = new long[2][5][];
            // Section 0: L0 has long uniform runs + alternating boundaries + water code
            sections[0][0] = new long[4096];
            Arrays.fill(sections[0][0], 0, 1500, FlatWaterSummary.withCode(LodColumn.voxel(0, 0, 0x0f, 0), 1));
            Arrays.fill(sections[0][0], 1500, 3000, FlatWaterSummary.withCode(LodColumn.voxel(2, 1, 0x0a, 1), 2));
            Arrays.fill(sections[0][0], 3000, 4096, FlatWaterSummary.withCode(LodColumn.voxel(1, 0, 0xf3, 15), 0));
            sections[0][0][1500] = FlatWaterSummary.withCode(LodColumn.voxel(1, 1, 0x12, 15), 0);
            // Section 1: all air with varying lights
            sections[1][0] = new long[4096];
            Arrays.fill(sections[1][0], 0, 2048, LodColumn.voxel(0, 0, 0x0f, 0));
            Arrays.fill(sections[1][0], 2048, 4096, LodColumn.voxel(0, 1, 0x08, 0));

            var col = new LodColumn(0, 0, 0, 77L, List.of(air, stone, water), List.of("minecraft:plains", "minecraft:desert"), sections);
            CoarseLodReceiver.receive(engine, col, registries, true);

            // Build uncached reference at distinct region-separated coordinate (32, 0).
            var mapper = engine.getMapper();
            int[] refStates = {mapper.getIdForBlockState(air), mapper.getIdForBlockState(stone), mapper.getIdForBlockState(water)};
            var biomeReg = registries.registryOrThrow(Registries.BIOME);
            int[] refBiomes = {
                    mapper.getIdForBiome(biomeReg.getHolderOrThrow(Biomes.PLAINS)),
                    mapper.getIdForBiome(biomeReg.getHolderOrThrow(Biomes.DESERT))
            };
            var refVs = VoxelizedSection.createEmpty();
            var batch = new RemoteLodWorld.Batch(engine);
            synchronized (coverage) {
                coverage.restrict(32, 0, 0, 2, 77L, true);
                coverage.meshBegin(32, 0, 0, 2);
                try {
                    for (int s = 0; s < 2; s++) {
                        refVs.setPosition(32, s, 0);
                        refVs.lvl0NonAirCount = 0;
                        boolean isAir = true;
                        long[] values = sections[s][0];
                        for (int l = 0; l <= 4; l++) {
                            if (l > 0) values = LodColumn.reduce(values);
                            int offset = VoxelizedSection.getBaseIndexForLevel(l);
                            for (int i = 0; i < values.length; i++) {
                                long v = values[i];
                                int b = refStates[LodColumn.state(v)];
                                refVs.section[offset + i] = me.cortex.voxy.common.world.other.FlatWaterSummary.withCode(
                                        b == 0 ? Mapper.airWithLight(LodColumn.light(v))
                                                : Mapper.composeMappingId((byte) LodColumn.light(v), b, refBiomes[LodColumn.biome(v)]),
                                        FlatWaterSummary.code(v));
                                if (l == 0 && b != 0) {
                                    isAir = false;
                                    refVs.lvl0NonAirCount++;
                                }
                            }
                        }
                        RemoteLodWorld.insertSparse(engine, refVs, 0, 77L, isAir, batch);
                    }
                    batch.publish();
                } finally {
                    coverage.meshEnd(engine, 32, 0, 0, 2);
                }
                batch.finish();
            }

            boolean sawNonEmpty = false;
            for (int l = 0; l < 5; l++) {
                for (int s = 0; s < 2; s++) {
                    var actual = engine.acquire(l, 0, s >> (l + 1), 0);
                    var expected = engine.acquire(l, 32 >> (l + 1), s >> (l + 1), 0);
                    try {
                        if (expected.getNonEmptyBlockCount() > 0) sawNonEmpty = true;
                        assertArrayEquals(expected._unsafeGetRawDataArray(), actual._unsafeGetRawDataArray(),
                                "voxel mismatch at level=" + l + " section=" + s);
                        assertEquals(expected.getNonEmptyBlockCount(), actual.getNonEmptyBlockCount(),
                                "nonEmptyBlockCount mismatch at level=" + l + " section=" + s);
                        assertEquals(expected.getNonEmptyChildren(), actual.getNonEmptyChildren(),
                                "nonEmptyChildren mismatch at level=" + l + " section=" + s);
                    } finally {
                        actual.release();
                        expected.release();
                    }
                }
            }
            assertTrue(sawNonEmpty, "test must verify populated WorldSections rather than empty sections");
        } finally {
            coverage.closeUnconfirmed();
            engine.free();
        }
    }

    private static RegistryAccess biomeRegistry() {
        var registry = new MappedRegistry<Biome>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
        var plains = new Biome.BiomeBuilder().hasPrecipitation(true).temperature(.8f).downfall(.4f)
                .specialEffects(new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build())
                .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
        var desert = new Biome.BiomeBuilder().hasPrecipitation(false).temperature(2.0f).downfall(0f)
                .specialEffects(new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build())
                .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
        //? if >=1.21.1 {
        registry.register(Biomes.PLAINS, plains, net.minecraft.core.RegistrationInfo.BUILT_IN);
        registry.register(Biomes.DESERT, desert, net.minecraft.core.RegistrationInfo.BUILT_IN);
        //?} else {
        /*registry.register(Biomes.PLAINS, plains, com.mojang.serialization.Lifecycle.stable());
        registry.register(Biomes.DESERT, desert, com.mojang.serialization.Lifecycle.stable());
        *///?}
        registry.freeze();
        return new RegistryAccess.ImmutableRegistryAccess(List.of(registry));
    }
}
