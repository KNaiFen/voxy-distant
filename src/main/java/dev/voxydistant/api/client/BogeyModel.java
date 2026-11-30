package dev.voxydistant.api.client;

import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import dev.voxydistant.platform.ModelDataAccess;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Client-only asset contract. Models are read on the render owner, once per resource generation.
 * Parts remain in local coordinates; pose must return snapshots, never mutate previously returned matrices. */
public interface BogeyModel extends ModelDataAccess {
    int parts();
    BakedModel model(int part);
    default BlockState state(int part) { return Blocks.AIR.defaultBlockState(); }
    default float u(int part, float u) { return u; }
    default float v(int part, float v) { return v; }
    /** Envelope of all animated vertices around BogeyStyle's local origin. */
    float radius();
    Pose pose(double radians);
    /** Optional reusable storage, owned by a single rendered bogey. */
    default Pose createPose() { return null; }
    default Pose pose(double radians, Pose workspace) { return pose(radians); }
    record Pose(Matrix4fc[] transforms, float[] uvOffsets) {
        public static Pose workspace(int parts, boolean scrolling) {
            var transforms = new Matrix4f[parts];
            for (int i = 0; i < parts; i++) transforms[i] = new Matrix4f();
            return new Pose(transforms, scrolling ? new float[parts * 2] : null);
        }
    }
}
