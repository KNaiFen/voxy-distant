package dev.voxydistant.network;

import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

public final class PacketTransport {
    private final ResourceLocation id;
    private final SimpleChannel channel;

    public PacketTransport(ResourceLocation id, String version) {
        this.id = id;
        channel = NetworkRegistry.newSimpleChannel(id, () -> version,
                NetworkRegistry.acceptMissingOr(version), NetworkRegistry.acceptMissingOr(version));
    }

    public <M> void register(int number, Class<M> type, BiConsumer<M, FriendlyByteBuf> encode,
                             Function<FriendlyByteBuf, M> decode, BiConsumer<M, Protocol.Context> receive, boolean clientbound) {
        channel.registerMessage(number, type, encode, decode, (message, supplier) -> {
            var context = supplier.get();
            var packet = new Protocol.Context(context.getNetworkManager(), context.getSender(), context::enqueueWork);
            if (clientbound) DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> receive.accept(message, packet));
            else receive.accept(message, packet);
            context.setPacketHandled(true);
        }, Optional.of(clientbound ? NetworkDirection.PLAY_TO_CLIENT : NetworkDirection.PLAY_TO_SERVER));
    }

    public boolean isRemotePresent(Connection connection) { return channel.isRemotePresent(connection); }
    public boolean hasClientChannel(ServerPlayer player) {
        var channels = NetworkHooks.getConnectionData(player.connection.connection);
        return channels != null && channels.getChannels().containsKey(id);
    }
    public void sendToServer(Object message) { channel.sendToServer(message); }
    public void send(ServerPlayer player, Object message) { channel.send(PacketDistributor.PLAYER.with(() -> player), message); }
}
