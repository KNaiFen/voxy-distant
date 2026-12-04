package dev.voxydistant.compat.create;

import dev.voxydistant.objects.create.TrackData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TrackSourcesTest {
    private final ResourceLocation dimension = ResourceLocation.fromNamespaceAndPath("test", "rail");
    private final TrackData.CurveKey key = new TrackData.CurveKey(dimension, -12, 34);
    private final AABB box = new AABB(0, 0, 0, 1, 1, 1);

    @AfterEach void reset() { TrackSources.stop(); }

    @Test void unpublishedRemovalReclaimsAllOverrideSlotsAndCannotReviveOnRebuild() throws Exception {
        var pending = table("pendingOverrides");
        var applied = table("overrides");
        var reserved = table("overrideBounds");
        var other = new TrackData.CurveKey(ResourceLocation.fromNamespaceAndPath("test", "other"), -12, 34);
        pending.put(other, curve(true));
        pending.put(key, curve(true)); applied.put(key, curve(true)); reserved.put(key, box);
        assertNull(TrackSources.get(key));

        TrackSources.connectionRemoved(dimension, 34, -12);
        assertFalse(pending.containsKey(key));
        assertFalse(applied.containsKey(key));
        assertFalse(reserved.containsKey(key));
        assertTrue(pending.containsKey(other));
        publish(UUID.randomUUID(), Map.of(key, curve(false)), Map.of(key, box));
        assertFalse(TrackSources.get(key).girder());
    }

    @Test void graphScanAndMigrationPreserveValidAppearanceInBothPublicationOrders() throws Exception {
        var old = UUID.randomUUID();
        var next = UUID.randomUUID();
        var curve = Map.of(key, curve(false));
        var boxByKey = Map.of(key, box);
        table("pendingOverrides").put(key, curve(true));
        publish(old, Map.of(), Map.of());
        assertTrue(table("pendingOverrides").containsKey(key));
        table("overrides").put(key, curve(true));
        table("overrideBounds").put(key, box);
        publish(old, curve, boxByKey);
        assertTrue(TrackSources.get(key).girder());

        publish(old, Map.of(), Map.of());
        assertNull(TrackSources.get(key));
        assertTrue(table("overrideBounds").containsKey(key));
        assertTrue(table("overrides").containsKey(key));
        publish(next, curve, boxByKey);
        assertTrue(TrackSources.get(key).girder());

        publish(old, curve, boxByKey);
        publish(next, Map.of(), Map.of());
        assertTrue(TrackSources.get(key).girder());
    }

    private TrackData.Curve curve(boolean girder) {
        return new TrackData.Curve(key,0,dimension,Vec3.ZERO,new Vec3(1,0,0),new Vec3(1,0,0),new Vec3(-1,0,0),
                new Vec3(0,1,0),new Vec3(0,1,0),true,girder,false,0,0,false);
    }

    @SuppressWarnings("unchecked")
    private static Map<TrackData.CurveKey,Object> table(String name) throws Exception {
        var field = TrackSources.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<TrackData.CurveKey,Object>)field.get(null);
    }

    private static void publish(UUID graph, Map<TrackData.CurveKey,TrackData.Curve> curves, Map<TrackData.CurveKey,AABB> boxes) throws Exception {
        var method = TrackSources.class.getDeclaredMethod("publish",UUID.class,Map.class,Map.class);
        method.setAccessible(true);
        method.invoke(null,graph,curves,boxes);
    }
}
