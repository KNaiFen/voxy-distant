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
    private static long tick, startTime, stopTime;
    private static long pendingTickNanos;
    private static int commandTicks;
    private static String lastCommand = "", reportId;
    private static Connection source;
    private static double x, y, z, spacing, speed;
    private static float yaw;
    private static final Set<Integer> TEXTURES = new HashSet<>();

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
                            queryDrops = 0; visibleMin = drawMin = Integer.MAX_VALUE; visibleMax = drawMax = 0;
                            startTime = System.nanoTime(); recording = true;
                        }
                        case "stop" -> { recording = false; stopTime = System.nanoTime(); reportId = id; finishing = true; }
                        default -> throw new IllegalArgumentException("Unknown object performance command");
                    }
                    var ack = new JsonObject(); ack.addProperty("id", id); ack.addProperty("action", request.get("action").getAsString());
                    ack.addProperty("synthetic_count", count); write("object-perf-ack.json", ack);
                }
            } catch (IOException e) { throw new UncheckedIOException(e); }
        }
        if (source == null || source != (mc.getConnection() == null ? null : mc.getConnection().getConnection())) return;
        if (mc.isPaused()) return;
        tick++;
        for (int first = 0; first < count; first += 64) {
            var poses = new ArrayList<ObjectPackets.Pose>(64);
            for (int i = first; i < Math.min(count, first + 64); i++) poses.add(new ObjectPackets.Pose(i + 1, pose(i)));
            ObjectClient.receive(source, new ObjectPackets.Poses(epoch, List.copyOf(poses)));
        }
    }

    private static void seed(JsonObject request) {
        var mc = Minecraft.getInstance();
        if (recording || finishing) throw new IllegalStateException("Seed outside the measured window");
        if (mc.level == null || mc.getConnection() == null) throw new IllegalStateException("Synthetic benchmark requires an active world");
        count = request.get("count").getAsInt();
        if (count != 0 && count != 100) throw new IllegalArgumentException("Only 0 or 100 synthetic players are supported");
        x = request.get("x").getAsDouble(); y = request.get("y").getAsDouble(); z = request.get("z").getAsDouble();
        spacing = request.has("spacing") ? request.get("spacing").getAsDouble() : 3;
        speed = request.has("speed") ? request.get("speed").getAsDouble() : 0;
        yaw = request.has("yaw") ? request.get("yaw").getAsFloat() : 180;
        source = mc.getConnection().getConnection(); epoch = Math.max(epoch + 1, 1000000); tick = 0;
        var empty = new PlayerArmor.Piece(PlayerArmor.Material.NONE, 0xFFFFFF);
        var armor = new PlayerArmor(empty, empty, empty, empty);
        ObjectClient.receive(source, new ObjectPackets.Reset(epoch, mc.level.dimension().location().toString(), tick, 100));
        for (int i = 0; i < count; i++) {
            var uuid = new UUID(0x4F424A5045524600L, i + 1);
            ObjectClient.receive(source, new ObjectPackets.PlayerAdded(epoch, i + 1, uuid, Integer.MAX_VALUE - i, 1, armor, pose(i)));
        }
    }

    private static PoseTimeline.Sample pose(int i) {
        return new PoseTimeline.Sample(tick, tick, x + (i % 10 - 4.5) * spacing + Math.sin(tick / 100.0) * speed * 5,
                y, z + (i / 10) * spacing, yaw, yaw, 0, 0);
    }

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
        out.addProperty("duration_seconds", (stopTime - startTime) / 1e9);
        out.addProperty("visible_min", visibleMin == Integer.MAX_VALUE ? 0 : visibleMin); out.addProperty("visible_max", visibleMax);
        out.addProperty("submitted_draws_min", drawMin == Integer.MAX_VALUE ? 0 : drawMin); out.addProperty("submitted_draws_max", drawMax);
        out.addProperty("unique_texture_ids", TEXTURES.size()); out.addProperty("gpu_query_drops", queryDrops);
        out.addProperty("gpu_scope", "Nonempty submitted render HEAD through RETURN: CPU cull gaps, attachments/clear, draws, depth merge and source bridge; asynchronous timestamps");
        out.addProperty("cpu_scope", "nanoTime elapsed wall time; tick/render/submit percentiles are independent and must not be summed");
        out.addProperty("combined_cpu_scope", "Each ObjectClient.render elapsed plus all ObjectClient.tick elapsed since the preceding object render");
        out.addProperty("skin_scope", "100 distinct UUIDs use Minecraft default skins; unique texture IDs are not 100 independent skins");
        out.add("client_tick", TICK.json()); out.add("client_render", CLIENT.json()); out.add("client_tick_plus_render", FRAME.json()); out.add("renderer_submit", SUBMIT.json());
        out.add("renderer_gpu", GPU.json());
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
