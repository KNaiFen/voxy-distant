package dev.voxydistant.client.objects;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;

/** Lighting around occupied columns and lamps; no allocation scales with the enclosing volume. */
final class SubLevelLighting {
    private static final int MAX_CELLS = 262_144;
    private static final Direction[] SIDES = Direction.values();
    private static final class Column {
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        void include(int y) { min = Math.min(min, y); max = Math.max(max, y); }
    }

    private final boolean hasSky;
    private final BlockPos origin;
    private final Long2ByteOpenHashMap emissions = new Long2ByteOpenHashMap(), block = new Long2ByteOpenHashMap(), sky = new Long2ByteOpenHashMap();
    private final Long2ObjectLinkedOpenHashMap<Column> columns = new Long2ObjectLinkedOpenHashMap<>();
    private final LongArrayFIFOQueue lamps = new LongArrayFIFOQueue(), daylight = new LongArrayFIFOQueue();
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(), logicalPos = new BlockPos.MutableBlockPos();
    private ObjectIterator<it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<Column>> scan;
    private Column column;
    private int x, y, z, direct, scanned;
    private boolean skyScanned;

    SubLevelLighting(boolean hasSky) {
        this(hasSky, BlockPos.ZERO);
    }

    SubLevelLighting(boolean hasSky, BlockPos origin) {
        this.hasSky = hasSky;
        this.origin = origin;
        sky.defaultReturnValue((byte) -1);
    }

    void addBlock(BlockPos pos) {
        if (!hasSky) return;
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
            columns.computeIfAbsent(ChunkPos.asLong(pos.getX() + x, pos.getZ() + z), ignored -> new Column()).include(pos.getY());
    }

    void seed(BlockPos pos, int emission) {
        emission = clampLight(emission);
        if (emission <= 0 || !validY(pos.getY())) return;
        long key = pos.asLong();
        if (emission <= emissions.get(key)) return;
        emissions.put(key, (byte) emission);
        offer(block, lamps, key, emission);
    }

    boolean step(BlockGetter view, long deadline) {
        while (System.nanoTime() < deadline) {
            if (!lamps.isEmpty()) spread(view, block, lamps, false);
            else if (!hasSky) return true;
            else if (!skyScanned) scanSky(view);
            else if (!daylight.isEmpty()) spread(view, sky, daylight, true);
            else return true;
        }
        return false;
    }

    private void scanSky(BlockGetter view) {
        if (scan == null) scan = columns.long2ObjectEntrySet().fastIterator();
        if (scanned == MAX_CELLS || column == null && !scan.hasNext()) { skyScanned = true; scan = null; return; }
        if (column == null) {
            var entry = scan.next();
            column = entry.getValue(); x = ChunkPos.getX(entry.getLongKey()); z = ChunkPos.getZ(entry.getLongKey());
            y = Math.min(2047, column.max + 1); direct = 15;
        }
        pos.set(x, y, z);
        direct = Math.max(0, direct - opacity(view, pos));
        // Record even zero so a fully shaded cell is distinct from unscanned sky.
        sky.put(pos.asLong(), (byte) direct);
        if (direct > 1) daylight.enqueue(pos.asLong());
        scanned++;
        if (--y < Math.max(-2048, column.min - 1)) column = null;
    }

    private void spread(BlockGetter view, Long2ByteOpenHashMap levels, LongArrayFIFOQueue pending, boolean sun) {
        long key = pending.dequeueLong();
        int level = levels.get(key);
        if (level <= 1) return;
        int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
        for (var side : SIDES) {
            if (sun && side == Direction.UP) continue;
            pos.set(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ());
            if (!validY(pos.getY())) continue;
            long adjacent = pos.asLong();
            if (sun && !columns.containsKey(ChunkPos.asLong(pos.getX(), pos.getZ()))) continue;
            int next = level - Math.max(1, opacity(view, pos));
            offer(levels, pending, adjacent, next);
        }
    }

    private static void offer(Long2ByteOpenHashMap levels, LongArrayFIFOQueue pending, long key, int value) {
        if (value <= 0 || value <= levels.get(key) || levels.size() >= MAX_CELLS && !levels.containsKey(key)) return;
        levels.put(key, (byte) value);
        if (value > 1) pending.enqueue(key);
    }

    private int opacity(BlockGetter view, BlockPos pos) {
        logicalPos.setWithOffset(origin, pos);
        return clampLight(view.getBlockState(logicalPos).getLightBlock(view, logicalPos));
    }

    private static int clampLight(int value) { return Math.max(0, Math.min(15, value)); }
    private static boolean validY(int y) { return y >= -2048 && y <= 2047; }

    int emission(BlockPos pos) { return validY(pos.getY()) ? emissions.get(pos.asLong()) : 0; }
    int brightness(LightLayer layer, BlockPos pos) {
        return brightness(layer, pos.getX(), pos.getY(), pos.getZ());
    }

    int brightness(LightLayer layer, int x, int y, int z) {
        if (layer == LightLayer.BLOCK) return validY(y) ? block.get(BlockPos.asLong(x, y, z)) : 0;
        if (!hasSky || !validY(y)) return 0;
        Column column = columns.get(ChunkPos.asLong(x, z));
        if (column == null || y > column.max) return 15;
        int value = sky.get(BlockPos.asLong(x, y, z));
        return value < 0 ? 15 : value;
    }

    int sample(BlockPos pos, Direction face, int emission) {
        int bl = clampLight(emission), sl = 0;
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (face != null) {
            int nx = x + face.getStepX(), ny = y + face.getStepY(), nz = z + face.getStepZ();
            return Math.max(bl, brightness(LightLayer.BLOCK, nx, ny, nz)) | (brightness(LightLayer.SKY, nx, ny, nz) << 4);
        }
        for (var side : SIDES) {
            int nx = x + side.getStepX(), ny = y + side.getStepY(), nz = z + side.getStepZ();
            bl = Math.max(bl, brightness(LightLayer.BLOCK, nx, ny, nz));
            sl = Math.max(sl, brightness(LightLayer.SKY, nx, ny, nz));
        }
        return bl | (sl << 4);
    }

    static int unorm(int level) { return level * 17; }
}
