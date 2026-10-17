package dev.voxydistant.smoke;

import com.google.gson.JsonObject;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.util.Arrays;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;

/** Test-only, independently reset timing windows for track owner and worker work. */
public final class TrackPerformanceProbe {
    public static final boolean ENABLED = Boolean.getBoolean("voxyDistant.trackPerf");
    private static final String[] NAMES = {"owner_graph", "observer_selection_and_send", "owner_read_step", "worker_track_decode"};
    private static final long[][] WALL = new long[4][65536], CPU = new long[4][65536];
    private static final int[] SIZE = new int[4], DROPPED = new int[4];
    private static final java.lang.management.ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static volatile boolean recording;
    private static long started;

    public TrackPerformanceProbe() {
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> event.getDispatcher().register(
                net.minecraft.commands.Commands.literal("distant-track-perf")
                        .then(net.minecraft.commands.Commands.argument("action", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(context -> {
                                    String action = com.mojang.brigadier.arguments.StringArgumentType.getString(context, "action");
                                    if (action.equals("start")) {
                                        Arrays.fill(SIZE, 0); Arrays.fill(DROPPED, 0); started = System.nanoTime(); recording = true;
                                    } else if (action.equals("stop")) write();
                                    else throw new IllegalArgumentException(action);
                                    return 1;
                                }))));
    }

    public static long wallStart() { return ENABLED && recording ? System.nanoTime() : 0; }
    public static long cpuStart(long wall) { return wall == 0 ? 0 : THREADS.getCurrentThreadCpuTime(); }
    public static synchronized void end(int scope, long wall, long cpu) {
        if (wall == 0 || !recording) return;
        int slot = SIZE[scope];
        if (slot == WALL[scope].length) { DROPPED[scope]++; return; }
        WALL[scope][slot] = System.nanoTime() - wall;
        CPU[scope][slot] = THREADS.getCurrentThreadCpuTime() - cpu;
        SIZE[scope]++;
    }

    private static synchronized void write() {
        recording = false;
        var result = new JsonObject();
        result.addProperty("duration_seconds", (System.nanoTime() - started) / 1e9);
        result.addProperty("scope", "Smoke mixin method HEAD/RETURN elapsed and current-thread CPU; timing overhead included. Owner read step includes idle calls; worker decode excludes disk NBT IO. Observer scope includes selection and control send.");
        result.addProperty("observers", dev.voxydistant.server.objects.ObjectServer.observers());
        for (int i = 0; i < NAMES.length; i++) {
            var stage = new JsonObject(); stage.addProperty("samples", SIZE[i]); stage.addProperty("dropped", DROPPED[i]);
            stage.add("wall", stats(WALL[i], SIZE[i])); stage.add("cpu", stats(CPU[i], SIZE[i]));
            result.add(NAMES[i], stage);
        }
        result.add("process", PerformanceProbe.sample());
        try { Files.writeString(LodBenchmark.OUTPUT.resolve("track-server-perf-result.json"), result.toString()); }
        catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
    }
    private static JsonObject stats(long[] values, int size) {
        var result = new JsonObject();
        if (size == 0) return result;
        long[] sorted = Arrays.copyOf(values, size); Arrays.sort(sorted);
        result.addProperty("total_ms", Arrays.stream(sorted).sum() / 1e6);
        result.addProperty("p95_ms", sorted[(int)Math.ceil(size * .95) - 1] / 1e6);
        result.addProperty("p99_ms", sorted[(int)Math.ceil(size * .99) - 1] / 1e6);
        result.addProperty("max_ms", sorted[size - 1] / 1e6);
        return result;
    }
}
