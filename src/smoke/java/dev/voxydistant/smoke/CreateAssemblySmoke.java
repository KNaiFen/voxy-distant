package dev.voxydistant.smoke;

import com.simibubi.create.AllBlocks;
import com.simibubi.create.Create;
import com.simibubi.create.content.contraptions.actors.trainControls.ControlsBlock;
import com.simibubi.create.content.contraptions.glue.SuperGlueEntity;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlock;
import com.simibubi.create.content.trains.entity.CarriageContraption;
import com.simibubi.create.content.trains.station.StationBlock;
import com.simibubi.create.content.trains.station.StationBlockEntity;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackShape;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import java.util.*;

/** Places actual track, station and glued body, then calls Create's station assembly entry point. */
public final class CreateAssemblySmoke {
    private static final int BASE_Y=Integer.getInteger("voxyDistant.fixtureY",0);
    private static final BlockPos STATION=new BlockPos(0,BASE_Y+1,3), TARGET=new BlockPos(-1,BASE_Y,0);
    private static BlockPos worldPos(int x,int y,int z){return new BlockPos(x,BASE_Y+y,z);}
    private static BlockPos bodyPos(int x,int y,int z){return worldPos(x,caseUpsideDown?-y:y,z);}
    private StationBlockEntity station;
    private static CreateAssemblySmoke active;
    private static String caseStyle,caseSize;
    private static boolean caseUpsideDown;
    private int ticks;
    private boolean attempted;
    private int assembledTick;
    private static double rootMaxError;
    private static double riderTransformMaxError;
    private static int rootSamples,nonAxialSamples,pitchedSamples;
    public static void registerCommands(){
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent event)->{
            event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-settings-compat-check").executes(context->{try{
                var type=dev.voxydistant.server.RemoteServer.class;var f=type.getDeclaredField("instance");f.setAccessible(true);var service=f.get(null);var check=new ServerSettingsSmoke(context.getSource().getServer(),service);var listener=new java.util.function.Consumer<TickEvent.ServerTickEvent>(){boolean done;public void accept(TickEvent.ServerTickEvent tick){if(done||tick.phase!=TickEvent.Phase.END)return;try{done=check.tick();if(done)System.out.println("SETTINGS_COMPAT_PASS");}catch(Exception error){throw new IllegalStateException(error);}}};MinecraftForge.EVENT_BUS.addListener(listener);return 1;
            }catch(ReflectiveOperationException error){throw new IllegalStateException(error);}}));
            event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-bogey-catalog").executes(context->{
                var rows=new ArrayList<Map<String,Object>>();
                com.simibubi.create.AllBogeyStyles.BOGEY_STYLES.values().stream().filter(style->style.id.getNamespace().equals("railways")).sorted(Comparator.comparing(style->style.id.toString())).forEach(style->{
                    style.validSizes().stream().sorted(Comparator.comparing(size->size.id().toString())).forEach(size->{var block=style.getBlockForSize(size);rows.add(Map.of("style",style.id.toString(),"size",size.id().toString(),"block",BuiltInRegistries.BLOCK.getKey(block).toString(),"gauge",block.getTrackType(style).id.toString(),"upsideDown",block.canBeUpsideDown(),"invisible",style.id.getPath().contains("invisible")));});
                });
                System.out.println("BOGEY_CATALOG "+new com.google.gson.Gson().toJson(rows));return 1;
            }));
            event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-bogey-case").then(net.minecraft.commands.Commands.argument("style",com.mojang.brigadier.arguments.StringArgumentType.string()).then(net.minecraft.commands.Commands.argument("size",com.mojang.brigadier.arguments.StringArgumentType.string()).then(net.minecraft.commands.Commands.argument("upsideDown",com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(context->{
                caseStyle=com.mojang.brigadier.arguments.StringArgumentType.getString(context,"style");caseSize=com.mojang.brigadier.arguments.StringArgumentType.getString(context,"size");caseUpsideDown=com.mojang.brigadier.arguments.BoolArgumentType.getBool(context,"upsideDown");active.ticks=0;active.attempted=false;active.assembledTick=0;active.setup(context.getSource().getServer());return 1;
            })))));
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent event)->event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-train-station").then(net.minecraft.commands.Commands.argument("action",com.mojang.brigadier.arguments.StringArgumentType.word()).executes(context->{
            var level=context.getSource().getLevel();var station=(StationBlockEntity)level.getBlockEntity(STATION);String action=com.mojang.brigadier.arguments.StringArgumentType.getString(context,"action");
            if(action.equals("disassemble")){if(!station.tryDisassembleTrain(context.getSource().getServer().getPlayerList().getPlayerByName("ObjectActor")))throw new AssertionError("Normal station disassembly rejected");}
            else if(action.equals("assemble")){if(!station.tryEnterAssemblyMode())throw new AssertionError("Station cannot reenter assembly");level.setBlock(STATION,station.getBlockState().setValue(StationBlock.ASSEMBLING,true),3);station.refreshAssemblyInfo();station.assemble(UUID.randomUUID());}
            else throw new IllegalArgumentException(action);
            System.out.println("CREATE_STATION_ACTION "+action+" trains="+Create.RAILWAYS.trains.size());return 1;
        }))));
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ServerTickEvent event)->{
            if(event.phase!=TickEvent.Phase.END)return;
            for(var train:Create.RAILWAYS.trains.values())for(var carriage:train.carriages){var entity=carriage.anyAvailableEntity();if(entity==null)continue;
                for(var seat:entity.getContraption().getSeats()){
                    var local=net.minecraft.world.phys.Vec3.atCenterOf(seat);var expected=entity.toGlobalVector(local,1);
                    var root=new org.joml.Matrix4f().translation(0,.5f,0).rotateY((float)Math.toRadians(entity.getViewYRot(1))).rotateZ((float)Math.toRadians(entity.getViewXRot(1))).rotateY((float)Math.toRadians(entity.getInitialYaw())).translate(-.5f,-.5f,-.5f);
                    var transformed=root.transformPosition(new org.joml.Vector3f((float)local.x,(float)local.y,(float)local.z));var actual=entity.position().add(transformed.x,transformed.y,transformed.z);double error=expected.distanceTo(actual);rootMaxError=Math.max(rootMaxError,error);rootSamples++;if(Math.abs(entity.getViewYRot(1)%90)>1)nonAxialSamples++;if(Math.abs(entity.getViewXRot(1))>1)pitchedSamples++;
                    if(error>.01)throw new AssertionError("Create root differs from toGlobalVector: "+error+" yaw="+entity.getViewYRot(1)+" local="+local);
                }
                for(var passenger:entity.getPassengers())if(!Boolean.getBoolean("voxyDistant.bogeyMotionSmoke")&&passenger instanceof net.minecraft.server.level.ServerPlayer player){var rider=dev.voxydistant.compat.create.CreateSources.rider(player);if(rider==null)throw new AssertionError("Mounted player lacks Create rider source");var expected=entity.toGlobalVector(new net.minecraft.world.phys.Vec3(rider.x(),rider.y(),rider.z()),1).add(0,rider.worldYOffset(),0);var root=new org.joml.Matrix4f().translation(0,.5f,0).rotateY((float)Math.toRadians(entity.getViewYRot(1))).rotateZ((float)Math.toRadians(entity.getViewXRot(1))).rotateY((float)Math.toRadians(entity.getInitialYaw())).translate(-.5f,-.5f,-.5f);var p=root.transformPosition(new org.joml.Vector3f((float)rider.x(),(float)rider.y(),(float)rider.z()));var actual=entity.position().add(p.x,p.y+rider.worldYOffset(),p.z);double error=expected.distanceTo(actual);riderTransformMaxError=Math.max(riderTransformMaxError,error);if(error>.01)throw new AssertionError("Rider worldYOffset transformed incorrectly: "+error);}
            }
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent event)->event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-train-rider").then(net.minecraft.commands.Commands.argument("player",com.mojang.brigadier.arguments.StringArgumentType.word()).then(net.minecraft.commands.Commands.argument("seat",com.mojang.brigadier.arguments.IntegerArgumentType.integer(-1,1)).executes(context->{
            var player=context.getSource().getServer().getPlayerList().getPlayerByName(com.mojang.brigadier.arguments.StringArgumentType.getString(context,"player"));int seat=com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context,"seat");var carriage=Create.RAILWAYS.trains.values().iterator().next().carriages.getFirst();var entity=carriage.anyAvailableEntity();
            if(seat<0)player.stopRiding();else{entity.addSittingPassenger(player,seat);if(player.getVehicle()!=entity||!Objects.equals(entity.getContraption().getSeatMapping().get(player.getUUID()),seat))throw new AssertionError("Create seat did not mount real player");}
            System.out.println("CREATE_RIDER player="+player.getGameProfile().getName()+" vehicle="+(player.getVehicle()==null?null:player.getVehicle().getUUID())+" seat="+entity.getContraption().getSeatMapping().get(player.getUUID())+" seats="+entity.getContraption().getSeats()+" position="+player.position());return 1;
        })))));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent event)->event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-train-drive").then(net.minecraft.commands.Commands.argument("ticks",com.mojang.brigadier.arguments.IntegerArgumentType.integer(1,200)).executes(context->{
            var player=context.getSource().getServer().getPlayerList().getPlayerByName(System.getProperty("voxyDistant.driverName","ObjectActor"));var carriage=Create.RAILWAYS.trains.values().iterator().next().carriages.getFirst();var entity=carriage.anyAvailableEntity();
            var controls=entity.getContraption().getBlocks().entrySet().stream().filter(entry->entry.getValue().state().is(AllBlocks.TRAIN_CONTROLS.get())).findFirst().orElseThrow().getKey();
            entity.addSittingPassenger(player,0);if(player.getVehicle()!=entity||!Objects.equals(entity.getContraption().getSeatMapping().get(player.getUUID()),0))throw new AssertionError("Driver did not mount Create seat");if(!entity.startControlling(controls,player))throw new AssertionError("Normal Create driving rejected");entity.setControllingPlayer(player.getUUID());
            final int[] remaining={com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context,"ticks")};
            var listener=new java.util.function.Consumer<TickEvent.ServerTickEvent>(){boolean done;public void accept(TickEvent.ServerTickEvent tick){if(done||tick.phase!=TickEvent.Phase.END)return;boolean braking=remaining[0]--<=0;if(!entity.control(controls,braking?Set.of(4):Set.of(0),player))throw new AssertionError("Create driving lost controls");if(braking&&Math.abs(carriage.train.speed)<.001){entity.stopControlling(controls);done=true;System.out.println("CREATE_DRIVE_STOPPED position="+entity.position());}}};
            MinecraftForge.EVENT_BUS.addListener(listener);System.out.println("CREATE_DRIVE_STARTED ticks="+remaining[0]+" position="+entity.position());return 1;
        }))));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent event)->event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-train-source").executes(context->{
            var level=context.getSource().getLevel();var report=new LinkedHashMap<String,Object>();int entities=0,active=0,readyBlocks=0;
            var bodyPositions=new ArrayList<Map<String,Object>>();
            for(var train:Create.RAILWAYS.trains.values())for(var carriage:train.carriages){var entity=carriage.anyAvailableEntity();if(entity!=null){entities++;if(com.simibubi.create.content.trains.entity.CarriageEntityHandler.isActiveChunk(level,entity.blockPosition()))active++;var blocks=new ArrayList<Map<String,Object>>();for(var entry:entity.getContraption().getBlocks().entrySet())if(entry.getValue().state().is(Blocks.STONE)&&blocks.size()<3)blocks.add(Map.of("local",entry.getKey().toShortString(),"world",entity.toGlobalVector(net.minecraft.world.phys.Vec3.atLowerCornerOf(entry.getKey()),1).toString()));bodyPositions.add(Map.of("entity",entity.position().toString(),"blocks",blocks));}}
            var poses=dev.voxydistant.compat.create.CreateSources.samples();for(var pose:poses){var shape=dev.voxydistant.compat.create.CreateSources.readyShape(pose.key().carriage(),pose.shapeVersion());if(shape!=null)readyBlocks+=shape.blocks().size();}
            report.put("trains",Create.RAILWAYS.trains.size());report.put("entities",entities);report.put("activeEntities",active);report.put("poses",poses);report.put("bodyPositions",bodyPositions);report.put("readyBlocks",readyBlocks);report.put("rootSamples",rootSamples);report.put("nonAxialSamples",nonAxialSamples);report.put("pitchedSamples",pitchedSamples);report.put("rootMaxError",rootMaxError);report.put("riderTransformMaxError",riderTransformMaxError);report.put("sampleThread",Thread.currentThread().getName());report.put("source",dev.voxydistant.compat.create.CreateSources.diagnostics());
            try{var f=dev.voxydistant.server.objects.ObjectServer.class.getDeclaredField("instance");f.setAccessible(true);var service=f.get(null);var summaries=new ArrayList<Map<String,Object>>();for(var observer:((Map<?,?>)LodMetrics.field(service,"observers")).values())summaries.add(Map.of("trains",((Map<?,?>)LodMetrics.field(observer,"trains")).size(),"shapes",((Map<?,?>)LodMetrics.field(observer,"shapes")).size(),"enabled",LodMetrics.field(observer,"enabled"),"reset",LodMetrics.field(observer,"reset")));report.put("objectObservers",summaries);report.put("shapeCache",dev.voxydistant.server.objects.ObjectServer.trainDiagnostics());}catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
            System.out.println("CREATE_SOURCE_STATE "+new com.google.gson.Gson().toJson(report));return 1;
        })));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent event)->event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-train-unforce").executes(context->{var level=context.getSource().getLevel();for(int x=-3;x<=Math.max(4,Integer.getInteger("voxyDistant.trackEnd",64)>>4);x++)for(int z=-1;z<=4;z++)level.setChunkForced(x,z,false);System.out.println("CREATE_UNFORCED");return 1;})));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent event)->event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-train-race").executes(context->{try{shapeRace(context.getSource().getServer());return 1;}catch(ReflectiveOperationException error){throw new IllegalStateException(error);}})));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent event)->event.getDispatcher().register(net.minecraft.commands.Commands.literal("distant-train-shape").then(net.minecraft.commands.Commands.argument("scene",com.mojang.brigadier.arguments.StringArgumentType.word()).executes(context->{
            var level=context.getSource().getLevel();String scene=com.mojang.brigadier.arguments.StringArgumentType.getString(context,"scene");var carriage=Create.RAILWAYS.trains.values().iterator().next().carriages.getFirst();
            var contraption=new CarriageContraption(Direction.EAST);contraption.anchor=BlockPos.ZERO;contraption.bounds=new AABB(0,0,0,32,32,32);
            int count=scene.equals("tint")?2:4096;
            for(int i=0;i<count;i++){var pos=scene.equals("tint")?new BlockPos(i,0,0):new BlockPos((i%16)*(scene.equals("sparse")?2:1),(i/256)*(scene.equals("sparse")?2:1),((i/16)%16)*(scene.equals("sparse")?2:1));var state=scene.equals("tint")&&i==1?Blocks.GRASS_BLOCK.defaultBlockState():Blocks.STONE.defaultBlockState();contraption.getBlocks().put(pos,new net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo(pos,state,null));}
            carriage.forEachPresentEntity(entity->entity.discard());carriage.setContraption(level,contraption);System.out.println("CREATE_PRESSURE_SHAPE "+scene+" "+count);return 1;
        }))));
    }
    @SuppressWarnings("unchecked") private static void shapeRace(MinecraftServer server)throws ReflectiveOperationException {
        var player=server.getPlayerList().getPlayerByName("LodBench");var type=dev.voxydistant.server.objects.ObjectServer.class;var instance=type.getDeclaredField("instance");instance.setAccessible(true);var service=instance.get(null);var observers=(Map<UUID,Object>)LodMetrics.field(service,"observers");var original=observers.get(player.getUUID());
        var observerType=Class.forName(type.getName()+"$Observer");var constructor=observerType.getDeclaredConstructor(net.minecraft.server.level.ServerPlayer.class,int.class);constructor.setAccessible(true);var observer=constructor.newInstance(player,991);
        for(String name:List.of("reset","enabled")){var field=observerType.getDeclaredField(name);field.setAccessible(true);field.set(observer,name.equals("enabled"));}
        var trainType=Class.forName(type.getName()+"$TrainKnown");var trainConstructor=trainType.getDeclaredConstructor(int.class,dev.voxydistant.objects.create.CarriageData.Pose.class);trainConstructor.setAccessible(true);
        var sendType=Class.forName(type.getName()+"$ShapeSend");var sendConstructor=sendType.getDeclaredConstructor(long.class);sendConstructor.setAccessible(true);
        var keyConstructor=Class.forName("dev.voxydistant.server.objects.TrainShapes$Key").getDeclaredConstructor(dev.voxydistant.objects.create.CarriageData.CarriageKey.class,int.class);keyConstructor.setAccessible(true);
        var trains=(Map<Object,Object>)LodMetrics.field(observer,"trains");var shapes=(Map<Object,Object>)LodMetrics.field(observer,"shapes");var old=new ArrayList<dev.voxydistant.objects.create.CarriageData.Pose>();int handle=0;var gson=new com.google.gson.Gson();
        for(var pose:dev.voxydistant.compat.create.CreateSources.samples()){
            var data=gson.toJsonTree(pose).getAsJsonObject();data.addProperty("shapeVersion",pose.shapeVersion()+1);var updated=gson.fromJson(data,dev.voxydistant.objects.create.CarriageData.Pose.class);trains.put(pose.key(),trainConstructor.newInstance(++handle,updated));shapes.put(keyConstructor.newInstance(pose.key().carriage(),pose.shapeVersion()),sendConstructor.newInstance((long)handle));old.add(pose);
        }
        if(old.size()!=2)throw new AssertionError("race requires two actual source carriages");
        observers.put(player.getUUID(),observer);
        try{
            for(int i=0;i<old.size();i++){var pose=old.get(i);type.getMethod("shapeCredit",net.minecraft.server.level.ServerPlayer.class,dev.voxydistant.objects.TrainPackets.ShapeCredit.class).invoke(null,player,new dev.voxydistant.objects.TrainPackets.ShapeCredit(991,pose.key().carriage(),pose.shapeVersion(),i+1,false));}
            int afterCancel=shapes.size();
            for(int i=0;i<old.size();i++){var pose=old.get(i);type.getMethod("shapeRequest",net.minecraft.server.level.ServerPlayer.class,dev.voxydistant.objects.TrainPackets.ShapeRequest.class).invoke(null,player,new dev.voxydistant.objects.TrainPackets.ShapeRequest(991,pose.key().carriage(),pose.shapeVersion()+1,i+101));}
            int newSlots=0;for(var pose:old)if(shapes.containsKey(keyConstructor.newInstance(pose.key().carriage(),pose.shapeVersion()+1)))newSlots++;
            var first=old.getFirst();type.getMethod("shapeRequest",net.minecraft.server.level.ServerPlayer.class,dev.voxydistant.objects.TrainPackets.ShapeRequest.class).invoke(null,player,new dev.voxydistant.objects.TrainPackets.ShapeRequest(991,first.key().carriage(),first.shapeVersion()+1,999));
            type.getMethod("shapeCredit",net.minecraft.server.level.ServerPlayer.class,dev.voxydistant.objects.TrainPackets.ShapeCredit.class).invoke(null,player,new dev.voxydistant.objects.TrainPackets.ShapeCredit(991,first.key().carriage(),first.shapeVersion()+1,101,false));
            var current=shapes.get(keyConstructor.newInstance(first.key().carriage(),first.shapeVersion()+1));boolean staleCancelSafe=current!=null&&(long)LodMetrics.field(current,"requestId")==999;
            System.out.println("CREATE_SHAPE_RACE "+gson.toJson(Map.of("initialOldSlots",2,"afterNegativeCancel",afterCancel,"newSlots",newSlots,"finalSlots",shapes.size(),"staleCancelSafe",staleCancelSafe,"productionEntryPoints",true,"syntheticInterleaving",true)));
        }finally{observers.put(player.getUUID(),original);dev.voxydistant.server.RemoteServer.clearObjectSends(player.getUUID());}
    }
    public CreateAssemblySmoke(){
        active=this;
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent event)->setup(event.getServer()));
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ServerTickEvent event)->{if(event.phase==TickEvent.Phase.END&&station!=null)tick(event.getServer());});
    }
    private void setup(MinecraftServer server){
        var level=server.overworld();
        for(var train:Create.RAILWAYS.trains.values())for(var carriage:train.carriages)carriage.forEachPresentEntity(entity->entity.discard());
        Create.RAILWAYS.trains.clear();
        for(int x=-2;x<=4;x++)for(int z=-1;z<=1;z++)level.setChunkForced(x,z,true);
        level.removeBlock(STATION,false);
        int trackEnd=Integer.getInteger("voxyDistant.trackEnd",64);
        for(int x=-16;x<=trackEnd;x++){level.setChunkForced(x>>4,0,true);for(int y=-4;y<=4;y++)for(int z=-2;z<=2;z++)level.removeBlock(worldPos(x,y,z),false);}
        String styleId=caseStyle!=null?caseStyle:System.getProperty("voxyDistant.bogeyStyle");
        var style=styleId==null?null:com.simibubi.create.AllBogeyStyles.BOGEY_STYLES.get(new net.minecraft.resources.ResourceLocation(styleId));
        var size=caseSize==null?(Boolean.getBoolean("voxyDistant.largeBogey")?com.simibubi.create.content.trains.bogey.BogeySizes.LARGE:com.simibubi.create.content.trains.bogey.BogeySizes.SMALL):com.simibubi.create.content.trains.bogey.BogeySizes.all().get(new net.minecraft.resources.ResourceLocation(caseSize));
        var selected=style==null?null:style.getBlockForSize(size);
        var material=selected==null?com.simibubi.create.content.trains.track.TrackMaterial.deserialize(System.getProperty("voxyDistant.trackMaterial","create:andesite")):com.simibubi.create.content.trains.track.TrackMaterial.ALL.values().stream().filter(m->m.trackType==selected.getTrackType(style)).sorted(Comparator.comparing(m->m.id.toString())).findFirst().orElseThrow();
        System.out.println("BOGEY_CASE_BEGIN "+new com.google.gson.Gson().toJson(Map.of("style",styleId==null?"create:standard":styleId,"size",size.id().toString(),"material",material.id.toString(),"upsideDown",caseUpsideDown)));
        var track=material.getBlock().defaultBlockState().setValue(TrackBlock.SHAPE,TrackShape.XO);
        for(int x=-16;x<=trackEnd;x++){if(!caseUpsideDown)for(int z=-2;z<=2;z++)level.setBlock(worldPos(x,-1,z),Blocks.WHITE_CONCRETE.defaultBlockState(),3);level.setBlock(worldPos(x,0,0),track,3);}
        if(Boolean.getBoolean("voxyDistant.curvedTrack")){
            int rise=Integer.getInteger("voxyDistant.trackRise",0);var start=worldPos(-16,0,0);var end=worldPos(-32,rise,16);
            for(int x=-3;x<=-1;x++)for(int z=0;z<=4;z++)level.setChunkForced(x,z,true);
            for(int z=16;z<=64;z++){for(int y=0;y<=8;y++)level.removeBlock(worldPos(-32,y,z),false);for(int x=-34;x<=-30;x++)level.setBlock(worldPos(x,rise-1,z),Blocks.WHITE_CONCRETE.defaultBlockState(),3);level.setBlock(worldPos(-32,rise,z),track.setValue(TrackBlock.SHAPE,TrackShape.ZO),3);}
            level.setBlock(start,track.setValue(TrackBlock.HAS_BE,true),3);level.setBlock(end,track.setValue(TrackBlock.SHAPE,TrackShape.ZO).setValue(TrackBlock.HAS_BE,true),3);
            var a=((com.simibubi.create.content.trains.track.ITrackBlock)track.getBlock()).getCurveStart(level,start,level.getBlockState(start),new net.minecraft.world.phys.Vec3(-1,0,0));var b=((com.simibubi.create.content.trains.track.ITrackBlock)track.getBlock()).getCurveStart(level,end,level.getBlockState(end),new net.minecraft.world.phys.Vec3(0,0,-1));
            var curve=new com.simibubi.create.content.trains.track.BezierConnection(net.createmod.catnip.data.Couple.create(start,end),net.createmod.catnip.data.Couple.create(a,b),net.createmod.catnip.data.Couple.create(new net.minecraft.world.phys.Vec3(-1,0,0),new net.minecraft.world.phys.Vec3(0,0,-1)),net.createmod.catnip.data.Couple.create(new net.minecraft.world.phys.Vec3(0,1,0),new net.minecraft.world.phys.Vec3(0,1,0)),true,false,material);
            var firstStep=curve.getPosition(.01).subtract(curve.getPosition(0));var lastStep=curve.getPosition(1).subtract(curve.getPosition(.99));if(firstStep.x>=0||lastStep.z<=0)throw new AssertionError("Curve tangents do not connect incoming -X to outgoing +Z");
            ((com.simibubi.create.content.trains.track.TrackBlockEntity)level.getBlockEntity(start)).addConnection(curve);((com.simibubi.create.content.trains.track.TrackBlockEntity)level.getBlockEntity(end)).addConnection(curve.secondary());
            System.out.println("CREATE_REAL_CURVE length="+curve.getLength()+" firstStep="+firstStep+" lastStep="+lastStep);
        }
        level.setBlock(STATION,AllBlocks.TRACK_STATION.getDefaultState(),3);station=(StationBlockEntity)level.getBlockEntity(STATION);
        var target=new CompoundTag();target.put("TargetTrack",NbtUtils.writeBlockPos(TARGET.subtract(STATION)));target.putBoolean("TargetDirection",true);target.putBoolean("Ortho",true);station.edgePoint.read(target,false);
        var bogey=(selected==null?(Boolean.getBoolean("voxyDistant.largeBogey")?AllBlocks.LARGE_BOGEY.get():AllBlocks.SMALL_BOGEY.get()):selected).defaultBlockState().setValue(AbstractBogeyBlock.AXIS,Direction.Axis.X);
        if(caseUpsideDown)bogey=((AbstractBogeyBlock<?>)bogey.getBlock()).getVersion(bogey,true);
        level.setBlock(bodyPos(0,1,0),bogey,3);level.setBlock(bodyPos(8,1,0),bogey,3);
        if(style!=null)for(int x:new int[]{0,8})((com.simibubi.create.content.trains.bogey.AbstractBogeyBlockEntity)level.getBlockEntity(bodyPos(x,1,0))).setBogeyStyle(style);
        for(int x=0;x<=8;x++)level.setBlock(bodyPos(x,2,0),Blocks.STONE.defaultBlockState(),3);
        level.setBlock(bodyPos(1,3,0),AllBlocks.TRAIN_CONTROLS.getDefaultState().setValue(ControlsBlock.FACING,Direction.EAST),3);
        if(Boolean.getBoolean("voxyDistant.driverSeat")){level.setBlock(bodyPos(2,3,0),AllBlocks.SEATS.get(net.minecraft.world.item.DyeColor.WHITE).getDefaultState(),3);level.setBlock(bodyPos(6,3,0),AllBlocks.SEATS.get(net.minecraft.world.item.DyeColor.WHITE).getDefaultState(),3);}
        level.addFreshEntity(new SuperGlueEntity(level,new AABB(0,BASE_Y+(caseUpsideDown?-3:1),0,9,BASE_Y+(caseUpsideDown?0:4),1)));
        if(Boolean.getBoolean("voxyDistant.twoCarriages")){
            level.setBlock(bodyPos(14,1,0),bogey,3);level.setBlock(bodyPos(22,1,0),bogey,3);for(int x=14;x<=22;x++)level.setBlock(bodyPos(x,2,0),Blocks.STONE.defaultBlockState(),3);
            if(style!=null)for(int x:new int[]{14,22})((com.simibubi.create.content.trains.bogey.AbstractBogeyBlockEntity)level.getBlockEntity(bodyPos(x,1,0))).setBogeyStyle(style);
            level.addFreshEntity(new SuperGlueEntity(level,new AABB(14,BASE_Y+(caseUpsideDown?-3:1),0,23,BASE_Y+(caseUpsideDown?0:4),1)));
        }
        System.out.println("CREATE_ASSEMBLY_PLACED station="+STATION+" target="+station.edgePoint.getGlobalPosition());
    }
    private void tick(MinecraftServer server){
        if(++ticks<60)return;
        if(!attempted){
            if(station.getStation()==null||station.edgePoint.determineGraphLocation()==null){if(ticks>200)throw new AssertionError("Station graph not ready "+station.edgePoint.getGlobalPosition());return;}
            if(!station.tryEnterAssemblyMode())throw new AssertionError("Track cannot enter assembly mode");
            server.overworld().setBlock(bodyPos(1,3,0),AllBlocks.TRAIN_CONTROLS.getDefaultState().setValue(ControlsBlock.FACING,station.getAssemblyDirection()),3);
            server.overworld().setBlock(STATION,station.getBlockState().setValue(StationBlock.ASSEMBLING,true),3);station.refreshAssemblyInfo();
            System.out.println("CREATE_ASSEMBLY_ATTEMPT direction="+station.getAssemblyDirection());station.assemble(UUID.randomUUID());attempted=true;assembledTick=ticks;
        }
        if(!Create.RAILWAYS.trains.isEmpty()&&ticks>=assembledTick+10){
            var codecShape=new dev.voxydistant.objects.create.CarriageData.Shape(new dev.voxydistant.objects.create.CarriageData.CarriageKey(UUID.randomUUID(),1),1,List.of(new dev.voxydistant.objects.create.CarriageData.Block(BlockPos.ZERO.asLong(),Blocks.STONE.defaultBlockState()),new dev.voxydistant.objects.create.CarriageData.Block(new BlockPos(1,2,3).asLong(),Blocks.GOLD_BLOCK.defaultBlockState())),0);
            var encoded=dev.voxydistant.objects.TrainShapeCodec.encode(codecShape);var decoded=dev.voxydistant.objects.TrainShapeCodec.decode(codecShape.key(),1,encoded,2,0);
            if(!codecShape.equals(decoded))throw new AssertionError("Train palette roundtrip changed state/position");
            boolean rejected=false;try{dev.voxydistant.objects.TrainShapeCodec.decode(codecShape.key(),1,encoded,3,0);}catch(IllegalArgumentException expected){rejected=true;}
            if(!rejected)throw new AssertionError("Wrong shape counts accepted");
            var dataShape=new dev.voxydistant.objects.create.CarriageData.Shape(codecShape.key(),2,List.of(new dev.voxydistant.objects.create.CarriageData.Block(BlockPos.ZERO.asLong(),Blocks.STONE.defaultBlockState(),true)),1);
            var dataEncoded=dev.voxydistant.objects.TrainShapeCodec.encode(dataShape);
            if(!dataShape.equals(dev.voxydistant.objects.TrainShapeCodec.decode(dataShape.key(),2,dataEncoded,1,1)))throw new AssertionError("Data marker changed");
            rejected=false;try{dev.voxydistant.objects.TrainShapeCodec.encode(new dev.voxydistant.objects.create.CarriageData.Shape(dataShape.key(),2,dataShape.blocks(),0));}catch(IllegalArgumentException expected){rejected=true;}
            if(!rejected)throw new AssertionError("Wrong data marker count accepted");
            System.out.println("CREATE_CODEC_ROUNDTRIP_PASS states=2 packedPositions=2 countMismatchRejected=true");
            var train=Create.RAILWAYS.trains.values().iterator().next();var data=new LinkedHashMap<String,Object>();data.put("train",train.id.toString());data.put("carriages",train.carriages.size());
            var blocks=new LinkedHashMap<String,Integer>();var withData=new LinkedHashMap<String,Object>();var withUpdates=new LinkedHashMap<String,Object>();
            for(var carriage:train.carriages){var entity=carriage.anyAvailableEntity();if(entity!=null&&entity.getContraption() instanceof CarriageContraption contraption){
                try{var field=com.simibubi.create.content.contraptions.Contraption.class.getDeclaredField("updateTags");field.setAccessible(true);var updates=(java.util.Map<BlockPos,CompoundTag>)field.get(contraption);for(var update:updates.entrySet())if(!update.getValue().isEmpty())withUpdates.put(BuiltInRegistries.BLOCK.getKey(contraption.getBlocks().get(update.getKey()).state().getBlock()).toString(),update.getValue().getAllKeys());}catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
                for(var block:contraption.getBlocks().values()){String id=BuiltInRegistries.BLOCK.getKey(block.state().getBlock()).toString();blocks.merge(id,1,Integer::sum);if(block.nbt()!=null&&!block.nbt().isEmpty())withData.put(id,block.nbt().getAllKeys());}
            }}
            if(blocks.isEmpty()){if(ticks>assembledTick+100)throw new AssertionError("Assembled live contraption absent");return;}
            data.put("blocks",blocks);data.put("data_keys",withData);data.put("update_tag_keys",withUpdates);System.out.println("CREATE_REAL_ASSEMBLY_SUCCESS "+new com.google.gson.Gson().toJson(data));station=null;
            // Keep this single world and train available for the D2 client acceptance run.
        }else if(ticks>220)throw new AssertionError("Actual station assembly did not create train");
    }
}
