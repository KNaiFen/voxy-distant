package dev.voxydistant.server;

import com.mojang.serialization.Codec;
import dev.voxydistant.objects.VetturaRoadBlocks;
import dev.voxydistant.objects.VetturaRoadData;
import dev.voxydistant.objects.VetturaRoadData.ChunkKey;
import dev.voxydistant.objects.VetturaRoadData.Entry;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

final class VetturaRoadReader {
    record Sample(boolean hasRoad, VetturaRoadData.Chunk chunk) {}
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final Codec<PalettedContainer<BlockState>> BLOCKS = PalettedContainer.codecRW(
            Block.BLOCK_STATE_REGISTRY, BlockState.CODEC, PalettedContainer.Strategy.SECTION_STATES, AIR);

    private VetturaRoadReader() {}

    static final class Live {
        private Iterator<BlockPos> positions;
        private final List<Entry> entries = new ArrayList<>();
        private int skipped, section;
        private boolean present;

        boolean step(ServerLevel level, LevelChunk live) {
            long deadline = System.nanoTime() + 500_000;
            if (positions == null) positions = live.getBlockEntitiesPos().iterator();
            while (positions.hasNext() && System.nanoTime() < deadline) {
                var pos = positions.next();
                var state = live.getBlockState(pos);
                if (!VetturaRoadBlocks.isRoadBlock(state)) continue;
                present = true;
                if (entries.size() == VetturaRoadData.MAX_ENTRIES || pos.getY() < -2048 || pos.getY() > 2047) {
                    skipped++; continue;
                }
                var entity = live.getBlockEntities().get(pos);
                var tag = entity == null ? live.getBlockEntityNbt(pos) : entity.saveWithoutMetadata(level.registryAccess());
                if (tag == null) { skipped++; continue; }
                boolean marking = VetturaRoadBlocks.isMarking(state);
                int block = level.getBrightness(LightLayer.BLOCK, pos), sky = level.getBrightness(LightLayer.SKY, pos);
                var above = pos.above();
                if (!live.getBlockState(above).canOcclude()) {
                    block = Math.max(block, level.getBrightness(LightLayer.BLOCK, above));
                    sky = Math.max(sky, level.getBrightness(LightLayer.SKY, above));
                }
                entries.add(new Entry(VetturaRoadData.pack(pos), marking, state, block | sky << 4,
                        marking ? live.getBlockState(pos.below()) : null, VetturaRoadData.appearance(tag, marking)));
            }
            if (positions.hasNext()) return false;
            while (!present && section < live.getSectionsCount() && System.nanoTime() < deadline) {
                var states = live.getSections()[section++].getStates();
                if (!states.maybeHas(VetturaRoadBlocks::isRoadBlock)) continue;
                // Live palettes may retain removed states, and global palettes always answer "maybe".
                var found = new boolean[1];
                states.count((state, count) -> {
                    if (count != 0 && VetturaRoadBlocks.isRoadBlock(state)) found[0] = true;
                });
                if (found[0]) { present = true; skipped++; }
            }
            return present || section == live.getSectionsCount();
        }

        Sample result() {
            return new Sample(present, new VetturaRoadData.Chunk(Math.min(65536, skipped), List.copyOf(entries)));
        }
    }

    /** An absent, partial or malformed saved chunk cannot certify that a candidate has no roads. */
    static Sample saved(ChunkKey key, CompoundTag tag, int minSection, int sectionCount, boolean hasSky) {
        if (!RegionNbtImporter.isFullChunk(key.x(), key.z(), tag) || !tag.contains("sections", Tag.TAG_LIST)
                || !tag.contains("block_entities", Tag.TAG_LIST)) return null;
        var sections = tag.getList("sections", Tag.TAG_COMPOUND);
        var sectionTags = new HashMap<Integer, CompoundTag>();
        var skyLayers = new java.util.TreeMap<Integer, byte[]>();
        boolean present = false;
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.getCompound(i);
            if (!section.contains("Y", Tag.TAG_BYTE) || sectionTags.put((int)section.getByte("Y"), section) != null) return null;
            int y = section.getByte("Y");
            if (hasSky && section.contains("SkyLight")) skyLayers.put(y, lightArray(section, "SkyLight"));
            if (!section.contains("block_states")) continue; // Light-only or omitted air sections have no states.
            if (!section.contains("block_states", Tag.TAG_COMPOUND) || y < minSection || y >= minSection + sectionCount) return null;
            var states = section.getCompound("block_states");
            var palette = states.getList("palette", Tag.TAG_COMPOUND);
            if (palette.isEmpty()) return null;
            for (int n = 0; n < palette.size(); n++) {
                var item = palette.getCompound(n);
                if (!item.contains("Name", Tag.TAG_STRING)) return null;
                var name = item.getString("Name");
                if (name.equals(VetturaRoadBlocks.SHAPE_ID) || name.equals(VetturaRoadBlocks.MARKING_ID)) present = true;
            }
        }
        var blocks = new HashMap<Integer, PalettedContainer<BlockState>>();
        var entries = new ArrayList<Entry>();
        int skipped = 0;
        var entities = tag.getList("block_entities", Tag.TAG_COMPOUND);
        var seen = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
        for (int i = 0; i < entities.size(); i++) {
            var entity = entities.getCompound(i);
            var id = entity.getString("id");
            boolean marking = id.equals(VetturaRoadBlocks.MARKING_ID);
            if (!marking && !id.equals(VetturaRoadBlocks.SHAPE_ID)) continue;
            if (!entity.contains("x", Tag.TAG_INT) || !entity.contains("y", Tag.TAG_INT) || !entity.contains("z", Tag.TAG_INT)) return null;
            var pos = new BlockPos(entity.getInt("x"), entity.getInt("y"), entity.getInt("z"));
            if (pos.getX() >> 4 != key.x() || pos.getZ() >> 4 != key.z()) return null;
            if (entries.size() == VetturaRoadData.MAX_ENTRIES || pos.getY() < -2048 || pos.getY() > 2047) { skipped++; continue; }
            var state = state(sectionTags, blocks, pos);
            if (!VetturaRoadBlocks.isRoadBlock(state) || marking != VetturaRoadBlocks.isMarking(state)) continue;
            int packed = VetturaRoadData.pack(pos);
            if (!seen.add(packed)) return null;
            int block = light(sectionTags, pos, "BlockLight");
            int sky = hasSky ? sky(skyLayers, pos) : 0;
            var above = pos.above();
            if (!state(sectionTags, blocks, above).canOcclude()) {
                block = Math.max(block, light(sectionTags, above, "BlockLight"));
                if (hasSky) sky = Math.max(sky, sky(skyLayers, above));
            }
            entries.add(new Entry(packed, marking, state, block | sky << 4, marking ? state(sectionTags, blocks, pos.below()) : null,
                    VetturaRoadData.appearance(entity, marking)));
        }
        if (present && entries.isEmpty() && skipped == 0) skipped++;
        return new Sample(present, new VetturaRoadData.Chunk(Math.min(65536, skipped), List.copyOf(entries)));
    }

    private static BlockState state(Map<Integer, CompoundTag> sections, Map<Integer, PalettedContainer<BlockState>> blocks, BlockPos pos) {
        int y = pos.getY() >> 4;
        var section = sections.get(y);
        if (section == null || !section.contains("block_states")) return AIR;
        return blocks.computeIfAbsent(y, ignored -> BLOCKS.parse(NbtOps.INSTANCE, section.get("block_states")).getOrThrow())
                .get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }
    private static int light(Map<Integer, CompoundTag> sections, BlockPos pos, String name) {
        var section = sections.get(pos.getY() >> 4);
        if (section == null) return 0;
        var bytes = lightArray(section, name);
        return bytes.length == 0 ? 0 : nibble(bytes, pos, pos.getY() & 15);
    }
    private static int sky(java.util.NavigableMap<Integer, byte[]> layers, BlockPos pos) {
        int y = pos.getY() >> 4;
        var next = layers.ceilingEntry(y);
        return next == null ? 15 : nibble(next.getValue(), pos, next.getKey() == y ? pos.getY() & 15 : 0);
    }
    private static byte[] lightArray(CompoundTag section, String name) {
        var bytes = section.getByteArray(name);
        if (section.contains(name) && bytes.length != DataLayer.SIZE) throw new IllegalArgumentException("Invalid saved road light array");
        return bytes;
    }
    private static int nibble(byte[] bytes, BlockPos pos, int y) {
        int index = y << 8 | (pos.getZ() & 15) << 4 | (pos.getX() & 15);
        return (bytes[index >>> 1] >>> ((index & 1) << 2)) & 15;
    }
}
