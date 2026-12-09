package dev.voxydistant.objects;

import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.data.BatchCodec;
import dev.voxydistant.data.LodColumn;
import dev.voxydistant.data.FlatWaterSummary;
import dev.voxydistant.config.DistanceBands;
import dev.voxydistant.network.ByteBudget;
import dev.voxydistant.objects.create.CarriageData;
import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.pbt.PropertyTestSupport;
import dev.voxydistant.server.PriorityState;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.nio.ByteBuffer;
import java.math.BigInteger;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** Deterministic randomized round trips for historically bounded shape and object payloads. */
class HistoryBugExtendedPbtTest {
    @BeforeAll static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        //?}
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) { boot.setBoolean(null, true); net.minecraft.core.registries.BuiltInRegistries.bootStrap(); }
    }

    private static <T> T roundtrip(T value, BiConsumer<T, FriendlyByteBuf> writer, Function<FriendlyByteBuf, T> reader) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            writer.accept(value, buffer);
            T decoded = reader.apply(buffer);
            assertFalse(buffer.isReadable());
            return decoded;
        } finally { buffer.release(); }
    }

    private static void rejects(byte[] bytes, Function<FriendlyByteBuf, ?> reader) {
        var buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
        try { assertThrows(RuntimeException.class, () -> reader.apply(buffer)); }
        finally { buffer.release(); }
    }

    private static net.minecraft.world.level.block.state.BlockState state(java.util.SplittableRandom rng) {
        var states = List.of(Blocks.STONE.defaultBlockState(), Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState());
        return states.get(rng.nextInt(states.size()));
    }

    @Test void trainShapeCodecRandomLegalShapesRoundtripAndOversizedHeadersReject() {
        PropertyTestSupport.forAll("TrainShapeCodec_RoundtripAndBounds", 250, 0xDE6E330L, (rng, trial) -> {
            int count = rng.nextInt(0, 80), unsupported = 0;
            var blocks = new ArrayList<CarriageData.Block>(count);
            for (int i = 0; i < count; i++) {
                boolean requiresData = rng.nextInt(8) == 0;
                if (requiresData) unsupported++;
                blocks.add(new CarriageData.Block(rng.nextLong(), state(rng), requiresData));
            }
            var key = new CarriageData.CarriageKey(new UUID(rng.nextLong(), rng.nextLong()), trial + 1);
            var shape = new CarriageData.Shape(key, rng.nextInt(1, 1000), List.copyOf(blocks), unsupported);
            var encoded = TrainShapeCodec.encode(shape);
            assertEquals(shape, TrainShapeCodec.decode(key, shape.version(), encoded, count, unsupported));
            assertThrows(IllegalArgumentException.class, () -> TrainShapeCodec.decode(key, 1,
                    new ColumnCodec.Encoded(false, TrainShapeCodec.RAW_LIMIT + 1, new byte[]{1}), 0, 0));
        });
    }

    @Test void subLevelShapeCodecRandomRootAndChildShapesRoundtripAndOversizedHeadersReject() {
        PropertyTestSupport.forAll("SubLevelShapeCodec_RoundtripAndBounds", 250, 0x61DB537L, (rng, trial) -> {
            UUID id = new UUID(rng.nextLong(), rng.nextLong());
            var rootBlocks = blocks(rng, rng.nextInt(0, 20));
            var lights = lights(rng, rng.nextInt(0, 4));
            var tag = new net.minecraft.nbt.CompoundTag();
            tag.putInt("trial", trial);
            var entities = rng.nextBoolean() ? List.of(new SubLevelData.BlockEntityTag(0, 0, 0, tag)) : List.<SubLevelData.BlockEntityTag>of();
            int childCount = rng.nextInt(0, 4);
            var children = new ArrayList<SubLevelData.SubContraption>(childCount);
            for (int i = 0; i < childCount; i++) {
                children.add(new SubLevelData.SubContraption(rng.nextFloat(-16, 16), rng.nextFloat(-16, 16), rng.nextFloat(-16, 16),
                        0, 0, 0, 1, blocks(rng, rng.nextInt(0, 8)), lights(rng, rng.nextInt(0, 3)), List.of()));
            }
            var shape = new SubLevelData.Shape(id, trial + 1, rng.nextInt(), rng.nextInt(), rng.nextInt(),
                    rootBlocks, lights, entities, children);
            var encoded = SubLevelShapeCodec.encode(shape);
            assertEquals(shape, SubLevelShapeCodec.decode(id, shape.version(), encoded, rootBlocks.size()));
            assertThrows(SubLevelShapeCodec.LimitException.class, () -> SubLevelShapeCodec.decode(id, 1,
                    new ColumnCodec.Encoded(false, SubLevelShapeCodec.RAW_LIMIT + 1, new byte[]{1}), 0));
        });
    }

    private static List<SubLevelData.Block> blocks(java.util.SplittableRandom rng, int count) {
        var result = new ArrayList<SubLevelData.Block>(count);
        for (int i = 0; i < count; i++) result.add(new SubLevelData.Block(rng.nextInt(-4096, 4097), rng.nextInt(-2047, 2048),
                rng.nextInt(-4096, 4097), state(rng)));
        return List.copyOf(result);
    }

    private static List<SubLevelData.LightEmitter> lights(java.util.SplittableRandom rng, int count) {
        var result = new ArrayList<SubLevelData.LightEmitter>(count);
        for (int i = 0; i < count; i++) result.add(new SubLevelData.LightEmitter(rng.nextInt(-4096, 4097),
                rng.nextInt(-2047, 2048), rng.nextInt(-4096, 4097), rng.nextInt(1, 16)));
        return List.copyOf(result);
    }

    @Test void trainPacketsRandomLegalPosesAndFragmentsRoundtrip() {
        PropertyTestSupport.forAll("TrainPackets_RoundtripAndFragmentBounds", 250, 0x87D04DDL, (rng, trial) -> {
            var carriage = new CarriageData.CarriageKey(new UUID(rng.nextLong(), rng.nextLong()), trial + 1);
            UUID entityUuid = rng.nextBoolean() ? null : new UUID(rng.nextLong(), rng.nextLong());
            int entityId = entityUuid == null ? -1 : rng.nextInt(0, Integer.MAX_VALUE);
            var bogeys = new ArrayList<CarriageData.Bogey>();
            for (int i = 0, n = rng.nextInt(0, 3); i < n; i++)
                bogeys.add(new CarriageData.Bogey("create:bogey_" + i, "create:style_" + i, "create:size_" + i,
                        rng.nextBoolean(), rng.nextFloat(.1f, 16f), rng.nextFloat(-180f, 180f), rng.nextFloat(-90f, 90f), rng.nextBoolean()));
            var pose = new CarriageData.Pose(new CarriageData.Key(carriage, "minecraft:overworld"), rng.nextLong(0, 1_000_000),
                    rng.nextDouble(-30_000_000, 30_000_000), rng.nextDouble(-30_000_000, 30_000_000), rng.nextDouble(-30_000_000, 30_000_000),
                    rng.nextFloat(-360, 360), rng.nextFloat(-180, 180), rng.nextFloat(-360, 360), Integer.MIN_VALUE, Integer.MAX_VALUE,
                    entityId, entityUuid, rng.nextInt(0, Integer.MAX_VALUE), rng.nextInt(0, 65537), List.copyOf(bogeys));
            var added = new TrainPackets.Added(trial + 1, rng.nextInt(1, Integer.MAX_VALUE), pose);
            assertEquals(added, roundtrip(added, TrainPackets::writeAdded, TrainPackets::readAdded));
            int size = rng.nextInt(1, TrainShapeCodec.CHUNK_BYTES + 1), offset = rng.nextInt(0, TrainShapeCodec.RAW_LIMIT - size + 1);
            byte[] bytes = new byte[size]; rng.nextBytes(bytes);
            var fragment = new TrainPackets.ShapeChunk(trial + 1, carriage, 1, rng.nextLong(1, Long.MAX_VALUE), offset, bytes);
            var decoded = roundtrip(fragment, TrainPackets::writeChunk, TrainPackets::readChunk);
            assertArrayEquals(bytes, decoded.bytes());
            assertThrows(RuntimeException.class, () -> roundtrip(new TrainPackets.ShapeChunk(trial + 1, carriage, 1, 1,
                    0, new byte[TrainShapeCodec.CHUNK_BYTES + 1]), TrainPackets::writeChunk, TrainPackets::readChunk));
        });
    }

    @Test void trackPacketsRandomCurveAndStraightChunkPayloadsRoundtrip() {
        PropertyTestSupport.forAll("TrackPackets_RoundtripAndBounds", 250, 0x9B0D8EDL, (rng, trial) -> {
            var dimension = ResourceLocation.fromNamespaceAndPath("minecraft", "overworld");
            int x = rng.nextInt(-1000, 1001), y = rng.nextInt(0, 256), z = rng.nextInt(-1000, 1001);
            long first = BlockPos.asLong(x, y, z), second = BlockPos.asLong(x + 1, y, z);
            var key = new TrackData.CurveKey(dimension, Math.min(first, second), Math.max(first, second));
            var start1 = Vec3.atLowerCornerOf(BlockPos.of(key.first())).add(rng.nextDouble(), rng.nextDouble(), rng.nextDouble());
            var start2 = Vec3.atLowerCornerOf(BlockPos.of(key.second())).add(rng.nextDouble(), rng.nextDouble(), rng.nextDouble());
            boolean smoothing = rng.nextBoolean();
            var curve = new TrackData.Curve(key, rng.nextLong(1, Long.MAX_VALUE), ResourceLocation.fromNamespaceAndPath("create", "track"),
                    start1, start2, new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1), new Vec3(0, 0, -1),
                    rng.nextBoolean(), rng.nextBoolean(), smoothing, smoothing ? rng.nextInt(-64, 65) : 0,
                    smoothing ? rng.nextInt(-64, 65) : 0, rng.nextBoolean());
            var added = new TrackPackets.Added(trial + 1, curve);
            assertEquals(added, roundtrip(added, TrackPackets::writeAdded, TrackPackets::readAdded));

            int count = rng.nextInt(0, 24);
            var blocks = new ArrayList<TrackData.Block>(count);
            for (int i = 0; i < count; i++) blocks.add(new TrackData.Block(i, state(rng)));
            var chunk = new TrackData.StraightChunk(new TrackData.ChunkKey(dimension, x, z), rng.nextLong(1, Long.MAX_VALUE),
                    List.copyOf(blocks), rng.nextInt(0, count + 1));
            assertEquals(new TrackPackets.StraightAdded(trial + 1, chunk),
                    roundtrip(new TrackPackets.StraightAdded(trial + 1, chunk), TrackPackets::writeStraightAdded, TrackPackets::readStraightAdded));
            rejects(new byte[65537], TrackPackets::readStraightAdded);
        });
    }

    @Test void objectPacketsRandomPosesRelationsAndArmorRoundtrip() {
        PropertyTestSupport.forAll("ObjectPackets_RoundtripAndBounds", 250, 0xF8B635EL, (rng, trial) -> {
            float angle = rng.nextInt(Short.MIN_VALUE, Short.MAX_VALUE + 1) * (360f / 65536);
            var sample = new PoseTimeline.Sample(rng.nextLong(0, Long.MAX_VALUE), rng.nextLong(0, Long.MAX_VALUE),
                    rng.nextDouble(-30_000_000, 30_000_000), rng.nextDouble(-20_000_000, 20_000_000), rng.nextDouble(-30_000_000, 30_000_000),
                    angle, angle, angle, rng.nextInt(0, 128), rng.nextFloat(-16, 16));
            var visual = new ObjectPackets.VehicleVisual(rng.nextFloat(-4, 4), rng.nextFloat(-4, 4), rng.nextFloat(-4, 4),
                    rng.nextFloat(-360, 360), rng.nextFloat(-180, 180));
            var kind = ObjectPackets.VehicleKind.values()[rng.nextInt(ObjectPackets.VehicleKind.values().length)];
            var vehicle = new ObjectPackets.VehicleAdded(trial + 1, rng.nextInt(1, Integer.MAX_VALUE), new UUID(rng.nextLong(), rng.nextLong()),
                    rng.nextInt(0, Integer.MAX_VALUE), kind, kind == ObjectPackets.VehicleKind.MINECART ? 0 : rng.nextInt(0, 9), sample,
                    kind == ObjectPackets.VehicleKind.MINECART ? visual : null);
            assertEquals(vehicle, roundtrip(vehicle, ObjectPackets::writeVehicleAdded, ObjectPackets::readVehicleAdded));
            var relation = new ObjectPackets.Relation(trial + 1, rng.nextInt(1, Integer.MAX_VALUE), rng.nextInt(1, Integer.MAX_VALUE),
                    rng.nextInt(0, Integer.MAX_VALUE), sample, rng.nextBoolean());
            assertEquals(relation, roundtrip(relation, ObjectPackets::writeRelation, ObjectPackets::readRelation));

            var id = ResourceLocation.fromNamespaceAndPath("test", "armor_" + trial);
            var piece = new PlayerArmor.Piece(id, rng.nextBoolean(), rng.nextInt());
            var armor = new PlayerArmor(piece, PlayerArmor.Piece.EMPTY, piece, PlayerArmor.Piece.EMPTY);
            var appearance = new ObjectPackets.Appearance(trial + 1, 1, rng.nextInt(1, Integer.MAX_VALUE), armor);
            assertEquals(appearance, roundtrip(appearance, ObjectPackets::writeAppearance, ObjectPackets::readAppearance));
            rejects(new byte[]{1, 2, 3}, ObjectPackets::readReset);
        });
    }

    @Test void relationTimelineRandomInsertionsJumpsAndQueriesKeepVersionAndSpace() {
        PropertyTestSupport.forAll("RelationTimeline_MonotonicSegments", 250, 0xB935B98L, (rng, trial) -> {
            int version = 1, parent = rng.nextInt(0, 1000);
            long tick = rng.nextLong(0, 1000), sequence = tick;
            var timeline = new RelationTimeline(version, parent, pose(sequence, tick, 0));
            for (int step = 0; step < 40; step++) {
                tick++;
                sequence++;
                double x = step / 10.0;
                if ((step & 1) == 0) {
                    assertTrue(timeline.addPose(version, pose(sequence, tick, x)));
                } else {
                    version++;
                    parent = rng.nextInt(0, 1000);
                    assertTrue(timeline.addRelation(version, parent, pose(sequence, tick, x), rng.nextInt(5) == 0));
                    var frame = timeline.sample(tick);
                    assertEquals(version, frame.relationVersion());
                    assertEquals(parent, frame.parentHandle());
                    assertEquals(x, frame.pose().x(), 1e-9);
                    assertFalse(timeline.addPose(version - 1, pose(sequence + 1, tick + 1, x)));
                }
                var frame = timeline.sample(tick);
                assertEquals(version, frame.relationVersion());
                assertEquals(parent, frame.parentHandle());
                assertTrue(Double.isFinite(frame.pose().x()));
                assertEquals(sequence, timeline.latest().sequence());
            }
        });
    }

    private static PoseTimeline.Sample pose(long sequence, long tick, double x) {
        return new PoseTimeline.Sample(sequence, tick, x, 64, 0, 0, 0, 0, 0);
    }

    @Test void byteBudgetZeroTimestampAndInvalidRatesPreserveCreditBounds() {
        PropertyTestSupport.forAll("ByteBudget_ZeroClockAndInvalidRates", 250, 0xB77EB0D6L, (rng, trial) -> {
            var budget = new ByteBudget();
            double rate = rng.nextDouble(1, 10_000_000);
            budget.update(0, rate);
            assertEquals((int) Math.min(Math.max(65_536, rate * 0.1), rate / 20), budget.available());
            budget.spend(Math.min(1, budget.available()));
            budget.update(1_000_000_000L, rate);
            assertTrue(budget.available() >= 0);
            int beforeInvalidRates = budget.available();
            for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
                budget.update(1_000_000_000L + trial, invalid);
                beforeInvalidRates = Math.min(beforeInvalidRates, 65_536);
                assertEquals(beforeInvalidRates, budget.available());
            }
        });
    }

    @Test void batchCodecLengthFramesAndLodReductionStayConsistent() {
        PropertyTestSupport.forAll("BatchCodec_And_LodColumn_Roundtrip", 250, 0x3804500L, (rng, trial) -> {
            int count = rng.nextInt(1, BatchCodec.MAX_COLUMNS + 1);
            var inputs = new ArrayList<byte[]>(count);
            for (int i = 0; i < count; i++) {
                byte[] bytes = new byte[rng.nextInt(0, 1024)];
                if (rng.nextBoolean()) Arrays.fill(bytes, (byte) rng.nextInt(256)); else rng.nextBytes(bytes);
                inputs.add(bytes);
            }
            var batch = BatchCodec.encode(inputs, 1);
            var raw = ByteBuffer.wrap(ColumnCodec.uncompress(batch));
            assertEquals(count, raw.getInt());
            for (byte[] input : inputs) {
                int length = raw.getInt();
                assertEquals(input.length, length);
                byte[] output = new byte[length]; raw.get(output);
                assertArrayEquals(input, output);
            }
            assertFalse(raw.hasRemaining());

            var states = List.of(Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(),
                    Blocks.OAK_PLANKS.defaultBlockState(), Blocks.WATER.defaultBlockState());
            var biomes = List.of("minecraft:plains", "minecraft:desert", "minecraft:forest", "minecraft:ocean");
            long[] level0 = new long[4096];
            for (int i = 0; i < level0.length; i++) {
                int state = rng.nextInt(states.size()), biome = rng.nextInt(biomes.size());
                long voxel = LodColumn.voxel(state, biome, rng.nextInt(256), rng.nextInt(16));
                level0[i] = FlatWaterSummary.withCode(voxel, rng.nextInt(3));
            }
            long[][] levels = new long[5][];
            levels[0] = level0;
            for (int level = 1; level < levels.length; level++) {
                levels[level] = LodColumn.reduce(levels[level - 1]);
                assertEquals(4096 >> (3 * level), levels[level].length);
            }
            long[] target = new long[512];
            LodColumn.reduceInto(level0, target);
            assertArrayEquals(levels[1], target);
            var column = new LodColumn(trial, -trial, -64, trial, states, biomes, new long[][][]{levels});
            var decoded = ColumnCodec.decode(ColumnCodec.encode(column, 31));
            assertEquals(column.x(), decoded.x());
            assertEquals(column.z(), decoded.z());
            assertEquals(column.minY(), decoded.minY());
            assertEquals(column.version(), decoded.version());
            for (int level = 0; level < levels.length; level++) {
                long[] source = levels[level], output = decoded.sections()[0][level];
                assertEquals(source.length, output.length);
                for (int i = 0; i < source.length; i++) {
                    assertEquals(states.get(LodColumn.state(source[i])), decoded.states().get(LodColumn.state(output[i])));
                    assertEquals(biomes.get(LodColumn.biome(source[i])), decoded.biomes().get(LodColumn.biome(output[i])));
                    assertEquals(LodColumn.light(source[i]), LodColumn.light(output[i]));
                    assertEquals((source[i] >>> 48) & 15, (output[i] >>> 48) & 15);
                    assertEquals(FlatWaterSummary.code(source[i]), FlatWaterSummary.code(output[i]));
                }
            }
        });
    }

    @Test void priorityViewMatchesForegroundThenExtraAreaRules() {
        PropertyTestSupport.forAll("PriorityState_ViewAreas", 250, 0x7F6BD77L, (rng, trial) -> {
            var foreground = new ArrayList<PriorityState.Area>();
            var extra = new ArrayList<PriorityState.Area>();
            for (int i = 0, n = rng.nextInt(0, 8); i < n; i++)
                foreground.add(new PriorityState.Area(rng.nextInt(-200, 201), rng.nextInt(-200, 201), rng.nextInt(0, 80)));
            for (int i = 0, n = rng.nextInt(0, 8); i < n; i++)
                extra.add(new PriorityState.Area(rng.nextInt(-200, 201), rng.nextInt(-200, 201), rng.nextInt(0, 80)));
            var view = new PriorityState.View(trial, List.copyOf(foreground), List.copyOf(extra));
            for (int point = 0; point < 100; point++) {
                int x = rng.nextInt(-300, 301), z = rng.nextInt(-300, 301);
                long pos = net.minecraft.world.level.ChunkPos.asLong(x, z);
                boolean expected = foreground.stream().noneMatch(area -> within(area, x, z))
                        && extra.stream().anyMatch(area -> within(area, x, z));
                assertEquals(expected, view.background(pos));
            }
        });
    }

    private static boolean within(PriorityState.Area area, int x, int z) {
        return Math.abs((long) x - area.x()) <= area.radius() && Math.abs((long) z - area.z()) <= area.radius();
    }

    @Test void distanceBandsMatchesOverflowFreeOracleAcrossIntegerExtremes() {
        var bands = DistanceBands.parse(List.of("32:0", "64:1"));
        int[] coordinates = {Integer.MIN_VALUE, Integer.MIN_VALUE + 1, -1, 0, 1, Integer.MAX_VALUE - 1, Integer.MAX_VALUE};
        PropertyTestSupport.forAll("DistanceBands_IntegerExtremeOracle", 250, 0x5CE5L, (rng, trial) -> {
            int x = coordinates[rng.nextInt(coordinates.length)], z = rng.nextInt();
            int px = coordinates[rng.nextInt(coordinates.length)], pz = coordinates[rng.nextInt(coordinates.length)];
            int expected = 1;
            for (int radius : new int[]{32, 64}) {
                int size = radius == 32 ? 4 : 8;
                int bx = x & -size, bz = z & -size;
                long dx = bx > px ? (long) bx - px : (long) px > (long) bx + size - 1 ? (long) px - ((long) bx + size - 1) : 0;
                long dz = bz > pz ? (long) bz - pz : (long) pz > (long) bz + size - 1 ? (long) pz - ((long) bz + size - 1) : 0;
                BigInteger rr = BigInteger.valueOf(radius).pow(2);
                BigInteger d2 = BigInteger.valueOf(dx).pow(2).add(BigInteger.valueOf(dz).pow(2));
                if (d2.compareTo(rr) <= 0) { expected = radius == 32 ? 0 : 1; break; }
            }
            assertEquals(expected, bands.select(x, z, px, pz), "trial=" + trial);
        });
    }
}
