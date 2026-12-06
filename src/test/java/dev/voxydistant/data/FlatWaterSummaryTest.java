package dev.voxydistant.data;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import java.util.Arrays;
import java.util.List;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class FlatWaterSummaryTest {
    @TempDir Path directory;
    @BeforeAll static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        // NeoForge asks the loading list for feature flags while bootstrapping the vanilla registries.
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        //?}
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if(!boot.getBoolean(null)){boot.setBoolean(null,true);net.minecraft.core.registries.BuiltInRegistries.bootStrap();}
    }
    @Test void realHeightSurvivesAllLevelsAndBothLayouts() {
        for (int height = 0; height <= 16; height++) {
            long[] current = new long[4096];
            for (int y = 0; y < 16; y++) Arrays.fill(current, y * 256, (y + 1) * 256,
                    FlatWaterSummary.withCode(LodColumn.voxel(y < height ? 1 : 0, 0, 0, 0), y < height ? 2 : 1));
            for (int level = 1; level <= 4; level++) {
                int size = 16 >> (level - 1), child = 1 << (level - 1);
                long[] next = LodColumn.reduce(current);
                for (int y = 0; y < size / 2; y++) for (int z = 0; z < size / 2; z++) for (int x = 0; x < size / 2; x++) {
                    int i = ((y * 2) * size + z * 2) * size + x * 2;
                    long[] inputs = {current[i], current[i+1], current[i+size], current[i+size+1], current[i+size*size], current[i+size*size+1], current[i+size*size+size], current[i+size*size+size+1]};
                    for (int j = 0; j < 8; j++) inputs[j] = (long) FlatWaterSummary.code(inputs[j]) << 7;
                    int nativeCode = me.cortex.voxy.common.world.other.FlatWaterSummary.merge(child,inputs[0],inputs[1],inputs[2],inputs[3],inputs[4],inputs[5],inputs[6],inputs[7]);
                    assertEquals(nativeCode, FlatWaterSummary.code(next[(y * (size/2)+z)*(size/2)+x]));
                }
                current = next;
            }
            assertEquals(height + 1, FlatWaterSummary.code(current[0]));
        }
    }
    @Test void unknownAndDisconnectedColumnsStayUnknown() {
        long air = FlatWaterSummary.withCode(0,1), water = FlatWaterSummary.withCode(1,2);
        assertEquals(0, FlatWaterSummary.merge(1,water,water,water,0,air,air,air,air));
        assertEquals(0, FlatWaterSummary.merge(1,air,air,air,air,water,water,water,water));
        assertEquals(0, FlatWaterSummary.merge(1,water,water,water,air,air,air,air,air));
    }
    @Test void encoderWorkspaceDoesNotLeakPalettesOrModifyEarlierPayloads() {
        var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
        var water = net.minecraft.world.level.block.Blocks.WATER.defaultBlockState();
        var sections = new long[2][5][];
        sections[0][3] = new long[8];
        Arrays.fill(sections[0][3], LodColumn.voxel(1, 1, 13, 1));
        sections[0][3][7] = LodColumn.voxel(2, 0, 30, 2);
        sections[1][3] = new long[8];
        var many = new LodColumn(3, -2, 4, 7, List.of(air, stone, water), List.of("minecraft:plains", "minecraft:desert"), sections);
        byte[] first = ColumnCodec.encodeRaw(many, 8), original = first.clone();
        var small = new LodColumn(0, 0, 0, 8, List.of(air), List.of("minecraft:plains"), new long[][][]{{null,null,null,null,{0}}});
        var decoded = ColumnCodec.decodeRaw(ColumnCodec.encodeRaw(small, 16), 31);
        assertEquals(List.of(air), decoded.states());
        assertEquals(List.of("minecraft:plains"), decoded.biomes());
        assertArrayEquals(original, first);
        assertArrayEquals(original, ColumnCodec.encodeRaw(many, 8));
        var second = ColumnCodec.decodeRaw(first, 31);
        assertEquals(stone, second.states().get(LodColumn.state(second.sections()[0][3][0])));
        assertEquals(water, second.states().get(LodColumn.state(second.sections()[0][3][7])));
        long expected = LodColumn.voxel(0, second.biomes().indexOf("minecraft:plains"), 0, 0);
        assertTrue(Arrays.stream(second.sections()[1][3]).allMatch(value -> value == expected));
    }
    @Test void compressionCopiesOnlyUsefulOutputAndKeepsRawFallback() {
        byte[] raw = new byte[32 << 10];
        var compressed = ColumnCodec.compress(raw, 1);
        assertTrue(compressed.compressed());
        assertArrayEquals(com.github.luben.zstd.Zstd.compress(raw, 1), compressed.bytes());
        byte[] random = raw.clone();
        new java.util.Random(9).nextBytes(random);
        var uncompressed = ColumnCodec.compress(random, 1);
        assertFalse(uncompressed.compressed());
        assertSame(random, uncompressed.bytes());
        assertArrayEquals(raw, ColumnCodec.uncompress(compressed));
    }
    @Test void byteSlicesMatchDecodeAndEncodeForEveryLevelAndOwnTheirOutput() {
        var air=net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        var water=net.minecraft.world.level.block.Blocks.WATER.defaultBlockState()
                .setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL,3);
        var stone=net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
        var sections=new long[5][5][];
        for(int s=0;s<sections.length;s++)for(int l=0;l<5;l++){
            var values=sections[s][l]=new long[4096>>(3*l)];
            for(int i=0;i<values.length;i++)values[i]=FlatWaterSummary.withCode(
                    LodColumn.voxel((2*i+s+l)%3,(i/7+s+l)%3,i&255,(i+s)&15),i%((1<<l)+2));
        }
        var column=new LodColumn(-33,90,-4,0x1_0234_5678L,List.of(air,water,stone),
                List.of("minecraft:plains","minecraft:desert","minecraft:forest"),sections);
        byte[] raw=ColumnCodec.encodeRaw(column,31);
        var packed=ColumnCodec.compress(raw,1);
        assertTrue(packed.compressed());
        byte[] expanded=ColumnCodec.uncompress(packed);
        var decoded=ColumnCodec.decodeRaw(raw,31);
        var small=new LodColumn(0,0,0,8,List.of(air),List.of("a"),new long[][][]{{null,null,null,null,{0}}});
        byte[] smallRaw=ColumnCodec.encodeRaw(small,16);
        byte[] zipped=com.github.luben.zstd.Zstd.compress(smallRaw);
        var smallPacked=new ColumnCodec.Encoded(true,smallRaw.length,zipped);
        for(int mask:new int[]{1,2,4,8,16,21,31}){
            for(boolean batch:new boolean[]{true,false}){
                var slices=ColumnCodec.extractLevels(packed,mask,batch,1);
                assertEquals(column.version(),slices.version());assertEquals(31,slices.mask());
                assertEquals(5,slices.encodings().length);
                var tiny=ColumnCodec.extractLevels(smallPacked,31,false,1).encoding(4);
                assertFalse(tiny.compressed());
                ColumnCodec.extractLevels(packed,31,false,1);
                assertArrayEquals(smallRaw,tiny.bytes());
                for(int level=0;level<5;level++){
                    var encoding=slices.encoding(level);
                    if((mask&(1<<level))==0)assertNull(encoding);
                    else assertArrayEquals(ColumnCodec.encodeRaw(decoded,1<<level),ColumnCodec.uncompress(encoding));
                }
            }
        }
        assertArrayEquals(raw,expanded);
        byte[] trailing=Arrays.copyOf(smallRaw,smallRaw.length+1);
        assertThrows(IllegalArgumentException.class,()->ColumnCodec.extractLevels(new ColumnCodec.Encoded(false,trailing.length,trailing),0,true,1));
        byte[] truncated=Arrays.copyOf(smallRaw,smallRaw.length-1);
        assertThrows(IllegalArgumentException.class,()->ColumnCodec.extractLevels(new ColumnCodec.Encoded(false,truncated.length,truncated),0,true,1));
    }
    @Test void batchRawFallbackDoesNotExposeReusableBufferOrTrailingBytes(){
        byte[] random=new byte[257];new java.util.Random(13).nextBytes(random);
        var first=BatchCodec.encode(List.of(random),1);
        assertFalse(first.compressed());
        var tiny=BatchCodec.encode(List.of(new byte[]{101}),1);
        assertFalse(tiny.compressed());
        BatchCodec.encode(List.of(new byte[511]),1);
        assertArrayEquals(new byte[]{0,0,0,1,0,0,0,1,101},tiny.bytes());
        assertArrayEquals(ByteBuffer.allocate(8+random.length).putInt(1).putInt(random.length).put(random).array(),first.bytes());
    }
    @Test void boundedColumnSlicesHandleTwoByteIndicesAndBorrowedFrames() {
        var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
        var water = net.minecraft.world.level.block.Blocks.WATER.defaultBlockState();
        var sections = new long[1][5][];
        var fine = sections[0][0] = new long[4096];
        for(int i=0;i<fine.length-1;i++)fine[i]=LodColumn.voxel(i%2,0,i%129,0);
        sections[0][2]=new long[64];
        Arrays.fill(sections[0][2],FlatWaterSummary.withCode(LodColumn.voxel(1,0,2,0),5));
        // Encode L0 alone so the last byte is a one-byte index we can replace by a three-byte VarInt.
        byte[] raw=ColumnCodec.encodeRaw(new LodColumn(-3,-8,-4,17,List.of(air,stone),List.of("minecraft:plains"),sections),1);
        byte[] middle=new byte[raw.length+19];int off=7;
        System.arraycopy(raw,0,middle,off,raw.length);
        assertArrayEquals(fine,ColumnCodec.decodeRaw(middle,off,raw.length,1).sections()[0][0]);
        assertThrows(IllegalArgumentException.class,()->ColumnCodec.decodeRaw(middle,off,raw.length-1,1));
        assertThrows(IllegalArgumentException.class,()->ColumnCodec.decodeRaw(middle,off,raw.length-1,0));
        middle[off+raw.length-1]=(byte)128;
        assertThrows(IllegalArgumentException.class,()->ColumnCodec.decodeRaw(middle,off,raw.length,1));
        middle[off+raw.length]=(byte)128;
        assertArrayEquals(fine,ColumnCodec.decodeRaw(middle,off,raw.length+2,1).sections()[0][0]);
        assertThrows(IllegalArgumentException.class,()->ColumnCodec.decodeRaw(middle,off,raw.length+3,1));

        byte[] wet=ColumnCodec.encodeRaw(new LodColumn(-3,-8,-4,18,List.of(air,water),List.of("minecraft:plains"),sections),5);
        var packed=new ColumnCodec.Encoded(true,wet.length,com.github.luben.zstd.Zstd.compress(wet));
        byte[] borrowed=ColumnCodec.decompressUnowned(packed);
        var before=ColumnCodec.decodeRaw(borrowed,0,wet.length,31);
        assertArrayEquals(sections[0][2],before.sections()[0][2]);
        var saved=ColumnCodec.uncompress(packed);
        var dry=new ColumnCodec.Encoded(true,raw.length,com.github.luben.zstd.Zstd.compress(raw));
        assertSame(borrowed,ColumnCodec.decompressUnowned(dry));
        assertEquals(List.of(air,stone),ColumnCodec.decode(dry).states());
        assertEquals(List.of(air,water),before.states());
        assertEquals(List.of(air,water),ColumnCodec.decode(packed).states());
        assertArrayEquals(wet,saved);
    }
    @Test void legacyCacheUpgradesOnceAndNetworkRejectsInvalidHeight() {
        var water = net.minecraft.world.level.block.Blocks.WATER.defaultBlockState();
        var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        assertEquals(2, FlatWaterSummary.fromState(water));
        for(var block:List.of(net.minecraft.world.level.block.Blocks.KELP,net.minecraft.world.level.block.Blocks.KELP_PLANT,
                net.minecraft.world.level.block.Blocks.SEAGRASS,net.minecraft.world.level.block.Blocks.TALL_SEAGRASS))
            assertEquals(2,FlatWaterSummary.fromState(block.defaultBlockState()));
        assertEquals(0,FlatWaterSummary.fromState(net.minecraft.world.level.block.Blocks.OAK_SLAB.defaultBlockState().setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED,true)));
        assertEquals(0, FlatWaterSummary.fromState(water.setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL,1)));
        long[][][] sections = new long[1][5][];
        sections[0][0] = new long[4096];
        Arrays.fill(sections[0][0],0,2048,LodColumn.voxel(1,0,0,0));
        for (int level = 1; level <= 4; level++) sections[0][level] = LodColumn.reduce(sections[0][level-1]);
        var column = new LodColumn(-1,-1,-1,10,List.of(air,water),List.of("minecraft:plains"),sections);
        byte[] modern = ColumnCodec.encodeRaw(column,31);
        // Schema 1 differs only by the missing summary byte in each voxel palette entry.
        var input = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(modern));
        var output = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        byte[] legacy;
        try {
            output.writeInt(1);input.readInt();output.writeBytes(input,21);
            int count=input.readVarInt();output.writeVarInt(count);
            for(int i=0;i<count;i++)output.writeNbt(input.readNbt());
            count=input.readVarInt();output.writeVarInt(count);
            for(int i=0;i<count;i++)output.writeUtf(input.readUtf());
            output.writeVarInt(input.readVarInt());
            for(int level=0;level<=4;level++){
                count=input.readVarInt();output.writeVarInt(count);
                for(int i=0;i<count;i++){output.writeVarInt(input.readVarInt());output.writeVarInt(input.readVarInt());output.writeByte(input.readByte());output.writeByte(input.readByte());input.readByte();}
                if(count>1)for(int i=0;i<(4096>>(level*3));i++)output.writeVarInt(input.readVarInt());
            }
            legacy=new byte[output.readableBytes()];output.readBytes(legacy);
        } finally {input.release();output.release();}
        byte[] key=LodDatabase.key("minecraft:overworld",-1L,1);
        for(int schema=1;schema<=3;schema++){
            byte[] framing=schema==1?legacy:modern.clone();ByteBuffer.wrap(framing).putInt(schema);
            byte[] embedded=new byte[framing.length+17];System.arraycopy(framing,0,embedded,9,framing.length);
            var decoded=ColumnCodec.decodeRaw(embedded,9,framing.length,21);
            assertEquals(-1,decoded.x());assertEquals(-1,decoded.z());assertEquals(-1,decoded.minY());
            assertEquals(21,decoded.mask());
            for(int l:new int[]{0,2,4})assertArrayEquals(sections[0][l],decoded.sections()[0][l]);
        }
        try(var database=new LodDatabase(directory,8L<<20)){
            assertNull(ColumnCodec.extractLevels(ColumnCodec.compress(legacy,1),31,true,1));
            database.storeColumn(key,LodDatabase.pack(ColumnCodec.compress(legacy,1)),10,31);
            var upgraded=database.readColumn(key,database.get(key),31);
            assertEquals(9,FlatWaterSummary.code(upgraded.sections()[0][4][0]));
            assertEquals(10,upgraded.version());
            byte[] first=database.get(key);
            assertEquals(3,ByteBuffer.wrap(ColumnCodec.uncompress(LodDatabase.unpack(first))).getInt());
            database.readColumn(key,first,31);
            assertArrayEquals(first,database.get(key));
            byte[] schema2=ColumnCodec.uncompress(LodDatabase.unpack(first));ByteBuffer.wrap(schema2).putInt(2);
            assertNull(ColumnCodec.extractLevels(ColumnCodec.compress(schema2,1),16,true,1));
            database.storeColumn(key,LodDatabase.pack(ColumnCodec.compress(schema2,1)),10,31);
            assertEquals(9,FlatWaterSummary.code(database.readColumn(key,database.get(key),31).sections()[0][4][0]));
            assertEquals(3,ByteBuffer.wrap(ColumnCodec.uncompress(LodDatabase.unpack(database.get(key)))).getInt());
        }
        sections[0][4][0]=FlatWaterSummary.withCode(sections[0][4][0],18);
        byte[] invalid=ColumnCodec.encodeRaw(column,16);
        assertThrows(IllegalArgumentException.class,()->ColumnCodec.decodeRaw(invalid,0));
    }
}
