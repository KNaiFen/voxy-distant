package dev.voxydistant.objects;

import java.util.ArrayDeque;

/** Client-thread bounded reliable relation boundaries, each with an independent pose coordinate space. */
public final class RelationTimeline {
    public record Frame(int parentHandle, int relationVersion, PoseTimeline.Sample pose) {}
    private static final class Segment {
        final int version, parent;
        final long tick;
        final PoseTimeline poses = new PoseTimeline();
        Segment(int version, int parent, PoseTimeline.Sample initial) {
            this.version = version; this.parent = parent; this.tick = initial.tick(); this.poses.add(initial);
        }
    }
    private final ArrayDeque<Segment> segments = new ArrayDeque<>(8);

    public RelationTimeline(int version, int parent, PoseTimeline.Sample initial) {
        this.segments.add(new Segment(version, parent, initial));
    }
    public PoseTimeline.Sample latest() { return this.segments.getLast().poses.latest(); }

    public boolean addPose(int version, PoseTimeline.Sample pose) {
        for (var segment : this.segments) if (segment.version == version) return segment.poses.add(pose);
        return false;
    }
    public boolean addRelation(int version, int parent, PoseTimeline.Sample boundary, boolean reset) {
        var last = this.segments.getLast();
        if (version <= last.version) return false;
        if (reset) this.segments.clear();
        else {
            if (boundary.tick() < last.tick || boundary.sequence() <= last.poses.latest().sequence())
                throw new IllegalArgumentException("Relation boundary precedes its previous segment");
            if (this.segments.size() == 8) throw new IllegalArgumentException("Relation timeline exceeds eight segments");
        }
        this.segments.add(new Segment(version, parent, boundary));
        return true;
    }
    public Frame sample(double displayTick) {
        while (this.segments.size() > 1) {
            var iterator = this.segments.iterator(); iterator.next();
            if (displayTick < iterator.next().tick) break;
            this.segments.removeFirst();
        }
        var segment = this.segments.getFirst();
        return new Frame(segment.parent, segment.version, segment.poses.sample(displayTick));
    }
    public boolean references(int parentHandle) {
        if (parentHandle == 0) return false;
        for (var segment : this.segments) if (segment.parent == parentHandle) return true;
        return false;
    }
}
