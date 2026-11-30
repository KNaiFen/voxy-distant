package dev.voxydistant.server;

import com.simibubi.create.content.trains.track.ITrackBlock;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import dev.voxydistant.objects.TrackPackets;
import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.generation.ChunkSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import java.util.*;

/** Small Create-only extraction adapter; worker inputs contain no live world references. */
final class StraightTrackReader {
    static boolean mayHaveTracks(LevelChunkSection section) {
        return !section.hasOnlyAir() && section.getStates().maybeHas(state -> state.getBlock() instanceof ITrackBlock);
    }
    /** Only the registered Create track BE with no data-dependent geometry is safe as a state-only model. */
    static Set<Integer> supportedSaved(TrackData.ChunkKey key, CompoundTag chunk) {
        var result = new HashSet<Integer>();
        var trackId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(com.simibubi.create.AllBlockEntityTypes.TRACK.get()).toString();
        for (var tag : chunk.getList("block_entities", Tag.TAG_COMPOUND)) {
            var block = (CompoundTag)tag;
            if (!block.contains("id", Tag.TAG_STRING) || !trackId.equals(block.getString("id"))
                    || !block.contains("x", Tag.TAG_INT) || !block.contains("y", Tag.TAG_INT) || !block.contains("z", Tag.TAG_INT)
                    || block.contains("Smoothing") || block.contains("Casing")) continue;
            int x = block.getInt("x"), y = block.getInt("y"), z = block.getInt("z");
            if (x >> 4 == key.x() && z >> 4 == key.z() && y >= -2048 && y <= 2047) result.add(pack(new BlockPos(x, y, z)));
        }
        return Set.copyOf(result);
    }
    static Set<Integer> unsupported(LevelChunk chunk) {
        var result = new HashSet<Integer>();
        for (var entry : chunk.getBlockEntities().entrySet()) if (entry.getValue() instanceof TrackBlockEntity track
                && (track.isTilted() || track.saveWithoutMetadata(track.getLevel().registryAccess()).contains("Casing"))) result.add(pack(entry.getKey()));
        return Set.copyOf(result);
    }
    static TrackData.StraightChunk read(TrackData.ChunkKey key, long version, List<ChunkSnapshot> snapshots, Set<Integer> unsupported, Set<Integer> supportedSaved, boolean saved) {
        var blocks = new ArrayList<TrackData.Block>(); var states = new HashSet<BlockState>(); int skipped = 0;
        for (var section : snapshots) {
            if (!section.blocks().maybeHas(state -> state.getBlock() instanceof ITrackBlock)) continue;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            var state = section.blocks().get(x, y, z);
            if (!(state.getBlock() instanceof ITrackBlock)) continue;
            int worldY = section.y() * 16 + y, pos = x | z << 4 | (worldY + 2048) << 8;
            if (worldY < -2048 || worldY > 2047 || unsupported.contains(pos)
                    || saved && state.hasProperty(TrackBlock.HAS_BE) && state.getValue(TrackBlock.HAS_BE) && !supportedSaved.contains(pos)) { skipped++; continue; }
            states.add(state);
            if (blocks.size() == 4096 || states.size() > 256) return new TrackData.StraightChunk(key, version, List.of(), Math.min(65536, skipped + blocks.size() + 1));
            blocks.add(new TrackData.Block(pos, state));
            }
        }
        var value = new TrackData.StraightChunk(key, version, List.copyOf(blocks), Math.min(65536, skipped));
        return TrackPackets.straightBytes(value) > 65536 ? new TrackData.StraightChunk(key, version, List.of(), Math.min(65536, skipped + blocks.size())) : value;
    }
    private static int pack(BlockPos pos) { return (pos.getX() & 15) | (pos.getZ() & 15) << 4 | (pos.getY() + 2048) << 8; }
}
