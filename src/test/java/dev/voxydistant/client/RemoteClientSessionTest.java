package dev.voxydistant.client;

import dev.voxydistant.config.DistanceBands;
import dev.voxydistant.network.Protocol;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.cortex.voxy.common.config.section.SectionStorage;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.LongConsumer;
import static org.junit.jupiter.api.Assertions.*;

class RemoteClientSessionTest {
    @Test void failedSessionConstructionReleasesAcquiredWorld() throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            //? if >=1.21.1 {
            net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
            //?}
            boot.setBoolean(null, true);
            net.minecraft.core.registries.BuiltInRegistries.bootStrap();
        }
        var engine = new WorldEngine(new SectionStorage() {
            public int loadSection(WorldSection section) { return 1; }
            public void saveSection(WorldSection section) {}
            public void putIdMapping(int id, ByteBuffer bytes) {}
            public Int2ObjectOpenHashMap<byte[]> getIdMappingsData() { return new Int2ObjectOpenHashMap<>(); }
            public void flush() {}
            public void close() {}
            public void iteratePositions(int level, LongConsumer callback) {}
        });
        var hello = new Protocol.Hello("test", "minecraft:overworld", 32, 0, 16, List.of("32:2"));
        engine.acquireRef();
        try {
            assertTrue(engine.isWorldUsed());
            assertThrows(RuntimeException.class, () -> RemoteClient.createSession(engine, null, hello, DistanceBands.parse(hello.bands())));
            assertFalse(engine.isWorldUsed());
        } finally {
            if (engine.isWorldUsed()) engine.releaseRef();
            engine.free();
        }
    }

    @Test void effectiveViewClampsExtremeRenderDistancesForProtocolCompatibility() {
        assertEquals(0, RemoteClient.effectiveView(-1));
        assertEquals(10, RemoteClient.effectiveView(10));
        assertEquals(64, RemoteClient.effectiveView(64));
        assertEquals(64, RemoteClient.effectiveView(109));
    }
}
