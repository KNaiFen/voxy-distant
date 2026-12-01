package dev.voxydistant.objects;

import dev.voxydistant.client.objects.ObjectClient;
import dev.voxydistant.server.objects.ObjectServer;
import dev.voxydistant.network.PacketTransport;
import dev.voxydistant.network.Protocol;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/** Optional object stream; independent of terrain protocol and receive sessions. */
public final class ObjectProtocol {
    public static final PacketTransport TRANSPORT = new PacketTransport(ResourceLocation.fromNamespaceAndPath("voxy_distant", "objects"), "7");

    public static void register() {
        TRANSPORT.register(0, ObjectPackets.Reset.class, ObjectPackets::writeReset, ObjectPackets::readReset,
                ObjectProtocol::client, true);
        TRANSPORT.register(1, ObjectPackets.Subscription.class, ObjectPackets::writeSubscription, ObjectPackets::readSubscription,
                (message, context) -> context.enqueueWork(() -> ObjectServer.subscribe(context.sender(), message)), false);
        TRANSPORT.register(2, ObjectPackets.PlayerAdded.class, ObjectPackets::writePlayerAdded, ObjectPackets::readPlayerAdded,
                ObjectProtocol::client, true);
        TRANSPORT.register(3, ObjectPackets.Removed.class, ObjectPackets::writeRemoved, ObjectPackets::readRemoved,
                ObjectProtocol::client, true);
        TRANSPORT.register(4, ObjectPackets.Poses.class, ObjectPackets::writePoses, ObjectPackets::readPoses,
                ObjectProtocol::client, true);
        TRANSPORT.register(5, ObjectPackets.Appearance.class, ObjectPackets::writeAppearance, ObjectPackets::readAppearance,
                ObjectProtocol::client, true);
        TRANSPORT.register(6, ObjectPackets.VehicleAdded.class, ObjectPackets::writeVehicleAdded, ObjectPackets::readVehicleAdded,
                ObjectProtocol::client, true);
        TRANSPORT.register(7, ObjectPackets.Relation.class, ObjectPackets::writeRelation, ObjectPackets::readRelation,
                ObjectProtocol::client, true);
        TRANSPORT.register(8, TrainPackets.Added.class, TrainPackets::writeAdded, TrainPackets::readAdded, ObjectProtocol::client, true);
        TRANSPORT.register(9, TrainPackets.Poses.class, TrainPackets::writePoses, TrainPackets::readPoses, ObjectProtocol::client, true);
        TRANSPORT.register(10, TrainPackets.ShapeRequest.class, TrainPackets::writeRequest, TrainPackets::readRequest, (message, context) -> context.enqueueWork(() -> ObjectServer.shapeRequest(context.sender(),message)), false);
        TRANSPORT.register(11, TrainPackets.ShapeOffer.class, TrainPackets::writeOffer, TrainPackets::readOffer, ObjectProtocol::client, true);
        TRANSPORT.register(12, TrainPackets.ShapeCredit.class, TrainPackets::writeCredit, TrainPackets::readCredit, (message, context) -> context.enqueueWork(() -> ObjectServer.shapeCredit(context.sender(),message)), false);
        TRANSPORT.register(13, TrainPackets.ShapeChunk.class, TrainPackets::writeChunk, TrainPackets::readChunk, ObjectProtocol::client, true);
        TRANSPORT.register(14, TrainPackets.ShapeUnavailable.class, TrainPackets::writeUnavailable, TrainPackets::readUnavailable, ObjectProtocol::client, true);
        TRANSPORT.register(15, TrackPackets.Subscription.class, TrackPackets::writeSubscription, TrackPackets::readSubscription, (message, context) -> context.enqueueWork(() -> ObjectServer.subscribeTracks(context.sender(), message)), false);
        TRANSPORT.register(16, TrackPackets.Added.class, TrackPackets::writeAdded, TrackPackets::readAdded, ObjectProtocol::client, true);
        TRANSPORT.register(17, TrackPackets.Removed.class, TrackPackets::writeRemoved, TrackPackets::readRemoved, ObjectProtocol::client, true);
        TRANSPORT.register(18, TrackPackets.StraightAdded.class, TrackPackets::writeStraightAdded, TrackPackets::readStraightAdded, ObjectProtocol::client, true);
        TRANSPORT.register(19, TrackPackets.StraightRemoved.class, TrackPackets::writeStraightRemoved, TrackPackets::readStraightRemoved, ObjectProtocol::client, true);
        TRANSPORT.register(20, SubLevelPackets.Added.class, SubLevelPackets::writeAdded, SubLevelPackets::readAdded, ObjectProtocol::client, true);
        TRANSPORT.register(21, SubLevelPackets.Poses.class, SubLevelPackets::writePoses, SubLevelPackets::readPoses, ObjectProtocol::client, true);
        TRANSPORT.register(22, SubLevelPackets.ShapeRequest.class, SubLevelPackets::writeRequest, SubLevelPackets::readRequest,
                (message, context) -> context.enqueueWork(() -> ObjectServer.subLevelShapeRequest(context.sender(), message)), false);
        TRANSPORT.register(23, SubLevelPackets.ShapeOffer.class, SubLevelPackets::writeOffer, SubLevelPackets::readOffer, ObjectProtocol::client, true);
        TRANSPORT.register(24, SubLevelPackets.ShapeCredit.class, SubLevelPackets::writeCredit, SubLevelPackets::readCredit,
                (message, context) -> context.enqueueWork(() -> ObjectServer.subLevelShapeCredit(context.sender(), message)), false);
        TRANSPORT.register(25, SubLevelPackets.ShapeChunk.class, SubLevelPackets::writeChunk, SubLevelPackets::readChunk, ObjectProtocol::client, true);
        TRANSPORT.register(26, SubLevelPackets.ShapeUnavailable.class, SubLevelPackets::writeUnavailable, SubLevelPackets::readUnavailable, ObjectProtocol::client, true);
    }

    private static void client(Object message, Protocol.Context context) { ObjectClient.receive(context.connection(), message); }
    public static boolean hasClientChannel(ServerPlayer player) { return TRANSPORT.hasClientChannel(player); }
    public static void sendToServer(Object message) { TRANSPORT.sendToServer(message); }
    public static void send(ServerPlayer player, Object message) { TRANSPORT.send(player, message); }
    private ObjectProtocol() {}
}
