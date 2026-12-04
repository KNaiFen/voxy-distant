package dev.voxydistant.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Optional;
import java.util.NoSuchElementException;

/** Small, deterministic helpers shared by maintenance commands and tests. */
public final class MaintenanceSupport {
    private static final int REGION_HEADER_BYTES = 4096;

    private MaintenanceSupport() {}

    public record Region(int x, int z) {}

    public record RegionHeader(int columns, long sectors) {}

    @FunctionalInterface
    public interface ChunkFilter {
        boolean test(int chunkX, int chunkZ);
    }

    public static Optional<Region> parseRegionFileName(String name) {
        if (name == null || !name.matches("r\\.-?[0-9]+\\.-?[0-9]+\\.mca")) return Optional.empty();
        String[] parts = name.substring(2, name.length() - 4).split("\\.", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return Optional.empty();
        try { return Optional.of(new Region(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]))); }
        catch (NumberFormatException ignored) { return Optional.empty(); }
    }

    /**
     * Reads only the 4 KiB Anvil location table at the start of a region file to count
     * non-empty chunk columns without opening a full {@code RegionFile} or inflating NBT.
     */
    public static RegionHeader inspectRegionHeader(Path file, int regionX, int regionZ, byte[] buffer, ChunkFilter excluded) throws IOException {
        return inspectRegionSlots(file, regionX, regionZ, buffer, excluded, null);
    }

    /**
     * Reads only the 4 KiB Anvil location table at the start of a region file, optionally
     * populating {@code present} (indexed by {@code localX | (localZ << 5)}) for every valid,
     * non-excluded chunk column.
     */
    public static RegionHeader inspectRegionSlots(Path file, int regionX, int regionZ, byte[] buffer,
                                                  ChunkFilter excluded, boolean[] present) throws IOException {
        if (buffer == null || buffer.length < REGION_HEADER_BYTES) {
            throw new IllegalArgumentException("Header buffer must hold at least 4096 bytes");
        }
        if (present != null) {
            if (present.length < 1024) {
                throw new IllegalArgumentException("Slot presence array must hold at least 1024 entries");
            }
            Arrays.fill(present, 0, 1024, false);
        }
        long fileSize = Files.size(file);
        if (fileSize < REGION_HEADER_BYTES) return new RegionHeader(0, 0);
        int read = 0;
        try (InputStream in = Files.newInputStream(file)) {
            while (read < REGION_HEADER_BYTES) {
                int n = in.read(buffer, read, REGION_HEADER_BYTES - read);
                if (n < 0) break;
                read += n;
            }
        }
        if (read < REGION_HEADER_BYTES) return new RegionHeader(0, 0);
        long totalSectors = fileSize >>> 12;
        int baseX = regionX << 5;
        int baseZ = regionZ << 5;
        int columns = 0;
        long sectors = 0;
        for (int localZ = 0; localZ < 32; localZ++) {
            int rowOffset = localZ << 5;
            for (int localX = 0; localX < 32; localX++) {
                int slot = rowOffset + localX;
                int off = slot << 2;
                int location = ((buffer[off] & 0xFF) << 24)
                        | ((buffer[off + 1] & 0xFF) << 16)
                        | ((buffer[off + 2] & 0xFF) << 8)
                        | (buffer[off + 3] & 0xFF);
                if (location == 0) continue;
                int sectorOffset = location >>> 8;
                int sectorCount = location & 0xFF;
                if (sectorOffset < 2 || sectorCount == 0 || (long) sectorOffset + sectorCount > totalSectors) continue;
                if (excluded != null && excluded.test(baseX + localX, baseZ + localZ)) continue;
                if (present != null) present[slot] = true;
                columns++;
                sectors += sectorCount;
            }
        }
        return new RegionHeader(columns, sectors);
    }

    public record Coordinate(int dx, int dz) {}

    public static Iterable<Coordinate> circularCoordinates(int radius) {
        validateRadius(radius);
        return () -> new Iterator<>() {
            private final long squared = (long) radius * radius;
            private int dx = -radius;
            private int dz = -radius;
            private Coordinate next = findNext();

            private Coordinate findNext() {
                while (dz <= radius) {
                    int currentDx = dx;
                    int currentDz = dz;
                    if (dx++ >= radius) {
                        dx = -radius;
                        dz++;
                    }
                    if ((long) currentDx * currentDx + (long) currentDz * currentDz <= squared) {
                        return new Coordinate(currentDx, currentDz);
                    }
                }
                return null;
            }

            @Override
            public boolean hasNext() {
                return next != null;
            }

            @Override
            public Coordinate next() {
                if (next == null) throw new NoSuchElementException();
                Coordinate result = next;
                next = findNext();
                return result;
            }
        };
    }

    public static long circularCoordinateCount(int radius) {
        validateRadius(radius);
        long squared = (long) radius * radius, count = 0;
        for (int dz = -radius; dz <= radius; dz++)
            count += 2 * (long) Math.sqrt(squared - (long) dz * dz) + 1;
        return count;
    }

    private static void validateRadius(int radius) {
        if (radius < 1 || radius > 2048) throw new IllegalArgumentException("半径必须在 1～2048 之间");
    }
}
