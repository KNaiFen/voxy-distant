package dev.voxydistant.smoke;

import com.google.gson.Gson;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.network.NetworkRegistry;
import java.nio.file.*;
import java.io.*;
import java.util.*;

/** Real login checks; the absent-client path has no dependency on Voxy Distant or Noxy. */
public final class OptionalConnectionCheck {
    private static final Path OUTPUT=Path.of(System.getProperty("voxyDistant.benchmarkOutput"));
    private static final Gson JSON=new Gson();
    private static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    private static void write(String file,Object value){
        try{
            Files.createDirectories(OUTPUT);var path=OUTPUT.resolve(file);var temporary=OUTPUT.resolve(file+".tmp");
            Files.writeString(temporary,JSON.toJson(value));Files.move(temporary,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    public OptionalConnectionCheck(){
        if(FMLEnvironment.dist.isClient())new Client();else new Server();
    }
    private static final class Server {
        private net.minecraft.server.MinecraftServer server;
        private final Map<String,Map<String,Object>> observed=new LinkedHashMap<>();
        private int ticks;
        Server(){
            MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e)->{
                server=e.getServer();
                try{
                    var channel=new net.minecraft.resources.ResourceLocation("voxy_distant","lod");
                    var build=NetworkRegistry.class.getDeclaredMethod("buildChannelVersions");build.setAccessible(true);
                    var channels=new HashMap<>((Map<net.minecraft.resources.ResourceLocation,String>)build.invoke(null));channels.remove(channel);
                    for(String name:List.of("validateServerChannels","validateClientChannels")){
                        var validate=NetworkRegistry.class.getDeclaredMethod(name,Map.class);validate.setAccessible(true);
                        check(((Map<?,?>)validate.invoke(null,channels)).isEmpty(),name+" accepts missing VD");
                        channels.put(channel,"19");check(((Map<?,?>)validate.invoke(null,channels)).isEmpty(),name+" accepts protocol 19");
                        channels.put(channel,"17");check(((Map<?,?>)validate.invoke(null,channels)).containsKey(channel),name+" rejects protocol 17");channels.remove(channel);
                    }
                    check(NetworkRegistry.acceptsVanillaClientConnections(),"server accepts vanilla clients");
                    System.out.println("VD_OPTIONAL_PREDICATES_PASS: absent, vanilla, compatible, incompatible");
                }catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
            });
            MinecraftForge.EVENT_BUS.addListener(this::tick);
        }
        private void tick(TickEvent.ServerTickEvent event){
            if(event.phase!=TickEvent.Phase.END||server==null||++ticks%20!=0)return;
            try{
                var field=dev.voxydistant.server.RemoteServer.class.getDeclaredField("instance");field.setAccessible(true);
                Object service=field.get(null);var playersField=service.getClass().getDeclaredField("players");playersField.setAccessible(true);
                var sessions=(Map<?,?>)playersField.get(service);
                for(var player:server.getPlayerList().getPlayers()){
                    if(!player.connection.connection.isConnected())continue;
                    var data=net.minecraftforge.network.NetworkHooks.getConnectionData(player.connection.connection);
                    observed.put(player.getGameProfile().getName(),Map.of("name",player.getGameProfile().getName(),
                            "lod_session",sessions.containsKey(player.getUUID()),"handshake_channels",data==null?Map.of():data.getChannels()));
                }
                write("server-players.json",observed.values());
            }catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
        }
    }
    private static final class Client {
        private final String mode=System.getProperty("voxyDistant.optionalMode");
        private boolean connected,finished;
        private int worldTicks;
        private net.minecraft.network.Connection loginConnection;
        Client(){MinecraftForge.EVENT_BUS.addListener(this::tick);}
        private void tick(TickEvent.ClientTickEvent event){
            if(event.phase!=TickEvent.Phase.END||finished)return;
            var mc=net.minecraft.client.Minecraft.getInstance();
            if(loginConnection!=null&&mc.getConnection()==null){if(loginConnection.isConnected())loginConnection.tick();else loginConnection.handleDisconnection();}
            if(connected&&mc.screen instanceof net.minecraft.client.gui.screens.DisconnectedScreen&&!mode.equals("mismatch")){
                try{
                    var reason=mc.screen.getClass().getDeclaredField("reason");reason.setAccessible(true);
                    throw new AssertionError("Unexpected disconnect: "+reason.get(mc.screen));
                }catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
            }
            if(!connected&&mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen&&mc.getOverlay()==null){
                check(ModList.get().isLoaded("voxy_distant")!=mode.equals("absent"),"expected client ModList");
                try{
                    var build=NetworkRegistry.class.getDeclaredMethod("buildChannelVersions");build.setAccessible(true);
                    var channel=new net.minecraft.resources.ResourceLocation("voxy_distant","lod");
                    check(((Map<?,?>)build.invoke(null)).containsKey(channel)!=mode.equals("absent"),"expected client channels");
                    if(mode.equals("mismatch")){
                        var find=NetworkRegistry.class.getDeclaredMethod("findTarget",net.minecraft.resources.ResourceLocation.class);find.setAccessible(true);
                        Object instance=((Optional<?>)find.invoke(null,channel)).orElseThrow();
                        var version=instance.getClass().getDeclaredField("networkProtocolVersion");version.setAccessible(true);version.set(instance,"16");
                    }
                }catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
                mc.options.pauseOnLostFocus=false;
                String address="127.0.0.1:25576";
                mc.setScreen(new net.minecraft.client.gui.screens.Screen(net.minecraft.network.chat.Component.literal("VD optional login check")){});
                loginConnection=net.minecraft.network.Connection.connectToServer(new java.net.InetSocketAddress("127.0.0.1",25576),false);
                loginConnection.setListener(new net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl(loginConnection,mc,
                        new net.minecraft.client.multiplayer.ServerData("VD Optional",address,false),new net.minecraft.client.gui.screens.TitleScreen(),false,null,message->{}));
                // Keep the fixture's initial protocol transitions ordered on Netty.
                loginConnection.channel().eventLoop().execute(()->{
                    loginConnection.send(new net.minecraft.network.protocol.handshake.ClientIntentionPacket("127.0.0.1",25576,net.minecraft.network.ConnectionProtocol.LOGIN));
                    loginConnection.send(new net.minecraft.network.protocol.login.ServerboundHelloPacket(mc.getUser().getName(),Optional.ofNullable(mc.getUser().getProfileId())));
                });
                connected=true;
            }
            if(mode.equals("mismatch")&&mc.screen instanceof net.minecraftforge.client.gui.ModMismatchDisconnectedScreen){
                complete(Map.of("mode",mode,"rejected",true));mc.stop();return;
            }
            if(mc.level==null||mc.player==null)return;
            check(!mode.equals("mismatch"),"incompatible VD must not join");
            if(++worldTicks<100||mc.level.getChunkSource().getChunk(mc.player.chunkPosition().x,mc.player.chunkPosition().z,net.minecraft.world.level.chunk.ChunkStatus.FULL,false)==null)return;
            if(!mode.equals("absent")){
                try{check(Class.forName("dev.voxydistant.client.RemoteClient").getMethod("greeting").invoke(null)!=null,"compatible client receives Hello");}
                catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
            }
            complete(Map.of("mode",mode,"in_world",true,"vanilla_chunk_loaded",true,"installed_vd",ModList.get().isLoaded("voxy_distant"),
                    "installed_noxy",ModList.get().isLoaded("voxy"),"player",mc.player.getGameProfile().getName(),"world_ticks",worldTicks));
            mc.stop();
        }
        private void complete(Object result){finished=true;write("client-result.json",result);System.out.println("VD_OPTIONAL_CLIENT_PASS "+JSON.toJson(result));}
    }
}
