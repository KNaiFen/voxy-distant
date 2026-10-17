package dev.voxydistant.compat.create;

import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllPartialModels;
import com.simibubi.create.AllSpriteShifts;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.createmod.ponder.render.VirtualRenderHelper;
import net.minecraftforge.client.model.data.ModelData;
import dev.voxydistant.api.client.BogeyModel;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Create standard palettes. Add-on models belong to separately installed patches. */
public final class CreateBogeyModels implements BogeyModel {
    private final boolean large;
    public CreateBogeyModels(boolean large) { this.large = large; }
    public ModelData data() { return VirtualRenderHelper.VIRTUAL_DATA; }
    public int parts() { return this.large ? 9 : 5; }
    public float radius() { return 3; }
    public float u(int part, float u) { return this.large && part == 5 ? u - AllSpriteShifts.BOGEY_BELT.getOriginal().getU0() + AllSpriteShifts.BOGEY_BELT.getTarget().getU0() : u; }
    public float v(int part, float v) { return this.large && part == 5 ? v - AllSpriteShifts.BOGEY_BELT.getOriginal().getV0() + AllSpriteShifts.BOGEY_BELT.getTarget().getV0() : v; }
    public BlockState state(int part) {
        return part < 2 || large && part < 4
                ? AllBlocks.SHAFT.getDefaultState().setValue(RotatedPillarBlock.AXIS, part < 2 ? Direction.Axis.Z : Direction.Axis.X)
                : Blocks.AIR.defaultBlockState();
    }
    public BakedModel model(int part) {
        if (part < 2 || large && part < 4) {
            return Minecraft.getInstance().getBlockRenderer().getBlockModel(this.state(part));
        }
        if (!large) return (part == 2 ? AllPartialModels.BOGEY_FRAME : AllPartialModels.SMALL_BOGEY_WHEELS).get();
        return switch (part) {
            case 4 -> AllPartialModels.BOGEY_DRIVE.get();
            case 5 -> AllPartialModels.BOGEY_DRIVE_BELT.get();
            case 6 -> AllPartialModels.BOGEY_PISTON.get();
            case 7 -> AllPartialModels.LARGE_BOGEY_WHEELS.get();
            case 8 -> AllPartialModels.BOGEY_PIN.get();
            default -> throw new IllegalArgumentException("Unknown standard bogey part");
        };
    }
    public Pose pose(double phase) {
        float radians = (float)(phase % (Math.PI * 2));
        var parts = new Matrix4fc[this.parts()];
        for (int i = 0; i < 2; i++) parts[i] = new Matrix4f().translation(-.5f, .25f, -i).translate(.5f, .5f, .5f).rotateZ(radians).translate(-.5f, -.5f, -.5f);
        if (!large) {
            parts[2] = new Matrix4f().scaling(.9980469f);
            parts[3] = new Matrix4f().translation(0, .75f, 1).rotateX(radians);
            parts[4] = new Matrix4f().translation(0, .75f, -1).rotateX(radians);
        } else {
            for (int i = 0; i < 2; i++) parts[2 + i] = new Matrix4f().translation(-.5f, .25f, .5f - 2*i).translate(.5f, .5f, .5f).rotateX(radians).translate(-.5f, -.5f, -.5f);
            parts[4] = new Matrix4f().scaling(.9980469f); parts[5] = parts[4];
            parts[6] = new Matrix4f().translation(0, 0, .25f * (float)Math.sin(radians));
            parts[7] = new Matrix4f().translation(0, 1, 0).rotateX(radians);
            parts[8] = new Matrix4f().translation(0, 1, 0).rotateX(radians).translate(0, .25f, 0).rotateX(-radians);
        }
        float[] offsets = null;
        if (this.large) {
            offsets = new float[this.parts() * 2];
            double scroll = .0054541538 * Math.toDegrees(phase);
            var sprite = AllSpriteShifts.BOGEY_BELT.getTarget();
            offsets[11] = (float)(scroll - Math.floor(scroll)) * (sprite.getV1() - sprite.getV0()) * .5f;
        }
        return new Pose(parts, offsets);
    }
}
