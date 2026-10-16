package dev.voxydistant.objects;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PoseTimelineTest {
    private static PoseTimeline.Sample pose(long sequence, long tick, double x, float angle, int flags) {
        return new PoseTimeline.Sample(sequence, tick, x, x / 2, -x, angle, angle, angle, flags);
    }

    @Test void rejectsOldSequencesAndResetStartsAnotherSession() {
        var timeline = new PoseTimeline();
        assertTrue(timeline.empty()); assertNull(timeline.latest()); assertNull(timeline.sample(10));
        assertTrue(timeline.add(pose(3, 10, 0, 0, 0)));
        assertFalse(timeline.add(pose(2, 11, 4, 0, 0)));
        assertFalse(timeline.add(pose(3, 11, 4, 0, 0)));
        assertEquals(3, timeline.latest().sequence());
        timeline.reset(); assertTrue(timeline.empty());
        assertTrue(timeline.add(pose(1, 1, 0, 0, 0)));
    }

    @Test void interpolatesPositionShortestAnglesAndDiscreteFlags() {
        var timeline = new PoseTimeline();
        timeline.add(pose(1, 10, 0, 170, 1));
        timeline.add(pose(2, 14, 8, -170, 2));
        var middle = timeline.sample(12);
        assertEquals(4, middle.x()); assertEquals(2, middle.y()); assertEquals(-4, middle.z());
        assertEquals(180, middle.bodyYaw()); assertEquals(180, middle.headYaw()); assertEquals(180, middle.pitch());
        assertEquals(1, middle.flags()); assertEquals(2, timeline.sample(14).flags());
        assertEquals(2, middle.sequence()); assertEquals(14, middle.tick());
        timeline.reset();
        timeline.add(pose(1, 0, 0, -170, 0)); timeline.add(pose(2, 2, 0, 170, 0));
        assertEquals(-180, timeline.sample(1).bodyYaw());
    }

    @Test void holdsFirstAndSameDisplayTimeDoesNotAdvanceDuringPause() {
        var timeline = new PoseTimeline();
        timeline.add(pose(1, 10, 0, 0, 0)); timeline.add(pose(2, 14, 8, 0, 0));
        assertEquals(0, timeline.sample(-100).x());
        var paused = timeline.sample(12.25);
        for (int i = 0; i < 20; i++) assertEquals(paused, timeline.sample(12.25));
    }

    @Test void teleportAndLargeDisplacementClearHistory() {
        var timeline = new PoseTimeline();
        timeline.add(pose(1, 1, 0, 0, 0)); timeline.add(pose(2, 3, 2, 0, 32));
        assertEquals(2, timeline.sample(-100).x()); assertEquals(2, timeline.sample(100).x());
        timeline.add(pose(3, 5, 30, 0, 0));
        assertEquals(30, timeline.sample(-100).x()); assertEquals(30, timeline.sample(100).x());
    }

    @Test void extrapolationStopsAtTwoTicksOrPreviousInterval() {
        var timeline = new PoseTimeline();
        timeline.add(pose(1, 10, 0, 0, 0)); timeline.add(pose(2, 14, 8, 20, 2));
        assertEquals(10, timeline.sample(15).x()); assertEquals(12, timeline.sample(16).x());
        assertEquals(timeline.sample(16), timeline.sample(1000));
        assertEquals(30, timeline.sample(1000).bodyYaw()); assertEquals(2, timeline.sample(1000).flags());
        timeline.reset();
        timeline.add(pose(1, 10, 0, 0, 0)); timeline.add(pose(2, 11, 2, 0, 0));
        assertEquals(4, timeline.sample(1000).x());
    }

    @Test void retainsOnlyFourSamplesAndReplacesSameTick() {
        var timeline = new PoseTimeline();
        for (int i = 1; i <= 6; i++) timeline.add(pose(i, i, i, 0, 0));
        assertEquals(3, timeline.sample(-100).x());
        timeline.add(pose(7, 6, 8, 0, 1));
        assertEquals(3, timeline.sample(-100).x()); assertEquals(8, timeline.sample(6).x());
        assertEquals(7, timeline.latest().sequence()); assertEquals(1, timeline.sample(6).flags());
    }
    @Test void interpolatesSeatWorldOffsetWithTheLocalPose(){
        var timeline=new PoseTimeline();
        timeline.add(new PoseTimeline.Sample(1,10,1,2,3,0,0,0,0,-1.5f));
        timeline.add(new PoseTimeline.Sample(2,14,1,2,3,0,0,0,0,-1.1f));
        assertEquals(-1.3f,timeline.sample(12).worldYOffset(),.00001f);
        assertEquals(-1.1f,timeline.sample(14).worldYOffset(),.00001f);
    }
}
