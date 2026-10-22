package dev.voxydistant.smoke;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.voxydistant.client.objects.ObjectClient;
import dev.voxydistant.objects.ObjectPackets;
import dev.voxydistant.objects.PlayerArmor;
import dev.voxydistant.objects.PoseTimeline;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.lwjgl.opengl.GL33C.*;

/** Explicit smoke-only synthetic directory and bounded asynchronous timing. Never ships in the mod. */
public final class ObjectPerformanceProbe {
    public static final boolean ENABLED = Boolean.getBoolean("voxyDistant.objectPerf");
    private static final Path OUTPUT = Path.of(System.getProperty("voxyDistant.benchmarkOutput", ".logs"));
    private static final Samples TICK = new Samples(), CLIENT = new Samples(), FRAME = new Samples(), SUBMIT = new Samples(), GPU = new Samples();
    private static final int[] QUERIES = new int[16];
    private static final boolean[] PENDING = new boolean[8];
    private static boolean allocated, finishing;
    private static volatile boolean recording;
    private static int activeQuery = -1, queryDrops, visibleMin, visibleMax, drawMin, drawMax, count, epoch, currentDraws;
    private static int visibleVehicleMin, visibleVehicleMax;
    private static String scene = "players";
    private static long tick, startTime, stopTime;
    private static long pendingTickNanos;
    private static long trackCaptureMax,trackCaptureTotal,trackUploadMax,trackUploadTotal,trackUploadBytesMax,trackUploadBytesTotal;
    private static long trackCaptureItemMax,trackBuildMax;
    private static boolean trackCaptureItemAvailable;
    public static final float[] trackProjection = new float[4];
    private static int commandTicks;
    private static String lastCommand = "", reportId;
    private static Connection source;
    private static double x, y, z, spacing, speed;
    private static float yaw;
    private static final Set<Integer> TEXTURES = new HashSet<>();

    // Reuse the smoke probe for short acceptance checks of the installed render chain.
    public static final boolean ACCEPTANCE = Boolean.getBoolean("voxyDistant.renderAcceptance");
    private static boolean acceptanceRecording, acceptanceInner;
    private static final boolean BEACON_DIAGNOSTICS=Boolean.getBoolean("noxy.beaconCorePrototype");
    private static final int[] acceptanceQueries = new int[ACCEPTANCE ? 64 : 0];
    private static final int[] acceptancePending = new int[ACCEPTANCE ? 8 : 0];
    private static final long[][] acceptanceSamples = new long[ACCEPTANCE ? 65536 : 0][11];
    private static long acceptanceLocalStart,acceptanceLocalNanos;
    private static int acceptanceLocalMask;
    private static long acceptanceFeatureCpu,acceptanceFeatureStart,acceptanceLateStart,acceptanceExistingStart;
    private static final java.util.Map<Integer, Boolean> acceptancePrograms = new java.util.HashMap<>();
    private static boolean acceptancePatched;
    private static int acceptanceCount, acceptanceSlot, acceptanceDrops;
    private static long acceptanceFrame, acceptanceStart, acceptanceDeadline, acceptanceTickStart, acceptanceTickEnd;
    private static long acceptanceOpaque, acceptanceTranslucent, acceptanceFinish, acceptanceObjectDraws;
    private static me.cortex.voxy.client.core.rendering.Viewport<?> acceptanceView;

    public static boolean acceptanceRecording() { return acceptanceRecording; }
    public static long beaconNativeChestDraws;
    public static void acceptanceFeature(boolean start){if(!acceptanceRecording||!BEACON_DIAGNOSTICS)return;if(start)acceptanceFeatureStart=System.nanoTime();else acceptanceFeatureCpu+=System.nanoTime()-acceptanceFeatureStart;}
    public static void acceptanceLateCpu(boolean start){if(!acceptanceRecording||!BEACON_DIAGNOSTICS)return;if(start)acceptanceLateStart=System.nanoTime();else acceptanceFeatureCpu+=System.nanoTime()-acceptanceLateStart;}
    public static void acceptanceExistingCpu(boolean start){if(!acceptanceRecording||!BEACON_DIAGNOSTICS||acceptanceLateStart==0)return;if(start)acceptanceExistingStart=System.nanoTime();else acceptanceFeatureCpu-=System.nanoTime()-acceptanceExistingStart;}
    public static void acceptanceCompileStart() { if (ACCEPTANCE) acceptancePatched = false; }
    public static void acceptanceSource(int type, String source) {
        if (ACCEPTANCE && type == GL_FRAGMENT_SHADER)
            acceptancePatched = java.util.regex.Pattern.compile("(?m)^\\s*#define PATCHED_SHADER(?:\\s|$)").matcher(source).find();
    }
    public static void acceptanceLinked(int program) { if (ACCEPTANCE) acceptancePrograms.put(program, acceptancePatched); }
    public static void acceptanceStage(int stage, me.cortex.voxy.client.core.rendering.Viewport<?> view) {
        if (!ACCEPTANCE) return;
        acceptanceView = view;
        if (stage == 0) acceptanceOpaque++;
        else if (stage == 1) acceptanceTranslucent++;
        else acceptanceFinish++;
        if (acceptanceRecording && acceptanceSlot >= 0 && acceptanceInner && stage != 2)
            glQueryCounter(acceptanceQueries[acceptanceSlot * 8 + stage + 1], GL_TIMESTAMP);
    }
    public static void acceptanceLocal(int stage){
        if(!acceptanceRecording||!BEACON_DIAGNOSTICS||acceptanceSlot<0)return;
        acceptanceLocalMask|=1<<stage;
        glQueryCounter(acceptanceQueries[acceptanceSlot*8+4+stage],GL_TIMESTAMP);
        if(stage==0)acceptanceLocalNanos=0;
        if((stage&1)==0)acceptanceLocalStart=System.nanoTime();else acceptanceLocalNanos+=System.nanoTime()-acceptanceLocalStart;
    }
    public static void acceptanceLocalFirst(){if((acceptanceLocalMask&1)==0)acceptanceLocal(0);}
    public static void acceptanceTranslucentStart(){if(acceptanceLateStart==0)acceptanceLocalFirst();}
    private static void acceptancePoll() {
        for (int i = 0; i < acceptancePending.length; i++) if (acceptancePending[i] >= 0) {
            int base = i * 8;
            if (glGetQueryObjecti(acceptanceQueries[base + 3], GL_QUERY_RESULT_AVAILABLE) == 0) continue;
            var row = acceptanceSamples[acceptancePending[i]];
            row[2] = glGetQueryObjecti64(acceptanceQueries[base + 3], GL_QUERY_RESULT)
                    - glGetQueryObjecti64(acceptanceQueries[base], GL_QUERY_RESULT);
            if (acceptanceInner) row[3] = glGetQueryObjecti64(acceptanceQueries[base + 2], GL_QUERY_RESULT)
                    - glGetQueryObjecti64(acceptanceQueries[base + 1], GL_QUERY_RESULT);
            if((row[9]&3)==3){row[8]=glGetQueryObjecti64(acceptanceQueries[base+5],GL_QUERY_RESULT)-glGetQueryObjecti64(acceptanceQueries[base+4],GL_QUERY_RESULT);if((row[9]&12)==12)row[8]+=glGetQueryObjecti64(acceptanceQueries[base+7],GL_QUERY_RESULT)-glGetQueryObjecti64(acceptanceQueries[base+6],GL_QUERY_RESULT);}
            acceptancePending[i] = -1;
        }
    }
    public static void acceptanceFrameHead() {
        if (!acceptanceRecording) return;
        acceptanceStart = System.nanoTime();
        acceptanceLocalNanos=-1;
        acceptanceLocalMask=0;
        acceptanceFeatureCpu=0;acceptanceLateStart=0;
        acceptancePoll(); acceptanceFrame++; acceptanceSlot = -1;
        for (int i = 0; i < 8; i++) if (acceptancePending[i] < 0) { acceptanceSlot = i; break; }
        if (acceptanceSlot >= 0) glQueryCounter(acceptanceQueries[acceptanceSlot * 8], GL_TIMESTAMP);
        else acceptanceDrops++;
    }
    public static void acceptanceFrameTail(float partial) {
        if (!acceptanceRecording) return;
        if (acceptanceCount == acceptanceSamples.length) throw new IllegalStateException("Acceptance sample overflow");
        if (acceptanceSlot >= 0) glQueryCounter(acceptanceQueries[acceptanceSlot * 8 + 3], GL_TIMESTAMP);
        long elapsed = System.nanoTime() - acceptanceStart;
        var row = acceptanceSamples[acceptanceCount];
        row[0] = acceptanceFrame; row[1] = elapsed; row[2] = row[3] = -1;
        row[4] = Minecraft.getInstance().level.getGameTime(); row[5] = Float.floatToRawIntBits(partial);
        row[6] = acceptanceStart;
        row[7]=acceptanceLocalNanos;row[8]=-1;row[9]=acceptanceLocalMask;
        row[10]=acceptanceFeatureCpu;
        if (acceptanceSlot >= 0) acceptancePending[acceptanceSlot] = acceptanceCount;
        acceptanceCount++;
        if (System.nanoTime() >= acceptanceDeadline) {
            acceptanceRecording = false; acceptanceTickEnd = Minecraft.getInstance().level.getGameTime();
        }
    }
    public static JsonObject acceptanceCommand(JsonObject request) {
        if (!ACCEPTANCE) throw new IllegalStateException("Render acceptance disabled");
        var mc = Minecraft.getInstance();
        String action = request.has("action") ? request.get("action").getAsString() : "status";
        var out = new JsonObject();
        if (action.equals("start")) {
            if (acceptanceRecording || mc.level == null || acceptanceView == null) throw new IllegalStateException("Acceptance scene not ready");
            if (acceptanceQueries[0] == 0) {
                Arrays.fill(acceptancePending, -1);
                for (int i = 0; i < acceptanceQueries.length; i++) acceptanceQueries[i] = glGenQueries();
            }
            acceptancePoll();
            for (int pending : acceptancePending) if (pending >= 0) throw new IllegalStateException("Previous acceptance query pending");
            acceptanceInner = request.get("inner").getAsBoolean(); acceptanceCount = acceptanceDrops = 0;
            acceptanceTickStart = mc.level.getGameTime(); acceptanceDeadline = System.nanoTime() + (request.has("seconds")?request.get("seconds").getAsLong():5)*1_000_000_000L;
            acceptanceRecording = true;
        } else if (action.equals("stop")) {
            if (acceptanceRecording) throw new IllegalStateException("Acceptance window still active");
            acceptancePoll(); int pending = 0;
            for (int row : acceptancePending) if (row >= 0) pending++;
            out.addProperty("pending", pending); out.addProperty("drops", acceptanceDrops);
            out.addProperty("tickStart", acceptanceTickStart); out.addProperty("tickEnd", acceptanceTickEnd);
            out.addProperty("inner", acceptanceInner);
            out.add("rows", new com.google.gson.Gson().toJsonTree(Arrays.copyOf(acceptanceSamples, acceptanceCount)));
        } else if (action.equals("release")) {
            acceptanceRecording = false;
            for (int query : acceptanceQueries) if (query != 0) glDeleteQueries(query);
            Arrays.fill(acceptanceQueries, 0); Arrays.fill(acceptancePending, -1);
        } else if(action.equals("beacon-config")){
            if(acceptanceRecording)throw new IllegalStateException("Beacon option change in acceptance window");
            try{var config=Class.forName("me.cortex.voxy.common.config.NoxyRenderConfig").getField("CONFIG").get(null);config.getClass().getField("distantBeacons").setBoolean(config,request.get("enabled").getAsBoolean());config.getClass().getMethod("save").invoke(config);}
            catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
        } else if(action.equals("beacon-graphics")){
            mc.options.graphicsMode().set(net.minecraft.client.GraphicsStatus.valueOf(request.get("mode").getAsString()));
            mc.levelRenderer.allChanged();
        } else if (action.equals("options")) {
            mc.options.pauseOnLostFocus = false; mc.options.enableVsync().set(false); mc.getWindow().updateVsync(false);
            mc.options.framerateLimit().set(260); mc.getWindow().setFramerateLimit(260); mc.setScreen(null);
        } else if (action.equals("shader")) {
            if (acceptanceRecording) throw new IllegalStateException("Shader change in acceptance window");
            net.irisshaders.iris.Iris.getIrisConfig().setShadersEnabled(request.get("enabled").getAsBoolean());
            try { net.irisshaders.iris.Iris.getIrisConfig().save(); net.irisshaders.iris.Iris.reload(); } catch (IOException error) { throw new UncheckedIOException(error); }
        } else if (action.equals("curvature")) {
            me.cortex.voxy.client.config.VoxyConfig.CONFIG.sectionRenderDistance = 4;
            net.irisshaders.iris.Iris.getShaderPackOptionQueue().put("NOXY_WORLD_CURVATURE",request.get("enabled").getAsString());
            net.irisshaders.iris.Iris.getShaderPackOptionQueue().put("TAAU","false");
            try { net.irisshaders.iris.Iris.reload(); } catch (IOException error) { throw new UncheckedIOException(error); }
        } else if (action.equals("reload")) {
            if (acceptanceRecording) throw new IllegalStateException("Reload in acceptance window");
            try { net.irisshaders.iris.Iris.reload(); } catch (IOException error) { throw new UncheckedIOException(error); }
        } else if (action.equals("status")) {
            var system = me.cortex.voxy.client.core.IGetVoxyRenderSystem.getNullable();
            if (system == null || acceptanceView == null) throw new IllegalStateException("No active Noxy render chain");
            var pipeline = system.getPipeline(); var camera = mc.gameRenderer.getMainCamera();
            out.addProperty("pipeline", pipeline.getClass().getName());
            out.add("curvature",new com.google.gson.Gson().toJsonTree(pipeline.worldCurvature()));
            out.addProperty("sectionRenderDistance",me.cortex.voxy.client.config.VoxyConfig.CONFIG.sectionRenderDistance);
            out.addProperty("pack", net.irisshaders.iris.Iris.getCurrentPackName());
            out.addProperty("shaders", net.irisshaders.iris.Iris.isPackInUseQuick());
            out.addProperty("fallback", net.irisshaders.iris.Iris.isFallback());
            out.add("pose", new com.google.gson.Gson().toJsonTree(new double[]{camera.getPosition().x, camera.getPosition().y, camera.getPosition().z, camera.getYRot(), camera.getXRot()}));
            out.add("projection", new com.google.gson.Gson().toJsonTree(new float[]{acceptanceView.projection.m00(), acceptanceView.projection.m11()}));
            out.addProperty("width", acceptanceView.width); out.addProperty("height", acceptanceView.height);
            out.addProperty("fov", mc.options.fov().get()); out.addProperty("distance", mc.options.renderDistance().get());
            out.addProperty("limiter", mc.getWindow().getFramerateLimit()); out.addProperty("vsync", mc.options.enableVsync().get());
            out.addProperty("focused", mc.isWindowActive());
            out.addProperty("graphics",mc.options.graphicsMode().get().toString());
            out.addProperty("shaderTransparency",Minecraft.useShaderTransparency());
            if(pipeline instanceof me.cortex.voxy.client.core.NormalRenderPipeline)try{out.addProperty("beaconPipeline",(boolean)pipeline.getClass().getMethod("hasBeacons").invoke(pipeline));}catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
            out.addProperty("opaque", acceptanceOpaque); out.addProperty("translucent", acceptanceTranslucent);
            out.addProperty("finish", acceptanceFinish); out.addProperty("objectDraws", acceptanceObjectDraws);
            out.addProperty("tick", mc.level.getGameTime()); out.addProperty("sections", ((me.cortex.voxy.client.core.rendering.section.geometry.IGeometryData)LodMetrics.field(system, "geometryData")).getSectionCount());
            Object renderer;
            try {
                var field = me.cortex.voxy.client.core.AbstractRenderPipeline.class.getDeclaredField("sectionRenderer");
                field.setAccessible(true); renderer = field.get(pipeline);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
            var programs = new JsonObject();
            for (String name : new String[]{"terrainShader", "translucentTerrainShader"}) {
                int program = ((me.cortex.voxy.client.core.gl.shader.Shader)LodMetrics.field(renderer, name)).id();
                if (!acceptancePrograms.containsKey(program)) throw new IllegalStateException("Untracked terrain shader " + program);
                var info = new JsonObject(); info.addProperty("id", program); info.addProperty("patched", acceptancePrograms.get(program));
                if (pipeline instanceof me.cortex.voxy.client.core.IrisVoxyRenderPipeline) {
                    if (glGetError() != 0) throw new IllegalStateException("UBO metadata entered with GL error");
                    var buffer = (me.cortex.voxy.client.core.gl.GlBuffer)LodMetrics.field(pipeline, "shaderUniforms");
                    int block = org.lwjgl.opengl.GL31C.glGetUniformBlockIndex(program, "ShaderUniformBindings");
                    int size = org.lwjgl.opengl.GL31C.glGetActiveUniformBlocki(program, block, org.lwjgl.opengl.GL31C.GL_UNIFORM_BLOCK_DATA_SIZE);
                    if (glGetError() != 0) throw new IllegalStateException("UBO metadata GL error");
                    if (size > buffer.size()) throw new IllegalStateException("Linked UBO exceeds allocation");
                    info.addProperty("blockBytes", size); info.addProperty("bufferBytes", buffer.size());
                    int index = org.lwjgl.opengl.GL31C.glGetUniformIndices(program, "frameCounter");
                    int offset = org.lwjgl.opengl.GL31C.glGetActiveUniformsi(program, index, org.lwjgl.opengl.GL31C.GL_UNIFORM_OFFSET);
                    if (offset < 0 || offset + 4 > size) throw new IllegalStateException("Frame counter outside linked UBO");
                    int[] value = new int[1]; org.lwjgl.opengl.GL45C.glGetNamedBufferSubData(buffer.id, offset, value);
                    if (glGetError() != 0) throw new IllegalStateException("UBO readback GL error");
                    if (value[0] == 0) throw new IllegalStateException("Nonzero UBO frame counter missing");
                    info.addProperty("frameCounterOffset", offset); info.addProperty("frameCounter", value[0]);
                }
                programs.add(name, info);
            }
            out.add("programs", programs);
            out.addProperty("noxySource", me.cortex.voxy.client.core.IrisVoxyRenderPipeline.class.getProtectionDomain().getCodeSource().getLocation().toString());
            if(Boolean.getBoolean("noxy.beaconCorePrototype"))try{out.add("beacons",new com.google.gson.Gson().toJsonTree(Class.forName("me.cortex.voxy.client.core.beacon.SeenBeacons").getMethod("diagnostics").invoke(null)));}catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
            if(Boolean.getBoolean("noxy.beaconCorePrototype")){
                int fixtureZ=request.has("fixtureZ")?request.get("fixtureZ").getAsInt():-48,fixtureY=request.has("fixtureY")?request.get("fixtureY").getAsInt():301;
                var world=mc.level;var chunk=world.getChunkSource().getChunk(1,fixtureZ>>4,net.minecraft.world.level.chunk.ChunkStatus.FULL,false);
                out.addProperty("beaconNativeFixtureResident",chunk!=null);
                out.addProperty("clipDepthMode",glGetInteger(org.lwjgl.opengl.GL45C.GL_CLIP_DEPTH_MODE));
                if(chunk!=null)out.addProperty("beaconNativeFixtureBlock",chunk.getBlockState(new net.minecraft.core.BlockPos(16,305,fixtureZ)).toString());
                var be=world.getBlockEntity(new net.minecraft.core.BlockPos(16,fixtureY,fixtureZ));
                out.addProperty("beaconNativeBEState",world.getBlockState(new net.minecraft.core.BlockPos(16,fixtureY,fixtureZ)).toString());
                out.addProperty("beaconNativeBEClass",be==null?"absent":be.getClass().getName());
                out.addProperty("beaconNativeChestDraws",beaconNativeChestDraws);
                if(be!=null){var beRenderer=mc.getBlockEntityRenderDispatcher().getRenderer(be);out.addProperty("beaconNativeBEShouldRender",beRenderer!=null&&beRenderer.shouldRender(be,mc.gameRenderer.getMainCamera().getPosition()));}
                if(request.has("beaconDepth")&&request.get("beaconDepth").getAsBoolean())try{
                    int pixelX=request.has("pixelX")?request.get("pixelX").getAsInt():960,pixelY=request.has("pixelY")?request.get("pixelY").getAsInt():540;
                    var depths=new com.google.gson.JsonObject();var pipelineClass=pipeline.getClass();
                    var sourceField=pipelineClass.getDeclaredField("beaconSource");sourceField.setAccessible(true);int sourceFb=sourceField.getInt(pipeline);
                    var earlyField=pipelineClass.getDeclaredField("beaconEarlyDepth");earlyField.setAccessible(true);var early=(me.cortex.voxy.client.core.rendering.util.DepthFramebuffer)earlyField.get(pipeline);
                    var coreField=pipelineClass.getDeclaredField("beaconCore");coreField.setAccessible(true);var core=coreField.get(pipeline);
                    var fbField=me.cortex.voxy.client.core.AbstractRenderPipeline.class.getDeclaredField("fb");fbField.setAccessible(true);var terrain=(me.cortex.voxy.client.core.rendering.util.DepthFramebuffer)fbField.get(pipeline);
                    int coreTexture=0;if(core!=null){var coreDepth=core.getClass().getDeclaredField("depth");coreDepth.setAccessible(true);coreTexture=((me.cortex.voxy.client.core.rendering.util.DepthFramebuffer)coreDepth.get(core)).getDepthTex().id;}
                    var iris=net.irisshaders.iris.Iris.getPipelineManager().getPipelineNullable();var targets=((me.cortex.voxy.client.mixin.iris.IrisRenderingPipelineAccessor)iris).getRenderTargets();
                    int[] ids={org.lwjgl.opengl.GL45C.glGetNamedFramebufferAttachmentParameteri(sourceFb,GL_DEPTH_ATTACHMENT,GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME),early==null?0:early.getDepthTex().id,coreTexture,terrain.getDepthTex().id,targets.getDepthTexture()};
                    String[] labels={"source","early","core","terrain","irisNative"};
                    for(int i=0;i<ids.length;i++){
                        var value=new com.google.gson.JsonObject();value.addProperty("texture",ids[i]);
                        if(ids[i]==0)value.addProperty("status","absent");else{float[] pixel=new float[1];org.lwjgl.opengl.GL45C.glGetTextureSubImage(ids[i],0,pixelX,pixelY,0,1,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,pixel);value.addProperty("depth",pixel[0]);}
                        depths.add(labels[i],value);
                    }
                    depths.addProperty("sourceFramebuffer",sourceFb);depths.addProperty("pixelX",pixelX);depths.addProperty("pixelY",pixelY);depths.add("projection",new com.google.gson.Gson().toJsonTree(acceptanceView.projection.get(new float[16])));depths.add("vanillaProjection",new com.google.gson.Gson().toJsonTree(acceptanceView.vanillaProjection.get(new float[16])));out.add("beaconDepth",depths);
                }catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
            }
        } else throw new IllegalArgumentException("Unknown acceptance action " + action);
        int error = glGetError(); if (error != 0) throw new IllegalStateException("Acceptance GL error " + error);
        out.addProperty("recording", acceptanceRecording); return out;
    }

    private static final class Samples {
        private final long[] values = new long[ENABLED ? 131072 : 0];
        private int size, dropped;
        void add(long value) { if (this.size < this.values.length) this.values[this.size++] = value; else this.dropped++; }
        void reset() { this.size = this.dropped = 0; }
        JsonObject json() {
            long[] sorted = Arrays.copyOf(this.values, this.size); Arrays.sort(sorted);
            var out = new JsonObject(); out.addProperty("samples", this.size); out.addProperty("dropped", this.dropped);
            if (this.size != 0) {
                out.addProperty("p50_ms", sorted[(this.size - 1) / 2] / 1e6);
                out.addProperty("p95_ms", sorted[(int)Math.ceil(this.size * .95) - 1] / 1e6);
                out.addProperty("p99_ms", sorted[(int)Math.ceil(this.size * .99) - 1] / 1e6);
                out.addProperty("max_ms", sorted[this.size - 1] / 1e6);
            }
            return out;
        }
    }

    /** Called at ObjectClient.tick HEAD, before normal mailbox application. Commands must be atomically replaced. */
    public static void tickHead() {
        if (!ENABLED) return;
        poll();
        var mc = Minecraft.getInstance();
        Path command = OUTPUT.resolve("object-perf-command.json");
        if (++commandTicks % 5 == 0 && Files.exists(command)) {
            try {
                var request = JsonParser.parseString(Files.readString(command)).getAsJsonObject();
                String id = request.get("id").getAsString();
                if (!id.equals(lastCommand)) {
                    lastCommand = id;
                    switch (request.get("action").getAsString()) {
                        case "seed" -> seed(request);
                        case "start" -> {
                            if (finishing) throw new IllegalStateException("Previous GPU queries are still draining");
                            TICK.reset(); CLIENT.reset(); FRAME.reset(); SUBMIT.reset(); GPU.reset(); TEXTURES.clear(); pendingTickNanos = 0;
                            trackCaptureMax=trackCaptureTotal=trackUploadMax=trackUploadTotal=trackUploadBytesMax=trackUploadBytesTotal=trackCaptureItemMax=trackBuildMax=0;
                            trackCaptureItemAvailable=false;
                            queryDrops = 0; visibleMin = drawMin = Integer.MAX_VALUE; visibleMax = drawMax = 0;
                            visibleVehicleMin = Integer.MAX_VALUE; visibleVehicleMax = 0;
                            startTime = System.nanoTime(); recording = true;
                        }
                        case "stop" -> { recording = false; stopTime = System.nanoTime(); reportId = id; finishing = true; }
                        default -> throw new IllegalArgumentException("Unknown object performance command");
                    }
                    var ack = new JsonObject(); ack.addProperty("id", id); ack.addProperty("action", request.get("action").getAsString());
                    ack.addProperty("synthetic_count", count); ack.addProperty("scene", scene); write("object-perf-ack.json", ack);
                }
            } catch (IOException e) { throw new UncheckedIOException(e); }
        }
        if (source == null || source != (mc.getConnection() == null ? null : mc.getConnection().getConnection())) return;
        if (mc.isPaused()) return;
        tick++;
        int handles = scene.equals("vehicles") ? count * 2 : count;
        for (int first = 0; first < handles; first += 64) {
            var poses = new ArrayList<ObjectPackets.Pose>(64);
            for (int i = first; i < Math.min(handles, first + 64); i++) {
                boolean vehicle = scene.equals("vehicles") && i < count;
                poses.add(new ObjectPackets.Pose(i + 1, scene.equals("vehicles") && !vehicle ? riderPose() : pose(i), vehicle ? 0 : 1, null));
            }
            ObjectClient.receive(source, new ObjectPackets.Poses(epoch, List.copyOf(poses)));
        }
    }

    private static void seed(JsonObject request) {
        var mc = Minecraft.getInstance();
        if (recording || finishing) throw new IllegalStateException("Seed outside the measured window");
        if (mc.level == null || mc.getConnection() == null) throw new IllegalStateException("Synthetic benchmark requires an active world");
        count = request.get("count").getAsInt();
        scene = request.has("scene") ? request.get("scene").getAsString() : "players";
        if (!(scene.equals("players") && (count == 0 || count == 100)
                || scene.equals("vehicles") && (count == 0 || count == 50)))
            throw new IllegalArgumentException("Synthetic scenes support 0/100 players or 0/50 boats with riders");
        x = request.get("x").getAsDouble(); y = request.get("y").getAsDouble(); z = request.get("z").getAsDouble();
        spacing = request.has("spacing") ? request.get("spacing").getAsDouble() : 3;
        speed = request.has("speed") ? request.get("speed").getAsDouble() : 0;
        yaw = request.has("yaw") ? request.get("yaw").getAsFloat() : 180;
        source = mc.getConnection().getConnection(); epoch = Math.max(epoch + 1, 1000000); tick = 0;
        var empty = new PlayerArmor.Piece(PlayerArmor.Material.NONE, 0xFFFFFF);
        var armor = new PlayerArmor(empty, empty, empty, empty);
        ObjectClient.receive(source, new ObjectPackets.Reset(epoch, mc.level.dimension().location().toString(), tick, 100));
        if (scene.equals("vehicles")) for (int i = 0; i < count; i++) {
            var uuid = new UUID(0x4F424A5645480000L, i + 1);
            ObjectClient.receive(source, new ObjectPackets.VehicleAdded(epoch, i + 1, uuid, Integer.MAX_VALUE - i,
                    ObjectPackets.VehicleKind.BOAT, 0, pose(i), null));
        }
        for (int i = 0; i < count; i++) {
            var uuid = new UUID(0x4F424A5045524600L, i + 1);
            boolean riding = scene.equals("vehicles");
            ObjectClient.receive(source, new ObjectPackets.PlayerAdded(epoch, riding ? count + i + 1 : i + 1, uuid,
                    Integer.MAX_VALUE - count - i, 1, armor, riding ? riderPose() : pose(i), 1, riding ? i + 1 : 0));
        }
    }

    private static PoseTimeline.Sample pose(int i) {
        float heading = scene.equals("vehicles") ? yaw + (float)Math.sin(tick / 150.0) * 20 : yaw;
        return new PoseTimeline.Sample(tick, tick, x + (i % 10 - 4.5) * spacing + Math.sin(tick / 100.0) * speed * 5,
                y, z + (i / 10) * spacing, heading, heading, 0, 0);
    }
    private static PoseTimeline.Sample riderPose() { return new PoseTimeline.Sample(tick, tick, 0, -.45, 0, 0, 0, 0, 0); }

    public static long start() { return ENABLED && recording ? System.nanoTime() : 0; }
    public static void tickEnd(long start) {
        if (start == 0) return;
        long elapsed = System.nanoTime() - start; TICK.add(elapsed); pendingTickNanos += elapsed;
    }
    public static void clientEnd(long start) {
        if (start == 0) return;
        long elapsed = System.nanoTime() - start;
        CLIENT.add(elapsed); FRAME.add(elapsed + pendingTickNanos); pendingTickNanos = 0;
        int visible = ObjectClient.visible(); visibleMin = Math.min(visibleMin, visible); visibleMax = Math.max(visibleMax, visible);
        int vehicles = ObjectClient.visibleVehicles(); visibleVehicleMin = Math.min(visibleVehicleMin, vehicles); visibleVehicleMax = Math.max(visibleVehicleMax, vehicles);
        var tracks=ObjectClient.diagnostics();
        long capture=((Number)tracks.get("trackCaptureNanos")).longValue(),upload=((Number)tracks.get("trackUploadNanos")).longValue(),bytes=((Number)tracks.get("trackUploadBytes")).longValue();
        trackCaptureMax=Math.max(trackCaptureMax,capture);trackCaptureTotal+=capture;
        trackUploadMax=Math.max(trackUploadMax,upload);trackUploadTotal+=upload;trackUploadBytesMax=Math.max(trackUploadBytesMax,bytes);trackUploadBytesTotal+=bytes;
        trackBuildMax=Math.max(trackBuildMax,((Number)tracks.get("trackBuildNanos")).longValue());
        if(tracks.containsKey("trackMaxCaptureItemNanos")){trackCaptureItemAvailable=true;trackCaptureItemMax=Math.max(trackCaptureItemMax,((Number)tracks.get("trackMaxCaptureItemNanos")).longValue());}
    }

    public static long rendererStart(List<me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer.Instance> instances) {
        if (!ENABLED) return 0;
        poll();
        if (!recording) return 0;
        activeQuery = -1;
        currentDraws = 0;
        for (var instance : instances) TEXTURES.add(instance.texture());
        if (!instances.isEmpty()) {
            if (!allocated) { for (int i = 0; i < QUERIES.length; i++) QUERIES[i] = glGenQueries(); allocated = true; }
            for (int i = 0; i < PENDING.length; i++) if (!PENDING[i]) { activeQuery = i; break; }
            if (activeQuery >= 0) glQueryCounter(QUERIES[activeQuery * 2], GL_TIMESTAMP); else queryDrops++;
        }
        return System.nanoTime();
    }
    /** Count actual draw calls after renderer frustum culling. */
    public static void firstDraw() {
        if (ACCEPTANCE) acceptanceObjectDraws++;
        if (!ENABLED || !recording) return;
        currentDraws++;
    }
    public static void rendererEnd(long start) {
        if (start == 0) return;
        SUBMIT.add(System.nanoTime() - start);
        drawMin = Math.min(drawMin, currentDraws); drawMax = Math.max(drawMax, currentDraws);
        if (activeQuery >= 0) { glQueryCounter(QUERIES[activeQuery * 2 + 1], GL_TIMESTAMP); PENDING[activeQuery] = true; activeQuery = -1; }
    }

    private static void poll() {
        if (allocated) for (int i = 0; i < PENDING.length; i++) if (PENDING[i]
                && glGetQueryObjecti(QUERIES[i * 2 + 1], GL_QUERY_RESULT_AVAILABLE) != 0) {
            GPU.add(glGetQueryObjecti64(QUERIES[i * 2 + 1], GL_QUERY_RESULT) - glGetQueryObjecti64(QUERIES[i * 2], GL_QUERY_RESULT));
            PENDING[i] = false;
        }
        if (!finishing) return;
        for (boolean pending : PENDING) if (pending) return;
        var out = new JsonObject(); out.addProperty("id", reportId); out.addProperty("synthetic_count", count);
        out.addProperty("scene", scene); out.addProperty("synthetic_vehicles", scene.equals("vehicles") ? count : 0); out.addProperty("synthetic_players", count);
        out.addProperty("duration_seconds", (stopTime - startTime) / 1e9);
        out.addProperty("visible_min", visibleMin == Integer.MAX_VALUE ? 0 : visibleMin); out.addProperty("visible_max", visibleMax);
        out.addProperty("visible_vehicles_min", visibleVehicleMin == Integer.MAX_VALUE ? 0 : visibleVehicleMin); out.addProperty("visible_vehicles_max", visibleVehicleMax);
        out.addProperty("submitted_draws_min", drawMin == Integer.MAX_VALUE ? 0 : drawMin); out.addProperty("submitted_draws_max", drawMax);
        out.addProperty("unique_texture_ids", TEXTURES.size()); out.addProperty("gpu_query_drops", queryDrops);
        out.addProperty("gpu_scope", "Nonempty submitted render HEAD through RETURN: CPU cull gaps, attachments/clear, draws, depth merge and source bridge; asynchronous timestamps");
        out.addProperty("cpu_scope", "nanoTime elapsed wall time; tick/render/submit percentiles are independent and must not be summed");
        out.addProperty("combined_cpu_scope", "Each ObjectClient.render elapsed plus all ObjectClient.tick elapsed since the preceding object render");
        out.addProperty("skin_scope", "Distinct synthetic player UUIDs use Minecraft default skins; unique texture IDs include vehicles and do not imply independent custom skins");
        out.add("client_tick", TICK.json()); out.add("client_render", CLIENT.json()); out.add("client_tick_plus_render", FRAME.json()); out.add("renderer_submit", SUBMIT.json());
        out.add("renderer_gpu", GPU.json());
        var trackWork=new JsonObject();trackWork.addProperty("capture_step_max_ms",trackCaptureMax/1e6);trackWork.addProperty("capture_step_total_ms",trackCaptureTotal/1e6);
        if(trackCaptureItemAvailable)trackWork.addProperty("capture_item_max_ms",trackCaptureItemMax/1e6);trackWork.addProperty("worker_build_observed_max_ms",trackBuildMax/1e6);
        trackWork.addProperty("upload_step_max_ms",trackUploadMax/1e6);trackWork.addProperty("upload_step_total_ms",trackUploadTotal/1e6);
        trackWork.addProperty("upload_step_max_bytes",trackUploadBytesMax);trackWork.addProperty("upload_total_bytes",trackUploadBytesTotal);out.add("track_work",trackWork);
        write("object-perf-result.json", out); finishing = false; release();
    }

    public static void release() {
        if (!ENABLED || !allocated) return;
        for (int query : QUERIES) glDeleteQueries(query);
        Arrays.fill(PENDING, false); allocated = false; activeQuery = -1;
    }
    private static void write(String name, JsonObject value) {
        try {
            Files.createDirectories(OUTPUT); Path target = OUTPUT.resolve(name), temporary = OUTPUT.resolve(name + ".tmp");
            Files.writeString(temporary, value.toString()); Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    private ObjectPerformanceProbe() {}
}
