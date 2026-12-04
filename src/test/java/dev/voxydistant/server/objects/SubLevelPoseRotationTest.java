package dev.voxydistant.server.objects;

import dev.voxydistant.network.ByteBudget;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.sable.SubLevelData;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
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
            ObjectServer.sendSubLevelPoses(observer, current, batch -> {
                int cost = 64;
                for (var item : batch) cost += SubLevelPackets.poseBytes(item.pose());
                if (cost > credit.available()) return false;
                credit.spend(cost);
                return true;
            });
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
            assertTrue(ObjectServer.sendSubLevelPoses(observer, java.util.Map.of(key, pose), batch -> {
                assertTrue(pose.tick() == 2 || pose.tick() == 22);
                assertEquals(pose, batch.getFirst().pose());
                return true;
            }));
            assertEquals(tick == 22 ? 22 : 2, known.pose.tick());
        }
    }

    private static SubLevelData.Pose pose(SubLevelData.Key key, long tick, boolean dormant) {
        return new SubLevelData.Pose(key, tick, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 1, dormant);
    }
}
