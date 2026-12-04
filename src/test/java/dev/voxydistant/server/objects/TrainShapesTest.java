package dev.voxydistant.server.objects;

import dev.voxydistant.compat.create.CreateSources;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.TrainPackets;
import dev.voxydistant.objects.TrainShapeCodec;
import dev.voxydistant.objects.create.CarriageData;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
//? if >=1.21.1 {
import net.neoforged.fml.ModList;
//?} else {
/*import net.minecraftforge.fml.ModList;
*///?}
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class TrainShapesTest {
    @Test void failedAndCancelledJobsReleaseCreditInBothOwnersAndKeepLegacyUnavailable() throws Exception {
        var modList = field(ModList.class, "INSTANCE");
        var previous = modList.get(null);
        var loaded = ModList.class.getDeclaredMethod("setLoadedMods", List.class);
        loaded.setAccessible(true);
        loaded.invoke(ModList.of(List.of(), List.of()), List.of());
        try {
            for (var cause : List.of(new TrainShapeCodec.LimitException(), new IllegalStateException("encoding"),
                    new LinkageError("linkage"), new CancellationException("cancel"))) {
                var current = new TrainShapes();
                var bad = key(1);
                var healthy = key(2);
                var shape = source(healthy);
                try {
                    inject(current, bad, failure(cause));
                    var result = new ColumnCodec.Encoded(false, 1, new byte[]{1});
                    inject(current, healthy, CompletableFuture.completedFuture(result));
                    assertDoesNotThrow(() -> current.tick(Set.of(bad, healthy), 1));
                    assertEquals(0, current.diagnostics().get("pending"));
                    assertEquals(1L, current.diagnostics().get("reservedBytes"));
                    assertNull(current.ready(bad));
                    assertSame(result, current.ready(healthy).encoded);
                    var reason = current.unavailable(bad);
                    assertEquals(TrainPackets.UnavailableReason.ENCODE_LIMIT, reason);
                    var packet = new TrainPackets.ShapeUnavailable(1, bad.carriage(), bad.version(), 1L, reason);
                    var buffer = new FriendlyByteBuf(Unpooled.buffer());
                    try {
                        TrainPackets.writeUnavailable(packet, buffer);
                        assertEquals(packet, TrainPackets.readUnavailable(buffer));
                        assertFalse(buffer.isReadable());
                    } finally { buffer.release(); }
                } finally { current.close(); sources().remove(shape.key()); }

                var closing = new TrainShapes();
                var future = new CompletableFuture<ColumnCodec.Encoded>();
                inject(closing, bad, future);
                closing.close();
                assertEquals(1, closing.diagnostics().get("retired"));
                complete(future, cause);
                var next = new TrainShapes();
                next.tick(Set.of(), 2);
                assertEquals(0L, next.diagnostics().get("reservedBytes"));
                assertEquals(0, next.diagnostics().get("retired"));
            }
        } finally { modList.set(null, previous); }
    }

    @Test void fullWorkerQueueRetriesWithoutChargingAndCloseDrainsCompletedRetired() throws Exception {
        var modList = field(ModList.class, "INSTANCE");
        var previous = modList.get(null);
        var loaded = ModList.class.getDeclaredMethod("setLoadedMods", List.class);
        loaded.setAccessible(true);
        loaded.invoke(ModList.of(List.of(), List.of()), List.of());
        try {
            var owner = new TrainShapes();
            var key = key(3);
            var shape = source(key);
            var encoder = (ThreadPoolExecutor) field(TrainShapes.class, "WORKER").get(null);
            var release = new CountDownLatch(1);
            var started = new CountDownLatch(1);
            encoder.submit(() -> { started.countDown(); release.await(); return null; });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var queued = encoder.submit(() -> {});
            try {
                owner.tick(Set.of(key), 1);
                assertEquals(0, owner.diagnostics().get("entries"));
                assertEquals(0L, owner.diagnostics().get("reservedBytes"));
                release.countDown();
                queued.get(5, TimeUnit.SECONDS);
                owner.tick(Set.of(key), 2);
                assertEquals(1, owner.diagnostics().get("pending"));
                entries(owner).get(key).future.get(5, TimeUnit.SECONDS);
                owner.tick(Set.of(key), 3);
                assertNotNull(owner.ready(key));

                var old = new TrainShapes();
                var future = new CompletableFuture<ColumnCodec.Encoded>();
                inject(old, key(4), future);
                old.close();
                future.completeExceptionally(new LinkageError("old world"));
                owner.close();
                assertEquals(0, owner.diagnostics().get("retired"));
                assertEquals(0L, owner.diagnostics().get("reservedBytes"));
            } finally { release.countDown(); owner.close(); sources().remove(shape.key()); }
        } finally { modList.set(null, previous); }
    }

    private static TrainShapes.Key key(int id) {
        return new TrainShapes.Key(new CarriageData.CarriageKey(new UUID(0, id), 1), 1);
    }

    private static CompletableFuture<ColumnCodec.Encoded> failure(Throwable cause) {
        var future = new CompletableFuture<ColumnCodec.Encoded>();
        complete(future, cause);
        return future;
    }

    private static void complete(CompletableFuture<ColumnCodec.Encoded> future, Throwable cause) {
        if (cause instanceof CancellationException) future.cancel(false);
        else future.completeExceptionally(cause);
    }

    private static CarriageData.Shape source(TrainShapes.Key key) throws Exception {
        var shape = new CarriageData.Shape(key.carriage(), key.version(), List.of(), 0);
        var type = Class.forName(CreateSources.class.getName() + "$Source");
        var constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        var source = constructor.newInstance((Object)null);
        field(type, "version").setInt(source, key.version());
        field(type, "ready").set(source, shape);
        sources().put(shape.key(), source);
        return shape;
    }

    private static void inject(TrainShapes owner, TrainShapes.Key key, Future<ColumnCodec.Encoded> future) throws Exception {
        var current = CreateSources.readyShape(key.carriage(), key.version());
        var entry = new TrainShapes.Entry(current == null ? new CarriageData.Shape(key.carriage(), key.version(), List.of(), 0) : current);
        entry.future = future;
        entries(owner).put(key, entry);
        var pending = field(TrainShapes.class, "pending");
        var reserved = field(TrainShapes.class, "reserved");
        pending.setInt(owner, pending.getInt(owner) + 1);
        reserved.setLong(owner, reserved.getLong(owner) + field(TrainShapes.class, "RESERVATION").getLong(null));
    }

    @SuppressWarnings("unchecked")
    private static Map<TrainShapes.Key, TrainShapes.Entry> entries(TrainShapes owner) throws Exception {
        return (Map<TrainShapes.Key, TrainShapes.Entry>) field(TrainShapes.class, "entries").get(owner);
    }

    @SuppressWarnings("unchecked")
    private static Map<CarriageData.CarriageKey, Object> sources() throws Exception {
        return (Map<CarriageData.CarriageKey, Object>) field(CreateSources.class, "sources").get(null);
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
