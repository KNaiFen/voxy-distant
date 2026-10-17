package dev.voxydistant.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;

class RegionTrackNbtTest {
    @Test void trackQueryRetainsSavedEntitiesWithoutChangingTerrainReader() throws IOException {
        var chunk = new CompoundTag(); chunk.putString("Status", "minecraft:full"); chunk.putInt("xPos", 0); chunk.putInt("zPos", 0);
        var entities = new ListTag(); var track = new CompoundTag(); track.putString("id", "create:track");
        track.putInt("x", 1); track.putInt("y", 64); track.putInt("z", 2); track.putDouble("Smoothing", 5);
        entities.add(track); chunk.put("block_entities", entities); chunk.putString("unrelated_attachment", "skip");
        var bytes = new ByteArrayOutputStream(); NbtIo.write(chunk, new DataOutputStream(bytes));
        var terrain = RegionNbtImporter.readNbt(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), 32768);
        var tracks = RegionNbtImporter.readNbt(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), 32768, true);
        assertFalse(terrain.contains("block_entities")); assertEquals(entities, tracks.get("block_entities"));
        assertEquals("minecraft:full", tracks.getString("Status")); assertFalse(tracks.contains("unrelated_attachment"));
    }
}
