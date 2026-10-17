package dev.voxydistant.smoke;

import com.google.gson.*;
import dev.voxydistant.client.*;
import dev.voxydistant.config.ServerSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.*;
import java.lang.reflect.*;

/** Drives actual screen widgets; never calls the server handler directly. */
final class SettingsClientCheck {
    static void command(JsonObject request)throws ReflectiveOperationException {
        var mc=Minecraft.getInstance();String action=request.get("command").getAsString();
        if(action.equals("settings-object-menu")){mc.setScreen(new DistantScreen(null));click("LOD 玩家与载具  ›");return;}
        if(action.equals("settings-client-toggle")){
            mc.setScreen(new DistantScreen(null));click(request.get("tracks").getAsBoolean()?"LOD 轨道  ›":"LOD 玩家与载具  ›");var button=(Button)mc.screen.children().getFirst();String wanted=request.get("enabled").getAsBoolean()?"开启":"关闭";if(!button.getMessage().getString().equals(wanted))button.onPress();click("保存");return;
        }
        if(action.equals("settings-object-check")){
            boolean objects=dev.voxydistant.config.DistantConfig.OBJECTS.get(),tracks=dev.voxydistant.config.DistantConfig.TRACKS.get();
            for(int h:new int[]{240,mc.getWindow().getGuiScaledHeight()}){
                mc.setScreen(new DistantScreen(null));mc.screen.init(mc,640,h);layout();click("LOD 玩家与载具  ›");var screen=mc.screen;var boxes=screen.children().stream().filter(w->w instanceof EditBox).map(w->(EditBox)w).toList();boxes.getFirst().setValue("1");click("保存");if(mc.screen!=screen)throw new AssertionError("invalid object radius accepted");click("取消");if(dev.voxydistant.config.DistantConfig.OBJECTS.get()!=objects)throw new AssertionError("cancel changed objects");
                mc.setScreen(new DistantScreen(null));mc.screen.init(mc,640,h);click("LOD 轨道  ›");layout();click("取消");
            }
            mc.setScreen(new DistantScreen(null));click("服务端设置  ›");var screen=(ServerConfigScreen)mc.screen;screen.init(mc,640,240);layout();
            var connection=ServerConfigScreen.class.getDeclaredField("connection");connection.setAccessible(true);var pending=ServerConfigScreen.class.getDeclaredField("pending");pending.setAccessible(true);var id=ServerConfigScreen.class.getDeclaredField("request");id.setAccessible(true);var group=ServerConfigScreen.class.getDeclaredField("group");group.setAccessible(true);group.setInt(screen,8);pending.setBoolean(screen,true);
            var values=ServerSettings.current().values().subList(0,ServerSettings.LEGACY_FIELD_COUNT);
            ServerConfigScreen.result((net.minecraft.network.Connection)connection.get(screen),new dev.voxydistant.network.Protocol.ConfigResult(id.getLong(screen),1,true,"",values));
            if(group.getInt(screen)!=-1||mc.screen.children().stream().filter(w->w instanceof Button b&&b.getMessage().getString().startsWith("LOD ")).count()!=0)throw new AssertionError("legacy pending category was not removed");layout();
            var draftBefore=java.util.List.copyOf(draft(screen));pending.setBoolean(screen,true);ServerConfigScreen.result((net.minecraft.network.Connection)connection.get(screen),new dev.voxydistant.network.Protocol.ConfigResult(id.getLong(screen),1,false,"expected",ServerSettings.current().values()));if(!draft(screen).equals(draftBefore))throw new AssertionError("failed result changed draft");
            var loaded=ServerConfigScreen.class.getDeclaredField("loaded");loaded.setAccessible(true);loaded.setBoolean(screen,true);pending.setBoolean(screen,true);ServerConfigScreen.result((net.minecraft.network.Connection)connection.get(screen),new dev.voxydistant.network.Protocol.ConfigResult(id.getLong(screen),1,false,"legacy expected",values));if(!loaded.getBoolean(screen)||!draft(screen).equals(draftBefore))throw new AssertionError("legacy failed result lost loaded draft");
            var packet=new dev.voxydistant.network.Protocol.ConfigRequest(1,true,1,draft(screen).subList(0,47));var buffer=new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());try{dev.voxydistant.network.Protocol.writeConfigRequest(packet,buffer);buffer.readLong();buffer.readBoolean();buffer.readLong();int count=buffer.readVarInt();if(count!=47)throw new AssertionError("legacy packet field count");for(int i=0;i<count;i++)buffer.readUtf(1024);if(buffer.isReadable())throw new AssertionError("legacy payload trailing");}finally{buffer.release();}
            screen.onClose();mc.setScreen(null);if(dev.voxydistant.config.DistantConfig.OBJECTS.get()!=objects||dev.voxydistant.config.DistantConfig.TRACKS.get()!=tracks)throw new AssertionError("menu check changed config");return;
        }
        if(action.equals("settings-open")){
            mc.setScreen(new DistantScreen(null));click("服务端设置  ›");return;
        }
        if(action.equals("settings-movement-open")){
            mc.setScreen(new DistantScreen(null));var widgets=mc.screen.children().stream().filter(w->w instanceof AbstractWidget).map(w->(AbstractWidget)w).toList();
            for(int i=0;i<widgets.size();i++)for(int j=i+1;j<widgets.size();j++){var a=widgets.get(i);var b=widgets.get(j);if(a.getX()<b.getX()+b.getWidth()&&b.getX()<a.getX()+a.getWidth()&&a.getY()<b.getY()+b.getHeight()&&b.getY()<a.getY()+a.getHeight())throw new AssertionError("overlapping settings buttons");}
            click("移动预测  ›");return;
        }
        if(action.equals("settings-movement-check")){
            var screen=(DistantScreen)mc.screen;var boxes=screen.children().stream().filter(w->w instanceof EditBox).map(w->(EditBox)w).toList();
            if(boxes.size()!=3)throw new AssertionError("movement settings missing");
            boxes.get(0).setValue("2.15");boxes.get(1).setValue("2");click("保存");
            var error=DistantScreen.class.getDeclaredField("error");error.setAccessible(true);if(mc.screen!=screen||!error.get(screen).toString().contains("必须大于"))throw new AssertionError("speed relationship accepted");
            boxes.get(1).setValue("22");boxes.get(2).setValue("0.5");click("保存");if(mc.screen==screen)throw new AssertionError("valid movement settings rejected");return;
        }
        if(action.equals("settings-close")){mc.screen.onClose();mc.setScreen(null);return;}
        if(action.equals("settings-refresh")){click("重新读取");return;}
        if(action.equals("settings-save")){click("保存并应用");return;}
        if(action.equals("settings-set")){
            String key=request.get("key").getAsString(),value=request.get("value").getAsString();
            int index=-1;for(int i=0;i<ServerSettings.FIELDS.size();i++)if(ServerSettings.FIELDS.get(i).key().equals(key))index=i;
            if(index<0)throw new IllegalArgumentException(key);
            var screen=(ServerConfigScreen)mc.screen;
            var group=ServerConfigScreen.class.getDeclaredField("group");group.setAccessible(true);
            if(group.getInt(screen)>=0)click("返回分类");
            String selectedGroup=ServerSettings.FIELDS.get(index).group();click(selectedGroup+"  ›");
            int row=0;for(int i=0;i<index;i++)if(ServerSettings.FIELDS.get(i).group().equals(selectedGroup))row++;
            var scroll=ServerConfigScreen.class.getDeclaredField("scroll");scroll.setAccessible(true);scroll.setInt(screen,row);
            var rebuild=ServerConfigScreen.class.getDeclaredMethod("rebuild");rebuild.setAccessible(true);rebuild.invoke(screen);
            var widget=(AbstractWidget)screen.children().getFirst();
            if(widget instanceof EditBox box)box.setValue(value);
            else {
                for(int tries=0;tries<6&&!draft(screen).get(index).equals(value);tries++)((Button)widget).onPress();
                if(!draft(screen).get(index).equals(value))throw new IllegalArgumentException("Cannot choose "+value);
            }
            return;
        }
        if(action.equals("settings-stale-reply")){
            var screen=(ServerConfigScreen)mc.screen;var id=ServerConfigScreen.class.getDeclaredField("request");id.setAccessible(true);var pending=ServerConfigScreen.class.getDeclaredField("pending");pending.setAccessible(true);pending.setBoolean(screen,true);
            ServerConfigScreen.result(new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.CLIENTBOUND),new dev.voxydistant.network.Protocol.ConfigResult(id.getLong(screen),99,true,"",ServerSettings.current().values()));
            if(!pending.getBoolean(screen))throw new AssertionError("old connection response accepted");pending.setBoolean(screen,false);return;
        }
        throw new IllegalArgumentException(action);
    }
    @SuppressWarnings("unchecked") private static java.util.List<String> draft(ServerConfigScreen screen)throws ReflectiveOperationException{var f=ServerConfigScreen.class.getDeclaredField("draft");f.setAccessible(true);return (java.util.List<String>)f.get(screen);}
    private static void layout(){var widgets=Minecraft.getInstance().screen.children().stream().filter(w->w instanceof AbstractWidget).map(w->(AbstractWidget)w).toList();for(int i=0;i<widgets.size();i++)for(int j=i+1;j<widgets.size();j++){var a=widgets.get(i);var b=widgets.get(j);if(a.getX()<b.getX()+b.getWidth()&&b.getX()<a.getX()+a.getWidth()&&a.getY()<b.getY()+b.getHeight()&&b.getY()<a.getY()+a.getHeight())throw new AssertionError("settings widgets overlap");}}
    private static void click(String label){
        var button=Minecraft.getInstance().screen.children().stream().filter(w->w instanceof Button b&&b.getMessage().getString().equals(label)).map(w->(Button)w).findFirst().orElseThrow();
        if(!button.active)throw new IllegalStateException("Button disabled: "+label);button.onPress();
    }
    static void state(JsonObject state){
        if(!(Minecraft.getInstance().screen instanceof ServerConfigScreen screen))return;
        try{
            for(String name:new String[]{"pending","loaded","message","revision"}){var f=ServerConfigScreen.class.getDeclaredField(name);f.setAccessible(true);state.add("settings_"+name,new Gson().toJsonTree(f.get(screen)));}
            var values=new JsonObject();var draft=draft(screen);for(int i=0;i<draft.size();i++)values.addProperty(ServerSettings.FIELDS.get(i).key(),draft.get(i));state.add("settings_values",values);
        }catch(ReflectiveOperationException ex){throw new IllegalStateException(ex);}
    }
}
