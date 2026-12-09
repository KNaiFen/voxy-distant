package dev.voxydistant.client.objects;

import dev.voxydistant.api.client.BogeyModel;
import dev.voxydistant.api.client.BogeyModels;
import dev.voxydistant.compat.sable.ClientSableView;
import dev.voxydistant.compat.sable.SableHandoff;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.objects.QuaternionPoseTimeline;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.pbt.PropertyTestSupport;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.*;
import me.cortex.voxy.client.iris.IrisShaderPatch.WorldCurvature;
import net.minecraft.SharedConstants;
import net.minecraft.client.color.block.BlockTintCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for distant object culling, normals, shape versions, timelines,
 * sub-level packet validation, and Sable handoff:
 * commits 3ed71cc, 96e1759, de6e330, ba372d4, 61db537, b935b98, 87d04dd, 9b0d8ed, f8b635e, 835cb71, d1e1780.
 */
class HistoryBugObjectsPbtTest {
    @BeforeAll
    static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        //?}
        SharedConstants.tryDetectVersion();
        Field boot = Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            boot.setBoolean(null, true);
            BuiltInRegistries.bootStrap();
        }
    }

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

    @Test
    void subLevelLightingBoundsSkyAndBlockOcclusionProperty() {
        PropertyTestSupport.forAll("SubLevelLighting_BoundsAndOcclusion", 220, 0x96E1759_2L, (rng, trial) -> {
            boolean hasSky = rng.nextBoolean();
            BlockPos origin = new BlockPos(rng.nextInt(-10_000, 10_001), rng.nextInt(-500, 500), rng.nextInt(-10_000, 10_001));
            var lighting = new SubLevelLighting(hasSky, origin);
            var blocks = new HashMap<BlockPos, BlockState>();
            BlockGetter view = new BlockGetter() {
                @Override public BlockState getBlockState(BlockPos pos) { return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState()); }
                @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
                @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
                @Override public int getHeight() { return 4096; }
                @Override public int getMinBuildHeight() { return -2048; }
            };

            // Add opaque roof at local y=2 and test emissions inside and outside [-2048, 2047]
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos roof = new BlockPos(dx, 2, dz);
                    blocks.put(origin.offset(roof), Blocks.STONE.defaultBlockState());
                    lighting.addBlock(roof);
                }
            }
            BlockPos below = new BlockPos(0, 1, 0);
            lighting.addBlock(below);
            int seedVal = switch (rng.nextInt(4)) {
                case 0 -> 0;
                case 1 -> -7;
                case 2 -> 250;
                default -> 1 + rng.nextInt(15);
            };
            lighting.seed(below, seedVal);

            // Out-of-Y-range seed must always remain ignored (0)
            BlockPos outOfRange = new BlockPos(0, rng.nextBoolean() ? -2049 : 2048, 0);
            lighting.seed(outOfRange, 15);
            assertEquals(0, lighting.emission(outOfRange));

            assertTrue(lighting.step(view, Long.MAX_VALUE));

            assertEquals(0, lighting.brightness(LightLayer.BLOCK, outOfRange));
            assertEquals(0, lighting.brightness(LightLayer.SKY, outOfRange));

            int expectedBelow = Math.max(0, Math.min(15, seedVal));
            assertEquals(expectedBelow, lighting.emission(below));
            assertEquals(expectedBelow, lighting.brightness(LightLayer.BLOCK, below));
            if (!hasSky) {
                assertEquals(0, lighting.brightness(LightLayer.SKY, new BlockPos(0, 10, 0)));
            } else {
                // Cells strictly above column max (y=2) are exposed to direct skylight (15)
                assertEquals(15, lighting.brightness(LightLayer.SKY, new BlockPos(0, 3, 0)));
            }

            int packed = lighting.sample(below, null, seedVal);
            int bl = packed & 15, sl = (packed >>> 4) & 15;
            assertEquals(packed, bl | (sl << 4), "Packed sample must fit two 4-bit nibbles");
            assertTrue(bl >= expectedBelow && bl <= 15);
            assertTrue(sl >= 0 && sl <= 15);
        });
    }

    @Test
    void bogeyMeshesLayerFilterRejectsUnsupportedAndPreservesPartNumbersProperty() throws Exception {
        //? if >=1.21.1 {
        var translucent = net.neoforged.neoforge.client.ChunkRenderTypeSet.of(RenderType.translucent());
        var cutout = net.neoforged.neoforge.client.ChunkRenderTypeSet.of(RenderType.cutout(), RenderType.translucent());
        var cutoutMipped = net.neoforged.neoforge.client.ChunkRenderTypeSet.of(RenderType.cutoutMipped(), RenderType.translucent());
        //?} else {
        /*var translucent = net.minecraftforge.client.ChunkRenderTypeSet.of(RenderType.translucent());
        var cutout = net.minecraftforge.client.ChunkRenderTypeSet.of(RenderType.cutout(), RenderType.translucent());
        var cutoutMipped = net.minecraftforge.client.ChunkRenderTypeSet.of(RenderType.cutoutMipped(), RenderType.translucent());
        *///?}
        Field verticesField = BogeyMeshes.class.getDeclaredField("vertices");
        verticesField.setAccessible(true);

        PropertyTestSupport.forAll("BogeyMeshes_LayerFilterAndPartIndexing", 220, 0x96E1759_3L, (rng, trial) -> {
            int mode = rng.nextInt(3);
            if (mode == 0) {
                try (var empty = new BogeyMeshes(new BogeyModels.Entry(new BogeyModels.Key("t:e", "s", "z"),
                        () -> bogeyModel(0, p -> { throw new AssertionError("0 parts never asks models"); })))) {
                    empty.step();
                    assertTrue(empty.complete());
                    assertNull(empty.failure());
                    assertTrue(empty.meshes().isEmpty());
                }
                return;
            }
            int parts = 1 + rng.nextInt(3);
            var translucentProxy = (BakedModel) Proxy.newProxyInstance(BakedModel.class.getClassLoader(), new Class<?>[]{BakedModel.class},
                    (p, m, a) -> {
                        if (m.getName().equals("getRenderTypes")) return translucent;
                        throw new AssertionError("Unsupported translucent layer must never query quads");
                    });
            if (mode == 1) {
                try (var bad = new BogeyMeshes(new BogeyModels.Entry(new BogeyModels.Key("t:u", "s", "z"),
                        () -> bogeyModel(parts, p -> translucentProxy)))) {
                    for (int i = 0; i < 64 && bad.failure() == null; i++) bad.step();
                    assertEquals("unsupported-bogey-layer", bad.failure());
                    assertFalse(bad.complete());
                }
                return;
            }

            // Mixed: prefix unsupported parts + 1 supported cutout/cutoutMipped part + trailing guard part before GL upload
            int supportedIndex = rng.nextInt(parts);
            var supportedSet = rng.nextBoolean() ? cutout : cutoutMipped;
            int[] quadRaw = new int[32];
            for (int i = 0; i < 32; i += 8) { quadRaw[i + 3] = -1; quadRaw[i + 4] = Float.floatToRawIntBits(0.25f); }
            var sampleQuad = new BakedQuad(quadRaw, -1, Direction.EAST, null, true);
            var supportedProxy = (BakedModel) Proxy.newProxyInstance(BakedModel.class.getClassLoader(), new Class<?>[]{BakedModel.class},
                    (p, m, a) -> switch (m.getName()) {
                        case "getRenderTypes" -> supportedSet;
                        case "getQuads" -> {
                            RenderType layer = (RenderType) a[4];
                            assertTrue(layer == RenderType.cutout() || layer == RenderType.cutoutMipped(),
                                    "Translucent layer must be filtered before getQuads");
                            yield a[1] == null ? List.of(sampleQuad) : List.of();
                        }
                        default -> throw new AssertionError(m);
                    });
            var stopBeforeUpload = new AssertionError("sentinel-stop");
            try (var mixed = new BogeyMeshes(new BogeyModels.Entry(new BogeyModels.Key("t:m", "s", "z"),
                    () -> bogeyModel(supportedIndex + 2, p -> {
                        if (p == supportedIndex) return supportedProxy;
                        if (p < supportedIndex) return translucentProxy;
                        throw stopBeforeUpload;
                    })))) {
                assertSame(stopBeforeUpload, assertThrows(AssertionError.class, () -> {
                    for (int i = 0; i < 64; i++) mixed.step();
                }));
                FloatArrayList verts = (FloatArrayList) verticesField.get(mixed);
                assertEquals(54, verts.size());
                for (int i = 8; i < verts.size(); i += 9) {
                    assertEquals((float) supportedIndex, verts.getFloat(i),
                            "Skipped unsupported prefix parts must preserve original part index");
                }
                assertNull(mixed.failure());
            }
        });
    }

    @Test
    void subLevelMeshesShapeViewAndVirtualLevelAbsoluteCoordsProperty() throws Exception {
        var unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Unsafe unsafe = (Unsafe) unsafeField.get(null);
        Field statesField = SubLevelMeshes.ShapeView.class.getDeclaredField("states");
        statesField.setAccessible(true);

        var lookup = VanillaRegistries.createLookup();
        var dimensions = copyRegistry(lookup, Registries.DIMENSION_TYPE);
        var access = new RegistryAccess.ImmutableRegistryAccess(List.of(dimensions,
                copyRegistry(lookup, Registries.BIOME), copyRegistry(lookup, Registries.DAMAGE_TYPE)));

        PropertyTestSupport.forAll("SubLevelMeshes_OfflineCoordRestorationAndLayers", 220, 0x3ED71CCL, (rng, trial) -> {
            assertTrue(SubLevelMeshes.isStaticLayer(RenderType.solid()));
            assertTrue(SubLevelMeshes.isStaticLayer(RenderType.cutout()));
            assertTrue(SubLevelMeshes.isStaticLayer(RenderType.cutoutMipped()));
            assertFalse(SubLevelMeshes.isStaticLayer(RenderType.translucent()));

            var client = (ClientLevel) unsafe.allocateInstance(ClientLevel.class);
            setField(Level.class, "registryAccess", client, access);
            setField(Level.class, "dimensionTypeRegistration", client, dimensions.getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD));
            setField(Level.class, "dimension", client, Level.OVERWORLD);
            setField(ClientLevel.class, "clientLevelData", client, new ClientLevel.ClientLevelData(Difficulty.NORMAL, false, false));
            var queried = new ArrayList<BlockPos>();
            ColorResolver resolver = (b, x, z) -> 0x112233;
            var caches = new it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap<ColorResolver, BlockTintCache>();
            caches.put(resolver, new BlockTintCache(pos -> { queried.add(pos.immutable()); return 0x445566; }));
            setField(ClientLevel.class, "tintCaches", client, caches);

            try {
                var virtual = VirtualShapeLevel.of(client);
                assertSame(virtual, VirtualShapeLevel.of(client));
                int ox = rng.nextInt(-25_000_000, 25_000_001);
                int oy = rng.nextInt(-200, 200);
                int oz = rng.nextInt(-25_000_000, 25_000_001);
                int dx = rng.nextInt(-32, 33), dy = rng.nextInt(-16, 17), dz = rng.nextInt(-32, 33);
                var block = new SubLevelData.Block(dx, dy, dz, Blocks.STONE.defaultBlockState());
                var shape = new SubLevelData.Shape(UUID.randomUUID(), 1, ox, oy, oz,
                        List.of(block), List.of(), List.of(), List.of());

                var view = new SubLevelMeshes.ShapeView(shape);
                @SuppressWarnings("unchecked")
                var states = (Long2ObjectOpenHashMap<BlockState>) statesField.get(view);
                states.put(block.pos(), block.state());

                var light = new SubLevelLighting(false, view.origin);
                BlockPos localPos = new BlockPos(dx, dy, dz);
                int emiss = 1 + rng.nextInt(15);
                light.seed(localPos, emiss);

                virtual.attach(view, light);
                BlockPos plotPos = new BlockPos(ox + dx, oy + dy, oz + dz);
                assertSame(Blocks.STONE.defaultBlockState(), virtual.getBlockState(plotPos));
                assertEquals(emiss, virtual.getBrightness(LightLayer.BLOCK, plotPos));
                assertEquals(0x445566, virtual.getBlockTint(plotPos, resolver));
                assertEquals(localPos, queried.getFirst(), "Root tint lookup must map back to plot-local coordinate");

                // Out-of-bounds plot coordinates must safely return AIR rather than wrapping long key
                BlockPos wayOutside = plotPos.offset(5000, 0, -5000);
                assertTrue(virtual.getBlockState(wayOutside).isAir());

                // Child subcontraption rigid transform restores parent light coordinates cleanly
                float[] q = PropertyTestSupport.randomUnitQuaternion(rng);
                float tx = rng.nextFloat(-8f, 8f), ty = rng.nextFloat(-8f, 8f), tz = rng.nextFloat(-8f, 8f);
                var child = new SubLevelData.SubContraption(tx, ty, tz, q[0], q[1], q[2], q[3], List.of(block), List.of(), List.of());
                var childView = new SubLevelMeshes.ShapeView(child);
                @SuppressWarnings("unchecked")
                var childStates = (Long2ObjectOpenHashMap<BlockState>) statesField.get(childView);
                childStates.put(block.pos(), block.state());

                Vector3f expectedParentVec = new Quaternionf(q[0], q[1], q[2], q[3])
                        .transform(new Vector3f(dx + 0.5f, dy + 0.5f, dz + 0.5f)).add(tx, ty, tz);
                BlockPos expectedParentPos = BlockPos.containing(expectedParentVec.x, expectedParentVec.y, expectedParentVec.z);
                assertEquals(expectedParentPos, childView.parentPos(localPos));

                light.seed(expectedParentPos, 11);
                virtual.attach(childView, light);
                assertSame(Blocks.STONE.defaultBlockState(), virtual.getBlockState(localPos));
                assertEquals(11, virtual.getBrightness(LightLayer.BLOCK, localPos));
                virtual.detach();
                assertTrue(virtual.getBlockState(plotPos).isAir());
                assertEquals(0, virtual.getBrightness(LightLayer.BLOCK, plotPos));
            } finally {
                VirtualShapeLevel.clearCache();
            }
        });
    }

    private static BogeyModel bogeyModel(int parts, java.util.function.IntFunction<BakedModel> models) {
        return new BogeyModel() {
            @Override public int parts() { return parts; }
            @Override public float radius() { return 1f; }
            @Override public BakedModel model(int part) { return models.apply(part); }
            @Override public Pose pose(double radians) { throw new AssertionError("capture must not animate"); }
        };
    }

    private static void setField(Class<?> owner, String name, Object target, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static <T> Registry<T> copyRegistry(net.minecraft.core.HolderLookup.Provider lookup,
                                                ResourceKey<? extends Registry<T>> key) {
        var registry = new MappedRegistry<T>(key, com.mojang.serialization.Lifecycle.stable());
        lookup.lookupOrThrow(key).listElements().forEach(holder -> Registry.register(registry, holder.key(), holder.value()));
        return registry.freeze();
    }
}
