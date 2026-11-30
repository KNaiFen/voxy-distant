package dev.voxydistant;

import dev.voxydistant.client.ClientEvents;
import dev.voxydistant.config.DistantConfig;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;

@Mod(VoxyDistant.ID)
public final class VoxyDistant {
    public static final String ID = "voxy_distant";
    public VoxyDistant() {
        DiagnosticLog.initialize();
        var modVersions=new java.util.TreeMap<String,String>();
        net.minecraftforge.fml.ModList.get().getMods().forEach(mod->modVersions.put(mod.getModId(),mod.getVersion().toString()));
        DebugLog.log("RUNTIME mods voxy_distant={} noxy={} minecraft={} forge={} loaded_mods={}",
                net.minecraftforge.fml.ModList.get().getModContainerById(ID).orElseThrow().getModInfo().getVersion().toString(),
                net.minecraftforge.fml.ModList.get().getModContainerById("voxy").map(mod->mod.getModInfo().getVersion().toString()).orElse("absent"),
                net.minecraft.SharedConstants.getCurrentVersion().getName(),net.minecraftforge.versions.forge.ForgeVersion.getVersion(),modVersions);
        dev.voxydistant.config.ConfigLanguage.initialize();
        DistantConfig.migrate();
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, DistantConfig.SPEC, "voxy_distant.toml");
        net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().addListener((net.minecraftforge.fml.event.config.ModConfigEvent.Loading e)->{
            if (e.getConfig().getSpec() == DistantConfig.SPEC) {
                var file = (com.electronwill.nightconfig.core.file.CommentedFileConfig) e.getConfig().getConfigData();
                com.electronwill.nightconfig.core.file.FileWatcher.defaultInstance().removeWatch(file.getNioPath());
                DistantConfig.register(file.getNioPath(), file);
            }
        });
        dev.voxydistant.network.Protocol.register();
        dev.voxydistant.objects.ObjectProtocol.register();
        dev.voxydistant.platform.ServerEvents.register();
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientEvents.register());
    }
}
