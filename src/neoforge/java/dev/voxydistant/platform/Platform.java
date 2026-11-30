package dev.voxydistant.platform;

import java.nio.file.Path;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;

public final class Platform {
    public static boolean isLoaded(String id) { return ModList.get().isLoaded(id); }
    public static boolean isLoading(String id) { return FMLLoader.getLoadingModList().getModFileById(id) != null; }
    public static boolean isClient() { return FMLLoader.getDist().isClient(); }
    public static Path configDirectory() { return FMLPaths.CONFIGDIR.get(); }
    public static Path gameDirectory() { return FMLPaths.GAMEDIR.get(); }
    private Platform() {}
}
