//? if >=1.21.1 {
package dev.voxydistant.server.objects;

import dev.voxydistant.objects.VetturaRoadData.ChunkKey;
import dev.voxydistant.objects.VetturaRoadPackets.ChunkAdded;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class VetturaRoadServerTest {
    private static final ResourceLocation OVERWORLD = ResourceLocation.parse("minecraft:overworld");
    private static final ResourceLocation NETHER = ResourceLocation.parse("minecraft:the_nether");

    @Test void indexAtomicallyReplacesSnapshotAndKeepsDimensionsSeparate(@TempDir Path directory) throws Exception {
        var file = directory.resolve("data/road-index.bin");
        long position = ChunkPos.asLong(-2, 3);
        var index = new VetturaRoadIndex();
        index.observe(OVERWORLD, position, true);
        index.observe(NETHER, position, true);
        var snapshot = index.snapshot();
        assertTrue(index.observe(OVERWORLD, position, false));
        assertFalse(index.observe(OVERWORLD, position, false));
        VetturaRoadIndex.save(file, snapshot);
        var initial = VetturaRoadIndex.load(file);
        assertArrayEquals(new long[]{position}, initial.get(OVERWORLD));
        assertArrayEquals(new long[]{position}, initial.get(NETHER));
        VetturaRoadIndex.save(file, index.snapshot());
        var after = VetturaRoadIndex.load(file);
        assertFalse(after.containsKey(OVERWORLD));
        assertArrayEquals(new long[]{position}, after.get(NETHER));
        assertFalse(Files.exists(directory.resolve("data/road-index.bin.tmp")));
    }

    @Test void pieceSeedsReadPackedWorldPositionsAndDeduplicateChunks(@TempDir Path directory) throws Exception {
        var root = new CompoundTag(); var data = new CompoundTag();
        var pieces = new ListTag(); var piece = new CompoundTag(); var spots = new ListTag();
        for (var pos : List.of(new BlockPos(-17, 4, 16), new BlockPos(-18, 6, 21), new BlockPos(0, -35, 0))) {
            var spot = new CompoundTag(); spot.putLong("Pos", pos.asLong()); spots.add(spot);
        }
        spots.add(new CompoundTag()); piece.put("Spots", spots); pieces.add(piece); data.put("Pieces", pieces); root.put("data", data);
        var file = directory.resolve("vettura_road_pieces.dat");
        NbtIo.writeCompressed(root, file);
        var result = VetturaRoadIndex.pieceCandidates(file);
        Arrays.sort(result);
        assertArrayEquals(new long[]{0, ChunkPos.asLong(-2, 1)}, result);
    }

    @Test void observersShareThePoolRankByRankAndIgnoreDuplicateDemand() {
        var a = key(0); var b = key(1); var c = key(2); var d = key(3);
        assertEquals(List.of(a, c, b, d), new ArrayList<>(
                VetturaRoadSources.select(List.of(List.of(a, b, d), List.of(c, b, d)), 4)));
        assertEquals(List.of(a, c, b), new ArrayList<>(
                VetturaRoadSources.select(List.of(List.of(a, b, d), List.of(c, b, d)), 3)));
    }

    @Test void cachePressureProtectsActiveChunksAndClearsAfterDemandChanges() {
        var sources = new VetturaRoadSources();
        var active = new LinkedHashSet<ChunkKey>();
        for (int i = 0; i < 280; i++) active.add(key(i));
        sources.updateActive(active);
        byte[] size = new byte[60000];
        for (int i = 0; i < 279; i++)
            assertTrue(sources.store(key(i), new ChunkAdded(1, key(i), 1, true, 60001, size)));
        var last = new ChunkAdded(1, key(279), 1, true, 60001, size);
        assertFalse(sources.store(key(279), last));
        assertNotNull(sources.get(key(0)));
        active.remove(key(1)); sources.updateActive(new LinkedHashSet<>(active));
        assertTrue(sources.store(key(279), last));
        assertNotNull(sources.get(key(0)));
        assertSame(last, sources.get(key(279)));
    }

    @Test void selectionCapsDistanceAndCountWithinTheRequestedDimension() {
        var index = new VetturaRoadIndex();
        for (int x = -6; x <= 6; x++) index.observe(OVERWORLD, ChunkPos.asLong(x, 0), true);
        index.observe(NETHER, 0, true);
        var origin = new ChunkPos(0, 0);
        assertEquals(List.of(key(0), key(-1), key(1)), VetturaRoadServer.ranked(index, OVERWORLD, origin, 64, 3));
        assertEquals(9, VetturaRoadServer.ranked(index, OVERWORLD, origin, 64, 512).size());
        assertEquals(List.of(new ChunkKey(NETHER, 0, 0)), VetturaRoadServer.ranked(index, NETHER, origin, 64, 512));
    }

    @Test void savedRoadDetectionUsesBlockEntitiesWithoutFalsePositives() {
        assertFalse(dev.voxydistant.objects.VetturaRoadBlocks.hasSavedRoad(null));
        var empty = new CompoundTag();
        assertFalse(dev.voxydistant.objects.VetturaRoadBlocks.hasSavedRoad(empty));
        var entities = new ListTag();
        var chest = new CompoundTag(); chest.putString("id", "minecraft:chest"); entities.add(chest);
        empty.put("block_entities", entities);
        assertFalse(dev.voxydistant.objects.VetturaRoadBlocks.hasSavedRoad(empty));
        var road = new CompoundTag(); road.putString("id", dev.voxydistant.objects.VetturaRoadBlocks.SHAPE_ID); entities.add(road);
        assertTrue(dev.voxydistant.objects.VetturaRoadBlocks.hasSavedRoad(empty));
        var markingOnly = new CompoundTag();
        var markList = new ListTag();
        var mark = new CompoundTag(); mark.putString("id", dev.voxydistant.objects.VetturaRoadBlocks.MARKING_ID); markList.add(mark);
        markingOnly.put("block_entities", markList);
        assertTrue(dev.voxydistant.objects.VetturaRoadBlocks.hasSavedRoad(markingOnly));
    }

    @Test void teleportJumpTriggersOnlyForSameDimensionLongJumpAndResetViewClearsState() {
        assertFalse(VetturaRoadServer.isTeleportJump(null, 0, 0, OVERWORLD, 100, 0));
        assertFalse(VetturaRoadServer.isTeleportJump(OVERWORLD, 0, 0, NETHER, 100, 0));
        assertFalse(VetturaRoadServer.isTeleportJump(OVERWORLD, 0, 0, OVERWORLD, 32, -32));
        assertTrue(VetturaRoadServer.isTeleportJump(OVERWORLD, 0, 0, OVERWORLD, 33, 0));
        assertTrue(VetturaRoadServer.isTeleportJump(OVERWORLD, 0, 0, OVERWORLD, 0, -33));
        var view = new VetturaRoadServer.View();
        view.reset = false;
        view.refresh = true;
        view.dimension = OVERWORLD;
        view.generation = 42;
        view.known.put(key(0), 7L);
        view.desired = List.of(key(0));
        view.selected = Set.of(key(0));
        VetturaRoadServer.resetView(view);
        assertTrue(view.reset);
        assertFalse(view.refresh);
        assertNull(view.dimension);
        assertNull(view.subscription);
        assertEquals(-1, view.generation);
        assertTrue(view.known.isEmpty());
        assertTrue(view.desired.isEmpty());
        assertTrue(view.selected.isEmpty());
    }

    private static ChunkKey key(int x) { return new ChunkKey(OVERWORLD, x, 0); }
}
//?}
