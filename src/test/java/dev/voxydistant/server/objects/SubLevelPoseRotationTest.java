package dev.voxydistant.server.objects;

import dev.voxydistant.network.ByteBudget;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.PoseTimeline;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.objects.create.CarriageData;
//? if >=1.21.1 {
import net.neoforged.fml.ModList;
//?} else {
/*import net.minecraftforge.fml.ModList;
*///?}
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SubLevelPoseRotationTest {
    @Test void oneBatchEveryTwentyTicksStillReachesTheTailInUnderFourHundredTicks() {
        var observer = new ObjectServer.Observer(null, 1);
        var current = new LinkedHashMap<SubLevelData.Key, SubLevelData.Pose>();
        for (int i = 0; i < 511; i++) {
            var key = new SubLevelData.Key(new UUID(0, i), "minecraft:overworld");
            observer.subLevels.put(key, new ObjectServer.SubLevelKnown(i + 1, pose(key, 0, true)));
            current.put(key, pose(key, 0, true));
        }
        var credit = new ByteBudget();
        credit.update(1, 0);
        int fullBatch = 64 + 32 * SubLevelPackets.poseBytes(current.firstEntry().getValue());
        for (int tick = 1; tick <= 800; tick++) {
            int now = tick;
            credit.update(1 + tick * 50_000_000L, tick % 20 == 0 ? fullBatch * 20 : 0);
            current.replaceAll((key, pose) -> pose(key, now, true));
            var poses = ObjectServer.subLevelPoses(observer, current, batch -> {
                int cost = 64;
                for (var item : batch) cost += SubLevelPackets.poseBytes(item.pose());
                if (cost > credit.available()) return false;
                credit.spend(cost);
                return true;
            });
            while (poses.send() == ObjectServer.PoseResult.SENT) {}
            for (var known : observer.subLevels.values())
                assertTrue(now - known.pose.tick() < 400, "heartbeat starved for handle " + known.handle);
        }
    }

    @Test void sameVersionTransitionSendsImmediatelyAndDormantHeartbeatStaysAtTwentyTicks() {
        var observer = new ObjectServer.Observer(null, 1);
        var key = new SubLevelData.Key(new UUID(0, 1), "minecraft:overworld");
        var known = new ObjectServer.SubLevelKnown(1, pose(key, 1, false));
        observer.subLevels.put(key, known);
        for (int tick = 2; tick <= 22; tick++) {
            var pose = pose(key, tick, true);
            assertNotEquals(ObjectServer.PoseResult.BLOCKED, ObjectServer.subLevelPoses(observer, java.util.Map.of(key, pose), batch -> {
                assertTrue(pose.tick() == 2 || pose.tick() == 22);
                assertEquals(pose, batch.getFirst().pose());
                return true;
            }).send());
            assertEquals(tick == 22 ? 22 : 2, known.pose.tick());
        }
    }

    @Test void oneIntermittentCreditRotatesAcrossClassesAndRetriesTheSameHeadWithFreshData() {
        var observer = new ObjectServer.Observer(null, 1);
        var players = new ArrayList<Integer>();
        var playerTick = new HashMap<Integer, Integer>();
        var trains = new LinkedHashMap<CarriageData.Key, CarriageData.Pose>();
        var subLevels = new LinkedHashMap<SubLevelData.Key, SubLevelData.Pose>();
        for (int i = 1; i <= 130; i++) {
            players.add(i);
            var train = new CarriageData.Key(new CarriageData.CarriageKey(new UUID(0, i), 1), "minecraft:overworld");
            observer.trains.put(train, new ObjectServer.TrainKnown(i, trainPose(train, 0)));
            var sub = new SubLevelData.Key(new UUID(1, i), "minecraft:overworld");
            observer.subLevels.put(sub, new ObjectServer.SubLevelKnown(i, pose(sub, 0, false)));
        }
        var acceptedOrder = new ArrayList<Integer>();
        int[] rejectedHead = new int[3];
        for (int tick = 1; tick <= 360; tick++) {
            int now = tick;
            for (var key : observer.trains.keySet()) trains.put(key, trainPose(key, now));
            for (var key : observer.subLevels.keySet()) subLevels.put(key,
                    new SubLevelData.Pose(key, now, now, 0, 0, 0, 0, 0, 1, 0, 0, 0, now + 1, 1, false));
            var admission = new java.util.function.BiPredicate<Integer, Integer>() {
                boolean credit = now % 20 == 0;
                public boolean test(Integer lane, Integer first) {
                    if (rejectedHead[lane] != 0) assertEquals(rejectedHead[lane], first);
                    if (!credit) { rejectedHead[lane] = first; return false; }
                    credit = false; rejectedHead[lane] = 0; acceptedOrder.add(lane); return true;
                }
            };
            ObjectServer.sendPoseRotation(observer,
                    new ObjectServer.PoseBatches<>(players, observer.playerPoseCursor, 64, i -> i, i -> i, batch -> {
                        if (!admission.test(0, batch.getFirst())) return false;
                        batch.forEach(handle -> playerTick.put(handle, now)); return true;
                    }, cursor -> observer.playerPoseCursor = cursor),
                    ObjectServer.trainPoses(observer, trains, batch -> {
                        assertEquals(now, batch.getFirst().pose().tick());
                        assertTrue(observer.trains.get(batch.getFirst().pose().key()).pose.shapeVersion() < now + 1);
                        return admission.test(1, batch.getFirst().handle());
                    }),
                    ObjectServer.subLevelPoses(observer, subLevels, batch -> {
                        assertEquals(now, batch.getFirst().pose().tick());
                        assertTrue(observer.subLevels.get(batch.getFirst().pose().key()).pose.shapeVersion() < now + 1);
                        return admission.test(2, batch.getFirst().handle());
                    }), false);
        }
        assertEquals(List.of(0, 1, 2), acceptedOrder.subList(0, 3));
        for (int i = 0; i < acceptedOrder.size(); i++) assertEquals(i % 3, acceptedOrder.get(i));
        assertTrue(playerTick.containsKey(130));
        assertTrue(observer.trains.values().stream().allMatch(known -> known.pose.tick() > 0));
        assertTrue(observer.subLevels.values().stream().allMatch(known -> known.pose.tick() > 0));
    }

    @Test void poseBatchesSkipUnchangedItemsWhenEmptyAcceptedOrBlocked() {
        var handles = List.of(10, 20, 30, 40);
        int[] cursor = {0};
        assertEquals(ObjectServer.PoseResult.EMPTY, new ObjectServer.PoseBatches<Integer, Integer>(handles, 0, 4,
                i -> i, i -> null, batch -> fail("unchanged batch sent"), value -> fail("empty cursor advanced")).send());
        for (boolean accept : List.of(false, true)) {
            assertEquals(accept ? ObjectServer.PoseResult.SENT : ObjectServer.PoseResult.BLOCKED,
                    new ObjectServer.PoseBatches<>(handles, 0, 4, i -> i, i -> i == 20 || i == 40 ? i : null, batch -> {
                        assertEquals(List.of(20, 40), batch); return accept;
                    }, value -> cursor[0] = value).send());
            assertEquals(accept ? 40 : 19, cursor[0]);
        }
    }

    @Test void stableCursorUsesTheNextHandleWhenARejectedObjectIsRemoved() {
        var seen = new ArrayList<Integer>();
        int[] cursor = {0};
        assertEquals(ObjectServer.PoseResult.BLOCKED, new ObjectServer.PoseBatches<>(List.of(10, 20, 30), 10, 1,
                i -> i, i -> i, batch -> false, value -> cursor[0] = value).send());
        assertEquals(ObjectServer.PoseResult.SENT, new ObjectServer.PoseBatches<>(List.of(10, 30, 40), cursor[0], 1,
                i -> i, i -> i, seen::addAll, value -> cursor[0] = value).send());
        assertEquals(List.of(30), seen);
    }

    @Test @SuppressWarnings({"rawtypes", "unchecked"})
    void playerPosesWaitForAddAndRelationAndNeverAdvanceWhenNotAdmitted() throws Exception {
        var constructor = ObjectServer.class.getDeclaredConstructor(net.minecraft.server.MinecraftServer.class);
        constructor.setAccessible(true);
        var instance = field(ModList.class, "INSTANCE");
        var previous = instance.get(null);
        var loaded = ModList.class.getDeclaredMethod("setLoadedMods", List.class);
        loaded.setAccessible(true);
        loaded.invoke(ModList.of(List.of(), List.of()), List.of());
        ObjectServer server;
        try { server = constructor.newInstance((Object)null); }
        finally { instance.set(null, previous); }
        var observer = new ObjectServer.Observer(null, 1);
        var uuid = new UUID(0, 1);
        var knownClass = Class.forName(ObjectServer.class.getName() + "$Known");
        var knownConstructor = knownClass.getDeclaredConstructor(UUID.class, int.class, int.class, PoseTimeline.Sample.class, int.class, boolean.class);
        knownConstructor.setAccessible(true);
        var initial = new PoseTimeline.Sample(1, 1, 0, 0, 0, 0, 0, 0, 0);
        var latest = new PoseTimeline.Sample(2, 2, 1, 0, 0, 0, 0, 0, 0);
        var known = knownConstructor.newInstance(uuid, 1, 42, initial, 1, false);
        var sourceClass = Class.forName(ObjectServer.class.getName() + "$PlayerSource");
        var sourceConstructor = sourceClass.getDeclaredConstructor();
        sourceConstructor.setAccessible(true);
        var source = sourceConstructor.newInstance();
        field(sourceClass, "pose").set(source, latest);
        field(sourceClass, "version").setInt(source, 2);
        ((Map)field(ObjectServer.class, "sources").get(server)).put(uuid, source);
        var build = ObjectServer.class.getDeclaredMethod("playerPoses", ObjectServer.Observer.class, java.util.function.Predicate.class);
        build.setAccessible(true);
        java.util.function.Predicate<List<?>> unexpected = batch -> fail("pose sent before add/relation or after removal");
        assertEquals(ObjectServer.PoseResult.EMPTY, ((ObjectServer.PoseBatches<?, ?>)build.invoke(server, observer, unexpected)).send());
        ((Map)observer.known).put(uuid, known);
        field(knownClass, "relationVersion").setInt(known, 1);
        assertEquals(ObjectServer.PoseResult.EMPTY, ((ObjectServer.PoseBatches<?, ?>)build.invoke(server, observer, unexpected)).send());
        field(knownClass, "relationVersion").setInt(known, 2);
        java.util.function.Predicate<List<?>> refuse = batch -> { assertEquals(List.of(known), batch); return false; };
        assertEquals(ObjectServer.PoseResult.BLOCKED, ((ObjectServer.PoseBatches<?, ?>)build.invoke(server, observer, refuse)).send());
        assertSame(initial, field(knownClass, "lastPose").get(known));
        assertEquals(1, field(knownClass, "lastSequence").getLong(known));
        java.util.function.Predicate<List<?>> accept = batch -> { assertEquals(List.of(known), batch); return true; };
        assertEquals(ObjectServer.PoseResult.SENT, ((ObjectServer.PoseBatches<?, ?>)build.invoke(server, observer, accept)).send());
        assertSame(latest, field(knownClass, "lastPose").get(known));
        observer.known.remove(uuid);
        assertEquals(ObjectServer.PoseResult.EMPTY, ((ObjectServer.PoseBatches<?, ?>)build.invoke(server, observer, unexpected)).send());
    }

    private static java.lang.reflect.Field field(Class<?> owner, String name) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static CarriageData.Pose trainPose(CarriageData.Key key, int tick) {
        return new CarriageData.Pose(key, tick, tick, 0, 0, 0, 0, 0, 0, 1, -1, null, tick + 1);
    }

    private static SubLevelData.Pose pose(SubLevelData.Key key, long tick, boolean dormant) {
        return new SubLevelData.Pose(key, tick, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 1, dormant);
    }
}
