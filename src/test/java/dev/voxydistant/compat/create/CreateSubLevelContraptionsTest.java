package dev.voxydistant.compat.create;

import com.simibubi.create.content.contraptions.Contraption;
import com.simibubi.create.content.contraptions.bearing.BearingContraption;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class CreateSubLevelContraptionsTest {
    @BeforeAll static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        //?}
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) { boot.setBoolean(null, true); net.minecraft.core.registries.BuiltInRegistries.bootStrap(); }
    }

    @Test void emptyAttachedAndNoPlotKeepOriginalRadius() {
        var key = new SubLevelData.Key(new UUID(0, 1), "minecraft:overworld");
        var pose = new SubLevelData.Pose(key, 1, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 13.25f, 1, false);
        assertEquals(new CreateSubLevelContraptions.Sample(List.of(), 0L, pose.boundingRadius()),
                CreateSubLevelContraptions.sample(null, List.of(), null, pose));
    }

    @Test void acceptedPoseIgnoresQuaternionSignAndSubthresholdMotionAcross180Degrees() {
        var accepted = new Quaterniond().rotationY(Math.toRadians(179.8));
        var negative = new Quaterniond(-accepted.x, -accepted.y, -accepted.z, -accepted.w);
        var translation = new Vector3d(.49, 0, 0);
        assertFalse(CreateSubLevelContraptions.moved(accepted, translation, negative, translation));
        assertFalse(CreateSubLevelContraptions.moved(accepted, translation,
                new Quaterniond().rotationY(Math.toRadians(180.2)), new Vector3d(.51, 0, 0)));
        assertTrue(CreateSubLevelContraptions.moved(accepted, translation,
                new Quaterniond().rotationY(Math.toRadians(181.1)), translation));
        var tilt = new Quaternionf().rotationZ((float) (Math.PI / 2));
        var rotation = new Quaterniond(tilt);
        var nearPivot = SubLevelData.contraptionTranslation(translation, rotation, tilt, new Vector3f(.75f, 0, 0));
        var farPivot = SubLevelData.contraptionTranslation(translation, rotation, tilt, new Vector3f(-.75f, 0, 0));
        assertTrue(CreateSubLevelContraptions.moved(rotation, nearPivot, rotation, farPivot));
    }

    @Test void slicedCaptureKeepsItsAcceptedTransformWhileNewSamplesKeepRotating() throws Exception {
        var contraption = new TestContraption();
        for (int i = 0; i < 48; i++) {
            var pos = new BlockPos(i, 0, 0);
            contraption.getBlocks().put(pos, new StructureBlockInfo(pos, Blocks.STONE.defaultBlockState(), null));
        }
        var part = Class.forName(CreateSubLevelContraptions.class.getName() + "$Part")
                .getDeclaredConstructor(Contraption.class, Quaterniond.class, Vector3d.class);
        part.setAccessible(true);
        var accepted = List.of(part.newInstance(contraption, new Quaterniond(), new Vector3d(2, 0, 0)));
        var capture = new CreateSubLevelContraptions.Capture(accepted, 0, 0, 0, new SubLevelShapeCodec.TagBudget());
        var gate = dev.voxydistant.compat.sable.SableSources.class.getDeclaredMethod("advanceVersion", boolean.class, boolean.class,
                boolean.class, boolean.class, long.class, long.class, long.class);
        gate.setAccessible(true);
        var clock = new AtomicLong();
        boolean complete = false;
        int ticks = 0;
        while (!complete && ticks++ < 100) {
            var sampled = List.of(part.newInstance(contraption, new Quaterniond().rotationY(ticks * .41), new Vector3d(3, 0, 0)));
            boolean moved = CreateSubLevelContraptions.moved(accepted, sampled);
            assertTrue(moved);
            assertEquals(false, gate.invoke(null, false, moved, true, false, 100L, 100L, 100L));
            complete = capture.step(clock.get() + 3, clock::getAndIncrement);
        }
        assertTrue(complete);
        assertTrue(ticks > 10);
        var frozen = capture.result.getFirst();
        assertEquals(48, frozen.blocks().size());
        assertEquals(2f, frozen.tx());
        assertEquals(0f, frozen.qy());
        assertEquals(1f, frozen.qw());
        assertEquals(false, gate.invoke(null, false, true, false, false, 100L, 100L, 0L));
        assertEquals(true, gate.invoke(null, false, true, false, false, 100L, 100L, 10L));
        assertEquals(true, gate.invoke(null, true, true, true, false, 10L, 10L, 0L));
    }

    private static final class TestContraption extends BearingContraption implements ContraptionShapeAccess {
        public int voxyDistant$shapeRevision() { return 0; }
        public void voxyDistant$shapeChanged() {}
        public Map<BlockPos, net.minecraft.nbt.CompoundTag> voxyDistant$updateTags() { return Map.of(); }
    }
}
