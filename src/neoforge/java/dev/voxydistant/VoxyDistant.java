package dev.voxydistant;

import dev.voxydistant.client.ClientEvents;
import dev.voxydistant.config.ConfigLanguage;
import dev.voxydistant.config.DistantConfig;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.objects.ObjectProtocol;
import dev.voxydistant.objects.VetturaRoadProtocol;
import dev.voxydistant.platform.Platform;
import dev.voxydistant.platform.ServerEvents;
import java.util.TreeMap;
import net.minecraft.SharedConstants;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

@Mod(VoxyDistant.ID)
public final class VoxyDistant {
    public static final String ID = "voxy_distant";

    public VoxyDistant(IEventBus bus, ModContainer container) {
        DiagnosticLog.initialize();
        var mods = new TreeMap<String, String>();
        ModList.get().getMods().forEach(mod -> mods.put(mod.getModId(), mod.getVersion().toString()));
        DebugLog.log("RUNTIME mods voxy_distant={} noxy={} minecraft={} neoforge={} loaded_mods={}",
                mods.get(ID), mods.getOrDefault("voxy", "absent"), SharedConstants.getCurrentVersion().getName(),
                FMLLoader.versionInfo().neoForgeVersion(), mods);
        ConfigLanguage.initialize();
        DistantConfig.migrate();
        container.registerConfig(ModConfig.Type.COMMON, DistantConfig.SPEC, "voxy_distant.toml");
        bus.addListener((ModConfigEvent.Loading e) -> configChanged(e.getConfig()));
        bus.addListener((ModConfigEvent.Reloading e) -> configChanged(e.getConfig()));
        bus.addListener((RegisterPayloadHandlersEvent e) -> {
            Protocol.TRANSPORT.register(e, Protocol::register);
            ObjectProtocol.TRANSPORT.register(e, ObjectProtocol::register);
            if (Platform.isLoaded("vettura")) VetturaRoadProtocol.TRANSPORT.register(e, VetturaRoadProtocol::register);
        });
        ServerEvents.register();
        if (Platform.isClient()) ClientEvents.register(bus, container);
    }

    private static void configChanged(ModConfig config) {
        if (config.getSpec() == DistantConfig.SPEC) DistantConfig.register(config.getFullPath(), config.getLoadedConfig().config());
    }
}
