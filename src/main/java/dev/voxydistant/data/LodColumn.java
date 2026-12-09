package dev.voxydistant.data;

import net.minecraft.world.level.block.state.BlockState;
import java.util.Arrays;
import java.util.List;

/** Immutable column. Each section has a sparse L0..L4 array; null means unavailable, never air. */
public record LodColumn(int x, int z, int minY, long version, List<BlockState> states,
                        List<String> biomes, long[][][] sections) {
    public int mask() {
        int mask = 0;
        for (int l = 0; l < 5; l++) if (sections[0][l] != null) mask |= 1 << l;
        return mask;
    }
    public int minimumLevel() { return Integer.numberOfTrailingZeros(mask()); }
    public long bytes() {
        long n = 1024L + states.size() * 128L + biomes.size() * 128L;
        for (var section : sections) for (var level : section) if (level != null) n += level.length * 8L;
        return n;
    }
    public static long voxel(int state, int biome, int light, int opacity) {
        return (state & 0xffffffL) | ((biome & 0xffffL) << 24) | ((light & 0xffL) << 40) | ((opacity & 0xfL) << 48);
    }
    public static int state(long v) { return (int) (v & 0xffffff); }
    public static int biome(long v) { return (int) ((v >>> 24) & 65535); }
    public static int light(long v) { return (int) ((v >>> 40) & 255); }

    public static long[] reduce(long[] input) {
        long[] result = new long[input.length / 8];
        reduceInto(input, result);
        return result;
    }

    private static long reduceUniformBlock(long v, int waterScale) {
        long selected = (v & 0xffffffL) != 0 ? v : voxel(0, 0, light(v), 0);
        int c = FlatWaterSummary.code(v);
        int code = c == 1 ? 1 : c == waterScale + 1 ? (waterScale << 1) + 1 : 0;
        return FlatWaterSummary.withCode(selected, code);
    }

    public static void reduceInto(long[] input, long[] result) {
        int size = switch (input.length) { case 4096 -> 16; case 512 -> 8; case 64 -> 4; case 8 -> 2;
            default -> throw new IllegalArgumentException("Invalid LOD dimensions"); };
        int out = size >> 1, outCount = input.length >>> 3, waterScale = 16 / size;
        long v0 = input[0];
        boolean uniform = true;
        for (int k = 1; k < input.length; k++) {
            if (input[k] != v0) { uniform = false; break; }
        }
        if (uniform) {
            Arrays.fill(result, 0, outCount, reduceUniformBlock(v0, waterScale));
            return;
        }
        int strideZ = size, strideY = size * size, strideZ2 = strideZ << 1, strideY2 = strideY << 1;
        int outIdx = 0;
        for (int y = 0, sliceBase = 0; y < out; y++, sliceBase += strideY2) {
            for (int z = 0, rowBase = sliceBase; z < out; z++, rowBase += strideZ2) {
                for (int x = 0, i = rowBase; x < out; x++, i += 2) {
                    int upper = i + strideY;
                    long v000 = input[i], v100 = input[i + 1];
                    long v001 = input[i + strideZ], v101 = input[i + strideZ + 1];
                    long v010 = input[upper], v110 = input[upper + 1];
                    long v011 = input[upper + strideZ], v111 = input[upper + strideZ + 1];

                    if (((v000 ^ v100) | (v000 ^ v001) | (v000 ^ v101)
                            | (v000 ^ v010) | (v000 ^ v110) | (v000 ^ v011) | (v000 ^ v111)) == 0L) {
                        result[outIdx++] = reduceUniformBlock(v000, waterScale);
                        continue;
                    }

                    long selected = 0;
                    int bestOpacity = -1, op;
                    // Visit in strictly decreasing tie order (X, Y, Z => 7..0) so opacity > bestOpacity breaks ties identically.
                    op = (v111 & 0xffffffL) != 0 ? (int) ((v111 >>> 48) & 15) : -1; if (op > bestOpacity) { bestOpacity = op; selected = v111; }
                    op = (v110 & 0xffffffL) != 0 ? (int) ((v110 >>> 48) & 15) : -1; if (op > bestOpacity) { bestOpacity = op; selected = v110; }
                    op = (v101 & 0xffffffL) != 0 ? (int) ((v101 >>> 48) & 15) : -1; if (op > bestOpacity) { bestOpacity = op; selected = v101; }
                    op = (v100 & 0xffffffL) != 0 ? (int) ((v100 >>> 48) & 15) : -1; if (op > bestOpacity) { bestOpacity = op; selected = v100; }
                    op = (v011 & 0xffffffL) != 0 ? (int) ((v011 >>> 48) & 15) : -1; if (op > bestOpacity) { bestOpacity = op; selected = v011; }
                    op = (v010 & 0xffffffL) != 0 ? (int) ((v010 >>> 48) & 15) : -1; if (op > bestOpacity) { bestOpacity = op; selected = v010; }
                    op = (v001 & 0xffffffL) != 0 ? (int) ((v001 >>> 48) & 15) : -1; if (op > bestOpacity) { bestOpacity = op; selected = v001; }
                    op = (v000 & 0xffffffL) != 0 ? (int) ((v000 >>> 48) & 15) : -1; if (op > bestOpacity) { bestOpacity = op; selected = v000; }

                    if (bestOpacity < 0) {
                        int l0 = light(v000), l1 = light(v100), l2 = light(v001), l3 = light(v101);
                        int l4 = light(v010), l5 = light(v110), l6 = light(v011), l7 = light(v111);
                        int sky = (l0 & 15) + (l1 & 15) + (l2 & 15) + (l3 & 15) + (l4 & 15) + (l5 & 15) + (l6 & 15) + (l7 & 15);
                        int block = (l0 >>> 4) + (l1 >>> 4) + (l2 >>> 4) + (l3 >>> 4) + (l4 >>> 4) + (l5 >>> 4) + (l6 >>> 4) + (l7 >>> 4);
                        selected = voxel(0, 0, ((block / 8) << 4) | ((sky + 7) / 8), 0);
                    }
                    int code = FlatWaterSummary.merge(waterScale, v000, v100, v001, v101, v010, v110, v011, v111);
                    result[outIdx++] = FlatWaterSummary.withCode(selected, code);
                }
            }
        }
    }
}
