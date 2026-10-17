package dev.voxydistant.railways;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod(RailwaysCompat.ID)
public final class RailwaysCompat {
    public static final String ID = "noxy_railways_compat";

    @Mod.EventBusSubscriber(modid = ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class Client {
        private Client() {}
        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(RailwaysBogeys::register);
        }
    }
}
