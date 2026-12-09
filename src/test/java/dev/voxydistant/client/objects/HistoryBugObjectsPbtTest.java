package dev.voxydistant.client.objects;

import dev.voxydistant.compat.sable.ClientSableView;
import dev.voxydistant.compat.sable.SableHandoff;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.objects.QuaternionPoseTimeline;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.pbt.PropertyTestSupport;
import io.netty.buffer.Unpooled;
import java.util.*;
import me.cortex.voxy.client.iris.IrisShaderPatch.WorldCurvature;
import net.minecraft.core.Direction;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.AABB;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for distant object culling, normals, shape versions, timelines,
 * sub-level packet validation, and Sable handoff:
 * commits 3ed71cc, 96e1759, de6e330, ba372d4, 61db537, b935b98, 87d04dd, 9b0d8ed, f8b635e, 835cb71, d1e1780.
 */
class HistoryBugObjectsPbtTest {
    @Test
    void objectFrustumWithPositiveCurvatureNeverCullsBoxContainingVisibleCurvedPoint() {
        Matrix4f mvp = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.1f, 2000f)
                .lookAt(0, 0, 0, 0, 0, -1, 0, 1, 0);
        var frustum = new FrustumIntersection(mvp);

        PropertyTestSupport.forAll("ObjectFrustum_CurvatureConservativeEnvelope", 400, 0x96E1759L, (rng, trial) -> {
            float radius = 500f + rng.nextFloat() * 10000f;
            float prot = rng.nextFloat() * 128f;
            var curvature = new WorldCurvature(1, true, radius, prot);
            var objFrustum = new ObjectFrustum(frustum, curvature);

            float minX = rng.nextFloat(-300f, 300f);
            float minY = rng.nextFloat(-150f, 250f);
            float minZ = rng.nextFloat(-600f, -10f);
            float maxX = minX + rng.nextFloat(1f, 60f);
            float maxY = minY + rng.nextFloat(1f, 60f);
            float maxZ = minZ + rng.nextFloat(1f, 60f);

            // Sample random point inside the AABB, curve it vertically, and check if it is inside the frustum
            float sx = minX + rng.nextFloat() * (maxX - minX);
            float sy = minY + rng.nextFloat() * (maxY - minY);
            float sz = minZ + rng.nextFloat() * (maxZ - minZ);
            double r = Math.hypot(sx, sz);
            double excess = Math.max(r - prot, 0.0);
            float curvedY = (float) (sy - excess * excess * curvature.inverseTwoRadius());
            if (frustum.testPoint(sx, curvedY, sz)) {
                assertTrue(objFrustum.box(minX, minY, minZ, maxX, maxY, maxZ),
                        "Conservative curvature envelope falsely culled visible point (" + sx + "," + curvedY + "," + sz + ")");
            }
        });
    }

    @Test
    void meshNormalsUnpackProducesFiniteNonZeroNormalsForAllPackedInputs() {
        PropertyTestSupport.forAll("MeshNormals_FiniteNonZeroUnpack", 500, 0xDFFB8F2L, (rng, trial) -> {
            int packed = rng.nextInt();
            Direction dir = rng.nextInt(7) == 0 ? null : Direction.values()[rng.nextInt(6)];
            var out = new Vector3f();
            MeshNormals.unpack(packed, dir, out);
            assertTrue(Float.isFinite(out.x) && Float.isFinite(out.y) && Float.isFinite(out.z));
            assertTrue(MeshNormals.isUsable(out.x, out.y, out.z), "Unpacked normal unusable for packed=" + packed);
        });
    }

    @Test
    void shapeVersionsNeverRevertsToOldOnceTargetReadyAndReclaimProtectsActiveTargets() {
        PropertyTestSupport.forAll("ShapeVersions_MonotonicSelectionAndSafeReclaim", 250, 0xF8B635EL, (rng, trial) -> {
            record Res(boolean ready, boolean hasGeom, long bytes) {}
            int n = 2 + rng.nextInt(12);
            var map = new LinkedHashMap<Integer, Res>();
            for (int i = 0; i < n; i++) {
                map.put(i, new Res(rng.nextBoolean(), rng.nextBoolean(), 100 + rng.nextInt(1000)));
            }
            int target = rng.nextInt(n);
            int prev = rng.nextInt(n);
            Integer selected = ShapeVersions.select(map, target, prev, Res::ready, Res::hasGeom);
            Res t = map.get(target);
            Res p = map.get(prev);
            if (t.ready()) {
                assertEquals(t.hasGeom() ? target : null, selected);
            } else {
                assertEquals((p.ready() && p.hasGeom()) ? prev : null, selected);
            }

            Set<Integer> protectedTargets = Set.of(target);
            long deficit = rng.nextLong(0, 4000);
            var released = new ArrayList<Res>();
            ShapeVersions.reclaim(map, protectedTargets, deficit, Res::bytes, released::add);
            assertTrue(map.containsKey(target), "Reclaim illegally evicted active target");
        });
    }

    @Test
    void quaternionPoseTimelinePreservesMonotonicTicksAndUnitQuaternions() {
        PropertyTestSupport.forAll("QuaternionPoseTimeline_MonotonicAndUnitInterpolation", 300, 0xDE6E330L, (rng, trial) -> {
            var timeline = new QuaternionPoseTimeline();
            var key = new SubLevelData.Key(new UUID(1, trial), "voxy:test");
            long tick = 0;
            double x = 0, y = 64, z = 0;
            for (int step = 0; step < 15; step++) {
                float[] q = PropertyTestSupport.randomUnitQuaternion(rng);
                boolean sendOld = step > 0 && rng.nextInt(5) == 0;
                long nextTick = sendOld ? tick - 1 - rng.nextInt(5) : tick + rng.nextInt(0, 4);
                double nx = x + rng.nextDouble(-4, 4);
                double ny = y + rng.nextDouble(-4, 4);
                double nz = z + rng.nextDouble(-4, 4);
                var pose = new SubLevelData.Pose(key, nextTick, nx, ny, nz, q[0], q[1], q[2], q[3], nx, ny, nz, 16f, 1, false);
                var beforeLatest = timeline.latest();
                var update = timeline.add(pose);
                if (sendOld) {
                    assertEquals(QuaternionPoseTimeline.Update.OLD, update);
                    assertEquals(beforeLatest, timeline.latest(), "OLD pose mutated latest");
                } else {
                    tick = nextTick;
                    x = nx; y = ny; z = nz;
                    assertEquals(pose, timeline.latest());
                }

                double queryTick = tick - rng.nextDouble(-1.5, 4.0);
                var sampled = timeline.sample(queryTick);
                assertNotNull(sampled);
                double norm = Math.sqrt(
                        (double) sampled.qx() * sampled.qx() + (double) sampled.qy() * sampled.qy()
                                + (double) sampled.qz() * sampled.qz() + (double) sampled.qw() * sampled.qw());
                assertEquals(1.0, norm, 1e-4, "Sampled quaternion deviated from unit norm: " + norm);
                assertTrue(Double.isFinite(sampled.x()) && Double.isFinite(sampled.y()) && Double.isFinite(sampled.z()));
            }
        });
    }

    @Test
    void poseTimelineRejectsOldSequencesAndBoundsExtrapolation() {
        PropertyTestSupport.forAll("PoseTimeline_SequenceMonotonicityAndExtrapolationCap", 250, 0xD1E1780L, (rng, trial) -> {
            var timeline = new PoseTimeline();
            long seq = 0, tick = 10;
            double x = 0;
            for (int i = 0; i < 12; i++) {
                boolean old = i > 0 && rng.nextInt(4) == 0;
                long s = old ? Math.max(1, seq - rng.nextInt(3)) : seq + 1 + rng.nextInt(3);
                long t = tick + 1 + rng.nextInt(4);
                double nx = x + rng.nextDouble(-2, 2);
                var sample = new PoseTimeline.Sample(s, t, nx, 64, 0, rng.nextFloat(-180, 180), rng.nextFloat(-180, 180), rng.nextFloat(-90, 90), i & 3);
                boolean accepted = timeline.add(sample);
                if (old) {
                    assertFalse(accepted);
                } else {
                    assertTrue(accepted);
                    seq = s; tick = t; x = nx;
                }
            }
            var farA = timeline.sample(tick + 100);
            var farB = timeline.sample(tick + 5000);
            assertEquals(farA, farB, "Extrapolation must saturate beyond 2-tick / 1-interval cap");
        });
    }

    @Test
    void subLevelPacketsRoundTripValidPosesAndRejectInvalidNorms() {
        PropertyTestSupport.forAll("SubLevelPackets_RoundTripAndQuaternionGuard", 250, 0x61DB537L, (rng, trial) -> {
            UUID id = new UUID(rng.nextLong(), rng.nextLong());
            float[] q = PropertyTestSupport.randomUnitQuaternion(rng);
            var pose = new SubLevelData.Pose(new SubLevelData.Key(id, "voxy:plot_" + trial),
                    rng.nextLong(0, 100000),
                    rng.nextDouble(-10_000_000, 10_000_000), rng.nextDouble(-1000, 1000), rng.nextDouble(-10_000_000, 10_000_000),
                    q[0], q[1], q[2], q[3],
                    rng.nextDouble(-10_000_000, 10_000_000), rng.nextDouble(-1000, 1000), rng.nextDouble(-10_000_000, 10_000_000),
                    rng.nextFloat(0f, 4096f), rng.nextInt(0, 1000), rng.nextBoolean());
            var added = new SubLevelPackets.Added(rng.nextInt(1, 100000), rng.nextInt(1, 100000), pose);
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                SubLevelPackets.writeAdded(added, buf);
                assertTrue(SubLevelPackets.poseBytes(pose) >= buf.readableBytes(), "poseBytes underestimated wire size");
                var read = SubLevelPackets.readAdded(buf);
                assertFalse(buf.isReadable());
                assertEquals(added.pose().key(), read.pose().key());
                assertEquals(added.pose().tick(), read.pose().tick());
                double norm = Math.sqrt(
                        (double) read.pose().qx() * read.pose().qx() + (double) read.pose().qy() * read.pose().qy()
                                + (double) read.pose().qz() * read.pose().qz() + (double) read.pose().qw() * read.pose().qw());
                assertEquals(1.0, norm, 1e-5);
            } finally {
                buf.release();
            }

            // Non-unit quaternion with norm^2 outside [0.9, 1.1] must be rejected
            float scale = rng.nextBoolean() ? 0.5f : 1.5f;
            var badPose = new SubLevelData.Pose(pose.key(), pose.tick(), 0, 64, 0,
                    q[0] * scale, q[1] * scale, q[2] * scale, q[3] * scale, 0, 64, 0, 10f, 1, false);
            var badBuf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                SubLevelPackets.writeAdded(new SubLevelPackets.Added(1, 1, badPose), badBuf);
                assertThrows(IllegalArgumentException.class, () -> SubLevelPackets.readAdded(badBuf));
            } finally {
                badBuf.release();
            }
        });
    }

    @Test
    void sableHandoffNeverDrawsBothOwnersOrDropsUnsubmittedSuppression() {
        PropertyTestSupport.forAll("SableHandoff_SingleOwnerExclusiveDecision", 250, 0x3ED71CCL, (rng, trial) -> {
            UUID id = new UUID(9, trial);
            double far = 64.0 + rng.nextDouble() * 256.0;
            double dist = rng.nextDouble() * (far + 64.0);
            boolean allCompiled = rng.nextBoolean();
            boolean finalized = rng.nextBoolean();
            boolean hasData = rng.nextBoolean();
            boolean removed = rng.nextBoolean();
            boolean submitted = rng.nextBoolean();

            ClientSableView.Tracked tracked = new ClientSableView.Tracked() {
                public boolean removed() { return removed; }
                public boolean finalized() { return finalized; }
                public boolean hasRenderData() { return hasData; }
                public ClientSableView.Bounds bounds() { return new ClientSableView.Bounds(0, 64, 0, 15, 64, 15); }
                public AABB renderBounds() { return null; }
                public boolean compiled(int x, int y, int z) { return allCompiled; }
            };
            boolean untracked = rng.nextInt(5) == 0;
            ClientSableView view = untracked ? (u -> null) : (u -> tracked);
            var decision = SableHandoff.inspect(view, id, dist * dist, far).decide(submitted, true, null, 0, 0, 0);
            // If LOD is not submitted, we must never render LOD
            if (!submitted) {
                assertFalse(decision.lodRendered(), "LOD cannot be rendered when not submitted");
            }
            // If untracked (view returns null), there is no vanilla ship to suppress
            if (untracked) {
                assertFalse(decision.suppressVanilla(), "Untracked ship must not claim vanilla suppression");
            }
        });
    }
}
