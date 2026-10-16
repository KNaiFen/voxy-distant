package dev.voxydistant.objects;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RelationTimelineTest {
    private static PoseTimeline.Sample pose(long tick, double x) { return new PoseTimeline.Sample(tick, tick, x, 0, 0, 0, 0, 0, 0); }

    @Test void relationsNeverInterpolateAcrossCoordinateSpaces() {
        var t = new RelationTimeline(1, 0, pose(0, 100));
        assertTrue(t.addPose(1, pose(4, 104)));
        assertTrue(t.addRelation(2, 7, pose(8, .5), false));
        assertTrue(t.addPose(2, pose(12, 1.5)));
        assertEquals(0, t.sample(7.99).parentHandle());
        assertTrue(t.sample(7.99).pose().x() >= 100);
        var seated = t.sample(8); assertEquals(7, seated.parentHandle()); assertEquals(.5, seated.pose().x());
        assertEquals(1, t.sample(10).pose().x()); assertFalse(t.addPose(1, pose(13, 999)));
    }
    @Test void reliableChangesSurvivePauseAndReleasePastParentReferences() {
        var t = new RelationTimeline(1, 1, pose(0, 0));
        t.addRelation(2, 2, pose(4, 1), false); t.addRelation(3, 3, pose(8, 2), false);
        assertTrue(t.references(1)); assertTrue(t.references(2)); assertTrue(t.references(3));
        for (int i = 0; i < 20; i++) assertEquals(1, t.sample(2).parentHandle());
        assertEquals(2, t.sample(4).parentHandle()); assertFalse(t.references(1)); assertTrue(t.references(2));
        assertEquals(3, t.sample(8).parentHandle()); assertFalse(t.references(2)); assertFalse(t.references(0));
        assertEquals(8, t.latest().tick());
    }
    @Test void explicitResetJumpsImmediatelyAndOldVersionsCannotReturn() {
        var t = new RelationTimeline(1, 1, pose(0, 0)); t.addRelation(2, 2, pose(4, 1), false);
        assertTrue(t.addRelation(12, 9, pose(100, 3), true));
        assertEquals(9, t.sample(0).parentHandle()); assertEquals(3, t.sample(0).pose().x());
        assertFalse(t.references(1)); assertFalse(t.references(2));
        assertFalse(t.addRelation(11, 1, pose(101, 0), true)); assertFalse(t.addPose(11, pose(102, 0)));
    }
    @Test void boundedSegmentsFailAtBoundaryUntilConsumedOrExplicitReset() {
        var t = new RelationTimeline(1, 0, pose(0, 0));
        for (int i = 2; i <= 8; i++) assertTrue(t.addRelation(i, i, pose(i, i), false));
        assertThrows(IllegalArgumentException.class, () -> t.addRelation(9, 9, pose(9, 9), false));
        assertTrue(t.addRelation(9, 9, pose(9, 9), true)); assertEquals(9, t.sample(1).relationVersion());
    }
    @Test void rejectsBackdatedAndDuplicateReliableBoundaries() {
        var t = new RelationTimeline(1, 0, pose(4, 0));
        assertFalse(t.addRelation(1, 3, pose(8, 0), false));
        assertThrows(IllegalArgumentException.class, () -> t.addRelation(2, 3, pose(3, 0), false));
        assertFalse(t.addPose(3, pose(9, 0)));
    }
}
