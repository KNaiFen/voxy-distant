package dev.voxydistant.compat.sable;

import dev.voxydistant.client.RemoteClient;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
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
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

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
}
