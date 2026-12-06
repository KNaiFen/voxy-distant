package dev.voxydistant.data;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.rocksdb.*;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class LodDatabaseDirectoryTest {
    @TempDir Path directory;
    private static byte[] key(int x,int z){return LodDatabase.key("minecraft:overworld",(x&0xffffffffL)|((long)z<<32),1);}
    private static byte[] body(long version){
        byte[] raw=ByteBuffer.allocate(25).putInt(1).putInt(0).putInt(0).putInt(-4).putLong(version).put((byte)31).array();
        return LodDatabase.pack(ColumnCodec.compress(raw,1));
    }
    @Test void missingChecksUseBodyPresenceForUnindexedAndStaleColumns() {
        try(var db=new LodDatabase(directory,8L<<20)){
            db.put(key(0,0),body(7));
            assertEquals(0,db.region("minecraft:overworld",0,0)[0].mask());
            assertTrue(db.storeColumn(key(1,0),body(8),8,31));
            byte[] invalid=LodDatabase.key("minecraft:overworld",1,2);
            byte[] legacy=LodDatabase.key("minecraft:overworld",0,4),stale=LodDatabase.key("minecraft:overworld",1,4),
                    missing=LodDatabase.key("minecraft:overworld",2,4);
            db.invalidationsAndMissing(Map.of(invalid,ByteBuffer.allocate(8).putLong(9).array()),List.of(legacy,stale,missing));
            assertTrue(db.contains(key(0,0)));assertTrue(db.contains(key(1,0)));assertFalse(db.contains(key(2,0)));
            assertFalse(db.metadata(key(1,0)).current());
            assertNull(db.pendingValue(legacy));assertNull(db.pendingValue(stale));
            assertArrayEquals(LodDatabase.pendingValue(0,0),db.pendingValue(missing));
        }
    }
    @Test void metadataSurvivesRestartAndRejectsStaleWrites(){
        try(var db=new LodDatabase(directory,8L<<20)){
            assertTrue(db.storeColumn(key(-1,-1),body(10),10,31));
            byte[] invalid=LodDatabase.key("minecraft:overworld",-1L,2);
            db.invalidationsAndMissing(Map.of(invalid,ByteBuffer.allocate(8).putLong(11).array()),List.of());
            assertFalse(db.metadata(key(-1,-1)).current());
            assertFalse(db.storeColumn(key(-1,-1),body(10),10,31));
            db.importColumn(key(-1,-1),body(12),12,31);
            // A metadata hit must not inspect the terrain body, even if it is unreadable.
            db.put(key(-1,-1),new byte[]{99});
            assertEquals(12,db.metadata(key(-1,-1)).version());
            assertEquals(1,db.cacheStats().columns());
        }
        try(var db=new LodDatabase(directory,8L<<20)){
            assertEquals(1,db.cacheStats().columns());
            assertEquals(12,db.metadata(key(-1,-1)).version());
        }
    }
    @Test void legacyRegionAndCountingResumeWithoutLosingConcurrentInserts()throws Exception{
        RocksDB.loadLibrary();
        try(var options=new Options().setCreateIfMissing(true);var db=RocksDB.open(options,directory.toString())){
            for(int i=0;i<1300;i++)db.put(key(i,0),body(7));
        }
        try(var db=new LodDatabase(directory,8L<<20)){
            assertEquals(-1,db.cacheStats().columns());
            assertFalse(db.countCachedColumnsStep());
            db.storeColumn(key(-2,0),body(8),8,31); // Ahead of the cursor in RocksDB byte order.
            db.storeColumn(key(2,-1),body(8),8,31);
            assertFalse(db.prepareRegion("minecraft:overworld",0,0));
        }
        try(var db=new LodDatabase(directory,8L<<20)){
            while(!db.countCachedColumnsStep()){}
            assertEquals(1302,db.cacheStats().columns());
            for(int i=0;i<15;i++)db.prepareRegion("minecraft:overworld",0,0);
            assertTrue(db.prepareRegion("minecraft:overworld",0,0));
            var region=db.region("minecraft:overworld",0,0);
            assertEquals(7,region[0].version());assertEquals(31,region[0].mask());
            assertEquals(0,region[32].mask());
        }
    }
    @Test void persistedMetadataReadsDoNotWaitForOtherColumnWriters()throws Exception{
        try(var db=new LodDatabase(directory,8L<<20);var reader=Executors.newSingleThreadExecutor()){
            db.storeColumn(key(0,0),body(10),10,31);
            synchronized(db){
                assertEquals(new LodDatabase.Metadata(10,0,31),reader.submit(()->db.metadata(key(0,0))).get(5,TimeUnit.SECONDS));
            }
            byte[] invalid=LodDatabase.key("minecraft:overworld",0,2);
            db.invalidationsAndMissing(Map.of(invalid,ByteBuffer.allocate(8).putLong(11).array()),List.of());
            assertEquals(new LodDatabase.Metadata(10,11,31),reader.submit(()->db.metadata(key(0,0))).get(5,TimeUnit.SECONDS));
            assertFalse(db.storeColumn(key(0,0),body(10),10,31));
            db.storeColumn(key(0,0),body(12),12,31);
            assertEquals(new LodDatabase.Metadata(12,11,31),reader.submit(()->db.metadata(key(0,0))).get(5,TimeUnit.SECONDS));
        }
    }
    @Test void regionCurrentColumnsDistinguishesCurrentStaleIncompleteMissingAndLegacy() throws Exception {
        RocksDB.loadLibrary();
        // Write a legacy column (4, 0) directly without kind=5 metadata before opening LodDatabase.
        try (var options = new Options().setCreateIfMissing(true); var raw = RocksDB.open(options, directory.toString())) {
            raw.put(key(4, 0), body(7));
        }
        try (var db = new LodDatabase(directory, 8L << 20)) {
            assertTrue(db.storeColumn(key(0, 0), body(10), 10, 31));      // current complete
            assertTrue(db.storeColumn(key(1, 0), body(10), 10, 31));      // will be invalidated
            assertTrue(db.storeColumn(key(2, 0), body(10), 10, 15));      // incomplete mask
            assertTrue(db.storeColumn(key(-1, -1), body(10), 10, 31));    // negative region (-1, -1)
            byte[] inv1 = LodDatabase.key("minecraft:overworld", (1L & 0xffffffffL), 2);
            db.invalidationsAndMissing(Map.of(inv1, ByteBuffer.allocate(8).putLong(11).array()), List.of());

            boolean[] present = new boolean[1024];
            present[0] = true; // (0, 0)
            present[1] = true; // (1, 0)
            present[2] = true; // (2, 0)
            present[3] = true; // (3, 0) absent
            present[4] = true; // (4, 0) legacy
            boolean[] covered = db.regionCurrentColumns("minecraft:overworld", 0, 0, present);
            assertTrue(covered[0]);
            assertFalse(covered[1]);
            assertFalse(covered[2]);
            assertFalse(covered[3]);
            assertTrue(covered[4]);

            // Negative region (-1, -1) slot (31, 31) -> index 1023
            boolean[] negPresent = new boolean[1024];
            negPresent[1023] = true;
            boolean[] negCovered = db.regionCurrentColumns("minecraft:overworld", -1, -1, negPresent);
            assertTrue(negCovered[1023]);

            // Unflushed in-memory dirty revision invalidates slot (0, 0) without waiting for RocksDB flush.
            boolean[] withLiveDirty = db.regionCurrentColumns("minecraft:overworld", 0, 0, present,
                    (x, z) -> (x == 0 && z == 0) ? 11L : 0L);
            assertFalse(withLiveDirty[0]);
            assertTrue(withLiveDirty[4]);
        }
    }
    @Test void corruptLegacyHeaderIsIsolatedReadOnlyAndHealedByImportColumn() throws Exception {
        RocksDB.loadLibrary();
        byte[] corruptBody = LodDatabase.pack(ColumnCodec.compress(
                ByteBuffer.allocate(25).putInt(99).putInt(0).putInt(0).putInt(-4).putLong(5).put((byte) 31).array(), 1));
        try (var options = new Options().setCreateIfMissing(true); var raw = RocksDB.open(options, directory.toString())) {
            raw.put(key(0, 0), body(7));
            raw.put(key(1, 0), corruptBody);
        }
        try (var db = new LodDatabase(directory, 8L << 20)) {
            boolean[] present = new boolean[1024];
            present[0] = true;
            present[1] = true;
            boolean[] covered = db.regionCurrentColumns("minecraft:overworld", 0, 0, present, null);
            assertTrue(covered[0]);
            assertFalse(covered[1]);

            // Fallback lookup must stay strictly read-only (does not backfill kind=5 metadata).
            assertEquals(0, db.region("minecraft:overworld", 0, 0)[0].mask());
            assertEquals(0, db.region("minecraft:overworld", 0, 0)[1].mask());

            // importColumn can overwrite and heal the corrupted legacy column without throwing.
            db.importColumn(key(1, 0), body(12), 12, 31);
            assertEquals(12, db.metadata(key(1, 0)).version());
            assertTrue(db.regionCurrentColumns("minecraft:overworld", 0, 0, present, null)[1]);
        }
    }
    @Test void importColumnClearsCoveredPendingEntriesAndPreservesNewerInvalidations() {
        try (var db = new LodDatabase(directory, 8L << 20)) {
            byte[] missingKey = LodDatabase.key("minecraft:overworld", 10L, 4);
            byte[] oldRefreshKey = LodDatabase.key("minecraft:overworld", 10L, 3);
            byte[] newerRefreshKey = LodDatabase.key("minecraft:overworld", 11L, 3);
            db.put(missingKey, LodDatabase.pendingValue(0, 0));
            db.put(oldRefreshKey, LodDatabase.pendingValue(10, 0));
            db.put(newerRefreshKey, LodDatabase.pendingValue(15, 0));

            db.importColumn(key(10, 0), body(12), 12, 31);
            db.importColumn(key(11, 0), body(12), 12, 31);

            assertNull(db.pendingValue(missingKey));
            assertNull(db.pendingValue(oldRefreshKey));
            assertNotNull(db.pendingValue(newerRefreshKey));
        }
    }

    @Test void legacyWatermarkIncludesMetadataPendingAndColumnHeadersAndReservesAcrossClockRollback() throws Exception {
        RocksDB.loadLibrary();
        try(var options=new Options().setCreateIfMissing(true);var legacy=RocksDB.open(options,directory.toString())){
            legacy.put(key(0,0),body(200));
            legacy.put(key(1,0),new byte[]{99});
            var meta=ByteBuffer.allocate("minecraft:overworld".length()+12).put((byte)5)
                    .put("minecraft:overworld".getBytes(java.nio.charset.StandardCharsets.UTF_8)).put((byte)0)
                    .putInt(0).putInt(0).putShort((short)1).array();
            legacy.put(meta,new LodDatabase.Metadata(300,400,31).encode());
            legacy.put(LodDatabase.key("minecraft:overworld",2,2),ByteBuffer.allocate(8).putLong(350).array());
            legacy.put(LodDatabase.key("minecraft:overworld",3,3),LodDatabase.pendingValue(450,0));
        }
        try(var db=new LodDatabase(directory,8L<<20)){
            assertEquals(new LodDatabase.VersionRange(450,550),db.reserveVersions(100,100));
            assertEquals(new LodDatabase.VersionRange(550,650),db.reserveVersions(549,100));
        }
        try(var db=new LodDatabase(directory,8L<<20)){
            assertEquals(new LodDatabase.VersionRange(650,750),db.reserveVersions(5,100));
            assertTrue(db.storeColumn(key(4,0),body(800),800,31));
        }
        try(var db=new LodDatabase(directory,8L<<20)){
            assertEquals(new LodDatabase.VersionRange(800,900),db.reserveVersions(5,100));
        }
    }

    @Test void staleImportAndInvalidationCannotLowerVersionAndPlotDeletionUsesObservedVersion() {
        try(var db=new LodDatabase(directory,8L<<20)){
            var invalid=LodDatabase.key("minecraft:overworld",0,2);
            var refresh=LodDatabase.key("minecraft:overworld",0,3);
            var missing=LodDatabase.key("minecraft:overworld",0,4);
            assertTrue(db.storeColumn(key(0,0),body(40),40,31));
            db.invalidationsAndMissing(Map.of(invalid,ByteBuffer.allocate(8).putLong(50).array(),
                    refresh,LodDatabase.pendingValue(50,0),missing,LodDatabase.pendingValue(0,0)),List.of());
            var observed=db.pending(3,null,1).entries();
            db.invalidationsAndMissing(Map.of(invalid,ByteBuffer.allocate(8).putLong(45).array(),
                    refresh,LodDatabase.pendingValue(60,0)),List.of());
            db.discardPending(observed);
            assertFalse(db.importColumn(key(0,0),body(39),39,31));
            assertFalse(db.importColumn(key(0,0),body(49),49,31));
            assertEquals(new LodDatabase.Metadata(40,50,31),db.metadata(key(0,0)));
            assertEquals(60,ByteBuffer.wrap(db.pendingValue(refresh)).getLong());
            db.discardPending(db.pending(3,null,1).entries());
            assertNull(db.pendingValue(refresh));
            assertNotNull(db.pendingValue(missing));
        }
    }
}
