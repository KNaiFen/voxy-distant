package dev.voxydistant.objects;

import dev.voxydistant.client.objects.ObjectClient;
import dev.voxydistant.server.objects.ObjectServer;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import java.util.Optional;
import java.util.function.Supplier;

/** Optional object stream; independent of terrain protocol and receive sessions. */
public final class ObjectProtocol {
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation("voxy_distant", "objects"), () -> "3",
            NetworkRegistry.acceptMissingOr("3"), NetworkRegistry.acceptMissingOr("3"));

    public static void register() {
        CHANNEL.registerMessage(0, ObjectPackets.Reset.class, ObjectPackets::writeReset, ObjectPackets::readReset,
                ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(1, ObjectPackets.Subscription.class, ObjectPackets::writeSubscription, ObjectPackets::readSubscription,
                (message, context) -> {
                    var ctx = context.get();
                    ctx.enqueueWork(() -> ObjectServer.subscribe(ctx.getSender(), message));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(2, ObjectPackets.PlayerAdded.class, ObjectPackets::writePlayerAdded, ObjectPackets::readPlayerAdded,
                ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(3, ObjectPackets.Removed.class, ObjectPackets::writeRemoved, ObjectPackets::readRemoved,
                ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(4, ObjectPackets.Poses.class, ObjectPackets::writePoses, ObjectPackets::readPoses,
                ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(5, ObjectPackets.Appearance.class, ObjectPackets::writeAppearance, ObjectPackets::readAppearance,
                ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(6, ObjectPackets.VehicleAdded.class, ObjectPackets::writeVehicleAdded, ObjectPackets::readVehicleAdded,
                ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(7, ObjectPackets.Relation.class, ObjectPackets::writeRelation, ObjectPackets::readRelation,
                ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    private static void client(Object message, Supplier<NetworkEvent.Context> context) {
        var ctx = context.get();
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ObjectClient.receive(ctx.getNetworkManager(), message));
        ctx.setPacketHandled(true);
    }

    public static boolean present(Connection connection) { return CHANNEL.isRemotePresent(connection); }
    public static void send(ServerPlayer player, Object message) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), message);
    }
    private ObjectProtocol() {}
}
