package dev.voxydistant.client.objects;

import me.cortex.voxy.client.iris.IrisShaderPatch.WorldCurvature;
import net.minecraft.world.phys.AABB;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ObjectFrustumTest {
    private static final WorldCurvature CURVED = new WorldCurvature(1, true, 10, 5);

    @Test void disabledPreservesSphereAndBoxEvenWhenACornerSeparatesThem() {
        var planes = new FrustumIntersection(new Matrix4f().rotateZ((float) Math.PI / 4));
        var disabled = new ObjectFrustum(planes, WorldCurvature.OFF);
        assertFalse(planes.testSphere(1.5f, 1.5f, 0, 1));
        assertTrue(planes.testAab(.5f, .5f, -1, 2.5f, 2.5f, 1));
        assertFalse(disabled.sphere(1.5f, 1.5f, 0, 1));
        assertTrue(disabled.box(.5f, .5f, -1, 2.5f, 2.5f, 1));
    }

    @Test void envelopeKeepsTheUnbentSideAcrossAProtectionRadiusOrCameraAxis() {
        var curved = new ObjectFrustum(new FrustumIntersection(new Matrix4f().ortho(-20, 20, 0, 1, -20, 20)), CURVED);
        assertTrue(curved.box(4, .5f, -.1f, 14, .6f, .1f));
        // The closest X is 0, not the nearer X corner (-8): z=4 remains inside protection.
        assertTrue(curved.box(-8, .1f, 4, 9, .2f, 4.1f));
        assertFalse(curved.box(14, .1f, 4, 15, .2f, 4.1f));
    }

    @Test void bendingBringsASphereAndWaitingCurveDemandIntoTheFrustumButDoesNotExtendSubscription() {
        var planes = new FrustumIntersection(new Matrix4f().ortho(-25, 25, -1, 1, -25, 25));
        var off = new ObjectFrustum(planes, WorldCurvature.OFF);
        var on = new ObjectFrustum(planes, CURVED);
        assertFalse(off.sphere(20, 11, 0, .5f));
        assertTrue(on.sphere(20, 11, 0, .5f));
        var hull = new AABB(119, 60, 0, 121, 62, 1);
        assertFalse(TrackClient.visibleSource(hull, 100, 50, 0, 30, off));
        assertTrue(TrackClient.visibleSource(hull, 100, 50, 0, 30, on));
        assertFalse(TrackClient.visibleSource(hull, 100, 50, 0, 20, on));
    }
}
