package dev.voxydistant.objects;

import dev.voxydistant.client.objects.VetturaRoadClient;
import dev.voxydistant.network.PacketTransport;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.platform.Platform;
import dev.voxydistant.server.objects.VetturaRoadServer;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

public final class VetturaRoadProtocol {
    public static final PacketTransport TRANSPORT = new PacketTransport(ResourceLocation.fromNamespaceAndPath("voxy_distant", "vettura"), "1");
    private static final boolean LOADED = Platform.isLoaded("vettura");

    private VetturaRoadProtocol() {}

    public static void register() {
        TRANSPORT.register(0, VetturaRoadPackets.Reset.class, VetturaRoadPackets::writeReset, VetturaRoadPackets::readReset, VetturaRoadProtocol::client, true);
        TRANSPORT.register(1, VetturaRoadPackets.Subscription.class, VetturaRoadPackets::writeSubscription, VetturaRoadPackets::readSubscription,
                (m, c) -> c.enqueueWork(() -> VetturaRoadServer.subscribe(c.sender(), m)), false);
        TRANSPORT.register(2, VetturaRoadPackets.ChunkAdded.class, VetturaRoadPackets::writeAdded, VetturaRoadPackets::readAdded, VetturaRoadProtocol::client, true);
        TRANSPORT.register(3, VetturaRoadPackets.ChunkRemoved.class, VetturaRoadPackets::writeRemoved, VetturaRoadPackets::readRemoved, VetturaRoadProtocol::client, true);
    }
    private static void client(Object message, Protocol.Context context) {
        if (isRemotePresent(context.connection())) VetturaRoadClient.receive(context.connection(), message);
    }
    public static boolean hasClientChannel(ServerPlayer player) { return LOADED && TRANSPORT.hasClientChannel(player); }
    public static boolean isRemotePresent(Connection connection) { return LOADED && TRANSPORT.isRemotePresent(connection); }
    public static void send(ServerPlayer player, Object message) { if (hasClientChannel(player)) TRANSPORT.send(player, message); }
    public static void subscribe(Connection connection, VetturaRoadPackets.Subscription message) {
        if (isRemotePresent(connection)) TRANSPORT.sendToServer(message);
    }
}
