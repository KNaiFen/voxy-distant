package dev.voxydistant.server;

import com.simibubi.create.content.trains.track.ITrackBlock;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import dev.voxydistant.objects.TrackPackets;
import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.generation.ChunkSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import java.util.*;

/** Small Create-only extraction adapter; worker inputs contain no live world references. */
final class StraightTrackReader {
    static Set<Integer> unsupported(LevelChunk chunk) {
        var result = new HashSet<Integer>();
        for (var entry : chunk.getBlockEntities().entrySet()) if (entry.getValue() instanceof TrackBlockEntity track
                && (track.isTilted() || track.saveWithoutMetadata().contains("Casing"))) result.add(pack(entry.getKey()));
        return Set.copyOf(result);
    }
    static TrackData.StraightChunk read(TrackData.ChunkKey key, long version, List<ChunkSnapshot> snapshots, Set<Integer> unsupported, boolean saved) {
        var blocks = new ArrayList<TrackData.Block>(); var states = new HashSet<BlockState>(); int skipped = 0;
        for (var section : snapshots) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            var state = section.blocks().get(x, y, z);
            if (!(state.getBlock() instanceof ITrackBlock)) continue;
            int worldY = section.y() * 16 + y, pos = x | z << 4 | (worldY + 2048) << 8;
            if (worldY < -2048 || worldY > 2047 || unsupported.contains(pos)
                    || saved && state.hasProperty(TrackBlock.HAS_BE) && state.getValue(TrackBlock.HAS_BE)) { skipped++; continue; }
            states.add(state);
            if (blocks.size() == 4096 || states.size() > 256) return new TrackData.StraightChunk(key, version, List.of(), Math.min(65536, skipped + blocks.size() + 1));
            blocks.add(new TrackData.Block(pos, state));
        }
        var value = new TrackData.StraightChunk(key, version, List.copyOf(blocks), Math.min(65536, skipped));
        return TrackPackets.straightBytes(value) > 65536 ? new TrackData.StraightChunk(key, version, List.of(), Math.min(65536, skipped + blocks.size())) : value;
    }
    private static int pack(BlockPos pos) { return (pos.getX() & 15) | (pos.getZ() & 15) << 4 | (pos.getY() + 2048) << 8; }
}
