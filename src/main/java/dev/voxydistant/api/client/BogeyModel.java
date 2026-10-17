package dev.voxydistant.api.client;

import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.client.model.data.ModelData;
import org.joml.Matrix4fc;

/** Client-only asset contract. Models are read on the render owner, once per resource generation.
 * Parts remain in local coordinates; pose must return snapshots, never mutate previously returned matrices. */
public interface BogeyModel {
    int parts();
    BakedModel model(int part);
    default BlockState state(int part) { return Blocks.AIR.defaultBlockState(); }
    default ModelData data() { return ModelData.EMPTY; }
    default float u(int part, float u) { return u; }
    default float v(int part, float v) { return v; }
    /** Envelope of all animated vertices around BogeyStyle's local origin. */
    float radius();
    Pose pose(double radians);
    record Pose(Matrix4fc[] transforms, float[] uvOffsets) {}
}
