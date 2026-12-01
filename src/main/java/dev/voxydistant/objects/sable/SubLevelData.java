package dev.voxydistant.objects.sable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.List;
import java.util.UUID;

public final class SubLevelData {
    private SubLevelData() {}

    public record Key(UUID id, String dimension) {}
    public record Pose(Key key, long tick, double x, double y, double z,
                       float qx, float qy, float qz, float qw, double rx, double ry, double rz,
                       float boundingRadius, int shapeVersion, boolean dormant) {}
    public record Block(int dx, int dy, int dz, BlockState state) {
        public Block {
            if (dx < -4096 || dx > 4096 || dz < -4096 || dz > 4096 || dy < -2047 || dy > 2047)
                throw new IllegalArgumentException("Sublevel block offset out of bounds");
        }
        public long pos() { return BlockPos.asLong(dx, dy, dz); }
    }
    public record Shape(UUID id, int version, int originX, int originY, int originZ, List<Block> blocks) {}

    public static int midpoint(int min, int max) { return (int) (((long) min + max) >> 1); }

    public static Vector3d anchorWorld(double px, double py, double pz, float qx, float qy, float qz, float qw,
                                       double rx, double ry, double rz, int originX, int originY, int originZ, Vector3d dest) {
        dest.set(originX - rx, originY - ry, originZ - rz);
        return new Quaterniond(qx, qy, qz, qw).normalize().transformUnit(dest).add(px, py, pz);
    }
}
