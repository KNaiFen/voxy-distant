package dev.voxydistant.client.objects;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SubLevelLightingTest {
    @BeforeAll static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        //?}
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) { boot.setBoolean(null, true); net.minecraft.core.registries.BuiltInRegistries.bootStrap(); }
    }

    private static class BlocksView implements BlockGetter {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        public BlockState getBlockState(BlockPos pos) { return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState()); }
        public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        public int getHeight() { return 4096; }
        public int getMinBuildHeight() { return -2048; }
    }

    @Test void serverEmitterPropagatesThroughAirButNotThroughOpaqueWall() {
        var view = new BlocksView();
        var light = new SubLevelLighting(false);
        var lamp = new BlockPos(-2, 0, 0);
        view.blocks.put(lamp, Blocks.STONE.defaultBlockState());
        assertEquals(0, view.getBlockState(lamp).getLightEmission());
        light.seed(lamp, 15);
        for (int y = -15; y <= 15; y++) for (int z = -15; z <= 15; z++)
            view.blocks.put(new BlockPos(0, y, z), Blocks.STONE.defaultBlockState());
        assertTrue(light.step(view, Long.MAX_VALUE));
        assertEquals(15, light.brightness(LightLayer.BLOCK, lamp));
        assertEquals(14, light.brightness(LightLayer.BLOCK, lamp.above()));
        assertEquals(12, light.brightness(LightLayer.BLOCK, lamp.offset(-1, 1, 1)));
        assertEquals(0, light.brightness(LightLayer.BLOCK, lamp.offset(3, 0, 0)));
        assertEquals(0, light.brightness(LightLayer.BLOCK, lamp.west(15)));
        assertEquals(1, light.brightness(LightLayer.BLOCK, lamp.west(14)));
        assertEquals(15, light.sample(lamp, Direction.EAST, light.emission(lamp)));
        assertEquals(15, light.sample(lamp.above(), null, 0));
    }

    @Test void blockAndSkyLightQueryOpacityAtThePlotOriginOffset() {
        var origin = new BlockPos(20_000_000, 4096, -12_000_000);
        var view = new BlocksView();
        var light = new SubLevelLighting(true, origin);
        light.seed(BlockPos.ZERO, 15);
        for (var dir : Direction.values()) {
            var local = BlockPos.ZERO.relative(dir);
            view.blocks.put(origin.offset(local), Blocks.STONE.defaultBlockState());
            light.addBlock(local);
        }
        assertTrue(light.step(view, Long.MAX_VALUE));
        assertEquals(15, light.brightness(LightLayer.BLOCK, BlockPos.ZERO));
        assertEquals(0, light.brightness(LightLayer.BLOCK, BlockPos.ZERO.east()));
        assertEquals(0, light.brightness(LightLayer.BLOCK, BlockPos.ZERO.east(2)));
        assertEquals(15, light.brightness(LightLayer.SKY, BlockPos.ZERO.above(2)));
        assertEquals(0, light.brightness(LightLayer.SKY, BlockPos.ZERO.above()));
        assertEquals(0, light.brightness(LightLayer.SKY, BlockPos.ZERO));
    }

    @Test void cappedSkyScanKeepsUnscannedCellsBrightAndScannedDarkCellsDark() {
        var view = new BlocksView() {
            @Override public BlockState getBlockState(BlockPos pos) { return Blocks.STONE.defaultBlockState(); }
        };
        var light = new SubLevelLighting(true);
        // 8 separated 3x3 columns spanning packed Y exhaust the 262144-cell scan.
        for (int x = 0; x <= 80; x += 10) {
            light.addBlock(new BlockPos(x, -2048, 0));
            light.addBlock(new BlockPos(x, 2047, 0));
        }
        assertTrue(light.step(view, Long.MAX_VALUE));
        assertEquals(0, light.brightness(LightLayer.SKY, BlockPos.ZERO));
        assertEquals(15, light.brightness(LightLayer.SKY, new BlockPos(80, 0, 0)));
        for (int y : new int[]{-2049, 2048}) {
            var outside = new BlockPos(80, y, 0);
            assertEquals(0, light.brightness(LightLayer.SKY, outside));
            assertEquals(0, light.brightness(LightLayer.BLOCK, outside));
        }
    }

    @Test void lowestColumnStopsAtThePackedYBoundary() {
        var view = new BlocksView() {
            @Override public BlockState getBlockState(BlockPos pos) {
                assertTrue(pos.getY() >= -2048 && pos.getY() <= 2047, () -> "out-of-range scan " + pos);
                return Blocks.STONE.defaultBlockState();
            }
        };
        var light = new SubLevelLighting(true);
        var bottom = new BlockPos(0, -2048, 0);
        light.addBlock(bottom);
        assertTrue(light.step(view, Long.MAX_VALUE));
        assertEquals(0, light.brightness(LightLayer.SKY, bottom));
        assertEquals(15, light.brightness(LightLayer.SKY, new BlockPos(0, 2047, 0)));
    }

    @Test void zeroLightFromAnOpaqueNeighborDoesNotMarkUnscannedSkyAsDark() {
        var view = new BlocksView() {
            @Override public BlockState getBlockState(BlockPos pos) {
                return (pos.getY() <= -2 ? Blocks.STONE : Blocks.AIR).defaultBlockState();
            }
        };
        var light = new SubLevelLighting(true);
        light.addBlock(BlockPos.ZERO);
        assertTrue(light.step(view, Long.MAX_VALUE));
        assertEquals(15, light.brightness(LightLayer.SKY, BlockPos.ZERO.below(2)));
    }

    @Test void skylightDiffusesUnderCanopyAndStaysOffInSkylessDimensions() {
        var view = new BlocksView();
        var light = new SubLevelLighting(true);
        var dark = new SubLevelLighting(false);
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
            var roof = new BlockPos(x, 1, z);
            view.blocks.put(roof, Blocks.STONE.defaultBlockState());
            light.addBlock(roof); dark.addBlock(roof);
        }
        assertTrue(light.step(view, Long.MAX_VALUE));
        assertTrue(dark.step(view, Long.MAX_VALUE));
        assertEquals(15, light.brightness(LightLayer.SKY, new BlockPos(0, 2, 0)));
        assertEquals(15, light.brightness(LightLayer.SKY, new BlockPos(3, 0, 0)));
        assertEquals(0, light.brightness(LightLayer.SKY, new BlockPos(0, 1, 0)));
        int shade = light.brightness(LightLayer.SKY, BlockPos.ZERO);
        assertTrue(shade > 0 && shade < 15, "a canopy should shade without making the open space pitch-black: " + shade);
        assertEquals(shade << 4, light.sample(BlockPos.ZERO.above(), Direction.DOWN, 0));
        assertEquals(0, dark.brightness(LightLayer.SKY, BlockPos.ZERO.above(10)));
    }

    @Test void lightUsesFullUnsignedByteRange() {
        for (int level = 0; level <= 15; level++) {
            int encoded = Byte.toUnsignedInt((byte) SubLevelLighting.unorm(level));
            assertEquals(level / 15.0, encoded / 255.0, 1e-10);
        }
    }

    @Test void sampleMatchesReferenceAcrossAllSixFacesNullAndYBoundaries() {
        var view = new BlocksView();
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
            view.blocks.put(new BlockPos(x, 1, z), Blocks.STONE.defaultBlockState());
        }
        view.blocks.put(new BlockPos(0, -2048, 0), Blocks.STONE.defaultBlockState());
        view.blocks.put(new BlockPos(0, 2047, 0), Blocks.STONE.defaultBlockState());

        for (boolean hasSky : new boolean[]{true, false}) {
            var light = new SubLevelLighting(hasSky);
            for (var pos : view.blocks.keySet()) light.addBlock(pos);
            light.seed(new BlockPos(0, 0, 0), 12);
            light.seed(new BlockPos(0, -2048, 1), 15);
            light.seed(new BlockPos(0, 2047, 1), 15);
            assertTrue(light.step(view, Long.MAX_VALUE));

            var probes = List.of(
                    new BlockPos(0, 0, 0),
                    new BlockPos(1, 0, 0),
                    new BlockPos(0, 2, 0),
                    new BlockPos(0, -2048, 0),
                    new BlockPos(0, -2047, 0),
                    new BlockPos(0, -2049, 0),
                    new BlockPos(0, 2047, 0),
                    new BlockPos(0, 2046, 0),
                    new BlockPos(0, 2048, 0),
                    new BlockPos(10, 0, 10)
            );
            Direction[] faces = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
            for (var pos : probes) {
                for (var face : faces) {
                    for (int emission : new int[]{-1, 0, 5, 15, 20}) {
                        int expected = referenceSample(light, pos, face, emission);
                        int actual = light.sample(pos, face, emission);
                        assertEquals(expected, actual,
                                "hasSky=" + hasSky + " pos=" + pos + " face=" + face + " emission=" + emission);
                    }
                }
            }
        }
    }

    private static int referenceSample(SubLevelLighting light, BlockPos pos, Direction face, int emission) {
        int bl = Math.max(0, Math.min(15, emission)), sl = 0;
        if (face != null) {
            var neighbor = pos.relative(face);
            return Math.max(bl, light.brightness(LightLayer.BLOCK, neighbor))
                    | (light.brightness(LightLayer.SKY, neighbor) << 4);
        }
        for (var side : Direction.values()) {
            var neighbor = pos.relative(side);
            bl = Math.max(bl, light.brightness(LightLayer.BLOCK, neighbor));
            sl = Math.max(sl, light.brightness(LightLayer.SKY, neighbor));
        }
        return bl | (sl << 4);
    }
}
