package dev.voxydistant.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class RegionTrackNbtTest {
    @Test void vanillaScanObservesPendingSaveBeforeDiskAndDoesNotChangeSource(@TempDir Path path) throws Exception {
//? if >=1.21.1 {
        try(var io=new IOWorker(new net.minecraft.world.level.chunk.storage.RegionStorageInfo("lod-test",Level.OVERWORLD,"chunk"),path,false){}){
//?} else {
/*        try(var io=new IOWorker(path,false,"lod-test"){}){
*///?}
            var pos=new ChunkPos(0,0);var old=new CompoundTag();old.putInt("xPos",3);
            io.store(pos,old).get(5,SECONDS);
            var holding=new CountDownLatch(1);var release=new CountDownLatch(1);
            var blocked=io.scanChunk(pos,new net.minecraft.nbt.visitors.CollectToTag(){
                @Override public ValueResult visitRootEntry(TagType<?> type){
                    holding.countDown();
                    try{if(!release.await(5,SECONDS))throw new IllegalStateException("scan gate timed out");}
                    catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                    return ValueResult.HALT;
                }
            });
            assertTrue(holding.await(5,SECONDS));
            var current=new CompoundTag();current.putInt("xPos",17);current.putString("irrelevant","still here");
            var stored=io.store(pos,current);
            var scan=new RegionNbtImporter.Scan(4096);
            var scanned=io.scanChunk(pos,scan);
            var sawPending=new AtomicBoolean();
            var observed=scanned.thenRun(()->sawPending.set(!stored.isDone()));
            release.countDown();
            blocked.get(5,SECONDS);observed.get(5,SECONDS);stored.get(5,SECONDS);
            assertTrue(sawPending.get());
            assertEquals(17,scan.result().getInt("xPos"));
            assertFalse(scan.result().contains("irrelevant"));
            assertEquals("still here",current.getString("irrelevant"));
        }
    }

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
