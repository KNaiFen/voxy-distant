package dev.voxydistant.server;

import dev.voxydistant.objects.create.TrackData;
import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import static org.junit.jupiter.api.Assertions.*;

/** Runs the production owner state machine, replacing only the external reader call. */
public class StraightTrackAdmissionTest {
    private static final List<TrackData.ChunkKey> attempts = new ArrayList<>();
    private static TrackData.ChunkKey accepted;
    private static TrackData.ChunkKey unavailable;
    private static boolean busy;
    private static Consumer<?> completion;
    public static RemoteServer.TrackReadAdmission read(TrackData.ChunkKey key, Consumer<?> callback) {
        attempts.add(key);
        if (busy) return RemoteServer.TrackReadAdmission.BUSY;
        if (key.equals(unavailable)) return RemoteServer.TrackReadAdmission.UNAVAILABLE;
        if (!key.equals(accepted)) return RemoteServer.TrackReadAdmission.DEFERRED;
        completion = callback;
        return RemoteServer.TrackReadAdmission.ACCEPTED;
    }

    private static Class<?> source() throws Exception {
        String name = "dev.voxydistant.server.objects.StraightTrackSources";
        byte[] original;
        try (var input = StraightTrackAdmissionTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class")) {
            original = input.readAllBytes();
        }
        var writer = new ClassWriter(0);
        new ClassReader(original).accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, method, descriptor, signature, exceptions)) {
                    @Override public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (owner.equals("dev/voxydistant/server/RemoteServer") && method.equals("readTrackChunk")) {
                            owner = "dev/voxydistant/server/StraightTrackAdmissionTest"; method = "read";
                        }
                        super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                    }
                };
            }
        }, 0);
        byte[] bytes = writer.toByteArray();
        attempts.clear(); accepted = null; unavailable = null; busy = false; completion = null;
        return new ClassLoader(StraightTrackAdmissionTest.class.getClassLoader()) {
            Class<?> define() { return defineClass(name, bytes, 0, bytes.length); }
        }.define();
    }
    private static void invoke(Class<?> source, String name, Object... args) throws Exception {
        Method method = source.getDeclaredMethod(name, args.length == 0 ? new Class<?>[0] : new Class<?>[]{UUID.class, List.class});
        method.setAccessible(true); method.invoke(null, args);
    }
    private static void tick(Class<?> source, List<TrackData.ChunkKey> keys) throws Exception {
        invoke(source, "begin"); invoke(source, "demand", new UUID(0, 0), keys); invoke(source, "tick");
    }
    private static List<TrackData.ChunkKey> keys(int count) {
        var keys = new ArrayList<TrackData.ChunkKey>();
        for (int i = 0; i < count; i++) keys.add(new TrackData.ChunkKey(ResourceLocation.fromNamespaceAndPath("minecraft", "overworld"), i, 0));
        return keys;
    }

    @Test void rejectedFrontCandidatesCannotStarveLaterAcceptedReadOrReenterPending() throws Exception {
        var source = source(); var keys = keys(20); accepted = keys.get(19);
        tick(source, keys);
        assertEquals(keys.subList(0, 8), attempts, "first scan must try eight distinct rejected candidates");
        tick(source, keys); tick(source, keys);
        assertEquals(keys, attempts, "cross-tick cursor must reach the accepted tail");
        tick(source, keys); assertEquals(20, attempts.size(), "one in-flight read must prevent reentry");
    }

    @Test void shrinkingDemandAndResetKeepCursorValid() throws Exception {
        var source = source(); var keys = keys(20);
        tick(source, keys);
        attempts.clear(); accepted = keys.get(19);
        tick(source, List.of(accepted));
        assertEquals(List.of(accepted), attempts);
        invoke(source, "reset"); attempts.clear(); accepted = keys.get(0);
        tick(source, keys);
        assertEquals(List.of(accepted), attempts);
    }

    @Test void busyStopsOnceAndKeepsCurrentCandidateForRecovery() throws Exception {
        var source = source(); var keys = keys(20); busy = true;
        tick(source, keys);
        assertEquals(List.of(keys.get(0)), attempts);
        busy = false; accepted = keys.get(0);
        tick(source, keys);
        assertEquals(List.of(keys.get(0), keys.get(0)), attempts);
        completion.accept(null);
        attempts.clear(); accepted = keys.get(1);
        tick(source, keys);
        assertEquals(List.of(accepted), attempts, "failed read must release pending and resume the queue");
    }

    @Test void demandChangesDoNotRestartRejectedPrefix() throws Exception {
        var source = source(); var keys = keys(21);
        tick(source, keys.subList(0, 20));
        attempts.clear();
        tick(source, keys);
        assertEquals(keys.subList(8, 16), attempts);
        attempts.clear(); accepted = keys.get(19);
        tick(source, keys.subList(1, 21));
        assertEquals(keys.subList(16, 20), attempts);
    }

    @Test void unavailablePlotNeverBecomesPendingAndDoesNotBlockNormalTrack() throws Exception {
        var source = source();
        var dimension = ResourceLocation.fromNamespaceAndPath("minecraft", "overworld");
        unavailable = new TrackData.ChunkKey(dimension, 1_280_000, 1_280_000);
        accepted = new TrackData.ChunkKey(dimension, 1_279_999, 1_280_000);
        tick(source,List.of(unavailable));
        var diagnostics = (Map<?,?>) source.getMethod("diagnostics").invoke(null);
        assertEquals(1,diagnostics.get("unavailable"));
        assertEquals(false,diagnostics.get("reading"));
        assertNull(completion);
        tick(source,List.of(unavailable));
        tick(source,List.of(unavailable,accepted));
        assertEquals(List.of(unavailable,accepted),attempts);
        assertNotNull(completion);
        assertEquals(true,((Map<?,?>) source.getMethod("diagnostics").invoke(null)).get("reading"));
    }
}
