package dev.voxydistant.platform;

import com.mojang.logging.LogUtils;
import dev.voxydistant.compat.sable.SableSources;
import dev.voxydistant.server.RemoteServer;
import dev.voxydistant.server.objects.ObjectServer;
import net.minecraft.server.MinecraftServer;

final class ServerShutdown {
    static void stop(MinecraftServer server, boolean worldsClosed) {
        stop("Sable LOD", () -> SableSources.stop(server, worldsClosed));
        stop("remote terrain", () -> RemoteServer.stop(server, worldsClosed));
        //? if >=1.21.1 {
        stop("Vettura roads", () -> dev.voxydistant.server.objects.VetturaRoadServer.stop(server));
        //?}
        stop("distant objects", () -> ObjectServer.stop(server));
    }

    private static void stop(String service, Runnable stop) {
        try { stop.run(); }
        catch (RuntimeException | LinkageError e) { LogUtils.getLogger().warn("Could not stop {}", service, e); }
    }
}
