package dev.voxydistant.client;

import dev.voxydistant.generation.GenerationController;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.fml.ModContainer;

public final class ClientEvents {
    public static void register(IEventBus modBus, ModContainer container) {
        dev.voxydistant.compat.VoxyBridge.register();
        if (dev.voxydistant.platform.Platform.isLoaded("vettura"))
            dev.voxydistant.client.objects.VetturaRoadClient.initialize();
        modBus.addListener(
                (net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent event) -> event.registerReloadListener(
                        (net.minecraft.server.packs.resources.ResourceManagerReloadListener) manager -> dev.voxydistant.client.objects.ObjectClient.reloadModels()));
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new DistantScreen(parent));
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(ClientEvents::clientTick);
        bus.addListener(ClientEvents::serverTick);
        bus.addListener(ClientEvents::serverStopping);
        bus.addListener(ClientEvents::screen);
        bus.addListener(ClientEvents::unload);
        bus.addListener((net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.Clone event)->RemoteClient.close());
        bus.addListener((net.neoforged.neoforge.client.event.RegisterClientCommandsEvent e) -> CacheIndexRebuild.commands(e.getDispatcher()));
    }
    private static void clientTick(ClientTickEvent.Post event) {
            var mc=net.minecraft.client.Minecraft.getInstance();var player=mc.player;
            var config=new dev.voxydistant.movement.MovementPrediction.Settings(dev.voxydistant.config.DistantConfig.MOVEMENT_PREDICTION.get(),dev.voxydistant.config.DistantConfig.MOVEMENT_START.get(),dev.voxydistant.config.DistantConfig.MOVEMENT_MAXIMUM.get(),dev.voxydistant.config.DistantConfig.MOVEMENT_SECONDS.get());
            dev.voxydistant.movement.MovementPrediction.CLIENT.capture(mc.level,player==null?0:player.getX(),player==null?0:player.getZ(),mc.isPaused(),config);
            RemoteClient.tick(); GenerationController.clientTick();
            dev.voxydistant.client.objects.VetturaRoadClient.tick();
            dev.voxydistant.client.objects.ObjectClient.tick();
            CacheIndexRebuild.tick();
    }
    private static void unload(net.neoforged.neoforge.event.level.ChunkEvent.Unload event) {
        if(event.getLevel().isClientSide()&&event.getChunk() instanceof net.minecraft.world.level.chunk.LevelChunk chunk)RemoteClient.unload(chunk);
    }
    private static void serverTick(ServerTickEvent.Post event) {
        GenerationController.serverTick(event.getServer());
    }
    private static void serverStopping(ServerStoppingEvent event) { GenerationController.serverStopping(event.getServer()); }
    private static void screen(ScreenEvent.Init.Post event) {
        if (event.getScreen() instanceof OptionsScreen parent) {
            // Match DH's 20×20 button position exactly.
            var button = Button.builder(Component.literal("VD"), pressed ->
                    net.minecraft.client.Minecraft.getInstance().setScreen(new DistantScreen(parent)))
                    .bounds(parent.width / 2 - 180, parent.height / 6 - 12, 20, 20).build();
            button.setTooltip(Tooltip.create(Component.literal("Voxy Distant 设置")));
            event.addListener(button);
        }
    }
    static void backgroundRendered(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.gui.GuiGraphics graphics) {
        NeoForge.EVENT_BUS.post(new ScreenEvent.BackgroundRendered(screen, graphics));
    }
    private ClientEvents() {}
}
