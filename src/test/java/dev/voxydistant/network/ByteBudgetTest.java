package dev.voxydistant.network;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ByteBudgetTest {
    @Test void lowRateBucketsEventuallyAdmitWholeStraightPacket() {
        for (double rate : new double[]{125000, 62500, 31250, 1}) {
            var budget = new ByteBudget();
            budget.update(1, rate);
            budget.update(1 + (long)Math.ceil(65536 / rate * 1e9), rate);
            assertEquals(65536, budget.available(), "rate=" + rate);
            budget.spend(65536);
            assertEquals(0, budget.available());
            assertThrows(IllegalArgumentException.class, () -> budget.spend(1));
        }
    }

    @Test void packetBoundariesAndRepeatedSpendingPreserveRateAccounting() {
        for (int packet : new int[]{33024, 33025, 65535, 65536}) {
            var budget = new ByteBudget();
            double rate = 31250;
            long start = 1;
            budget.update(start, rate);
            double initial = budget.available();
            long spent = 0;
            for (int step = 1; step <= 2000; step++) {
                long now = start + step * 50_000_000L;
                budget.update(now, rate);
                assertTrue(budget.available() <= 65536);
                if (budget.available() >= packet) { budget.spend(packet); spent += packet; }
                assertTrue(spent <= initial + (now - start) / 1e9 * rate);
            }
            assertTrue(spent >= packet, "never sent packet=" + packet);
            assertThrows(IllegalArgumentException.class, () -> budget.spend(-1));
            int available = budget.available();
            assertThrows(IllegalArgumentException.class, () -> budget.spend(available + 1));
            budget.spend(available);
            assertEquals(0, budget.available());
        }
    }

    @Test void mixedTerrainPoseAndWholeShapeKeepAllSharedBucketsAccounted() {
        var total = new ByteBudget(); var personal = new ByteBudget();
        var shape = new ByteBudget(); var pose = new ByteBudget();
        double[] rates = {125000, 62500, 31250, 12500};
        ByteBudget[] buckets = {total, personal, shape, pose};
        long[] spent = new long[4];
        for (int i = 0; i < buckets.length; i++) buckets[i].update(1, rates[i]);
        int shapePackets = 0, posePackets = 0, terrainPackets = 0;
        int lastShape = 0, maxShapeGap = 0;
        for (int step = 1; step <= 2400; step++) {
            long now = 1 + step * 50_000_000L;
            for (int i = 0; i < buckets.length; i++) buckets[i].update(now, rates[i]);
            // Each accepted payload is charged once to both shared buckets and its class bucket.
            if (step % 20 == 0 && total.available() >= 8192 && personal.available() >= 8192) {
                total.spend(8192); personal.spend(8192); spent[0] += 8192; spent[1] += 8192; terrainPackets++;
            }
            if (total.available() >= 65536 && personal.available() >= 65536 && shape.available() >= 65536) {
                total.spend(65536); personal.spend(65536); shape.spend(65536);
                spent[0] += 65536; spent[1] += 65536; spent[2] += 65536; shapePackets++;
                maxShapeGap = Math.max(maxShapeGap, step - lastShape); lastShape = step;
            }
            if (total.available() >= 256 && personal.available() >= 256 && pose.available() >= 256) {
                total.spend(256); personal.spend(256); pose.spend(256);
                spent[0] += 256; spent[1] += 256; spent[3] += 256; posePackets++;
            }
            for (int i = 0; i < buckets.length; i++) {
                assertTrue(spent[i] <= rates[i] / 20 + step * .05 * rates[i], "bucket=" + i);
                assertTrue(buckets[i].available() >= 0 && buckets[i].available() <= 65536);
            }
        }
        assertTrue(posePackets > 2300 && terrainPackets > 110);
        assertTrue(shapePackets > 30 && maxShapeGap <= 65, "whole shape progress under mixed virtual traffic");
        assertEquals(spent[0], spent[1]);
        assertEquals(spent[0], spent[2] + spent[3] + terrainPackets * 8192L);
    }

}
