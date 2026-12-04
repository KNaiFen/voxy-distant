package dev.voxydistant.smoke;

import dev.voxydistant.client.RemoteClient;
import dev.voxydistant.config.DistantConfig;
import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicLong;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

public final class LodClientBenchmark {
    private final PrintWriter frames,samples,threads;
    private final AtomicLong incoming=new AtomicLong(),outgoing=new AtomicLong();
    private long lastFrame,lastSample;
    private final Gson json=new Gson();
    private String lastCommand="";
    private JsonObject capture;
    private int auditCursor;
    private int[] auditedLevels;
    private Channel channel;
    private float cameraYaw;
    private double cameraX,cameraZ;
    private double cameraY=180;
    private float cameraPitch=15;
    private double cruiseSpeed=22;private com.google.gson.JsonArray cruiseRoute;private int cruiseSegment;
    private int auditedInsufficient;
    private boolean recording;
    private volatile boolean recordingPending;
    private volatile RuntimeException recordingFailure;
    private long lastRecordedFrame;
    private int recordedFrames;
    private Object voxyImporter;
    private me.cortex.voxy.commonImpl.ImportManager voxyImportManager;
    private java.lang.reflect.Field voxyImportTasks;
    private boolean holdLocalPause;
    private final ObjectRenderProbe objectProbe = new ObjectRenderProbe();
    private final int snapshotColumnsPerTick=Integer.getInteger("voxyDistant.snapshotColumnsPerTick",0);
    private int snapshotColumn;
    private me.cortex.voxy.common.world.service.SectionSavingService voxySaving;
    private final java.lang.reflect.Field savingField,storageSaveCount;
    private final PrintWriter importSamples;
    public LodClientBenchmark()throws IOException,ReflectiveOperationException {
        savingField=me.cortex.voxy.commonImpl.VoxyInstance.class.getDeclaredField("savingService");
        storageSaveCount=me.cortex.voxy.common.world.remote.RemoteLodDiagnostics.Metric.class.getDeclaredField("count");
        savingField.setAccessible(true);storageSaveCount.setAccessible(true);
        importSamples=new PrintWriter(Files.newBufferedWriter(LodBenchmark.OUTPUT.resolve("voxy-import.csv")));
        importSamples.println("epoch_ms,time_ns,running,completed,total,estimated,backlog,service_jobs,saving_jobs,native_buffer_bytes");
        frames=new PrintWriter(Files.newBufferedWriter(LodBenchmark.OUTPUT.resolve("frames.csv")));
        frames.println("time_ns,frame_ns,in_world,render_ns");
        samples=new PrintWriter(Files.newBufferedWriter(LodBenchmark.OUTPUT.resolve("client-samples.csv")));
        samples.println("time_ns,incoming_tcp_payload,outgoing_tcp_payload,heap_bytes,process_cpu_ns,applied,received,memory,pending,queue,active,scanning,invalid,mesh_queue,geometry_bytes,geometry_sections,receive_limit,snapshot_limit,advertised_credit,full_retry,retries,status,request_state,saving_jobs,storage_saves");
        threads=new PrintWriter(Files.newBufferedWriter(LodBenchmark.OUTPUT.resolve("threads.csv")));
        threads.println("time_ns,id,name,cpu_ns");
        MinecraftForge.EVENT_BUS.addListener(this::frame);
        MinecraftForge.EVENT_BUS.addListener(this::tick);
        Runtime.getRuntime().addShutdownHook(new Thread(()->{frames.close();samples.close();threads.close();importSamples.close();}));
    }
    private long renderStart;
    private java.io.PrintWriter trainSamples;
    private void frame(TickEvent.RenderTickEvent e) {
        if(e.phase==TickEvent.Phase.START){renderStart=System.nanoTime();return;}
        if(ObjectPerformanceProbe.acceptanceRecording())return;
        if(holdLocalPause&&!(Minecraft.getInstance().screen instanceof net.minecraft.client.gui.screens.PauseScreen))Minecraft.getInstance().setScreen(new net.minecraft.client.gui.screens.PauseScreen(true));
        if(recordingFailure!=null)throw recordingFailure;
        long now=System.nanoTime();if(lastFrame!=0)frames.printf(Locale.ROOT,"%d,%d,%s,%d%n",now,now-lastFrame,Minecraft.getInstance().level!=null,now-renderStart);lastFrame=now;
        if(Boolean.getBoolean("voxyDistant.trainMetrics")){
            if(trainSamples==null)try{trainSamples=new java.io.PrintWriter(java.nio.file.Files.newBufferedWriter(LodBenchmark.OUTPUT.resolve("train-frames.jsonl")));}catch(java.io.IOException error){throw new java.io.UncheckedIOException(error);}
            var metrics=new JsonObject();metrics.addProperty("time_ns",now);metrics.add("diagnostics",json.toJsonTree(dev.voxydistant.client.objects.ObjectClient.diagnostics()));trainSamples.println(json.toJson(metrics));trainSamples.flush();
        }
        if(capture==null&&recording&&!recordingPending&&now-lastRecordedFrame>=200_000_000L){
            lastRecordedFrame=now;recordingPending=true;capture=new JsonObject();
            capture.addProperty("id",String.format(Locale.ROOT,"record-%06d",recordedFrames++));
        }
        if(capture!=null){
            JsonObject request=capture;capture=null;
            var mc=Minecraft.getInstance();var state=state();
            String id=request.get("id").getAsString();
            var path=LodBenchmark.OUTPUT.resolve("screenshots").resolve(id+".png");
            try{
                var pixels=Screenshot.takeScreenshot(mc.getMainRenderTarget());
                int width=pixels.getWidth(),height=pixels.getHeight();
                net.minecraft.Util.ioPool().execute(()->{
                    try(pixels){
                        Files.createDirectories(path.getParent());pixels.writeToFile(path);
                        state.addProperty("path",path.toAbsolutePath().toString());state.addProperty("width",width);state.addProperty("height",height);
                        ack(id,"ok",state);
                        if(id.startsWith("record-"))recordingPending=false;
                    }catch(IOException|RuntimeException ex){captureFailed(id,ex);}
                });
            }catch(RuntimeException ex){captureFailed(id,ex);}
        }
    }
    private JsonObject state(){
        var mc=Minecraft.getInstance();var state=new JsonObject();
        state.addProperty("epoch_ms",System.currentTimeMillis());
        state.addProperty("nano_time",System.nanoTime());
        state.addProperty("screen",mc.screen==null?"":mc.screen.getClass().getSimpleName());
        if(mc.screen instanceof net.minecraftforge.client.gui.LoadingErrorScreen){var widgets=new java.util.ArrayList<String>();for(var widget:mc.screen.children())if(widget instanceof net.minecraft.client.gui.components.AbstractWidget item)widgets.add(item.getMessage().getString());state.add("loading_error_widgets",json.toJsonTree(widgets));}
        state.addProperty("overlay",mc.getOverlay()==null?"":mc.getOverlay().getClass().getSimpleName());
        state.addProperty("ready",mc.screen instanceof TitleScreen&&mc.getOverlay()==null);
        state.addProperty("in_world",mc.level!=null&&mc.player!=null);
        state.addProperty("object_subscribed", dev.voxydistant.client.objects.ObjectClient.subscribed());
        state.addProperty("object_visible", dev.voxydistant.client.objects.ObjectClient.visible());
        state.addProperty("object_vanilla", dev.voxydistant.client.objects.ObjectClient.vanilla());
        state.add("object_diagnostics", json.toJsonTree(dev.voxydistant.client.objects.ObjectClient.diagnostics()));
        if(Boolean.getBoolean("voxyDistant.trainRepro")){
            try{var type=Class.forName("dev.voxydistant.client.objects.TrainClient");var f=type.getDeclaredField("trains");f.setAccessible(true);var details=new java.util.ArrayList<java.util.Map<String,Object>>();for(var train:((java.util.Map<?,?>)f.get(null)).values())details.add(java.util.Map.of("state",LodMetrics.field(train,"state"),"wheelPhase",LodMetrics.field(train,"wheelPhase"),"realtime",LodMetrics.field(train,"realtime"),"drawable",LodMetrics.field(train,"drawable")));state.add("train_repro",json.toJsonTree(details));}catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
            try{var type=Class.forName("dev.voxydistant.client.objects.TrackClient");var f=type.getDeclaredField("templates");f.setAccessible(true);var details=new java.util.ArrayList<java.util.Map<String,Object>>();for(var entry:((java.util.Map<?,?>)f.get(null)).entrySet()){var capture=(dev.voxydistant.compat.create.CreateTrackModels.Capture)entry.getValue();if(!capture.ready())continue;float minX=Float.POSITIVE_INFINITY,maxX=Float.NEGATIVE_INFINITY,minZ=Float.POSITIVE_INFINITY,maxZ=Float.NEGATIVE_INFINITY;for(var vertices:capture.models())for(int i=0;i<vertices.length;i+=8){minX=Math.min(minX,vertices[i]);maxX=Math.max(maxX,vertices[i]);minZ=Math.min(minZ,vertices[i+2]);maxZ=Math.max(maxZ,vertices[i+2]);}details.add(java.util.Map.of("key",entry.getKey().toString(),"minX",minX,"maxX",maxX,"minZ",minZ,"maxZ",maxZ));}state.add("track_template_bounds",json.toJsonTree(details));}catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
        }
        if(mc.player!=null){state.addProperty("flying",mc.player.getAbilities().flying);state.addProperty("mayfly",mc.player.getAbilities().mayfly);state.addProperty("player_mode",mc.gameMode.getPlayerMode().getName());}
        var viewCamera=mc.gameRenderer.getMainCamera();
        state.addProperty("camera_x",viewCamera.getPosition().x);state.addProperty("camera_y",viewCamera.getPosition().y);state.addProperty("camera_z",viewCamera.getPosition().z);
        state.addProperty("camera_pitch",viewCamera.getXRot());state.addProperty("camera_yaw",viewCamera.getYRot());
        if(mc.player!=null){state.addProperty("player_old_y",mc.player.yo);state.addProperty("player_old_z",mc.player.zo);state.addProperty("player_old_pitch",mc.player.xRotO);}
        state.addProperty("paused",mc.isPaused());state.addProperty("pause_screen",mc.screen!=null&&mc.screen.isPauseScreen());
        state.addProperty("window_active",mc.isWindowActive());state.addProperty("pause_on_lost_focus",mc.options.pauseOnLostFocus);
        state.addProperty("window_iconified",org.lwjgl.glfw.GLFW.glfwGetWindowAttrib(mc.getWindow().getWindow(),org.lwjgl.glfw.GLFW.GLFW_ICONIFIED)==org.lwjgl.glfw.GLFW.GLFW_TRUE);
        state.addProperty("vsync",mc.options.enableVsync().get());state.addProperty("max_fps",mc.getWindow().getFramerateLimit());
        state.addProperty("fov",mc.options.fov().get());
        state.addProperty("entity_distance_scaling",mc.options.entityDistanceScaling().get());state.addProperty("scoping",mc.player!=null&&mc.player.isScoping());
        state.addProperty("render_distance",mc.options.renderDistance().get());if(mc.player!=null)state.addProperty("main_hand",net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(mc.player.getMainHandItem().getItem()).toString());
        state.addProperty("lod_hello",RemoteClient.greeting()!=null);
        var instance=me.cortex.voxy.commonImpl.VoxyCommon.getInstance();
        if(instance!=null)state.addProperty("storage_base",((me.cortex.voxy.client.VoxyClientInstance)instance).getStorageBasePath().toString());
        state.addProperty("remote_world_id",String.valueOf(me.cortex.voxy.common.world.remote.RemoteLodHooks.worldId));
        if(NoxyModelMetrics.ENABLED)NoxyModelMetrics.snapshot(state);
        if(NoxyWorkMetrics.ENABLED)NoxyWorkMetrics.snapshot(state);
        if(mc.level!=null)state.addProperty("dimension",mc.level.dimension().location().toString());
        if(RemoteClient.greeting()!=null){state.addProperty("hello_dimension",RemoteClient.greeting().dimension());state.addProperty("hello_world",RemoteClient.greeting().world());}
        if(mc.level!=null)state.addProperty("world_id",me.cortex.voxy.commonImpl.WorldIdentifier.of(mc.level).getWorldId());
        if(mc.player!=null)state.addProperty("dead",mc.player.isDeadOrDying());
        if(RemoteClient.greeting()!=null){state.addProperty("hello_radius",RemoteClient.greeting().radius());state.add("hello_bands",json.toJsonTree(RemoteClient.greeting().bands()));}
        state.addProperty("status",RemoteClient.status());
        state.addProperty("receive_memory_mib",DistantConfig.RECEIVE_MIB.get());
        state.addProperty("request_window_columns",DistantConfig.REQUEST_WINDOW.get());
        state.addProperty("mask_bypass",Boolean.getBoolean("voxyDistant.maskBypass"));
        state.addProperty("auto_ingest",me.cortex.voxy.client.config.VoxyConfig.CONFIG.ingestEnabled);
        var rebuildRenderer=me.cortex.voxy.client.core.IGetVoxyRenderSystem.getNullable();
        state.addProperty("renderer_identity",rebuildRenderer==null?0:System.identityHashCode(rebuildRenderer));
        objectProbe.describe(state);
        state.addProperty("sub_division_size",me.cortex.voxy.client.config.VoxyConfig.CONFIG.subDivisionSize);
        if(rebuildRenderer!=null&&Boolean.getBoolean("voxyDistant.rebuildBench")){
            var meshes=(me.cortex.voxy.client.core.rendering.building.RenderGenerationService)LodMetrics.field(rebuildRenderer,"renderGen");
            var lock=(java.util.concurrent.locks.StampedLock)LodMetrics.field(meshes,"taskMapLock");long stamp=lock.readLock();
            try{var tasks=(it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<?>)LodMetrics.field(meshes,"taskMap");state.addProperty("rebuild_tasks",tasks.size());int running=0,maxAttempts=0;long totalAttempts=0;for(var task:tasks.values()){if((boolean)LodMetrics.field(task,"running"))running++;int attempts=(int)LodMetrics.field(task,"attempts");maxAttempts=Math.max(maxAttempts,attempts);totalAttempts+=attempts;}state.addProperty("rebuild_running",running);state.addProperty("rebuild_max_attempts",maxAttempts);state.addProperty("rebuild_total_attempts",totalAttempts);}finally{lock.unlockRead(stamp);}
            var parked=(java.util.Collection<?>)LodMetrics.field(meshes,"parkedTasks");synchronized(parked){state.addProperty("rebuild_parked",parked.size());}
            state.addProperty("rebuild_queue",meshes.getTaskCount());
            var nodes=(me.cortex.voxy.client.core.rendering.hierachical.AsyncNodeManager)LodMetrics.field(rebuildRenderer,"nodeManager");state.addProperty("rebuild_node_work",nodes.hasWork());
            state.addProperty("rebuild_upload_bytes",((java.util.concurrent.atomic.AtomicLong)LodMetrics.field(nodes,"pendingGeometryBytes")).get());
            state.addProperty("rebuild_geometry_results",((java.util.Collection<?>)LodMetrics.field(nodes,"geometryUpdateQueue")).size());
            var models=(me.cortex.voxy.client.core.model.ModelBakerySubsystem)LodMetrics.field(rebuildRenderer,"modelService");state.addProperty("rebuild_model_processing",models.getProcessingCount());state.addProperty("rebuild_appearance",models.factory.appearance().generation());
            for(String queue:new String[]{"bakeQueue","uploadResults","uploadedBatches","biomeQueue"})state.addProperty("rebuild_"+queue,((java.util.Collection<?>)LodMetrics.field(models.factory,queue)).size());
            var modelLock=(java.util.concurrent.locks.ReentrantLock)LodMetrics.field(models.factory,"blockStatesInFlightLock");modelLock.lock();try{state.addProperty("rebuild_model_inflight",((it.unimi.dsi.fastutil.ints.IntOpenHashSet)LodMetrics.field(models.factory,"blockStatesInFlight")).size());}finally{modelLock.unlock();}
            var seenLock=(java.util.concurrent.locks.ReentrantLock)LodMetrics.field(models,"seenIdsLock");seenLock.lock();try{
                var seen=(it.unimi.dsi.fastutil.ints.IntOpenHashSet)LodMetrics.field(models,"seenIds");var missing=new java.util.ArrayList<Integer>();int[] ids=models.factory._unsafeRawAccess();for(int id:seen)if(ids[id]==-1&&missing.size()<32)missing.add(id);state.add("rebuild_missing_seen",json.toJsonTree(missing));
            }finally{seenLock.unlock();}
            for(var metric:me.cortex.voxy.common.world.remote.RemoteLodDiagnostics.Metric.values())if(metric.name().startsWith("CLIENT_MESH"))state.addProperty(metric.name(),((java.util.concurrent.atomic.LongAdder)LodMetrics.field(metric,"count")).sum());
        }
        if(rebuildRenderer!=null){var debugLines=new java.util.ArrayList<String>();rebuildRenderer.addDebugInfo(debugLines);state.add("renderer_debug",json.toJsonTree(debugLines));}
        var motion=dev.voxydistant.movement.MovementPrediction.CLIENT.snapshot();state.addProperty("prediction_speed",motion.speed());state.addProperty("prediction_amount",motion.amount());state.addProperty("prediction_center_x",motion.centerX());state.addProperty("prediction_center_z",motion.centerZ());
        state.addProperty("cruise_segment",cruiseSegment);state.addProperty("cruise_done",cruiseRoute!=null&&cruiseSegment>=cruiseRoute.size());
        var local=dev.voxydistant.generation.GenerationController.status();state.addProperty("local_completed",local.completed());state.addProperty("local_generating",local.generating());state.addProperty("local_converting",local.converting());state.addProperty("local_bytes",local.bytes());state.addProperty("local_reason",local.reason());state.addProperty("local_failure",local.failure());
        state.addProperty("local_checks",local.checks());state.addProperty("local_submitted",local.submitted());state.addProperty("local_cancelled",local.cancelled());
        SettingsClientCheck.state(state);
        if(mc.screen instanceof ConnectScreen&&!Boolean.getBoolean("voxyDistant.renderAcceptance")){
            var connection=(net.minecraft.network.Connection)LodMetrics.field(mc.screen,"connection");
            if(connection!=null&&connection.channel()!=null){
                state.addProperty("connection_auto_read",connection.channel().config().isAutoRead());
                state.addProperty("connection_protocol",String.valueOf(connection.channel().attr(net.minecraft.network.Connection.ATTRIBUTE_PROTOCOL).get()));
            state.addProperty("connection_open",connection.channel().isOpen());
                try{
                    var field=io.netty.channel.nio.AbstractNioChannel.class.getDeclaredField("selectionKey");field.setAccessible(true);
                    var key=(java.nio.channels.SelectionKey)field.get(connection.channel());
                    state.addProperty("connection_interest_ops",key.interestOps());
                }catch(ReflectiveOperationException ex){throw new IllegalStateException(ex);}
            }
        }
        if(mc.player!=null){state.addProperty("x",mc.player.getX());state.addProperty("y",mc.player.getY());state.addProperty("z",mc.player.getZ());state.addProperty("yaw",mc.player.getYRot());state.addProperty("pitch",mc.player.getXRot());}
        if(Boolean.getBoolean("voxyDistant.cpuCheck")&&mc.level!=null){
            int pigs=0,moving=0;
            for(var entity:mc.level.entitiesForRendering())if(entity instanceof net.minecraft.world.entity.animal.Pig){pigs++;double dx=entity.getX()-entity.xo,dz=entity.getZ()-entity.zo;if(dx*dx+dz*dz>1e-6)moving++;}
            state.addProperty("cpu_entity_count",pigs);state.addProperty("cpu_moving_entities",moving);
            state.addProperty("cpu_vsync",mc.options.enableVsync().get());state.addProperty("cpu_max_fps",mc.options.framerateLimit().get());
        }
        return state;
    }
    private void writeJson(Path path,JsonObject value)throws IOException{
        Files.createDirectories(path.getParent());Path temporary=path.resolveSibling(path.getFileName()+".tmp");
        Files.writeString(temporary,json.toJson(value));Files.move(temporary,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    private void ack(String id,String status,JsonObject details)throws IOException{
        Path path=LodBenchmark.OUTPUT.resolve("acks").resolve(id+".json");
        if(Files.exists(path)){
            var previous=json.fromJson(Files.readString(path),JsonObject.class);
            if(previous.get("result").getAsString().equals("error")||status.equals("ok"))return;
        }
        details=details.deepCopy();
        details.addProperty("id",id);details.addProperty("result",status);
        writeJson(path,details);
        System.out.println("DISTANT_CLIENT_ACK "+json.toJson(details));
    }
    private void captureFailed(String id,Exception error){
        if(id.startsWith("record-"))recordingFailure=new IllegalStateException("Process recording failed",error);
        com.mojang.logging.LogUtils.getLogger().error("Client acceptance screenshot failed: "+id,error);
        var details=new JsonObject();details.addProperty("error",error.toString());
        try{ack(id,"error",details);}catch(IOException ex){throw new UncheckedIOException(ex);}
    }
    private void tick(TickEvent.ClientTickEvent e) {
        if(e.phase!=TickEvent.Phase.END)return;
        var mc=Minecraft.getInstance();
        objectProbe.checkLifecycle();
        if(snapshotColumnsPerTick>0&&mc.level!=null&&DistantConfig.RECEIVE.get()){
            try{
                var field=RemoteClient.class.getDeclaredField("session");field.setAccessible(true);Object current=field.get(null);
                if(current!=null&&(long)LodMetrics.field(current,"applied")>0&&(long)LodMetrics.field(current,"applied")<70_000){
                    for(int i=0;i<snapshotColumnsPerTick;i++){
                        int column=snapshotColumn++&15;
                        RemoteClient.lightApplied(mc.level,mc.player.chunkPosition().x+(column&3)-2,mc.player.chunkPosition().z+(column>>2)-2);
                    }
                }
            }catch(ReflectiveOperationException ex){throw new IllegalStateException(ex);}
        }
        if(cruiseRoute!=null&&cruiseSegment<cruiseRoute.size()){
            if(Boolean.getBoolean("voxyDistant.cpuCheck")){cameraX=mc.player.getX();cameraZ=mc.player.getZ();}
            var point=cruiseRoute.get(cruiseSegment).getAsJsonArray();double x=point.get(0).getAsDouble()*16,z=point.get(1).getAsDouble()*16,dx=x-cameraX,dz=z-cameraZ,distance=Math.hypot(dx,dz),step=cruiseSpeed/20;
            if(distance<=step){cameraX=x;cameraZ=z;cruiseSegment++;}else{cameraX+=dx/distance*step;cameraZ+=dz/distance*step;}
            if(Boolean.getBoolean("voxyDistant.cpuCheck")){var p=mc.player;p.move(net.minecraft.world.entity.MoverType.SELF,new net.minecraft.world.phys.Vec3(cameraX-p.getX(),0,cameraZ-p.getZ()));p.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);p.connection.send(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.Pos(p.getX(),p.getY(),p.getZ(),p.onGround()));}
        }
        if(Boolean.getBoolean("voxyDistant.fixedCamera")&&Minecraft.getInstance().player!=null){var p=Minecraft.getInstance().player;p.setPos(cameraX,cameraY,cameraZ);p.setYRot(cameraYaw);p.setXRot(cameraPitch);
            if(cruiseRoute!=null&&cruiseSegment<cruiseRoute.size())p.connection.send(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.Pos(cameraX,cameraY,cameraZ,p.onGround()));}
        if(Boolean.getBoolean("voxyDistant.cpuCheck")&&mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen)mc.setScreen(null);
        if(ObjectPerformanceProbe.acceptanceRecording())return;
        long now=System.nanoTime();if(now-lastSample<1_000_000_000)return;lastSample=now;
        try {
            // A Windows reader can deny replacement of an open file. Keep complete state records.
            TransportMetrics.sample();
            Files.writeString(LodBenchmark.OUTPUT.resolve("states.jsonl"),json.toJson(state())+"\n",StandardOpenOption.CREATE,StandardOpenOption.APPEND);
            if(mc.screen instanceof ConnectScreen)System.out.println("DISTANT_LOGIN_STATE "+json.toJson(state()));
            Path control=LodBenchmark.OUTPUT.resolve("client-command.json");
            if(Files.exists(control)) {
                var request=json.fromJson(Files.readString(control),JsonObject.class);String id=request.get("id").getAsString();
                // Consume before acknowledging; the next command then has no reader or old target.
                Files.delete(control);
                if(!id.equals(lastCommand)){
                    if(!id.matches("[A-Za-z0-9_-]{1,100}"))throw new IllegalArgumentException("Invalid acceptance command id");
                    lastCommand=id;String command=request.get("command").getAsString();
                    try{
                        if(command.equals("preparation-overlap")){ack(id,"ok",PreparationOverlapProbe.command(request));return;}
                        if(command.equals("p0-status")||command.equals("p0-window")){ack(id,"ok",ObjectPerformanceProbe.acceptanceCommand(request));return;}
                        if(command.equals("water-geometry")){ack(id,"ok",WaterGeometrySnapshot.command(request));return;}
                        if(command.equals("objects")) {
                            ack(id,"ok",objectProbe.apply(request));
                        } else
                        if(command.equals("connect")){
                            if(!state().get("ready").getAsBoolean())throw new IllegalStateException("Client title screen not ready");
                            String address=request.has("address")?request.get("address").getAsString():System.getProperty("voxyDistant.benchmarkServer","127.0.0.1:25576");
                            ConnectScreen.startConnecting(new TitleScreen(),mc,ServerAddress.parseString(address),new ServerData("LOD Acceptance",address,false),false);
                        }
                        else if(command.equals("open-world")){
                            if(!state().get("ready").getAsBoolean())throw new IllegalStateException("Client title screen not ready");
                            mc.createWorldOpenFlows().loadLevel(new TitleScreen(),request.get("world").getAsString());
                        }
                        else if(command.equals("voxy-import")){
                            if(!net.minecraftforge.client.ClientCommandHandler.runCommand("voxy import current"))throw new IllegalStateException("Voxy import command not handled");
                            var instance=me.cortex.voxy.commonImpl.VoxyCommon.getInstance();voxyImportManager=instance.getImportManager();
                            voxyImportTasks=me.cortex.voxy.commonImpl.ImportManager.class.getDeclaredField("activeImporters");voxyImportTasks.setAccessible(true);
                            synchronized(voxyImportManager){
                                var tasks=(Map<?,?>)voxyImportTasks.get(voxyImportManager);
                                if(tasks.size()!=1)throw new IllegalStateException("Voxy import did not start");
                                var importer=Class.forName("me.cortex.voxy.commonImpl.ImportManager$ImportTask").getDeclaredField("importer");importer.setAccessible(true);
                                voxyImporter=importer.get(tasks.values().iterator().next());
                            }
                            var saving=me.cortex.voxy.commonImpl.VoxyInstance.class.getDeclaredField("savingService");saving.setAccessible(true);
                            voxySaving=(me.cortex.voxy.common.world.service.SectionSavingService)saving.get(instance);
                        }
                        else if(command.equals("receive")){
                            if(mc.level==null||RemoteClient.greeting()==null)throw new IllegalStateException("World or LOD handshake not ready");
                            boolean pauseMenu=request.has("pause_menu")&&request.get("pause_menu").getAsBoolean();
                            if(Boolean.getBoolean("voxyDistant.fixedCamera")){mc.options.pauseOnLostFocus=pauseMenu;mc.setScreen(null);}
                            recording=Boolean.getBoolean("voxyDistant.recordProcess");DistantConfig.RECEIVE.set(true);
                            if(pauseMenu)mc.pauseGame(false);
                        }
                        else if(command.equals("receive-disable")){DistantConfig.RECEIVE.set(false);}
                        else if(command.equals("window-background")){mc.options.pauseOnLostFocus=true;mc.setScreen(null);org.lwjgl.glfw.GLFW.glfwIconifyWindow(mc.getWindow().getWindow());}
                        else if(command.equals("window-foreground")){org.lwjgl.glfw.GLFW.glfwRestoreWindow(mc.getWindow().getWindow());org.lwjgl.glfw.GLFW.glfwFocusWindow(mc.getWindow().getWindow());mc.setScreen(null);}
                        else if(command.equals("respawn")){mc.player.respawn();}
                        else if(command.equals("rebuild-index")){if(!net.minecraftforge.client.ClientCommandHandler.runCommand("voxydistant rebuildindex"))throw new IllegalStateException("Index command not handled");}
                        else if(command.equals("discovery-state")){
                            var currentField=RemoteClient.class.getDeclaredField("session");currentField.setAccessible(true);Object current=currentField.get(null);
                            ((ThreadPoolExecutor)LodMetrics.field(current,"worker")).execute(()->{
                                var details=new JsonObject();details.addProperty("regions",((Map<?,?>)LodMetrics.field(LodMetrics.field(current,"discovery"),"regions")).size());
                                details.addProperty("generation",(int)LodMetrics.field(current,"generation"));details.addProperty("center",(int)LodMetrics.field(current,"x"));
                                mc.execute(()->{try{ack(id,"ok",details);}catch(IOException ex){throw new UncheckedIOException(ex);}});
                            });
                        }
                        else if(command.equals("identity-cache")){
                            var world=dev.voxydistant.compat.VoxyBridge.acquire(mc.level);
                            try{
                                var stamp=world.getCoverage().column(0,0,mc.level.getMinSection(),mc.level.getMaxSection());
                                var details=state();details.addProperty("cache_version",stamp.version());details.addProperty("cache_level",stamp.level());ack(id,"ok",details);
                            }finally{world.releaseRef();}
                        }
                        else if(command.equals("auto-ingest")){me.cortex.voxy.client.config.VoxyConfig.CONFIG.ingestEnabled=request.get("enabled").getAsBoolean();}
                        else if(command.equals("rebuild-options")){
                            var config=me.cortex.voxy.common.config.NoxyRenderConfig.CONFIG;
                            config.incrementalSeasonUpdates=request.get("incremental").getAsBoolean();
                            if(config.waitForModels!=request.get("models").getAsBoolean()||config.budgetModelUploads!=request.get("models").getAsBoolean())throw new IllegalStateException("Change model options through rebuild-ui-change so renderer reloads");
                            config.waitForModels=request.get("models").getAsBoolean();config.budgetModelUploads=config.waitForModels;
                            config.rebuildDiagnostics=false;
                            mc.options.framerateLimit().set(60);mc.getWindow().setFramerateLimit(60);
                        }
                        else if(command.equals("rebuild-season")){
                            mc.player.connection.sendCommand("season set "+request.get("season").getAsString());
                        }
                        else if(command.equals("rebuild-ui")){
                            var screen=new me.jellysquid.mods.sodium.client.gui.SodiumOptionsGUI(mc.screen);mc.setScreen(screen);
                            var pages=(java.util.List<me.jellysquid.mods.sodium.client.gui.options.OptionPage>)LodMetrics.field(screen,"pages");
                            var performance=pages.stream().filter(p->p.getName().getString().contains("Performance")||p.getOptions().stream().anyMatch(opt->opt.getName().getString().contains("Season"))).findFirst().orElseThrow();screen.setPage(performance);
                            if(mc.screen instanceof org.embeddedt.embeddium.gui.EmbeddiumVideoOptionsScreen modern){
                                var selected=modern.getClass().getDeclaredField("tabFrameSelectedTab");selected.setAccessible(true);((java.util.concurrent.atomic.AtomicReference<net.minecraft.network.chat.Component>)selected.get(null)).set(pages.stream().filter(p->p.getName().getString().equals("Noxy Performance")).findFirst().orElseThrow().getName());modern.rebuildUI();
                            }
                            var details=state();details.add("ui_options",json.toJsonTree(pages.stream().flatMap(p->p.getOptions().stream()).map(opt->opt.getName().getString()+"="+opt.getValue()).toList()));ack(id,"ok",details);
                        }
                        else if(command.equals("rebuild-ui-change")){
                            var screen=mc.screen;
                            var pages=(java.util.List<me.jellysquid.mods.sodium.client.gui.options.OptionPage>)LodMetrics.field(screen,"pages");
                            var options=pages.stream().flatMap(p->p.getOptions().stream()).toList();
                            for(var entry:request.getAsJsonObject("values").entrySet()){
                                var option=(me.jellysquid.mods.sodium.client.gui.options.Option)options.stream().filter(opt->opt.getName().getString().contains(entry.getKey())).findFirst().orElseThrow();option.setValue(option.getValue() instanceof Boolean?entry.getValue().getAsBoolean():entry.getValue().getAsInt());
                            }
                            var method=screen.getClass().getDeclaredMethod(request.get("apply").getAsBoolean()?"applyChanges":"undoChanges");method.setAccessible(true);method.invoke(screen);
                        }
                        else if(command.equals("prediction-toggle")){DistantConfig.MOVEMENT_PREDICTION.set(request.get("enabled").getAsBoolean());}
                        else if(command.equals("cpu-view")){mc.options.pauseOnLostFocus=false;mc.options.enableVsync().set(false);mc.getWindow().updateVsync(false);mc.options.framerateLimit().set(260);mc.getWindow().setFramerateLimit(260);mc.setScreen(null);mc.player.setYRot(0);mc.player.setXRot(15);}
                        else if(command.equals("model-window-reset")){if(!NoxyModelMetrics.ENABLED)throw new IllegalStateException("Model metrics disabled");NoxyModelMetrics.resetWindow();}
                        else if(command.equals("model-burst")){if(!NoxyModelMetrics.ENABLED)throw new IllegalStateException("Model metrics disabled");NoxyModelMetrics.burst();}
                        else if(command.equals("model-status")){if(!NoxyModelMetrics.ENABLED)throw new IllegalStateException("Model metrics disabled");}
                        else if(command.equals("model-biomes")){NoxyModelMetrics.biomes();}
                        else if(command.equals("model-resources")){var details=state();NoxyModelMetrics.resources(details);ack(id,"ok",details);}
                        else if(command.equals("natural-leaves")){
                            var config=me.cortex.voxy.client.config.VoxyConfig.CONFIG;
                            var setting=config.getClass().getField("naturalLeaves");setting.setBoolean(config,request.get("enabled").getAsBoolean());config.save();
                            dev.voxydistant.compat.VoxyBridge.resetRenderer();
                            var renderer=me.cortex.voxy.client.core.IGetVoxyRenderSystem.getNullable();
                            var models=(me.cortex.voxy.client.core.model.ModelBakerySubsystem)LodMetrics.field(renderer,"modelService");
                            if((boolean)LodMetrics.field(models.factory.bakery2,"naturalLeaves")!=request.get("enabled").getAsBoolean())throw new AssertionError("Leaf option did not rebuild the bakery");
                        }
                        else if(command.equals("gpu-timing")){me.cortex.voxy.client.core.util.GPUTiming.INSTANCE.setEnabled(request.get("enabled").getAsBoolean());}
                        else if(command.equals("profile-render")){
                            var start=Class.forName("dev.renderbench.RenderBench").getDeclaredMethod("start",int.class,int.class,boolean.class,boolean.class,int.class,boolean.class);
                            start.setAccessible(true);
                            start.invoke(null,request.get("seconds").getAsInt(),4,true,false,5,true);
                        }
                        else if(command.equals("fullscreen")){mc.getWindow().toggleFullScreen();}
                        else if(command.equals("shadow-mask-check")){ShadowMaskCheck.run();}
                        else if(command.equals("resource-reload")){mc.reloadResourcePacks();}
                        else if(command.equals("bogey-provider-check")){
                            var type=request.get("type").getAsString();var style=request.get("style").getAsString();var size=request.get("size").getAsString();var entry=dev.voxydistant.api.client.BogeyModels.find(type,style,size);if(entry==null)throw new AssertionError("missing provider "+style+"/"+size);var model=entry.factory().get();var random=net.minecraft.util.RandomSource.create();var vertices=new java.util.ArrayList<java.util.List<org.joml.Vector3f>>();
                            for(int part=0;part<model.parts();part++){var points=new java.util.ArrayList<org.joml.Vector3f>();random.setSeed(42);for(var layer:model.model(part).getRenderTypes(model.state(part),random,model.data()))for(int face=-1;face<6;face++){random.setSeed(42);for(var quad:model.model(part).getQuads(model.state(part),face<0?null:net.minecraft.core.Direction.values()[face],random,model.data(),layer)){int[] data=quad.getVertices();int stride=data.length/4;for(int v=0;v<4;v++){int offset=v*stride;points.add(new org.joml.Vector3f(Float.intBitsToFloat(data[offset]),Float.intBitsToFloat(data[offset+1]),Float.intBitsToFloat(data[offset+2])));}}}vertices.add(points);}
                            float maxRadius=0;int matrices=0;for(int degrees:new int[]{0,90,180,270}){var pose=model.pose(Math.toRadians(degrees));if(pose.transforms().length!=model.parts())throw new AssertionError("pose part count");for(int part=0;part<model.parts();part++){var matrix=pose.transforms()[part];float determinant=matrix.determinant();if(!matrix.isFinite()||!Float.isFinite(determinant)||Math.abs(determinant)<1e-8)throw new AssertionError("invalid pose "+style+" part="+part+" phase="+degrees);matrices++;for(var vertex:vertices.get(part)){float radius=matrix.transformPosition(vertex,new org.joml.Vector3f()).length();if(!Float.isFinite(radius)||radius>model.radius()+.001)throw new AssertionError("radius exceeded "+style+" part="+part+" phase="+degrees+" radius="+radius+" limit="+model.radius());maxRadius=Math.max(maxRadius,radius);}}}
                            var details=new JsonObject();details.addProperty("parts",model.parts());details.addProperty("matrices",matrices);details.addProperty("maxRadius",maxRadius);details.addProperty("declaredRadius",model.radius());ack(id,"ok",details);
                        }
                        else if(command.equals("track-range-check")){
                            var type=Class.forName("dev.voxydistant.client.objects.TrackClient");var method=type.getDeclaredMethod("inNearRange",net.minecraft.core.BlockPos.class,me.jellysquid.mods.sodium.client.render.viewport.CameraTransform.class,float.class);method.setAccessible(true);int checks=0;
                            for(int sign:new int[]{-1,1})for(double offset:new double[]{31.99,32,32.01}){
                                double x=sign>0?16+offset:-offset;var camera=new me.jellysquid.mods.sodium.client.render.viewport.CameraTransform(x,8,-.125);boolean actual=(boolean)method.invoke(null,net.minecraft.core.BlockPos.ZERO,camera,32f);
                                float dx=sign>0?(float)(x-16):(float)-x;boolean expected=org.embeddedt.embeddium.api.render.chunk.RenderSectionDistanceFilter.DEFAULT.isWithinDistance(dx,0,0,32f);if(actual!=expected)throw new AssertionError("near boundary differs sign="+sign+" offset="+offset);checks++;
                            }var details=state();details.addProperty("rangeChecks",checks);ack(id,"ok",details);
                        }
                        else if(command.equals("actor-flight")){mc.player.getAbilities().flying=request.get("enabled").getAsBoolean();mc.player.onUpdateAbilities();}
                        else if(command.equals("player-mode")){var details=new JsonObject();details.addProperty("mode",mc.gameMode.getPlayerMode().getName());ack(id,"ok",details);}
                        else if(command.equals("disconnect")){if(mc.level==null)throw new IllegalStateException("Not in a world");mc.level.disconnect();mc.clearLevel();mc.setScreen(new TitleScreen());}
                        else if(command.equals("quit")){mc.stop();}
                        else if(command.equals("reload")){DistantConfig.reload();}
                        else if(command.equals("renderer")){dev.voxydistant.compat.VoxyBridge.resetRenderer();}
                        else if(command.equals("worker-allocation-check")){
                            var config=me.cortex.voxy.client.config.VoxyConfig.CONFIG;
                            int previous=config.serviceThreads;
                            try{
                                config.serviceThreads=6;
                                var instance=me.cortex.voxy.commonImpl.VoxyCommon.getInstance();instance.updateDedicatedThreads();
                                var pool=instance.getThreadPool();
                                int dedicated=((List<?>)LodMetrics.field(pool,"threads")).size();
                                int borrowed=0;
                                if(!config.dontUseSodiumBuilderThreads){
                                    var renderer=(me.cortex.voxy.client.mixin.sodium.AccessorSodiumWorldRenderer)me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer.instanceNullable();
                                    var builder=renderer.getRenderSectionManager().getBuilder();
                                    Object block=LodMetrics.field(LodMetrics.field(builder,"queue"),"voxy$semaphoreBlock");
                                    if(block!=null&&LodMetrics.field(block,"man")==pool.groupSemaphore)borrowed=builder.getTotalThreadCount();
                                }
                                if(dedicated!=Math.max(1,6-borrowed))throw new AssertionError("Worker allocation: dedicated="+dedicated+", borrowed="+borrowed);
                                var details=state();details.addProperty("dedicated_workers",dedicated);details.addProperty("borrowed_workers",borrowed);ack(id,"ok",details);
                            }finally{config.serviceThreads=previous;me.cortex.voxy.commonImpl.VoxyCommon.getInstance().updateDedicatedThreads();}
                        }
                        else if(command.equals("identity-performance")){
                            var hello=RemoteClient.greeting();var measurements=new com.google.gson.JsonArray();
                            for(int sample=0;sample<3;sample++){
                                long started=System.nanoTime();dev.voxydistant.compat.VoxyBridge.resetRenderer();long renderer=System.nanoTime()-started;
                                started=System.nanoTime();RemoteClient.hello(new dev.voxydistant.network.Protocol.Hello(hello.world()+"-"+sample,hello.dimension(),hello.radius(),hello.minY(),hello.maxY(),hello.bands()));
                                var measurement=new JsonObject();measurement.addProperty("renderer_ms",renderer/1e6);measurement.addProperty("identity_ms",(System.nanoTime()-started)/1e6);measurements.add(measurement);
                            }
                            RemoteClient.hello(hello);var details=state();details.add("measurements",measurements);ack(id,"ok",details);
                        }
                        else if(command.equals("local-server-command")){
                            var server=mc.getSingleplayerServer();
                            server.execute(()->server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),request.get("commandLine").getAsString()));
                        }
                        else if(command.equals("identity-lan")){
                            mc.getSingleplayerServer().setUsesAuthentication(false);
                            if(!mc.getSingleplayerServer().publishServer(net.minecraft.world.level.GameType.CREATIVE,false,request.get("port").getAsInt()))throw new IllegalStateException("LAN publication failed");
                        }
                        else if(command.equals("fov")){mc.options.fov().set(request.get("degrees").getAsInt());}
                        else if(command.equals("entity-distance")){mc.options.entityDistanceScaling().set(request.get("scale").getAsDouble());}
                        else if(command.equals("object-capacity")){DistantConfig.OBJECT_LIMIT.set(request.get("count").getAsInt());}
                        else if(command.equals("object-enabled")){DistantConfig.OBJECTS.set(request.get("enabled").getAsBoolean());}
                        else if(command.equals("track-enabled")){DistantConfig.TRACKS.set(request.get("enabled").getAsBoolean());}
                        else if(command.equals("track-simplify")){DistantConfig.TRACK_SIMPLIFY.set(request.get("enabled").getAsBoolean());}
                        else if(command.equals("track-capacity")){DistantConfig.TRACK_LIMIT.set(request.get("curves").getAsInt());DistantConfig.TRACK_CHUNK_LIMIT.set(request.get("chunks").getAsInt());}
                        else if(command.equals("track-target")){TrackTargetProbe.target=new net.minecraft.core.BlockPos(request.get("x").getAsInt(),request.get("y").getAsInt(),request.get("z").getAsInt());}
                        else if(command.equals("track-pose-backlog")){
                            var connection=mc.getConnection().getConnection();
                            int epoch=((Number)dev.voxydistant.client.objects.ObjectClient.diagnostics().get("wireEpoch")).intValue();
                            for(int n=0;n<128;n++){
                                var key=new dev.voxydistant.objects.create.TrackData.ChunkKey(mc.level.dimension().location(),n-64,100);
                                var block=new dev.voxydistant.objects.create.TrackData.Block(2048<<8,com.simibubi.create.AllBlocks.TRACK.getDefaultState());
                                dev.voxydistant.client.objects.ObjectClient.receive(connection,new dev.voxydistant.objects.TrackPackets.StraightAdded(epoch,new dev.voxydistant.objects.create.TrackData.StraightChunk(key,1,java.util.List.of(block),0)));
                            }
                        }
                        else if(command.equals("track-rapid-toggle")){DistantConfig.TRACKS.set(false);dev.voxydistant.client.objects.ObjectClient.tick();DistantConfig.TRACKS.set(true);dev.voxydistant.client.objects.ObjectClient.tick();}
                        else if(command.equals("track-state")){
                            var tracks=new com.google.gson.JsonArray();
                            var manager=dev.engine_room.flywheel.api.visualization.VisualizationManager.get(mc.level);
                            var positions=new java.util.ArrayList<net.minecraft.core.BlockPos>(java.util.List.of(new net.minecraft.core.BlockPos(-16,0,0),new net.minecraft.core.BlockPos(-32,0,16),new net.minecraft.core.BlockPos(-16,12,64),new net.minecraft.core.BlockPos(-32,12,80)));
                            if(request.has("positions"))for(var entry:request.getAsJsonArray("positions")){var coordinates=entry.getAsJsonArray();positions.add(new net.minecraft.core.BlockPos(coordinates.get(0).getAsInt(),coordinates.get(1).getAsInt(),coordinates.get(2).getAsInt()));}
                            for(var pos:positions){
                                var item=new JsonObject();item.addProperty("position",pos.toShortString());
                                boolean loaded=mc.level.hasChunk(pos.getX()>>4,pos.getZ()>>4);item.addProperty("chunkLoaded",loaded);
                                var block=loaded?mc.level.getBlockEntity(pos):null;
                                item.addProperty("trackBlockEntity",block instanceof com.simibubi.create.content.trains.track.TrackBlockEntity);
                                if(block instanceof com.simibubi.create.content.trains.track.TrackBlockEntity track)item.addProperty("connections",track.getConnections().size());
                                item.addProperty("flywheelSupported",dev.engine_room.flywheel.api.visualization.VisualizationManager.supportsVisualization(mc.level));
                                item.addProperty("activeVisual",manager!=null&&manager.blockEntities() instanceof dev.engine_room.flywheel.impl.visualization.VisualManagerImpl<?,?> visuals&&visuals.getStorage() instanceof dev.engine_room.flywheel.impl.visualization.storage.BlockEntityStorage storage&&storage.visualAtPos(pos.asLong())!=null);
                                tracks.add(item);
                            }
                            var details=state();details.add("trackEndpoints",tracks);details.add("trackProjection",new com.google.gson.Gson().toJsonTree(ObjectPerformanceProbe.trackProjection));details.add("trackTarget",TrackTargetProbe.latest);ack(id,"ok",details);
                        }
                        else if(command.equals("object-rapid-reentry")){DistantConfig.OBJECTS.set(false);dev.voxydistant.client.objects.ObjectClient.tick();DistantConfig.OBJECTS.set(true);dev.voxydistant.client.objects.ObjectClient.tick();}
                        else if(command.equals("render-distance")){mc.options.renderDistance().set(request.get("chunks").getAsInt());mc.levelRenderer.needsUpdate();}
                        else if(command.equals("scoping")){boolean enabled=request.get("enabled").getAsBoolean();mc.options.keyUse.setDown(enabled);if(enabled)mc.gameMode.useItem(mc.player,net.minecraft.world.InteractionHand.MAIN_HAND);else mc.gameMode.releaseUsingItem(mc.player);}
                        else if(command.equals("turn")){cameraYaw+=90;}
                        else if(command.equals("move-camera")){cruiseRoute=null;cameraX=request.get("x").getAsDouble();cameraZ=request.get("z").getAsDouble();if(request.has("y"))cameraY=request.get("y").getAsDouble();if(request.has("pitch"))cameraPitch=request.get("pitch").getAsFloat();if(request.has("yaw"))cameraYaw=request.get("yaw").getAsFloat();mc.player.setPos(cameraX,cameraY,cameraZ);}
                        else if(command.equals("receive-radius")){DistantConfig.RECEIVE_RADIUS.set(request.get("radius").getAsInt());}
                        else if(command.equals("cruise")){cruiseRoute=request.getAsJsonArray("waypoints");cruiseSegment=0;cruiseSpeed=request.has("speed")?request.get("speed").getAsDouble():22;}
                        else if(command.equals("prediction-local")){mc.options.pauseOnLostFocus=false;mc.setScreen(null);DistantConfig.RECEIVE.set(false);DistantConfig.ENABLED.set(true);DistantConfig.RADIUS.set(24);}
                        else if(command.equals("local-disable")){holdLocalPause=false;mc.setScreen(null);DistantConfig.ENABLED.set(false);}
                        else if(command.equals("local-cache-setup")){
                            mc.options.pauseOnLostFocus=false;mc.setScreen(null);mc.options.renderDistance().set(2);
                            me.cortex.voxy.client.config.VoxyConfig.CONFIG.ingestEnabled=true;
                            DistantConfig.ENABLED.set(true);DistantConfig.RADIUS.set(8);
                            DistantConfig.MOVEMENT_PREDICTION.set(false);
                            mc.getSingleplayerServer().execute(()->mc.getSingleplayerServer().getPlayerList().setViewDistance(2));
                        }
                        else if(command.equals("local-route-setup")){
                            mc.getSingleplayerServer().execute(()->{
                                var player=mc.getSingleplayerServer().getPlayerList().getPlayer(mc.player.getUUID());
                                player.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
                                player.teleportTo(0,180,0);
                            });
                        }
                        else if(command.equals("local-cache-check")){
                            mc.getSingleplayerServer().submit(()->{try{LocalCacheCheck.run(mc.getSingleplayerServer().overworld());}catch(Exception ex){throw new java.util.concurrent.CompletionException(ex);}}).whenComplete((unused,error)->mc.execute(()->{
                                try{var details=state();if(error!=null)details.addProperty("error",error.toString());ack(id,error==null?"ok":"error",details);}catch(IOException ex){throw new UncheckedIOException(ex);}
                            }));
                        }
                        else if(command.equals("local-pause")){holdLocalPause=true;mc.setScreen(new net.minecraft.client.gui.screens.PauseScreen(true));}
                        else if(command.equals("local-resume")){holdLocalPause=false;mc.setScreen(null);}
                        else if(command.equals("mask-off")){System.setProperty("voxyDistant.maskBypass","true");}
                        else if(command.equals("mask-on")){System.setProperty("voxyDistant.maskBypass","false");}
                        else if(command.equals("audit")){
                            auditCursor=0;auditedLevels=new int[6];auditedInsufficient=0;
                            if(Boolean.getBoolean("voxyDistant.nodeDiagnostic")){
                                var renderer=me.cortex.voxy.client.core.IGetVoxyRenderSystem.getNullable();
                                var manager=LodMetrics.field(renderer,"nodeManager");
                                var submit=manager.getClass().getDeclaredMethod("submitRequestBatch",int.class,me.cortex.voxy.common.util.MemoryBuffer.class);
                                submit.setAccessible(true);
                                submit.invoke(manager,0,new me.cortex.voxy.common.util.MemoryBuffer(8));
                            }
                        }
                        else if(command.equals("loaded-audit")){
                            var activeField=RemoteClient.class.getDeclaredField("session");activeField.setAccessible(true);Object active=activeField.get(null);
                            var engine=(me.cortex.voxy.common.world.WorldEngine)LodMetrics.field(active,"engine");var coverage=dev.voxydistant.compat.VoxyBridge.coverage(engine);
                            var details=state();int loaded=0,insufficient=0;var gaps=new com.google.gson.JsonArray();
                            for(int z=mc.player.chunkPosition().z-10;z<=mc.player.chunkPosition().z+10;z++)for(int x=mc.player.chunkPosition().x-10;x<=mc.player.chunkPosition().x+10;x++)if(mc.level.getChunkSource().getChunk(x,z,net.minecraft.world.level.chunk.ChunkStatus.FULL,false)!=null){
                                loaded++;var stamp=coverage.column(x,z,mc.level.getMinSection(),mc.level.getMaxSection());if(stamp.level()!=0){insufficient++;gaps.add(x+","+z+":"+stamp);}
                            }
                            details.addProperty("actual_loaded",loaded);details.addProperty("loaded_insufficient",insufficient);details.add("loaded_gaps",gaps);ack(id,"ok",details);
                        }
                        else if(command.equals("missing-version-check")){
                            MissingVersionCheck.run().whenComplete((details,error)->{
                                try{if(error!=null){details=state();details.addProperty("error",error.toString());}ack(id,error==null?"ok":"error",details);}
                                catch(IOException ex){throw new UncheckedIOException(ex);}
                            });
                        }
                        else if(command.equals("perf-probe")){ack(id,"ok",PerformanceProbe.sample());}
                        else if(command.equals("perf-recapture")){
                            var f=RemoteClient.class.getDeclaredField("session");f.setAccessible(true);Object active=f.get(null);
                            if(request.has("missing")&&request.get("missing").getAsBoolean())((Map<?,?>)LodMetrics.field(active,"versions")).remove(mc.player.chunkPosition().toLong());
                            RemoteClient.lightApplied(mc.level,mc.player.chunkPosition().x,mc.player.chunkPosition().z);
                        }
                        else if(command.equals("perf-gc")){System.gc();}
                        else if(command.equals("request-check")){
                            RequestCompletionCheck.run().whenComplete((unused,error)->{
                                try{var details=state();if(error!=null)details.addProperty("error",error.toString());ack(id,error==null?"ok":"error",details);}
                                catch(IOException ex){throw new UncheckedIOException(ex);}
                            });
                        }
                        else if(command.equals("screenshot")){capture=request;}
                        else if(command.startsWith("settings-")){try{SettingsClientCheck.command(request);}catch(ReflectiveOperationException ex){throw new IllegalStateException(ex);}}
                        else throw new IllegalArgumentException("Unknown acceptance command "+command);
                        if(!command.equals("bogey-provider-check")&&!command.equals("track-range-check")&&!command.equals("track-state")&&!command.equals("objects")&&!command.equals("player-mode")&&!command.equals("rebuild-ui")&&!command.equals("screenshot")&&!command.equals("request-check")&&!command.equals("perf-probe")&&!command.equals("missing-version-check")&&!command.equals("loaded-audit")&&!command.equals("discovery-state")&&!command.equals("local-cache-check")&&!command.equals("model-resources")&&!command.equals("identity-cache")&&!command.equals("identity-performance")&&!command.equals("worker-allocation-check"))ack(id,"ok",state());
                    }catch(RuntimeException ex){com.mojang.logging.LogUtils.getLogger().error("Client acceptance command failed: "+id,ex);var details=state();details.addProperty("error",ex.toString());ack(id,"error",details);}
                }
            }
            if(mc.getConnection()!=null) {
                Channel current=mc.getConnection().getConnection().channel();
                if(current!=channel) {
                    channel=current;
                    channel.pipeline().addFirst("lod-benchmark-bytes",new ChannelDuplexHandler(){
                        @Override public void channelRead(ChannelHandlerContext ctx,Object msg)throws Exception {if(msg instanceof ByteBuf b)incoming.addAndGet(b.readableBytes());super.channelRead(ctx,msg);}
                        @Override public void write(ChannelHandlerContext ctx,Object msg,ChannelPromise promise)throws Exception {if(msg instanceof ByteBuf b)outgoing.addAndGet(b.readableBytes());super.write(ctx,msg,promise);}
                    });
                }
            }
            var f=RemoteClient.class.getDeclaredField("session");f.setAccessible(true);Object session=f.get(null);
            long applied=0,received=0,memory=0,receiveLimit=0,snapshotLimit=0;int pending=0,queue=0,active=0,invalid=0,credit=0,fullRetry=0,retries=0;boolean scanning=false;
            if(session!=null) {
                receiveLimit=(long)LodMetrics.field(session,"receiveLimit");snapshotLimit=(long)LodMetrics.field(session,"snapshotLimit");credit=(int)LodMetrics.field(session,"networkCapacity");
                fullRetry=((Set<?>)LodMetrics.field(session,"fullRetry")).size();
                retries=Boolean.getBoolean("voxyDistant.cpuBaseline")?((dev.voxydistant.client.RetryQueue)LodMetrics.field(session,"retries")).size():(int)LodMetrics.field(session,"retryCount");
                applied=(long)LodMetrics.field(session,"applied");received=(long)LodMetrics.field(session,"received");memory=((AtomicLong)LodMetrics.field(session,"memory")).get();pending=((Map<?,?>)LodMetrics.field(session,"pending")).size();
                var worker=(ThreadPoolExecutor)LodMetrics.field(session,"worker");queue=worker.getQueue().size();active=worker.getActiveCount();
                if(Boolean.getBoolean("voxyDistant.cpuBaseline")){var discovery=LodMetrics.field(session,"discovery");var busy=discovery.getClass().getDeclaredMethod("busy");busy.setAccessible(true);scanning=(boolean)busy.invoke(discovery);invalid=((Set<?>)LodMetrics.field(session,"invalid")).size();}
                else{scanning=(boolean)LodMetrics.field(session,"scanning");invalid=(int)LodMetrics.field(session,"invalidCount");}
                if(auditedLevels!=null){
                    int radius=(int)LodMetrics.field(session,"radius"),width=radius*2+1;
                    var engine=(me.cortex.voxy.common.world.WorldEngine)LodMetrics.field(session,"engine");
                    var coverage=dev.voxydistant.compat.VoxyBridge.coverage(engine);
                    var lightField=RemoteClient.class.getDeclaredField("lightReady");lightField.setAccessible(true);var lightReady=(Set<?>)lightField.get(null);
                    for(int budget=0;budget<8192&&auditCursor<width*width;budget++,auditCursor++){
                        int dx=auditCursor%width-radius,dz=auditCursor/width-radius;
                        if(dx*dx+dz*dz>radius*radius)continue;
                        int x=mc.player.chunkPosition().x+dx,z=mc.player.chunkPosition().z+dz;
                        var stamp=coverage.column(x,z,mc.level.getMinSection(),mc.level.getMaxSection());auditedLevels[stamp.level()]++;
                        if(stamp.level()>((dev.voxydistant.config.DistanceBands)LodMetrics.field(session,"bands")).select(x,z,mc.player.chunkPosition().x,mc.player.chunkPosition().z)){
                            auditedInsufficient++;long p=net.minecraft.world.level.ChunkPos.asLong(x,z);
                            System.out.println("DISTANT_AUDIT_INSUFFICIENT x="+x+" z="+z+" stamp="+stamp+" loaded="+((Set<?>)LodMetrics.field(session,"loadedFull")).contains(p)+" version="+((Map<?,?>)LodMetrics.field(session,"versions")).get(p)+" capture="+((Map<?,?>)LodMetrics.field(session,"captures")).get(p)+" light="+lightReady.contains(p)+" actual="+(mc.level.getChunkSource().getChunk(x,z,net.minecraft.world.level.chunk.ChunkStatus.FULL,false)!=null));
                        }
                        if(stamp.level()==5)System.out.println("DISTANT_AUDIT_MISSING x="+x+" z="+z+" full_retry="+fullRetry+" queue="+queue+" active="+active);
                    }
                    if(auditCursor==width*width){
                        Files.writeString(LodBenchmark.OUTPUT.resolve("coverage.json"),"{\"radius\":"+radius+",\"insufficient\":"+auditedInsufficient+",\"level_counts\":"+Arrays.toString(auditedLevels)+"}");auditedLevels=null;
                        var diagnostic=new StringBuilder();
                        diagnostic.append("fullRetry=").append(((Set<?>)LodMetrics.field(session,"fullRetry")).size()).append(" versions=").append(((Map<?,?>)LodMetrics.field(session,"versions")).size()).append('\n');
                        var renderer=me.cortex.voxy.client.core.IGetVoxyRenderSystem.getNullable();diagnostic.append("same render engine=").append(renderer!=null&&LodMetrics.field(renderer,"worldIn")==engine).append('\n');
                        if(renderer!=null){var lines=new ArrayList<String>();renderer.addDebugInfo(lines);diagnostic.append(String.join("\n",lines)).append('\n');}
                        Files.writeString(LodBenchmark.OUTPUT.resolve("diagnostics.txt"),diagnostic);
                    }
                }
            }
            int meshQueue=0,geometrySections=0;long geometryBytes=0;
            var renderer=me.cortex.voxy.client.core.IGetVoxyRenderSystem.getNullable();
            if(renderer!=null){
                meshQueue=((me.cortex.voxy.client.core.rendering.building.RenderGenerationService)LodMetrics.field(renderer,"renderGen")).getTaskCount();
                geometryBytes=((me.cortex.voxy.client.core.rendering.hierachical.AsyncNodeManager)LodMetrics.field(renderer,"nodeManager")).getUsedGeometryCapacity();
                geometrySections=((me.cortex.voxy.client.core.rendering.section.geometry.IGeometryData)LodMetrics.field(renderer,"geometryData")).getSectionCount();
            }
            var os=(com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
            if(voxyImporter!=null){
                boolean importing;synchronized(voxyImportManager){importing=!((Map<?,?>)voxyImportTasks.get(voxyImportManager)).isEmpty();}
                importSamples.printf(Locale.ROOT,"%d,%d,%b,%s,%s,%s,%d,%d,%d,%d%n",System.currentTimeMillis(),now,importing,
                        LodMetrics.field(voxyImporter,"chunksProcessed"),LodMetrics.field(voxyImporter,"totalChunks"),LodMetrics.field(voxyImporter,"estimatedTotalChunks"),
                        ((Collection<?>)LodMetrics.field(voxyImporter,"jobQueue")).size(),((me.cortex.voxy.common.thread.Service)LodMetrics.field(voxyImporter,"service")).numJobs(),
                        voxySaving.getTaskCount(),me.cortex.voxy.common.util.MemoryBuffer.getTotalSize());
                importSamples.flush();
            }
            var instance=me.cortex.voxy.commonImpl.VoxyCommon.getInstance();int savingJobs=instance==null?0:((me.cortex.voxy.common.world.service.SectionSavingService)savingField.get(instance)).getTaskCount();
            long storageSaves=((java.util.concurrent.atomic.LongAdder)storageSaveCount.get(me.cortex.voxy.common.world.remote.RemoteLodDiagnostics.Metric.CLIENT_STORAGE_SAVE)).sum();
            samples.printf(Locale.ROOT,"%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s,%s,%d,%d%n",now,incoming.get(),outgoing.get(),ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),os.getProcessCpuTime(),applied,received,memory,pending,queue,active,scanning,invalid,meshQueue,geometryBytes,geometrySections,receiveLimit,snapshotLimit,credit,fullRetry,retries,RemoteClient.status(),session==null?"":LodMetrics.field(session,"requestState"),savingJobs,storageSaves);
            var bean=ManagementFactory.getThreadMXBean();for(var info:bean.dumpAllThreads(false,false))threads.printf(Locale.ROOT,"%d,%d,%s,%d%n",now,info.getThreadId(),info.getThreadName(),bean.getThreadCpuTime(info.getThreadId()));
            frames.flush();samples.flush();threads.flush();LodMetrics.flush();
        }catch(IOException|ReflectiveOperationException ex){throw new IllegalStateException(ex);}
    }
}
