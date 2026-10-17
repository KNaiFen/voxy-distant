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
import net.minecraft.resources.ResourceLocation;

/** Fixed standard bogey assets; resource models are read only by their render owner. */
public final class CreateBogeyModels {
    private CreateBogeyModels() {}
    public static ModelData data() { return VirtualRenderHelper.VIRTUAL_DATA; }
    public static float[] beltUv() {
        var shift = AllSpriteShifts.BOGEY_BELT;
        return new float[]{shift.getTarget().getU0() - shift.getOriginal().getU0(), shift.getTarget().getV0() - shift.getOriginal().getV0(),
                (shift.getTarget().getV1() - shift.getTarget().getV0()) * .5f};
    }
    public static float beltU(float u) { return AllSpriteShifts.BOGEY_BELT.getTargetU(u); }
    public static float beltV(float v) { return AllSpriteShifts.BOGEY_BELT.getTargetV(v); }
    public static int parts(boolean large) { return large ? 9 : 5; }
    public static int parts(int kind) { return kind == 3 ? 11 : parts(kind == 1); }
    public static int beltPart(int kind) { return kind == 1 ? 5 : kind == 3 ? 7 : -1; }
    public static BlockState state(int kind, int part) { return kind < 2 ? state(kind == 1, part) : Blocks.AIR.defaultBlockState(); }
    public static BakedModel model(int kind, int part) {
        if (kind < 2) return model(kind == 1, part);
        if (part < (kind == 2 ? 2 : 6)) return AllPartialModels.SHAFT.get();
        String path = kind == 2 ? (part == 2 ? "default/frame" : "wheels") : switch (part) {
            case 6 -> "scotch_yoke/frame";
            case 7 -> "scotch_yoke/belt";
            case 8 -> "scotch_yoke/pistons";
            case 9 -> "scotch_yoke/wheels";
            case 10 -> "scotch_yoke/pins";
            default -> throw new IllegalArgumentException("Unknown wide bogey part");
        };
        // Railways registers these partials before baking; read the existing model, never register a late partial.
        return Minecraft.getInstance().getModelManager().getModel(new ResourceLocation("railways", "block/bogey/wide/" + path));
    }
    public static BlockState state(boolean large, int part) {
        return part < 2 || large && part < 4
                ? AllBlocks.SHAFT.getDefaultState().setValue(RotatedPillarBlock.AXIS, part < 2 ? Direction.Axis.Z : Direction.Axis.X)
                : Blocks.AIR.defaultBlockState();
    }
    public static BakedModel model(boolean large, int part) {
        if (part < 2 || large && part < 4) {
            return Minecraft.getInstance().getBlockRenderer().getBlockModel(state(large, part));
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
}
