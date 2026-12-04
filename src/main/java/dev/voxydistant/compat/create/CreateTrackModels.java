package dev.voxydistant.compat.create;

import dev.voxydistant.DebugLog;
import dev.voxydistant.client.objects.MeshNormals;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.AllPartialModels;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackMaterial;
import com.simibubi.create.content.trains.track.TrackRenderer;
import dev.engine_room.flywheel.lib.transform.TransformStack;
import dev.voxydistant.objects.create.TrackData;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.createmod.catnip.data.Couple;
import net.createmod.catnip.math.VecHelper;
import net.createmod.ponder.render.VirtualRenderHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import dev.voxydistant.platform.ModelDataAccess;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3f;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Optional Create client adapter. Models stay on their owner; a worker sees only captured vertices. */
public final class CreateTrackModels {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    public static final int MAX_BYTES = 8 << 20, CHUNK_FLOATS = 682 * 48;
    public static final int MAX_CURVE_BYTES = 9 << 20;
    private static final Direction[] FACES = {Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
    private static final int[] TRIANGLE = {0, 1, 2, 0, 2, 3};
    private CreateTrackModels() {}

    public static final class Capture {
        private final TrackMaterial material;
        private final BlockState state;
        private final float[][] models;
        private final int limit;
        private FloatArrayList vertices = new FloatArrayList();
        private final Vector3f normal = new Vector3f();
        private final RandomSource random = RandomSource.create(42);
        private Iterator<BakedQuad> quads;
        private Iterator<RenderType> layers;
        private RenderType layer;
        private int part, face, bytes;
        private String failure;
        private long lastNanos, maxItemNanos;
        public Capture(ResourceLocation id) {
            this.material = TrackMaterial.ALL.get(id);
            this.state = Blocks.AIR.defaultBlockState(); this.models = new float[6][]; this.limit = 256 * 1024;
            if (this.material == null) this.failure = "unknown-track-material";
        }
        public Capture(BlockState state) {
            this.material = null; this.state = state; this.models = new float[1][]; this.limit = 64 * 1024;
        }
        private net.minecraft.client.resources.model.BakedModel model() {
            if (this.models.length == 1) return Minecraft.getInstance().getModelManager().getBlockModelShaper().getBlockModel(this.state);
            var holder = this.material.getModelHolder();
            return switch (this.part) {
                case 0 -> holder.tie().get();
                case 1 -> holder.leftSegment().get();
                case 2 -> holder.rightSegment().get();
                case 3 -> AllPartialModels.GIRDER_SEGMENT_MIDDLE.get();
                case 4 -> AllPartialModels.GIRDER_SEGMENT_TOP.get();
                case 5 -> AllPartialModels.GIRDER_SEGMENT_BOTTOM.get();
                default -> throw new IllegalStateException("Track template cursor exhausted");
            };
        }
        public void step() {
            if (this.ready() || this.failure != null) return;
            try { this.captureStep(); }
            catch (RuntimeException | LinkageError e) {
                DebugLog.warnObject(LOG, "Track template capture failed for {}", this.material == null ? this.state : this.material, e);
                this.fail();
            }
        }
        public void fail() {
            this.failure = "template-error";
            this.clearCapture();
        }
        private void clearCapture() {
            this.vertices = null; this.quads = null; this.layers = null;
            if (this.failure != null) { java.util.Arrays.fill(this.models, null); this.bytes = 0; }
        }
        private void captureStep() {
            long start = System.nanoTime(), deadline = start + 500_000;
            while (!this.ready() && this.failure == null && System.nanoTime() < deadline) {
                long item = System.nanoTime();
                if (this.quads != null && this.quads.hasNext()) {
                    var quad = this.quads.next();
                    // Create bakes these partials in an AIR virtual world, not the track's biome.
                    if (quad.isTinted() && (Minecraft.getInstance().getBlockColors().getColor(this.state,
                            dev.engine_room.flywheel.lib.model.baked.EmptyVirtualBlockGetter.FULL_DARK, BlockPos.ZERO, quad.getTintIndex()) & 0xffffff) != 0xffffff) {
                        this.failure = "colored-track-model"; break;
                    }
                    if (this.bytes + (this.vertices.size() + 48) * Float.BYTES > this.limit) { this.failure = "track-template-budget"; break; }
                    int[] data = quad.getVertices(); int stride = data.length / 4;
                    for (int vertex : TRIANGLE) {
                        int offset = vertex * stride;
                        for (int i = 0; i < 3; i++) this.vertices.add(Float.intBitsToFloat(data[offset + i]));
                        MeshNormals.unpack(data[offset + 7], quad.getDirection(), this.normal);
                        this.vertices.add(this.normal.x); this.vertices.add(this.normal.y); this.vertices.add(this.normal.z);
                        this.vertices.add(Float.intBitsToFloat(data[offset + 4])); this.vertices.add(Float.intBitsToFloat(data[offset + 5]));
                    }
                } else if (this.layers == null) {
                    this.random.setSeed(42);
                    this.layers = this.model().getRenderTypes(this.state, this.random, this.models.length == 1 ? ModelDataAccess.EMPTY : VirtualRenderHelper.VIRTUAL_DATA).iterator();
                    this.layer = null;
                } else if (this.layer == null || this.face == FACES.length) {
                    if (this.layers.hasNext()) {
                        this.layer = this.layers.next(); this.face = 0;
                        if (this.layer != RenderType.solid() && this.layer != RenderType.cutout() && this.layer != RenderType.cutoutMipped()) this.failure = "unsupported-track-layer";
                    } else {
                        this.models[this.part++] = this.vertices.toFloatArray(); this.bytes += this.vertices.size() * Float.BYTES;
                        this.vertices.clear(); this.layers = null; this.quads = null;
                    }
                } else {
                    this.random.setSeed(42);
                    this.quads = this.model().getQuads(this.state, FACES[this.face++], this.random,
                            this.models.length == 1 ? ModelDataAccess.EMPTY : VirtualRenderHelper.VIRTUAL_DATA, this.layer).iterator();
                }
                this.maxItemNanos = Math.max(this.maxItemNanos, System.nanoTime() - item);
            }
            if (this.ready() || this.failure != null) this.clearCapture();
            this.lastNanos = System.nanoTime() - start;
        }
        public boolean ready() { return this.part == this.models.length; }
        public String failure() { return this.failure; }
        public float[][] models() { return this.models; }
        public int bytes() { return this.bytes; }
        public long lastNanos() { return this.lastNanos; }
        public long maxItemNanos() { return this.maxItemNanos; }
    }

    public record Built(List<float[]> chunks, int bytes, float radius, long nanos, String failure, int detailChunks, int coarseBytes) {}
    /** A section contains only real state snapshots; model evaluation has already finished on its owner. */
    public static Built buildStraight(List<TrackData.Block> blocks, int sectionY, Map<BlockState, float[]> templates) {
        long start = System.nanoTime();
        var output = new Builder(new Vector3f());
        var pose = new PoseStack();
        for (var block : blocks) {
            int position = block.packedLocal();
            pose.setIdentity();
            pose.translate(position & 15, (position >>> 8) - 2048 - sectionY * 16, (position >>> 4) & 15);
            if (!output.append(templates.get(block.state()), pose.last())) return new Built(List.of(), 0, 0, System.nanoTime() - start, "track-mesh-budget", 0, 0);
        }
        output.flush();
        return new Built(output.chunks, output.bytes, (float)Math.sqrt(output.radiusSquared), System.nanoTime() - start, null, output.chunks.size(), 0);
    }
    /** Worker only: own Bezier instance and immutable template arrays, no world/model-manager/GL calls. */
    public static Built build(TrackData.Curve c, float[][] templates) {
        long start = System.nanoTime();
        boolean primary = c.firstIsPrimary();
        var first = BlockPos.of(primary ? c.key().first() : c.key().second());
        var second = BlockPos.of(primary ? c.key().second() : c.key().first());
        // Identity uses sorted endpoints; the model transforms must retain Create's real drawing direction.
        var curve = new BezierConnection(Couple.create(first, second),
                Couple.create(primary ? c.start1() : c.start2(), primary ? c.start2() : c.start1()),
                Couple.create(primary ? c.axis1() : c.axis2(), primary ? c.axis2() : c.axis1()),
                Couple.create(primary ? c.normal1() : c.normal2(), primary ? c.normal2() : c.normal1()),
                true, c.girder(), TrackMaterial.ALL.get(c.material()));
        if (c.hasSmoothing()) curve.smoothing = Couple.create(primary ? c.smoothing1() : c.smoothing2(), primary ? c.smoothing2() : c.smoothing1());
        if (!supportedLength(curve)) return new Built(List.of(), 0, 0, System.nanoTime() - start, "track-curve-length", 0, 0);
        var segments = curve.getBakedSegments();
        var girders = c.girder() ? curve.getBakedGirders() : null;
        var offset = first.subtract(BlockPos.of(c.key().first()));
        var output = new Builder(new Vector3f(offset.getX(), offset.getY(), offset.getZ()));
        for (int i = 1; i < segments.length; i++) {
            if (!output.append(templates[0], segments.tieTransform[i])
                    || !output.append(templates[1], segments.railTransforms[i].getFirst())
                    || !output.append(templates[2], segments.railTransforms[i].getSecond())) return new Built(List.of(), 0, 0, System.nanoTime() - start, "track-mesh-budget", 0, 0);
            if (girders != null) for (boolean side : new boolean[]{true, false}) {
                if (!output.append(templates[3], girders.beams[i].get(side))
                        || !output.append(templates[4], girders.beamCaps[i].getFirst().get(side))
                        || !output.append(templates[5], girders.beamCaps[i].getSecond().get(side))) return new Built(List.of(), 0, 0, System.nanoTime() - start, "track-mesh-budget", 0, 0);
            }
        }
        output.flush();
        int detailChunks = output.chunks.size(), coarseBytes = 0;
        var coarse = coarse(curve, templates, segments, girders, new Vector3f(offset.getX(), offset.getY(), offset.getZ()));
        if (coarse != null && coarse.bytes <= output.bytes / 2) {
            coarseBytes = coarse.bytes; output.chunks.addAll(coarse.chunks); output.bytes += coarse.bytes;
            output.radiusSquared = Math.max(output.radiusSquared, coarse.radiusSquared);
        }
        return new Built(output.chunks, output.bytes, (float)Math.sqrt(output.radiusSquared), System.nanoTime() - start, null, detailChunks, coarseBytes);
    }
    private record Sample(Vec3 position, Vec3 normal, Vec3 derivative) {
        Vec3 rail(boolean side) { return position.add(normal.scale(side ? .9649999737739563 : -.9649999737739563)); }
        Vec3 cap(boolean top, boolean side) {
            var up = derivative.normalize().cross(normal);
            return position.add(normal.scale(side ? 1 : -1)).add(up.scale(top ? -.5 : -1.125));
        }
    }
    private static Builder coarse(BezierConnection curve, float[][] templates, BezierConnection.SegmentAngles segments,
                                  BezierConnection.GirderAngles girders, Vector3f offset) {
        var samples = new ArrayList<Sample>(segments.length);
        for (var point : curve) samples.add(new Sample(point.position, point.normal, point.derivative));
        var output = new Builder(offset, 1 << 20);
        int last = samples.size() - 1;
        for (int a = 0; a < last;) {
            int b = Math.min(a + 4, last);
            if (!fits(samples, a, b, girders != null)) {
                b = Math.min(a + 2, last);
                if (!fits(samples, a, b, girders != null)) b = a + 1;
            }
            if (!output.append(templates[0], segments.tieTransform[a + 1])) return null;
            var current = samples.get(b); var previous = samples.get(a);
            var before = samples.get(b - 1);
            for (boolean side : new boolean[]{true, false}) {
                var rail = b == a + 1 ? segments.railTransforms[b].get(side)
                        : transform(previous.rail(side), current.rail(side), current.normal, -.12890625f,
                        b == last ? 2.2f : 2.1f, before.rail(side).distanceTo(current.rail(side)));
                if (!output.append(templates[side ? 1 : 2], rail)) return null;
                if (girders == null) continue;
                float y = .125f + (b % 2 == 0 ? 1 : -1) / 2048f - .0009765625f;
                var beam = b == a + 1 ? girders.beams[b].get(side)
                        : transform(previous.cap(true, side).add(previous.cap(false, side)).scale(.5),
                        current.cap(true, side).add(current.cap(false, side)).scale(.5), current.normal, y, b == last ? 2.3f : 2.2f,
                        before.cap(true, side).add(before.cap(false, side)).scale(.5).distanceTo(current.cap(true, side).add(current.cap(false, side)).scale(.5)));
                if (!output.append(templates[3], beam)) return null;
                for (boolean top : new boolean[]{true, false}) {
                    var cap = b == a + 1 ? girders.beamCaps[b].get(top).get(side)
                            : transform(previous.cap(top, side), current.cap(top, side), current.normal, y,
                            b == last ? 2.3f : 2.2f, before.cap(top, side).distanceTo(current.cap(top, side)));
                    if (!output.append(templates[top ? 4 : 5], cap)) return null;
                }
            }
            a = b;
        }
        output.flush();
        return output;
    }
    private static PoseStack.Pose transform(Vec3 from, Vec3 to, Vec3 normal, float y, float factor, double lastFineLength) {
        var difference = to.subtract(from); var angles = TrackRenderer.getModelAngles(normal, difference); var pose = new PoseStack();
        TransformStack.of(pose).translate(from).rotateY((float)angles.y).rotateX((float)angles.x).rotateZ((float)angles.z)
                // Each real partial spans z=0..0.5. Preserve the final fine segment's absolute overlap.
                .translate(0, y, -.03125f).scale(1, 1, (float)(2 * difference.length() + (factor - 2) * lastFineLength));
        return pose.last();
    }
    /** Discrete bound at every original half-block sample, not a continuous Bezier error guarantee. */
    private static boolean fits(List<Sample> samples, int a, int b, boolean girder) {
        for (boolean side : new boolean[]{true, false}) {
            Vec3 from = samples.get(a).rail(side), to = samples.get(b).rail(side);
            for (int i = a + 1; i < b; i++) if (chordDistance(samples.get(i).rail(side), from, to) > 1.0 / 1024) return false;
            if (girder) for (boolean top : new boolean[]{true, false}) {
                from = samples.get(a).cap(top, side); to = samples.get(b).cap(top, side);
                for (int i = a + 1; i < b; i++) if (chordDistance(samples.get(i).cap(top, side), from, to) > 1.0 / 1024) return false;
            }
        }
        return true;
    }
    private static double chordDistance(Vec3 point, Vec3 from, Vec3 to) {
        var difference = to.subtract(from); double length = difference.lengthSqr();
        double t = length == 0 ? 0 : Mth.clamp(point.subtract(from).dot(difference) / length, 0, 1);
        return point.distanceToSqr(from.add(difference.scale(t)));
    }
    /** Mirrors Create 6.0.8 Runtime before it allocates its length-dependent LUT and baked matrices. */
    private static boolean supportedLength(BezierConnection c) {
        Vec3 start1 = c.starts.getFirst(), start2 = c.starts.getSecond();
        Vec3 first = c.axes.getFirst().normalize(), second = c.axes.getSecond().normalize();
        double handle = handleLength(start1, start2, first, second);
        if (!Double.isFinite(handle)) return false;
        Vec3 control1 = first.scale(handle).add(start1), control2 = second.scale(handle).add(start2);
        double length = 0; Vec3 previous = start1;
        for (int i = 0; i <= 16; i++) {
            Vec3 current = VecHelper.bezier(start1, start2, control1, control2, i / 16f);
            length += current.distanceTo(previous); previous = current;
        }
        return Double.isFinite(length) && length >= .5 && length * 2 < 2049;
    }
    /** The cubic lies inside its control hull; no length LUT or mesh is needed for waiting demand. */
    public static AABB sourceBounds(TrackData.Curve curve) {
        Vec3 start1 = curve.firstIsPrimary() ? curve.start1() : curve.start2(), start2 = curve.firstIsPrimary() ? curve.start2() : curve.start1();
        Vec3 first = (curve.firstIsPrimary() ? curve.axis1() : curve.axis2()).normalize(), second = (curve.firstIsPrimary() ? curve.axis2() : curve.axis1()).normalize();
        double handle = handleLength(start1, start2, first, second);
        var bounds = new AABB(start1, start2);
        bounds = bounds.minmax(new AABB(first.scale(handle).add(start1), second.scale(handle).add(start2)));
        return bounds.inflate(2);
    }
    private static double handleLength(Vec3 start1, Vec3 start2, Vec3 first, Vec3 second) {
        Vec3 side1 = first.cross(new Vec3(0, 1, 0)), side2 = second.cross(new Vec3(0, 1, 0));
        double angle = Mth.atan2(-second.z, -second.x) - Mth.atan2(first.z, first.x);
        float tau = (float)(Math.PI * 2);
        angle = (angle + tau) % tau;
        if (Math.abs(tau - angle) < Math.abs(angle)) angle = tau - angle;
        double handle;
        if (Mth.equal(angle, 0)) {
            double[] intersection = VecHelper.intersect(start1, start2, first, side2, Direction.Axis.Y);
            handle = start2.distanceTo(start1) / 3;
            if (intersection != null) {
                double min = Math.min(Math.abs(intersection[0]), Math.abs(intersection[1]));
                double max = Math.max(Math.abs(intersection[0]), Math.abs(intersection[1]));
                if (min > 1.2 && max / min > 1 && max / min < 3) handle = max - min;
            }
        } else {
            double factor = 1.3333333333333333 * Math.tan(Math.PI / (2 * (tau / angle)));
            double[] intersection = VecHelper.intersect(start1, start2, side1, side2, Direction.Axis.Y);
            handle = intersection == null ? start2.distanceTo(start1) / 3 : Math.abs(intersection[1]) * factor;
            if (intersection != null && Mth.equal(handle, 0)) handle = 1;
        }
        return handle;
    }
    private static final class Builder {
        final ArrayList<float[]> chunks = new ArrayList<>();
        final FloatArrayList current = new FloatArrayList(CHUNK_FLOATS);
        final Vector3f position = new Vector3f(), normal = new Vector3f();
        final Vector3f offset;
        final int limit;
        int bytes;
        float radiusSquared;
        Builder(Vector3f offset) { this(offset, MAX_BYTES); }
        Builder(Vector3f offset, int limit) { this.offset = offset; this.limit = limit; }
        boolean append(float[] vertices, PoseStack.Pose transform) {
            if ((long)this.bytes + (this.current.size() + vertices.length) * Float.BYTES > this.limit) return false;
            for (int offset = 0; offset < vertices.length; offset += 8) {
                transform.pose().transformPosition(vertices[offset], vertices[offset + 1], vertices[offset + 2], this.position);
                this.position.add(this.offset);
                transform.normal().transform(vertices[offset + 3], vertices[offset + 4], vertices[offset + 5], this.normal).normalize();
                this.radiusSquared = Math.max(this.radiusSquared, this.position.lengthSquared());
                this.current.add(this.position.x); this.current.add(this.position.y); this.current.add(this.position.z);
                this.current.add(this.normal.x); this.current.add(this.normal.y); this.current.add(this.normal.z);
                this.current.add(vertices[offset + 6]); this.current.add(vertices[offset + 7]);
                if (this.current.size() == CHUNK_FLOATS) this.flush();
            }
            return true;
        }
        void flush() { if (!this.current.isEmpty()) { this.chunks.add(this.current.toFloatArray()); this.bytes += this.current.size() * Float.BYTES; this.current.clear(); } }
    }

    /** Read only already loaded primary BE; vanilla/Flywheel own the curve while their real source is ready. */
    public static boolean near(TrackData.Curve curve) {
        return CreateTrackOwnership.near(curve, Minecraft.getInstance().gameRenderer.getMainCamera().getPosition());
    }
}
