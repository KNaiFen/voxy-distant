package dev.voxydistant.compat.sable;

import dev.voxydistant.pbt.PropertyTestSupport;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.voxydistant.compat.sable.SableBridge.Capability.*;
import static java.lang.invoke.MethodType.methodType;
import static org.junit.jupiter.api.Assertions.*;

class SableBridgeTest {
    private record SubLevel(UUID getUniqueId) {}
    private record RenderData(SubLevel getSubLevel) {}
    public record OptionalMethods(ArrayList<String> values, String wrong) {}

    @AfterEach void resetFuses() {
        for (var capability : SableBridge.Capability.values()) capability.failed.set(false);
    }

    @Test void resolvesRenderDataIdThroughMethodHandles() throws ReflectiveOperationException {
        var lookup = MethodHandles.lookup();
        var getSubLevel = lookup.findVirtual(RenderData.class, "getSubLevel", methodType(SubLevel.class))
                .asType(methodType(Object.class, Object.class));
        var getUniqueId = lookup.findVirtual(SubLevel.class, "getUniqueId", methodType(UUID.class))
                .asType(methodType(UUID.class, Object.class));
        var id = new UUID(0, 42);

        assertEquals(id, SableBridge.renderDataId(new RenderData(new SubLevel(id)), getSubLevel, getUniqueId));
        assertNull(SableBridge.renderDataId(new RenderData(null), getSubLevel, getUniqueId));
        assertNull(SableBridge.renderDataId(null, getSubLevel, getUniqueId));
    }

    @Test void nullRenderDataDoesNotRequireModDiscovery() {
        assertNull(SableBridge.renderDataId(null));
    }

    @Test void fixedArgumentCallsPreserveArityAndArrayIdentity() throws Throwable {
        var arrayIdentity = MethodHandles.identity(Object[].class);
        var value = new Object();
        Object[] array = {"a", "b"};
        Object a = "a", b = "b", c = "c", d = "d";

        assertSame(value, (Object) MethodHandles.identity(Object.class).invokeExact(value));
        assertSame(array, (Object[]) arrayIdentity.invokeExact(array));
        assertArrayEquals(new Object[]{"a", "b"}, (Object[]) arrayIdentity.asCollector(Object[].class, 2).invokeExact(a, b));
        assertArrayEquals(new Object[]{"a", "b", "c"}, (Object[]) arrayIdentity.asCollector(Object[].class, 3).invokeExact(a, b, c));
        assertArrayEquals(new Object[]{"a", "b", "c", "d"}, (Object[]) arrayIdentity.asCollector(Object[].class, 4).invokeExact(a, b, c, d));
    }

    @Test void randomizedFixedArityMethodHandleAdaptersPreserveEachArgument() {
        PropertyTestSupport.forAll("SableBridge_MethodHandleFixedArityAdapters", 250, 0xB935B98L, (rng, trial) -> {
            int count = rng.nextInt(1, 17);
            Object[] expected = new Object[count];
            for (int i = 0; i < count; i++) expected[i] = i % 3 == 0 ? new Object() : "trial-" + trial + "-arg-" + i;
            var adapted = MethodHandles.identity(Object[].class).asCollector(Object[].class, count).asSpreader(Object[].class, count);
            try {
                Object[] actual = (Object[]) adapted.invokeExact(expected);
                assertEquals(expected.length, actual.length);
                for (int i = 0; i < count; i++) assertSame(expected[i], actual[i]);
            } catch (Throwable failure) {
                throw new AssertionError(failure);
            }
        });
    }

    @Test void nestedCallsPassTheInnerResultAsOneArgument() throws Throwable {
        var identity = MethodHandles.identity(Object.class);
        var value = new Object();
        assertSame(value, (Object) identity.invokeExact((Object) identity.invokeExact(value)));
    }

    @Test void optionalRequiresAnAssignableReturnType() throws Throwable {
        Object input = new OptionalMethods(new ArrayList<>(List.of("part")), "mismatch");
        assertNull(SableBridge.optional(OptionalMethods.class, "wrong", List.class));
        assertNull(SableBridge.optional(OptionalMethods.class, "missing", List.class));
        var method = SableBridge.optional(OptionalMethods.class, "values", List.class);
        assertNotNull(method);
        assertEquals(methodType(List.class, Object.class), method.type());
        assertEquals(List.of("part"), (List<?>) method.invokeExact(input));
    }

    @Test void plotFailsClosedForLinkFailureAndKeepsNullContainerOpen() {
        var empty = new SableBridge.PlotBinding(MethodHandles.dropArguments(MethodHandles.constant(Object.class, null), 0, Level.class), null);
        assertFalse(SableBridge.isPlotChunk(null, 1, 2, empty));
        assertSame(SableBridge.NO_PLOTS, SableBridge.plotFilter(null, empty));
        assertTrue(SableBridge.isPlotChunk(null, 1, 2, null));
        assertSame(SableBridge.ALL_PLOTS, SableBridge.plotFilter(null, null));
    }

    @Test void plotFusesBothContainerAndCapturedBoundsFailures() {
        for (var error : List.of(new IllegalStateException("container"), new NoSuchMethodError("inBounds"))) {
            var broken = throwing(Object.class, error, Level.class);
            var container = MethodHandles.dropArguments(MethodHandles.constant(Object.class, new Object()), 0, Level.class);
            var bounds = throwing(boolean.class, error, Object.class, int.class, int.class);
            var filter = SableBridge.plotFilter(null, new SableBridge.PlotBinding(container, bounds));
            assertTrue(filter.test(1, 2));
            assertTrue(PLOT.failed.get());
            assertTrue(filter.test(3, 4));
            assertSame(SableBridge.ALL_PLOTS, SableBridge.plotFilter(null, new SableBridge.PlotBinding(null, null)));
            PLOT.failed.set(false);
            assertTrue(SableBridge.isPlotChunk(null, 1, 2, new SableBridge.PlotBinding(broken, bounds)));
            assertTrue(PLOT.failed.get());
            assertFalse(SableBridge.clientFailed());
            assertFalse(SableBridge.serverFailed());
            PLOT.failed.set(false);
        }
    }

    @Test void clientFuseSkipsBrokenLookupAndRecoversAfterReset() {
        var identity = MethodHandles.identity(Object.class);
        var returnsId = MethodHandles.dropArguments(MethodHandles.constant(UUID.class, new UUID(0, 42)), 0, Object.class);
        for (var error : List.of(new IllegalStateException("client"), new NoSuchMethodError("client"), new Exception("checked"))) {
            var broken = throwing(Object.class, error, Object.class);
            var data = new Object();
            assertNull(SableBridge.renderDataId(data, broken, returnsId));
            assertTrue(SableBridge.clientFailed());
            assertNull(SableBridge.renderDataId(data, identity, returnsId));
            assertNull(SableBridge.client(data));
            assertFalse(PLOT.failed.get());
            assertFalse(SableBridge.serverFailed());
            CLIENT.failed.set(false);
            assertEquals(new UUID(0, 42), SableBridge.renderDataId(data, identity, returnsId));
            assertNull(SableBridge.client(data, broken, null));
            assertTrue(SableBridge.clientFailed());
            CLIENT.failed.set(false);
        }
    }

    @Test void bridgePropagatesNonLinkageErrors() {
        var fatal = new OutOfMemoryError("test");
        var broken = throwing(Object.class, fatal, Object.class);
        assertSame(fatal, assertThrows(OutOfMemoryError.class, () -> SableBridge.renderDataId(new Object(), broken, null)));
        assertFalse(SableBridge.clientFailed());
        var plot = new SableBridge.PlotBinding(throwing(Object.class, fatal, Level.class), null);
        assertSame(fatal, assertThrows(OutOfMemoryError.class, () -> SableBridge.plotFilter(null, plot)));
        assertFalse(PLOT.failed.get());
    }

    private static MethodHandle throwing(Class<?> result, Throwable error, Class<?>... parameters) {
        var handle = MethodHandles.throwException(result, Throwable.class).bindTo(error);
        return MethodHandles.dropArguments(handle, 0, parameters);
    }

    @Test void linkingWarningsAreIndependent() {
        var capabilities = SableBridge.Capability.values();
        var previous = new boolean[capabilities.length];
        for (var capability : capabilities) previous[capability.ordinal()] = capability.linkWarning.getAndSet(false);
        try {
            for (var capability : capabilities) {
                assertFalse(capability.linkWarning.get());
                assertNull(SableBridge.load(capability, () -> { throw new NoSuchMethodException(capability.name()); }));
                assertTrue(capability.linkWarning.get());
                assertFalse(capability.failed.get());
            }
        } finally {
            for (var capability : capabilities) capability.linkWarning.set(previous[capability.ordinal()]);
        }
    }

    enum Reason { UNLOADED }
    interface Observer {
        void onSubLevelRemoved(Object level, Object reason);
        void onSubLevelRemoved();
        boolean flag();
        byte small();
        short shortNumber();
        int number();
        long large();
        float fraction();
        double precise();
        char letter();
        String name();
    }

    @Test void observerIsolatesRemovalAndProvidesPrimitiveDefaults() {
        var calls = new AtomicInteger();
        for (var error : List.of(new IllegalStateException("removal"), new NoSuchMethodError("removal"))) {
            var observer = (Observer) SableBridge.removalObserver(Observer.class, (level, unload) -> {
                assertEquals(level, unload);
                calls.incrementAndGet();
                if (error instanceof RuntimeException e) throw e;
                throw (LinkageError) error;
            });
            assertDoesNotThrow(() -> observer.onSubLevelRemoved(Boolean.TRUE, Reason.UNLOADED));
            assertDoesNotThrow(() -> observer.onSubLevelRemoved(Boolean.FALSE, new Object()));
            assertDoesNotThrow(() -> observer.onSubLevelRemoved(null, Reason.UNLOADED));
            assertDoesNotThrow(() -> observer.onSubLevelRemoved());
            assertFalse(observer.flag());
            assertEquals((byte) 0, observer.small());
            assertEquals((short) 0, observer.shortNumber());
            assertEquals(0, observer.number());
            assertEquals(0L, observer.large());
            assertEquals(0f, observer.fraction());
            assertEquals(0d, observer.precise());
            assertEquals((char) 0, observer.letter());
            assertNull(observer.name());
        }
        assertEquals(4, calls.get());
    }

    @Test void bridgeBytecodeNeverCastsToAnObjectArray() throws Exception {
        var root = Path.of(SableBridge.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (var files = Files.walk(root.resolve("dev/voxydistant"))) {
            var classes = files.filter(p -> p.toString().endsWith(".class")).toList();
            assertTrue(classes.stream().anyMatch(p -> p.getFileName().toString().equals("SableBridge$Server.class")));
            List<String> violations = new ArrayList<>();
            for (var path : classes) try (var bytes = Files.newInputStream(path)) {
                violations.addAll(violations(bytes, path.getFileName().toString().startsWith("SableBridge")));
            }
            assertEquals(List.of(), violations);
        }
    }

    @Test void bytecodeGateDetectsOriginalNestedVarargsFailure() throws Exception {
        try (var bytes = SableBridgeTest.class.getResourceAsStream("SableBridgeTest.class")) {
            var findings = violations(bytes, true);
            assertTrue(findings.stream().anyMatch(v -> v.contains(".badNested") && v.endsWith("CHECKCAST [Ljava/lang/Object;")), findings.toString());
            assertTrue(findings.stream().anyMatch(v -> v.contains(".badVarargsCall") && v.endsWith("MethodHandle.invokeWithArguments")), findings.toString());
        }
    }

    private static List<String> violations(InputStream bytes, boolean checkBridgeCalls) throws Exception {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        List<String> result = new ArrayList<>();
        for (var method : node.methods) for (var instruction : method.instructions) {
            if (instruction instanceof TypeInsnNode type && type.getOpcode() == Opcodes.CHECKCAST && type.desc.equals("[Ljava/lang/Object;"))
                result.add(node.name + "." + method.name + method.desc + " CHECKCAST " + type.desc);
            if (checkBridgeCalls && instruction instanceof MethodInsnNode call && call.owner.equals("java/lang/invoke/MethodHandle")
                    && call.name.equals("invokeWithArguments"))
                result.add(node.name + "." + method.name + method.desc + " MethodHandle.invokeWithArguments");
        }
        return result;
    }

    @SuppressWarnings("unchecked") // Deliberate 0.2.68-style regression fixture.
    private static <T> T badVarargsCall(MethodHandle handle, Object... arguments) throws Throwable {
        return (T) handle.invokeWithArguments(arguments);
    }

    private static Object badNested(MethodHandle handle, Object argument) throws Throwable {
        return badVarargsCall(handle, badVarargsCall(handle, argument));
    }
}
