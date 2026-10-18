package dev.voxydistant.smoke;

import com.simibubi.create.AllBlocks;
import com.simibubi.create.Create;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.ITrackBlock;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import com.simibubi.create.content.trains.track.TrackMaterial;
import com.simibubi.create.content.trains.track.TrackShape;
import net.createmod.catnip.data.Couple;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStartedEvent;

/** Two actual curve connections, one above stone and one floating, without a train. */
public final class CreateTrackSmoke {
    private static final java.util.Set<Long> highForced = new java.util.HashSet<>();
    private static boolean highFixture;
    public CreateTrackSmoke() {
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent event) -> {
            if(Boolean.getBoolean("voxyDistant.trackFixtureReadOnly"))return;
            var level = event.getServer().overworld();
            if(!event.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toAbsolutePath().normalize().toString().contains("create-e")
                    && !event.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toString().contains("Create-E-integrated"))
                throw new IllegalStateException("Track fixture requires its disposable E test world");
            for(var train:Create.RAILWAYS.trains.values())for(var carriage:train.carriages)carriage.forEachPresentEntity(entity->entity.discard());
            Create.RAILWAYS.trains.clear();
            level.setDefaultSpawnPos(new BlockPos(0, 180, -200), 0);
            for (int x = -3; x <= 2; x++) for (int z = -1; z <= 7; z++) level.setChunkForced(x, z, true);
            for (int x = -36; x <= 36; x++) for (int z = -4; z <= 52; z++)
                level.setBlock(new BlockPos(x, -1, z), Blocks.STONE.defaultBlockState(), 3);
            place(level, false);
            place(level, true);
            System.out.println("CREATE_TRACK_FIXTURE_READY ground=(-16,0,0)->(-32,0,16) floating=(-16,12,64)->(-32,12,80)");
        });
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> event.getDispatcher().register(
                net.minecraft.commands.Commands.literal("distant-track-fixture")
                        .then(net.minecraft.commands.Commands.argument("action", com.mojang.brigadier.arguments.StringArgumentType.word()).executes(context -> {
                            var level = context.getSource().getLevel();
                            String action = com.mojang.brigadier.arguments.StringArgumentType.getString(context, "action");
                            switch (action) {
                                case "place-ground" -> place(level, false);
                                case "place-floating" -> place(level, true);
                                case "remove-ground" -> remove(level, false);
                                case "remove-floating" -> remove(level, true);
                                case "slope-girder" -> {
                                    var start=new BlockPos(-16,12,64);var end=new BlockPos(-32,12,80);
                                    var first=(TrackBlockEntity)level.getBlockEntity(start);var second=(TrackBlockEntity)level.getBlockEntity(end);
                                    first.removeConnection(end);second.removeConnection(start);
                                    level.removeBlock(end,false);
                                    end=new BlockPos(-32,20,80);
                                    for(int z=80;z<=112;z++){level.removeBlock(new BlockPos(-32,12,z),false);level.setBlock(new BlockPos(-32,20,z),AllBlocks.TRACK.getDefaultState().setValue(TrackBlock.SHAPE,TrackShape.ZO),3);}
                                    level.setBlock(start,AllBlocks.TRACK.getDefaultState().setValue(TrackBlock.SHAPE,TrackShape.XO).setValue(TrackBlock.HAS_BE,true),3);
                                    level.setBlock(end,AllBlocks.TRACK.getDefaultState().setValue(TrackBlock.SHAPE,TrackShape.ZO).setValue(TrackBlock.HAS_BE,true),3);
                                    var block=(ITrackBlock)AllBlocks.TRACK.get();var incoming=new Vec3(-1,0,0);var outgoing=new Vec3(0,0,-1);var up=new Vec3(0,1,0);
                                    var curve=new BezierConnection(Couple.create(start,end),Couple.create(block.getCurveStart(level,start,level.getBlockState(start),incoming),block.getCurveStart(level,end,level.getBlockState(end),outgoing)),Couple.create(incoming,outgoing),Couple.create(up,up),true,true,TrackMaterial.ANDESITE);
                                    ((TrackBlockEntity)level.getBlockEntity(start)).addConnection(curve);((TrackBlockEntity)level.getBlockEntity(end)).addConnection(curve.secondary());
                                }
                                case "unforce" -> {for(int x=-3;x<=2;x++)for(int z=-1;z<=7;z++)level.setChunkForced(x,z,false);}
                                case "state-matrix" -> {
                                    // Real track blocks, with straight access lines so Create publishes their graph.
                                    int lane=0;
                                    for(var shape:new TrackShape[]{TrackShape.CR_O,TrackShape.CR_D,TrackShape.CR_PDX,TrackShape.CR_NDX,TrackShape.CR_PDZ,TrackShape.CR_NDZ,TrackShape.AE,TrackShape.AW,TrackShape.AN,TrackShape.AS}){
                                        int z=160+lane++*16;
                                        level.setChunkForced(0,z>>4,true);level.setChunkForced(-1,z>>4,true);
                                        for(int x=-16;x<=16;x++)level.setBlock(new BlockPos(x,4,z),AllBlocks.TRACK.getDefaultState().setValue(TrackBlock.SHAPE,TrackShape.XO),3);
                                        level.setBlock(new BlockPos(0,4,z),AllBlocks.TRACK.getDefaultState().setValue(TrackBlock.SHAPE,shape),3);
                                        System.out.println("CREATE_TRACK_STATE_CASE shape="+shape+" pos=0,4,"+z);
                                    }
                                }
                                case "scale100" -> {
                                    for(int row=0;row<10;row++)for(int column=0;column<10;column++){
                                        int x=column*32-160,z=row*32+256;
                                        var start=new BlockPos(x,32,z);var end=new BlockPos(x-16,32,z+16);
                                        for(var pos:new BlockPos[]{start,end})level.setChunkForced(pos.getX()>>4,pos.getZ()>>4,true);
                                        var track=AllBlocks.TRACK.getDefaultState();
                                        level.setBlock(start,track.setValue(TrackBlock.SHAPE,TrackShape.XO).setValue(TrackBlock.HAS_BE,true),3);
                                        level.setBlock(end,track.setValue(TrackBlock.SHAPE,TrackShape.ZO).setValue(TrackBlock.HAS_BE,true),3);
                                        var incoming=new Vec3(-1,0,0);var outgoing=new Vec3(0,0,-1);var up=new Vec3(0,1,0);var block=(ITrackBlock)track.getBlock();
                                        var curve=new BezierConnection(Couple.create(start,end),Couple.create(block.getCurveStart(level,start,level.getBlockState(start),incoming),block.getCurveStart(level,end,level.getBlockState(end),outgoing)),Couple.create(incoming,outgoing),Couple.create(up,up),true,false,TrackMaterial.ANDESITE);
                                        ((TrackBlockEntity)level.getBlockEntity(start)).addConnection(curve);((TrackBlockEntity)level.getBlockEntity(end)).addConnection(curve.secondary());
                                    }
                                }
                                case "scale100-high" -> {
                                    if(highFixture)throw new IllegalStateException("High fixture already active");
                                    for(int row=0;row<10;row++)for(int column=0;column<10;column++){
                                        int x=column*32-160,z=row*32+256;
                                        for(var pos:new BlockPos[]{new BlockPos(x,300,z),new BlockPos(x-16,300,z+16)}){
                                            if(level.isOutsideBuildHeight(pos)||!level.getWorldBorder().isWithinBounds(pos)||!level.isEmptyBlock(pos)||level.getBlockEntity(pos)!=null)throw new IllegalStateException("High fixture requires empty endpoints: "+pos);
                                        }
                                    }
                                    highForced.addAll(level.getForcedChunks());highFixture=true;
                                    for(int row=0;row<10;row++)for(int column=0;column<10;column++){
                                        int x=column*32-160,z=row*32+256;var start=new BlockPos(x,300,z);var end=new BlockPos(x-16,300,z+16);
                                        for(var pos:new BlockPos[]{start,end})level.setChunkForced(pos.getX()>>4,pos.getZ()>>4,true);
                                        var track=AllBlocks.TRACK.getDefaultState();
                                        level.setBlock(start,track.setValue(TrackBlock.SHAPE,TrackShape.XO).setValue(TrackBlock.HAS_BE,true),3);
                                        level.setBlock(end,track.setValue(TrackBlock.SHAPE,TrackShape.ZO).setValue(TrackBlock.HAS_BE,true),3);
                                        var incoming=new Vec3(-1,0,0);var outgoing=new Vec3(0,0,-1);var up=new Vec3(0,1,0);var block=(ITrackBlock)track.getBlock();
                                        var curve=new BezierConnection(Couple.create(start,end),Couple.create(block.getCurveStart(level,start,level.getBlockState(start),incoming),block.getCurveStart(level,end,level.getBlockState(end),outgoing)),Couple.create(incoming,outgoing),Couple.create(up,up),true,false,TrackMaterial.ANDESITE);
                                        ((TrackBlockEntity)level.getBlockEntity(start)).addConnection(curve);((TrackBlockEntity)level.getBlockEntity(end)).addConnection(curve.secondary());
                                    }
                                }
                                case "remove-scale100-high" -> {
                                    if(!highFixture)throw new IllegalStateException("No high fixture owned by this run");
                                    for(int row=0;row<10;row++)for(int column=0;column<10;column++){
                                        int x=column*32-160,z=row*32+256;
                                        for(var pos:new BlockPos[]{new BlockPos(x,300,z),new BlockPos(x-16,300,z+16)}){
                                            level.removeBlock(pos,false);long chunk=net.minecraft.world.level.ChunkPos.asLong(pos.getX()>>4,pos.getZ()>>4);
                                            if(!highForced.contains(chunk))level.setChunkForced(pos.getX()>>4,pos.getZ()>>4,false);
                                        }
                                    }
                                    if(!level.getForcedChunks().equals(new it.unimi.dsi.fastutil.longs.LongOpenHashSet(highForced)))throw new IllegalStateException("Forced chunks did not restore");
                                    highFixture=false;highForced.clear();
                                }
                                case "verify-scale100-high-clean" -> {
                                    if(highFixture)throw new IllegalStateException("High fixture still active");
                                    for(int row=0;row<10;row++)for(int column=0;column<10;column++){
                                        int x=column*32-160,z=row*32+256;
                                        for(var pos:new BlockPos[]{new BlockPos(x,300,z),new BlockPos(x-16,300,z+16)})
                                            if(!level.isEmptyBlock(pos)||level.getBlockEntity(pos)!=null)throw new IllegalStateException("High fixture cleanup incomplete: "+pos);
                                    }
                                    System.out.println("HIGH_TRACK_FIXTURE_CLEAN endpoints=200");
                                }
                                case "remove-scale100" -> {
                                    for(int row=0;row<10;row++)for(int column=0;column<10;column++){
                                        int x=column*32-160,z=row*32+256;var start=new BlockPos(x,32,z);var end=new BlockPos(x-16,32,z+16);
                                        level.removeBlock(start,false);level.removeBlock(end,false);
                                        for(var pos:new BlockPos[]{start,end})level.setChunkForced(pos.getX()>>4,pos.getZ()>>4,false);
                                    }
                                }
                                case "state" -> { }
                                case "source-state-check" -> System.out.println("TRACK_SOURCE_STATE_CHECK "+TrackSourceStateCheck.run());
                                case "admission-check" -> System.out.println("TRACK_ADMISSION_CHECK "+TrackSourceStateCheck.admission(level));
                                case "admission-finish-check" -> System.out.println("TRACK_ADMISSION_FINISH_CHECK "+TrackSourceStateCheck.admissionFinished());
                                case "sender-check" -> {try{System.out.println("SENDER_FAIRNESS_CHECK "+SenderFairnessCheck.run(level.getServer()));}catch(Exception error){throw new IllegalStateException(error);}}
                                default -> throw new IllegalArgumentException(action);
                            }
                            int straightEdges=0,curveEdges=0;
                            for(var graph:Create.RAILWAYS.trackNetworks.values())for(var node:graph.getNodes())for(var edge:graph.getConnectionsFrom(graph.locateNode(node)).values()){
                                if(edge.isTurn())curveEdges++;else straightEdges++;
                            }
                            int loadedEndpoints=0;
                            for(var pos:new BlockPos[]{new BlockPos(-16,0,0),new BlockPos(-32,0,16),new BlockPos(-16,12,64),new BlockPos(-32,12,80)})
                                if(level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4)!=null)loadedEndpoints++;
                            System.out.println("CREATE_TRACK_FIXTURE_STATE action=" + action
                                    + " ground=" + connections(level, false) + " floating=" + connections(level, true)
                                    + " graphs=" + Create.RAILWAYS.trackNetworks.size() + " tick=" + level.getGameTime()
                                    + " source=" + new com.google.gson.Gson().toJson(dev.voxydistant.compat.create.TrackSources.diagnostics())
                                    + " straight=" + new com.google.gson.Gson().toJson(dev.voxydistant.server.objects.StraightTrackSources.diagnostics())
                                    + " reads=" + new com.google.gson.Gson().toJson(dev.voxydistant.server.RemoteServer.trackDiagnostics())
                                    + " candidates=" + dev.voxydistant.compat.create.TrackSources.candidates().size()
                                    + " straightEdges=" + straightEdges + " curveEdges=" + curveEdges
                                    + " loadedEndpoints=" + loadedEndpoints
                                    + " curves=" + new com.google.gson.Gson().toJson(dev.voxydistant.compat.create.TrackSources.values()));
                            return 1;
                        }))));
    }

    private static void place(ServerLevel level, boolean floating) {
        int y = floating ? 12 : 0, z = floating ? 64 : 0;
        if(floating)for(int dz=16;dz<=48;dz++)level.removeBlock(new BlockPos(-32,20,z+dz),false);
        var track = AllBlocks.TRACK.getDefaultState().setValue(TrackBlock.SHAPE, TrackShape.XO);
        for (int x = -16; x <= 32; x++) level.setBlock(new BlockPos(x, y, z), track, 3);
        for (int dz = 16; dz <= 48; dz++) level.setBlock(new BlockPos(-32, y, z + dz), track.setValue(TrackBlock.SHAPE, TrackShape.ZO), 3);
        var start = new BlockPos(-16, y, z);
        var end = new BlockPos(-32, y, z + 16);
        level.setBlock(start, track.setValue(TrackBlock.HAS_BE, true), 3);
        level.setBlock(end, track.setValue(TrackBlock.SHAPE, TrackShape.ZO).setValue(TrackBlock.HAS_BE, true), 3);
        var incoming = new Vec3(-1, 0, 0);
        var outgoing = new Vec3(0, 0, -1);
        var block = (ITrackBlock) track.getBlock();
        var a = block.getCurveStart(level, start, level.getBlockState(start), incoming);
        var b = block.getCurveStart(level, end, level.getBlockState(end), outgoing);
        var up = new Vec3(0, 1, 0);
        var curve = new BezierConnection(Couple.create(start, end), Couple.create(a, b), Couple.create(incoming, outgoing), Couple.create(up, up), true, false, TrackMaterial.ANDESITE);
        ((TrackBlockEntity) level.getBlockEntity(start)).addConnection(curve);
        ((TrackBlockEntity) level.getBlockEntity(end)).addConnection(curve.secondary());
        if (connections(level, floating) != 2) throw new AssertionError("Missing paired real curve connection");
    }

    private static void remove(ServerLevel level, boolean floating) {
        int y = floating ? 12 : 0, z = floating ? 64 : 0;
        var start = new BlockPos(-16, y, z);
        var end = new BlockPos(-32, floating && level.getBlockEntity(new BlockPos(-32,20,z+16)) instanceof TrackBlockEntity ? 20 : y, z + 16);
        var first = (TrackBlockEntity) level.getBlockEntity(start);
        var second = (TrackBlockEntity) level.getBlockEntity(end);
        first.removeConnection(end);
        second.removeConnection(start);
        for (int x = -16; x <= 32; x++) level.removeBlock(new BlockPos(x, y, z), false);
        for (int dz = 16; dz <= 48; dz++) level.removeBlock(new BlockPos(-32, y, z + dz), false);
        if(floating)for(int dz=16;dz<=48;dz++)level.removeBlock(new BlockPos(-32,20,z+dz),false);
        if (connections(level, floating) != 0) throw new AssertionError("Removed curve remains in block entity");
    }

    private static int connections(ServerLevel level, boolean floating) {
        int y = floating ? 12 : 0, z = floating ? 64 : 0, count = 0;
        for (var pos : new BlockPos[]{new BlockPos(-16, y, z), new BlockPos(-32, y, z + 16)}) {
            var chunk=level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
            if (chunk!=null&&chunk.getBlockEntity(pos) instanceof TrackBlockEntity track) count += track.getConnections().size();
        }
        return count;
    }
}
