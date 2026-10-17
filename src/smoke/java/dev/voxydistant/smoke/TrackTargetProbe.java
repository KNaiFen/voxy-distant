package dev.voxydistant.smoke;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import java.util.Map;

/** Reflection stays in smoke: inspect only one requested track section and its draw submission. */
public final class TrackTargetProbe {
    public static BlockPos target;
    public static JsonObject latest = new JsonObject();
    public static void sample(me.cortex.voxy.client.core.rendering.Viewport<?> view) {
        if (target == null) return;
        try {
            var mc=net.minecraft.client.Minecraft.getInstance();
            var type=Class.forName("dev.voxydistant.client.objects.TrackClient");var field=type.getDeclaredField("entries");field.setAccessible(true);
            var result=new JsonObject();result.addProperty("target",target.toShortString());
            var origin=new BlockPos(target.getX()>>4<<4,target.getY()>>4<<4,target.getZ()>>4<<4);
            result.addProperty("origin",origin.toShortString());result.addProperty("hasChunk",mc.level.hasChunkAt(origin));result.addProperty("compiled",mc.levelRenderer.isChunkCompiled(origin));
            for(var entry:((Map<?,?>)field.get(null)).values()){
                var cls=entry.getClass();var pos=cls.getDeclaredField("origin");pos.setAccessible(true);if(!origin.equals(pos.get(entry)))continue;
                for(var name:new String[]{"ready","near","gpuBytes","gpuReserved","radius","failure","uploaded"}){var f=cls.getDeclaredField(name);f.setAccessible(true);result.add(name,new com.google.gson.Gson().toJsonTree(f.get(entry)));}
                var meshes=cls.getDeclaredField("meshes");meshes.setAccessible(true);result.addProperty("meshes",((java.util.List<?>)meshes.get(entry)).size());
                var radius=cls.getDeclaredField("radius");radius.setAccessible(true);result.addProperty("sphereInFrustum",view.frustum.testSphere((float)(origin.getX()-view.cameraX),(float)(origin.getY()-view.cameraY),(float)(origin.getZ()-view.cameraZ),radius.getFloat(entry)));
                result.addProperty("sphereInNormalizedFrustum",new org.joml.FrustumIntersection().set(view.MVP,true).testSphere((float)(origin.getX()-view.cameraX),(float)(origin.getY()-view.cameraY),(float)(origin.getZ()-view.cameraZ),radius.getFloat(entry)));
            }
            var instances=dev.voxydistant.client.objects.ObjectClient.class.getDeclaredField("instances");instances.setAccessible(true);int submitted=0;
            for(var item:(java.util.List<me.cortex.voxy.client.core.rendering.objects.DistantObjectRenderer.Instance>)instances.get(null))if(item.x()==origin.getX()&&item.y()==origin.getY()&&item.z()==origin.getZ())submitted++;
            result.addProperty("submittedInstances",submitted);latest=result;
        } catch(ReflectiveOperationException error){throw new IllegalStateException(error);}
    }
}
