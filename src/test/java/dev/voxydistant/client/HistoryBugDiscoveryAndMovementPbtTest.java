package dev.voxydistant.client;

import dev.voxydistant.config.DistanceBands;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.data.FlatWaterSummary;
import dev.voxydistant.data.LodColumn;
import dev.voxydistant.movement.MovementPrediction;
import dev.voxydistant.movement.RequestShape;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.pbt.PropertyTestSupport;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Constructor;
import java.util.*;
import me.cortex.voxy.common.world.remote.CoverageStore;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for historical bug fixes in movement prediction, geometric request shapes,
 * distance bands, region discovery, protocol limits, and flat-water summary encoding:
 * commits 7f6bd77, 3804500, 62e4883, ad85766, e2cfddb, c498d00, 69c9883, dd21d22, 4b6c7ed.
 */
class HistoryBugDiscoveryAndMovementPbtTest {
    @Test
    void movementPredictionClampsCentersAndMaintainsUnitDirectionAndMonotonicRevision() {
        PropertyTestSupport.forAll("MovementPrediction_WorldBorderClampAndMonotonicity", 250, 0x62E4883L, (rng, trial) -> {
            var pred = new MovementPrediction();
            double start = rng.nextDouble() * 5.0;
            double max = start + 1.0 + rng.nextDouble() * 40.0;
            double seconds = rng.nextDouble() * 120.0;
            var settings = new MovementPrediction.Settings(true, start, max, seconds);
            Object worldA = new Object();
            Object worldB = new Object();
            Object world = worldA;
            double x = rng.nextDouble(-3.5e7, 3.5e7); // intentionally beyond world border
            double z = rng.nextDouble(-3.5e7, 3.5e7);
            long prevRevision = -1;

            for (int step = 0; step < 30; step++) {
                boolean teleport = rng.nextInt(8) == 0;
                if (teleport) {
                    x += rng.nextDouble(-5000, 5000);
                    z += rng.nextDouble(-5000, 5000);
                } else {
                    x += rng.nextDouble(-30, 30);
                    z += rng.nextDouble(-30, 30);
                }
                if (rng.nextInt(10) == 0) world = (world == worldA) ? worldB : worldA;
                boolean paused = rng.nextInt(10) == 0;
                pred.sample(world, x, z, paused, settings);
                var snap = pred.snapshot();
                assertTrue(Double.isFinite(snap.centerX()) && Math.abs(snap.centerX()) <= RequestShape.MAX_CENTER,
                        "centerX exceeded MAX_CENTER: " + snap.centerX());
                assertTrue(Double.isFinite(snap.centerZ()) && Math.abs(snap.centerZ()) <= RequestShape.MAX_CENTER,
                        "centerZ exceeded MAX_CENTER: " + snap.centerZ());
                assertTrue(snap.amount() >= -1e-12 && snap.amount() <= 1.0 + 1e-12,
                        "amount out of [0,1]: " + snap.amount());
                double dirLen = Math.hypot(snap.directionX(), snap.directionZ());
                assertEquals(1.0, dirLen, 1e-9, "direction vector must remain unit length");
                assertTrue(snap.revision() >= prevRevision, "revision must never regress");
                prevRevision = snap.revision();
            }
        });
    }

    @Test
    void requestShapeConvexMinimumsRelationAndSpanXAreSound() {
        PropertyTestSupport.forAll("RequestShape_ConvexGeometrySoundness", 350, 0x54A9EL, (rng, trial) -> {
            RequestShape shape = PropertyTestSupport.randomShape(rng, 48);
            int x0 = shape.playerX() + rng.nextInt(-60, 40);
            int z0 = shape.playerZ() + rng.nextInt(-60, 40);
            int x1 = x0 + rng.nextInt(0, 16);
            int z1 = z0 + rng.nextInt(0, 16);

            // 1. minimumX(z) minimizes score along row z
            double minX = shape.minimumX(z0);
            double minRowScore = shape.score(minX, z0);
            for (int x = x0; x <= x1; x++) {
                assertTrue(shape.score(x, z0) + 1e-7 >= minRowScore,
                        "score(" + x + "," + z0 + ") < score(minimumX)");
            }

            // 2. minimumScore is a true lower bound over every grid point in [x0..x1] x [z0..z1]
            double rectMin = shape.minimumScore(x0, z0, x1, z1);
            int rel = shape.relation(x0, z0, x1, z1);
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    assertTrue(shape.score(x, z) + 1e-7 >= rectMin,
                            "score(" + x + "," + z + ") < minimumScore=" + rectMin);
                    boolean in = shape.contains(x, z);
                    if (rel == 1) assertTrue(in, "relation==1 must imply all points contained");
                    if (rel == -1) assertFalse(in, "relation==-1 must imply no point contained");
                }
            }

            // 3. spanX covers every contained integer x on row z0
            double[] span = new double[2];
            boolean hasSpan = shape.spanX(z0, z0, shape.radius(), span);
            for (int x = shape.minX() - 2; x <= shape.maxX() + 2; x++) {
                if (shape.contains(x, z0)) {
                    assertTrue(hasSpan, "spanX returned false despite contained point");
                    assertTrue(x >= Math.floor(span[0]) - 1 && x <= Math.ceil(span[1]) + 1,
                            "contained x=" + x + " outside span [" + span[0] + "," + span[1] + "]");
                }
            }

            // 4. compare is a strict weak ordering (antisymmetry & transitivity on random triples)
            int ax = rng.nextInt(-200, 201), az = rng.nextInt(-200, 201);
            int bx = rng.nextInt(-200, 201), bz = rng.nextInt(-200, 201);
            int cx = rng.nextInt(-200, 201), cz = rng.nextInt(-200, 201);
            assertEquals(0, shape.compare(ax, az, ax, az));
            assertEquals(-Integer.signum(shape.compare(bx, bz, ax, az)), Integer.signum(shape.compare(ax, az, bx, bz)));
            int ab = shape.compare(ax, az, bx, bz);
            int bc = shape.compare(bx, bz, cx, cz);
            int ac = shape.compare(ax, az, cx, cz);
            if (ab <= 0 && bc <= 0) assertTrue(ac <= 0, "transitivity violated");
        });
    }

    @Test
    void distanceBandsAreMonotonicAndConsistentAcrossSiblingParentBlocks() {
        PropertyTestSupport.forAll("DistanceBands_MonotonicAndSiblingConsistent", 250, 0xBA4D5L, (rng, trial) -> {
            int count = 1 + rng.nextInt(5);
            List<String> specs = new ArrayList<>();
            int r = 0, lvl = 0;
            for (int i = 0; i < count; i++) {
                r += 4 + rng.nextInt(64);
                if (r > 2048) break;
                lvl = Math.min(4, lvl + rng.nextInt(2));
                specs.add(r + ":" + lvl);
            }
            var bands = DistanceBands.parse(specs);
            int px = rng.nextInt(-5000, 5001), pz = rng.nextInt(-5000, 5001);
            int x = px + rng.nextInt(-512, 513), z = pz + rng.nextInt(-512, 513);
            int selected = bands.select(x, z, px, pz);
            assertTrue(selected >= 0 && selected <= 4);

            // Siblings within the same 2^(selected+2) block for the matching band never get coarser than selected
            int size = 1 << (selected + 2);
            int bx = x & -size, bz = z & -size;
            int siblingX = bx + rng.nextInt(size);
            int siblingZ = bz + rng.nextInt(size);
            assertTrue(bands.select(siblingX, siblingZ, px, pz) <= selected,
                    "Sibling in same parent block received coarser level");
        });
    }

    @Test
    void regionDiscoveryPreservesNeedsAcrossPendingMaskAndCoarseReplies() throws Exception {
        Constructor<CoverageStore.Directory> dirCtor = CoverageStore.Directory.class.getDeclaredConstructor(int.class, int.class);
        dirCtor.setAccessible(true);
        var bands = DistanceBands.parse(List.of("16:0", "32:1", "64:2"));

        PropertyTestSupport.forAll("RegionDiscovery_PendingMaskCoarseReplyAndCounterConservation", 250, 0xE2CFDDBL, (rng, trial) -> {
            var discovery = new RegionDiscovery(bands);
            RequestShape s1 = new RequestShape(0, 0, 0, 0, 1, 0, 0, 40, 40);
            discovery.move(s1);
            for (var region : discovery.regions.values()) {
                if (region.maskPending) discovery.applyMasks(region, s1, discovery.buildMasks(region, s1));
                var dir = dirCtor.newInstance(-4, 20);
                discovery.local(region, dir);
            }

            // Move to a new shape WITHOUT applying masks yet (maskPending == true), then deliver coarse replies (commit e2cfddb)
            int nx = rng.nextInt(-24, 25), nz = rng.nextInt(-24, 25);
            RequestShape s2 = new RequestShape(nx, nz, nx, nz, 1, 0, 0, 40, 40);
            discovery.move(s2);

            for (int k = 0; k < 25; k++) {
                int cx = nx + rng.nextInt(-30, 31);
                int cz = nz + rng.nextInt(-30, 31);
                int target = s2.desired(bands, cx, cz);
                int coarseLevel = Math.min(4, target + 1);
                long pos = RegionDiscovery.key(cx, cz);
                discovery.updated(pos, new CoverageStore.Stamp(10L + k, coarseLevel));
            }
            for (var region : discovery.regions.values()) {
                if (region.maskPending) discovery.applyMasks(region, s2, discovery.buildMasks(region, s2));
            }

            // Counter conservation invariant: region.needed == bitcount(needs), region.nearNeeded == bitcount(needs & urgent)
            for (var region : discovery.regions.values()) {
                int actualNeeded = 0, actualNear = 0;
                for (int w = 0; w < 16; w++) {
                    actualNeeded += Long.bitCount(region.needs[w]);
                    actualNear += Long.bitCount(region.needs[w] & region.urgent[w]);
                }
                assertEquals(actualNeeded, region.needed, "needed count drifted from bitmap");
                assertEquals(actualNear, region.nearNeeded, "nearNeeded count drifted from bitmap");
            }

            // Polled columns must be contained in s2 and never returned twice without re-marking
            var seen = new HashSet<Long>();
            for (int p = 0; p < 40; p++) {
                Long polled = discovery.poll();
                if (polled == null) break;
                assertTrue(seen.add(polled), "Duplicate column polled without dirty/update");
                assertTrue(s2.contains(RegionDiscovery.x(polled), RegionDiscovery.z(polled)),
                        "Polled column outside active RequestShape");
            }
        });
    }

    @Test
    void protocolRequestsRoundTripAndRejectsOutOfRangeShape() {
        PropertyTestSupport.forAll("Protocol_Requests_RoundTripAndValidation", 250, 0xAD85766L, (rng, trial) -> {
            int wantsCount = rng.nextInt(0, 65);
            var wants = new ArrayList<Protocol.Want>(wantsCount);
            for (int i = 0; i < wantsCount; i++) {
                wants.add(new Protocol.Want(rng.nextInt(-10000, 10001), rng.nextInt(-10000, 10001),
                        rng.nextLong(0, 100000), rng.nextInt(0, 6), rng.nextLong(0, 100000), rng.nextInt(0, 5)));
            }
            int cancelCount = rng.nextInt(0, 17);
            var cancels = new ArrayList<Protocol.Cancel>(cancelCount);
            for (int i = 0; i < cancelCount; i++) {
                cancels.add(new Protocol.Cancel(rng.nextInt(-1000, 1001), rng.nextInt(-1000, 1001), rng.nextLong()));
            }
            RequestShape base = PropertyTestSupport.randomShape(rng, 128);
            RequestShape wireShape = rng.nextBoolean() ? null
                    : new RequestShape(0, 0, base.centerX(), base.centerZ(), base.directionX(), base.directionZ(), base.amount(), base.radius(), base.radius());
            int view = rng.nextInt(2, 129); // includes >64 client render distances (commit ad85766)
            var req = new Protocol.Requests(rng.nextInt(), base.radius(), view, 1_000_000, 64, wants, cancels, wireShape);

            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                req.write(buf);
                var decoded = Protocol.Requests.read(buf);
                assertEquals(req, decoded);
                assertFalse(buf.isReadable());
            } finally {
                buf.release();
            }

            // Invalid shape center > MAX_CENTER must be rejected on read
            var badShape = new RequestShape(0, 0, RequestShape.MAX_CENTER + 10, 0, 1, 0, 0.5, 32, 32);
            var badReq = new Protocol.Requests(1, 32, 16, 100000, 16, List.of(), List.of(), badShape);
            var badBuf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                badReq.write(badBuf);
                assertThrows(IllegalArgumentException.class, () -> Protocol.Requests.read(badBuf));
            } finally {
                badBuf.release();
            }
        });
    }

    @Test
    void columnCodecCompressionAndFlatWaterSummaryHoldUniversally() {
        PropertyTestSupport.forAll("ColumnCodec_CompressionAndFlatWaterSummary", 200, 0x3804500L, (rng, trial) -> {
            int len = 1 + rng.nextInt(8192);
            byte[] raw = new byte[len];
            if (rng.nextBoolean()) {
                byte fill = (byte) rng.nextInt(256);
                Arrays.fill(raw, fill); // compressible
            } else {
                rng.nextBytes(raw); // incompressible
            }
            var packed = ColumnCodec.compress(raw, 1);
            assertArrayEquals(raw, ColumnCodec.uncompress(packed));
            if (packed.compressed()) {
                assertTrue(packed.bytes().length < raw.length, "Compressed payload must be strictly smaller than raw");
            }

            int[] sizes = {1, 2, 4, 8};
            int sz = sizes[rng.nextInt(sizes.length)];
            long[] v = new long[8];
            for (int i = 0; i < 8; i++) {
                int c = rng.nextInt(sz + 2);
                v[i] = FlatWaterSummary.withCode(LodColumn.voxel(rng.nextInt(16), rng.nextInt(8), rng.nextInt(256), rng.nextInt(16)), c);
                assertEquals(c, FlatWaterSummary.code(v[i]));
            }
            int merged = FlatWaterSummary.merge(sz, v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7]);
            assertTrue(merged >= 0 && merged <= 2 * sz + 1);
        });
    }
}
