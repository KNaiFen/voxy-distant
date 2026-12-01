package dev.voxydistant.objects.sable;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.List;
import java.util.UUID;

public final class SubLevelData {
    private SubLevelData() {}

    public record Key(UUID id, String dimension) {}
    public record Pose(Key key, long tick, double x, double y, double z,
                       float qx, float qy, float qz, float qw, double rx, double ry, double rz,
                       float boundingRadius, int shapeVersion, boolean dormant) {}
    public record Block(int dx, int dy, int dz, BlockState state) {
        public Block { checkOffset(dx, dy, dz); }
        public long pos() { return BlockPos.asLong(dx, dy, dz); }
    }
    public record LightEmitter(int dx, int dy, int dz, int emission) {
        public LightEmitter {
            checkOffset(dx, dy, dz);
            if (emission < 1 || emission > 15) throw new IllegalArgumentException("Invalid sublevel light emission");
        }
        public long pos() { return BlockPos.asLong(dx, dy, dz); }
    }
    public record BlockEntityTag(int dx, int dy, int dz, CompoundTag tag) {
        public BlockEntityTag {
            checkOffset(dx, dy, dz);
            java.util.Objects.requireNonNull(tag);
        }
        public long pos() { return BlockPos.asLong(dx, dy, dz); }
    }
    public record SubContraption(float tx, float ty, float tz, float qx, float qy, float qz, float qw,
                                 List<Block> blocks, List<LightEmitter> emitters, List<BlockEntityTag> blockEntities) {
        public SubContraption {
            double norm = (double) qx*qx + (double) qy*qy + (double) qz*qz + (double) qw*qw;
            if (!Float.isFinite(tx) || !Float.isFinite(ty) || !Float.isFinite(tz) || !(norm >= .9 && norm <= 1.1))
                throw new IllegalArgumentException("Invalid sublevel contraption transform");
            float scale = (float) (1 / Math.sqrt(norm));
            qx *= scale; qy *= scale; qz *= scale; qw *= scale;
            blocks = List.copyOf(blocks); emitters = List.copyOf(emitters); blockEntities = List.copyOf(blockEntities);
        }
    }
    public record Shape(UUID id, int version, int originX, int originY, int originZ, List<Block> blocks,
                        List<LightEmitter> emitters, List<BlockEntityTag> blockEntities, List<SubContraption> contraptions) {
        public Shape {
            blocks = List.copyOf(blocks); emitters = List.copyOf(emitters);
            blockEntities = List.copyOf(blockEntities); contraptions = List.copyOf(contraptions);
        }
        public Shape(UUID id, int version, int x, int y, int z, List<Block> blocks) {
            this(id, version, x, y, z, blocks, List.of(), List.of(), List.of());
        }
    }
    private static void checkOffset(int x, int y, int z) {
        if (x < -4096 || x > 4096 || z < -4096 || z > 4096 || y < -2047 || y > 2047)
            throw new IllegalArgumentException("Sublevel block offset out of bounds");
    }

    public static int midpoint(int min, int max) { return (int) (((long) min + max) >> 1); }

    public static Vector3d anchorWorld(double px, double py, double pz, float qx, float qy, float qz, float qw,
                                       double rx, double ry, double rz, int originX, int originY, int originZ, Vector3d dest) {
        dest.set(originX - rx, originY - ry, originZ - rz);
        return new Quaterniond(qx, qy, qz, qw).normalize().transformUnit(dest).add(px, py, pz);
    }

    public static Vector3d contraptionTranslation(Vector3d anchor, Quaterniondc rotation, Quaternionfc tilt, Vector3fc pivot) {
        var center = rotation.transform(new Vector3d(.5));
        var translation = new Vector3d(anchor).add(.5, .5, .5).sub(center);
        if (tilt != null) {
            var offset = tilt.transform(new Vector3f(pivot)).sub(pivot);
            translation.add(offset.x, offset.y, offset.z);
        }
        return translation;
    }
}
