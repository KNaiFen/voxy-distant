package dev.voxydistant.platform;

import com.mojang.logging.LogUtils;
import dev.voxydistant.compat.create.CreateSources;
import dev.voxydistant.compat.sable.SableSources;
import dev.voxydistant.server.RemoteServer;
import dev.voxydistant.server.objects.ObjectServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;

public final class ServerEvents {
    public static void register() {
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener((ServerStartedEvent e) -> { RemoteServer.start(e.getServer()); ObjectServer.start(e.getServer()); SableSources.start(e.getServer()); });
        bus.addListener((ServerStoppingEvent e) -> {
            stop("Sable LOD", SableSources::stop);
            stop("remote terrain", RemoteServer::stop);
            stop("distant objects", ObjectServer::stop);
        });
        bus.addListener((TickEvent.ServerTickEvent e) -> {
            if (e.phase == TickEvent.Phase.END) { RemoteServer.serverTick(); SableSources.serverTick(); ObjectServer.serverTick(); }
        });
        bus.addListener((PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer player) { RemoteServer.playerJoined(player); ObjectServer.playerJoined(player); }
        });
        bus.addListener((PlayerEvent.PlayerLoggedOutEvent e) -> {
            RemoteServer.playerLeft(e.getEntity().getUUID()); ObjectServer.playerLeft(e.getEntity().getUUID());
        });
        bus.addListener((PlayerEvent.PlayerChangedDimensionEvent e) -> replace(e.getEntity()));
        bus.addListener((PlayerEvent.PlayerRespawnEvent e) -> replace(e.getEntity()));
        bus.addListener((LivingEquipmentChangeEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer player) ObjectServer.equipmentChanged(player, e.getSlot());
        });
        bus.addListener((ChunkEvent.Load e) -> RemoteServer.chunkLoaded(e.getLevel(), e.getChunk()));
        bus.addListener((RegisterCommandsEvent e) -> RemoteServer.commands(e.getDispatcher()));
        if (Platform.isLoaded("create")) {
            bus.addListener((ServerStartedEvent e) -> CreateSources.start(e.getServer()));
            bus.addListener((ServerStoppedEvent e) -> CreateSources.stop());
            bus.addListener((TickEvent.ServerTickEvent e) -> {
                if (e.phase == TickEvent.Phase.END) CreateSources.serverTick(e.getServer());
            });
        }
    }

    private static void stop(String service, Runnable stop) {
        try { stop.run(); }
        catch (RuntimeException | LinkageError e) { LogUtils.getLogger().warn("Could not stop {}", service, e); }
    }

    private static void replace(net.minecraft.world.entity.player.Player entity) {
        if (entity instanceof ServerPlayer player) { RemoteServer.playerJoined(player); ObjectServer.playerReplaced(player); }
    }
    private ServerEvents() {}
}
