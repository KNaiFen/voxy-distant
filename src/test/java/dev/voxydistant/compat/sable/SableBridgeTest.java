package dev.voxydistant.compat.sable;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.lang.invoke.MethodHandles;
import java.util.UUID;

import static dev.voxydistant.compat.sable.SableBridge.call;
import static java.lang.invoke.MethodType.methodType;
import static org.junit.jupiter.api.Assertions.*;

class SableBridgeTest {
    private record SubLevel(UUID getUniqueId) {}
    private record RenderData(SubLevel getSubLevel) {}

    @Test void resolvesRenderDataIdThroughMethodHandles() throws ReflectiveOperationException {
        var lookup = MethodHandles.lookup();
        var getSubLevel = lookup.findVirtual(RenderData.class, "getSubLevel", methodType(SubLevel.class));
        var getUniqueId = lookup.findVirtual(SubLevel.class, "getUniqueId", methodType(UUID.class));
        var id = new UUID(0, 42);

        assertEquals(id, SableBridge.renderDataId(new RenderData(new SubLevel(id)), getSubLevel, getUniqueId));
        assertNull(SableBridge.renderDataId(new RenderData(null), getSubLevel, getUniqueId));
    }

    @Test void nullRenderDataDoesNotRequireModDiscovery() {
        assertNull(SableBridge.renderDataId(null));
    }

    @Test void fixedArgumentCallsPreserveArityAndArrayIdentity() {
        var arrayIdentity = MethodHandles.identity(Object[].class);
        var value = new Object();
        Object[] array = {"a", "b"};

        assertSame(value, call(MethodHandles.identity(Object.class), value));
        assertSame(array, call(arrayIdentity, array));
        assertArrayEquals(new Object[]{"a", "b"}, call(arrayIdentity.asCollector(Object[].class, 2), "a", "b"));
        assertArrayEquals(new Object[]{"a", "b", "c"}, call(arrayIdentity.asCollector(Object[].class, 3), "a", "b", "c"));
        assertArrayEquals(new Object[]{"a", "b", "c", "d"}, call(arrayIdentity.asCollector(Object[].class, 4), "a", "b", "c", "d"));
    }

    @Test void nestedCallsPassTheInnerResultAsOneArgument() {
        var identity = MethodHandles.identity(Object.class);
        var value = new Object();
        assertSame(value, call(identity, call(identity, value)));
    }

    @Test void bridgeBytecodeNeverCastsToAnObjectArray() throws Exception {
        var bridge = new ClassNode();
        try (var bytes = SableBridge.class.getResourceAsStream("SableBridge.class")) {
            new ClassReader(bytes).accept(bridge, 0);
        }
        for (var method : bridge.methods) {
            for (var instruction : method.instructions) {
                if (instruction instanceof TypeInsnNode type && type.getOpcode() == Opcodes.CHECKCAST) {
                    assertNotEquals("[Ljava/lang/Object;", type.desc, method.name + method.desc);
                }
            }
        }
    }
}
