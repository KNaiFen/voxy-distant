package dev.voxydistant.network;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.extensions.ICommonPacketListener;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.HandlerThread;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class PacketTransport {
    private record Payload(CustomPacketPayload.Type<Payload> type, Object message) implements CustomPacketPayload {}

    private final ResourceLocation id;
    private final String version;
    private final Map<Class<?>, CustomPacketPayload.Type<Payload>> types = new HashMap<>();
    private PayloadRegistrar registrar;

    public PacketTransport(ResourceLocation id, String version) { this.id = id; this.version = version; }

    public void register(RegisterPayloadHandlersEvent event, Runnable protocol) {
        registrar = event.registrar(id.getNamespace()).versioned(version).optional().executesOn(HandlerThread.NETWORK);
        protocol.run();
        registrar = null;
    }

    public <M> void register(int number, Class<M> messageClass, BiConsumer<M, FriendlyByteBuf> encode,
                             Function<FriendlyByteBuf, M> decode, BiConsumer<M, Protocol.Context> receive, boolean clientbound) {
        var type = new CustomPacketPayload.Type<Payload>(location(number));
        types.put(messageClass, type);
        StreamCodec<RegistryFriendlyByteBuf, Payload> codec = StreamCodec.of(
                (buffer, payload) -> encode.accept(messageClass.cast(payload.message()), buffer),
                buffer -> new Payload(type, decode.apply(buffer)));
        IPayloadHandler<Payload> handler = (payload, context) -> receive.accept(messageClass.cast(payload.message()),
                new Protocol.Context(context.connection(), clientbound ? null : (ServerPlayer) context.player(), context::enqueueWork));
        if (clientbound) registrar.playToClient(type, codec, handler);
        else registrar.playToServer(type, codec, handler);
    }

    private ResourceLocation location(int number) { return id.withSuffix("/" + number); }
    public boolean isRemotePresent(Connection connection) {
        return connection.getPacketListener() instanceof ICommonPacketListener listener && listener.hasChannel(location(0));
    }
    public boolean hasClientChannel(ServerPlayer player) { return player.connection.hasChannel(location(0)); }
    public void sendToServer(Object message) { PacketDistributor.sendToServer(new Payload(types.get(message.getClass()), message)); }
    public void send(ServerPlayer player, Object message) { PacketDistributor.sendToPlayer(player, new Payload(types.get(message.getClass()), message)); }
}
