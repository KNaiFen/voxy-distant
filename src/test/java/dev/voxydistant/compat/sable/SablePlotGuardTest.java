package dev.voxydistant.compat.sable;

import dev.voxydistant.client.RemoteClient;
import dev.voxydistant.objects.SubLevelPackets.UnavailableReason;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.server.objects.SableShapes;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
//? if >=1.21.1 {
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.LoadingModList;
//?} else {
/*import net.minecraftforge.fml.ModList;
*///?}
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.*;

class SablePlotGuardTest {
    private static final int PLOT = 1_280_000;
    private static ServerLevel level;
    private static Unsafe allocator;
    private static Field modListInstance;
    private static Object previousModList;

    @BeforeAll static void bootstrapLevelTypes() throws Exception {
        modListInstance = ModList.class.getDeclaredField("INSTANCE");
        modListInstance.setAccessible(true);
        previousModList = modListInstance.get(null);
        var setLoadedMods = ModList.class.getDeclaredMethod("setLoadedMods", List.class);
        setLoadedMods.setAccessible(true);
        setLoadedMods.invoke(ModList.of(List.of(), List.of()), List.of());
        SharedConstants.tryDetectVersion();
        var boot = Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            //? if >=1.21.1 {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
            //?}
            boot.setBoolean(null, true);
            BuiltInRegistries.bootStrap();
        }
        // Stand-ins for coordinate guards: no chunk source, save, or Minecraft server is started.
        var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        allocator = (Unsafe) unsafe.get(null);
        level = (ServerLevel) allocator.allocateInstance(ServerLevel.class);
    }

    @AfterAll static void restoreModList() throws Exception {
        modListInstance.set(null, previousModList);
    }

    @Test void nullAndMissingSableAreSafe() {
        assertFalse(SableBridge.isPlotChunk((LevelChunk) null));
        assertFalse(SableBridge.isPlotChunk((Level) null, PLOT, PLOT));
        assertSame(SableBridge.NO_PLOTS, SableBridge.plotFilter(null));
        assertFalse(SableBridge.isPlotChunk(level, PLOT, PLOT));
        assertSame(SableBridge.NO_PLOTS, SableBridge.plotFilter(level));
        assertFalse(SableBridge.plotFilter(level).test(PLOT, PLOT));
        assertNull(SableBridge.renderDataId(new Object()));
    }

    @Test void capturedFilterWorksOnAnotherThreadAndOverrideCanBeCleared() {
        SableBridge.ChunkPredicate filter;
        SableBridge.plotOverride = (x, z) -> x == PLOT && z == PLOT;
        try {
            assertTrue(SableBridge.isPlotChunk(level, PLOT, PLOT));
            assertFalse(SableBridge.isPlotChunk(level, PLOT + 1, PLOT));
            assertFalse(SableBridge.isPlotChunk(null, PLOT, PLOT));
            filter = SableBridge.plotFilter(level);
        } finally {
            SableBridge.plotOverride = null;
        }
        assertFalse(filter.test(PLOT + 1, PLOT));
        assertFalse(SableBridge.isPlotChunk(level, PLOT, PLOT));
        assertSame(SableBridge.NO_PLOTS, SableBridge.plotFilter(level));
        assertTrue(CompletableFuture.supplyAsync(() -> filter.test(PLOT, PLOT)).join());
    }

    @Test void clientFullConsumesPlotWithoutStartingVanillaCapture() throws Exception {
        var chunk = (LevelChunk) allocator.allocateInstance(LevelChunk.class);
        var chunkLevel = LevelChunk.class.getDeclaredField("level");
        chunkLevel.setAccessible(true);
        chunkLevel.set(chunk, level);
        var position = ChunkAccess.class.getDeclaredField("chunkPos");
        position.setAccessible(true);
        SableBridge.plotOverride = (x, z) -> x == PLOT && z == PLOT;
        try {
            position.set(chunk, new ChunkPos(PLOT, PLOT));
            assertTrue(SableBridge.isPlotChunk(chunk));
            assertTrue(RemoteClient.full(null, chunk), "Plot must be handled even without a remote session");
            position.set(chunk, new ChunkPos(PLOT + 1, PLOT));
            assertFalse(SableBridge.isPlotChunk(chunk));
            assertFalse(RemoteClient.full(null, chunk), "ordinary chunks keep the existing no-session path");
        } finally {
            SableBridge.plotOverride = null;
        }
    }

    @Test void sableSourceWithoutAnInstanceReportsMissing() {
        var key = new SableShapes.Key(new SubLevelData.Key(UUID.randomUUID(), "minecraft:overworld"), 1);
        assertEquals(UnavailableReason.MISSING, SableSources.unavailable(key));
    }

    @Test void sableStopClosesTheStoreWhenTheBridgeFails(@TempDir Path directory) throws Exception {
        var server = allocator.allocateInstance(DedicatedServer.class);
        set(MinecraftServer.class, server, "levels", Map.of(Level.OVERWORLD, level));
        var bridge = allocator.allocateInstance(SableBridge.Server.class);
        MethodHandle broken = MethodHandles.throwException(Object.class, NoSuchMethodError.class)
                .bindTo(new NoSuchMethodError("container getter changed"));
        set(SableBridge.Server.class, bridge, "getContainer", MethodHandles.dropArguments(broken, 0, ServerLevel.class));
        var instance = allocator.allocateInstance(SableSources.class);
        var shapes = new SableShapes(new SableStore(directory));
        try {
            set(SableSources.class, instance, "server", server);
            set(SableSources.class, instance, "bridge", bridge);
            set(SableSources.class, instance, "shapes", shapes);
            set(SableSources.class, null, "instance", instance);
            assertDoesNotThrow(SableSources::stop);
            assertTrue(SableBridge.serverFailed());
            assertFalse(SableSources.active());
            assertThrows(RejectedExecutionException.class, shapes::scan);
        } finally {
            set(SableSources.class, null, "instance", null);
            SableBridge.Capability.SERVER.failed.set(false);
            shapes.stop();
        }
    }

    @Test void sableDiscoveryClearsFailedPersistenceAndReportsMissing(@TempDir Path directory) throws Exception {
        var server = allocator.allocateInstance(DedicatedServer.class);
        set(MinecraftServer.class, server, "levels", Map.of());
        var instance = allocator.allocateInstance(SableSources.class);
        var shapes = new SableShapes(new SableStore(directory));
        var key = new SubLevelData.Key(UUID.randomUUID(), "minecraft:overworld");
        var type = Class.forName(SableSources.class.getName() + "$Source");
        var source = allocator.allocateInstance(type);
        set(type, source, "version", 1);
        set(type, source, "persisted", CompletableFuture.failedFuture(new IllegalStateException("test write failed")));
        try {
            set(SableSources.class, instance, "server", server);
            set(SableSources.class, instance, "shapes", shapes);
            set(SableSources.class, instance, "sources", new LinkedHashMap<>(Map.of(key, source)));
            set(SableSources.class, null, "instance", instance);
            assertDoesNotThrow(SableSources::serverTick);
            assertEquals(UnavailableReason.MISSING, SableSources.unavailable(new SableShapes.Key(key, 1)));
            var persisted = type.getDeclaredField("persisted");
            persisted.setAccessible(true);
            assertNull(persisted.get(source));
        } finally {
            SableSources.stop();
        }
    }

    private static void set(Class<?> type, Object receiver, String name, Object value) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(receiver, value);
    }
}
