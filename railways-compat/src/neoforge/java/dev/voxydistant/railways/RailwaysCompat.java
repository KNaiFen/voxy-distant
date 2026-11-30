package dev.voxydistant.railways;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

@Mod(value = "noxy_railways_compat", dist = Dist.CLIENT)
public final class RailwaysCompat {
    public RailwaysCompat(IEventBus bus) {
        bus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(RailwaysBogeys::register));
    }
}
