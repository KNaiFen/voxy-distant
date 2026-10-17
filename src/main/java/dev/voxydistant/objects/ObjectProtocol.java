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
            new ResourceLocation("voxy_distant", "objects"), () -> "5",
            NetworkRegistry.acceptMissingOr("5"), NetworkRegistry.acceptMissingOr("5"));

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
        CHANNEL.registerMessage(8, TrainPackets.Added.class, TrainPackets::writeAdded, TrainPackets::readAdded, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(9, TrainPackets.Poses.class, TrainPackets::writePoses, TrainPackets::readPoses, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(10, TrainPackets.ShapeRequest.class, TrainPackets::writeRequest, TrainPackets::readRequest, (message, context) -> {
            var ctx=context.get(); ctx.enqueueWork(() -> ObjectServer.shapeRequest(ctx.getSender(),message)); ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(11, TrainPackets.ShapeOffer.class, TrainPackets::writeOffer, TrainPackets::readOffer, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(12, TrainPackets.ShapeCredit.class, TrainPackets::writeCredit, TrainPackets::readCredit, (message, context) -> {
            var ctx=context.get(); ctx.enqueueWork(() -> ObjectServer.shapeCredit(ctx.getSender(),message)); ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(13, TrainPackets.ShapeChunk.class, TrainPackets::writeChunk, TrainPackets::readChunk, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(14, TrainPackets.ShapeUnavailable.class, TrainPackets::writeUnavailable, TrainPackets::readUnavailable, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(15, TrackPackets.Subscription.class, TrackPackets::writeSubscription, TrackPackets::readSubscription, (message, context) -> {
            var ctx = context.get(); ctx.enqueueWork(() -> ObjectServer.subscribeTracks(ctx.getSender(), message)); ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(16, TrackPackets.Added.class, TrackPackets::writeAdded, TrackPackets::readAdded, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(17, TrackPackets.Removed.class, TrackPackets::writeRemoved, TrackPackets::readRemoved, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(18, TrackPackets.StraightAdded.class, TrackPackets::writeStraightAdded, TrackPackets::readStraightAdded, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(19, TrackPackets.StraightRemoved.class, TrackPackets::writeStraightRemoved, TrackPackets::readStraightRemoved, ObjectProtocol::client, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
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
