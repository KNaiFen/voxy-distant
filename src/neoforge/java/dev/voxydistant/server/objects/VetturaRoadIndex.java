package dev.voxydistant.server.objects;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

/** Candidate coordinates, separate from all terrain storage. Mutated only on the server thread. */
final class VetturaRoadIndex {
    private static final int MAGIC = 0x56524431;
    private final Map<ResourceLocation, LongSet> dimensions = new HashMap<>();
    private long generation;

    long generation() { return generation; }
    LongSet positions(ResourceLocation dimension) { return dimensions.getOrDefault(dimension, LongSet.of()); }
    boolean observe(ResourceLocation dimension, long pos, boolean present) {
        if (present) {
            if (!dimensions.computeIfAbsent(dimension, ignored -> new LongOpenHashSet()).add(pos)) return false;
        } else {
            var set = dimensions.get(dimension);
            if (set == null || !set.remove(pos)) return false;
            if (set.isEmpty()) dimensions.remove(dimension);
        }
        generation++;
        return true;
    }
    Map<ResourceLocation, long[]> snapshot() {
        var result = new HashMap<ResourceLocation, long[]>();
        dimensions.forEach((key, positions) -> result.put(key, positions.toLongArray()));
        return Map.copyOf(result);
    }
    static Map<ResourceLocation, long[]> load(Path path) throws IOException {
        if (!Files.exists(path)) return Map.of();
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            if (in.readInt() != MAGIC) throw new IOException("Invalid Vettura road index format");
            int count = in.readInt();
            long remaining = Files.size(path) - 8;
            if (count < 0 || count > remaining / 7) throw new IOException("Invalid Vettura road index dimension count");
            var dimensions = new HashMap<ResourceLocation, long[]>();
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                var dimension = ResourceLocation.tryParse(name);
                int size = in.readInt();
                // Resource locations are ASCII, so the modified UTF bytes are the string length.
                remaining -= 6L + name.length();
                if (dimension == null || size < 0 || size > remaining / 8 || dimensions.containsKey(dimension))
                    throw new IOException("Invalid Vettura road index dimension");
                var positions = new long[size];
                for (int j = 0; j < size; j++) positions[j] = in.readLong();
                remaining -= 8L * size;
                dimensions.put(dimension, positions);
            }
            if (remaining != 0 || in.read() != -1) throw new IOException("Trailing Vettura road index data");
            return dimensions;
        }
    }
    static void save(Path path, Map<ResourceLocation, long[]> dimensions) throws IOException {
        Files.createDirectories(path.getParent());
        var temp = path.resolveSibling(path.getFileName() + ".tmp");
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
            out.writeInt(MAGIC); out.writeInt(dimensions.size());
            for (var dimension : dimensions.entrySet()) {
                out.writeUTF(dimension.getKey().toString()); out.writeInt(dimension.getValue().length);
                for (long pos : dimension.getValue()) out.writeLong(pos);
            }
        }
        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    static long[] pieceCandidates(Path path) throws IOException {
        if (!Files.exists(path)) return new long[0];
        var positions = new LongOpenHashSet();
        var pieces = NbtIo.readCompressed(path, NbtAccounter.create(64L << 20)).getCompound("data").getList("Pieces", Tag.TAG_COMPOUND);
        for (int i = 0; i < pieces.size(); i++) {
            var spots = pieces.getCompound(i).getList("Spots", Tag.TAG_COMPOUND);
            for (int j = 0; j < spots.size(); j++) {
                var spot = spots.getCompound(j);
                if (spot.contains("Pos", Tag.TAG_LONG)) {
                    var pos = BlockPos.of(spot.getLong("Pos"));
                    positions.add(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
                }
            }
        }
        return positions.toLongArray();
    }
}
