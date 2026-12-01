package dev.voxydistant.objects;

import dev.voxydistant.objects.sable.SubLevelData;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class QuaternionPoseTimelineTest {
    private static final SubLevelData.Key KEY = new SubLevelData.Key(UUID.randomUUID(), "minecraft:overworld");
    private static SubLevelData.Pose pose(long tick, double x, double rx, double degrees, boolean negative) {
        var q = new Quaterniond().rotationY(Math.toRadians(degrees));
        double sign = negative ? -1 : 1;
        return new SubLevelData.Pose(KEY, tick, x, 40, 3, 0, (float) (sign * q.y), 0, (float) (sign * q.w), rx, 0, 0, 30, 1, false);
    }
    private static double angle(SubLevelData.Pose p) { return Math.toDegrees(2 * Math.atan2(p.qy(), p.qw())); }

    @Test void positionAnchorAndQuaternionFollowBoundedShortestArc() {
        var timeline = new QuaternionPoseTimeline();
        timeline.add(pose(10, 0, 0, 170, false)); timeline.add(pose(14, 8, 12, 190, true));
        var mid = timeline.sample(12);
        assertEquals(4, mid.x(), 1e-9); assertEquals(6, mid.rx(), 1e-9); assertEquals(180, angle(mid), 1e-5);
        var extrap = timeline.sample(400);
        assertEquals(12, extrap.x(), 1e-9); assertEquals(18, extrap.rx(), 1e-9); assertEquals(200, angle(extrap), 1e-5);
        timeline.reset();
        timeline.add(pose(20, 0, 0, 30, false)); timeline.add(pose(21, 2, 4, 60, false));
        assertEquals(90, angle(timeline.sample(23)), 1e-5);
        assertEquals(4, timeline.sample(99).x(), 1e-9);
        timeline.reset();
        timeline.add(pose(20, 0, 0, 60, false)); timeline.add(pose(21, 0, 0, 60, true));
        assertEquals(60, angle(timeline.sample(20.5)), 1e-5);
    }

    @Test void expiredSamplesAndJumpsCannotBlendAcrossHistory() {
        var timeline = new QuaternionPoseTimeline();
        assertNull(timeline.sample(5));
        for (int tick = 1; tick <= 6; tick++) timeline.add(pose(tick, tick, 0, 0, false));
        assertEquals(3, timeline.sample(0).tick());
        assertEquals(QuaternionPoseTimeline.Update.OLD, timeline.add(pose(5, 50, 0, 0, false)));
        assertEquals(QuaternionPoseTimeline.Update.ACCEPTED, timeline.add(pose(6, 10, 16, 0, false)));
        assertEquals(10, timeline.latest().x());
        assertEquals(QuaternionPoseTimeline.Update.JUMP, timeline.add(pose(7, 10, 32.0001, 0, false)));
        assertEquals(32.0001, timeline.sample(1).rx());
        assertEquals(QuaternionPoseTimeline.Update.JUMP, timeline.add(pose(8, -7, 32.0001, 0, false)));
        assertEquals(-7, timeline.sample(1).x());
    }

    @Test void largePlotAnchorMatchesSableTransformAndCentroidReanchoring() {
        int ox = 20_742_144, oy = 76, oz = -21_122_048;
        var origin = new Vector3d(ox, oy, oz);
        var point = new Vector3d(ox + .186532, oy - .816325, oz + .362705);
        var position = new Vector3d(221.3, 81.87, -512.79);
        var q = new Quaterniond().rotationXYZ(.23, -1.08, .13);
        var world = SubLevelData.anchorWorld(position.x, position.y, position.z, (float) q.x, (float) q.y, (float) q.z, (float) q.w,
                point.x, point.y, point.z, ox, oy, oz, new Vector3d());
        // Pose3dc.transformPosition subtracts the local rotation point before applying unit scale and rotating.
        var direct = q.transform(new Vector3d(origin).sub(point)).add(position);
        assertTrue(direct.distance(world) < 1e-5);
        // SubLevelSerializer saves transformPosition(centerOfMass) as position, with centerOfMass as rotationPoint.
        var centroid = new Vector3d(ox + 11.623749, oy - 1.264991, oz - 9.325719);
        var saved = q.transform(new Vector3d(centroid).sub(point)).add(position);
        var reanchored = SubLevelData.anchorWorld(saved.x, saved.y, saved.z, (float) q.x, (float) q.y, (float) q.z, (float) q.w,
                centroid.x, centroid.y, centroid.z, ox, oy, oz, new Vector3d());
        assertTrue(world.distance(reanchored) < 1e-5);
    }
}
