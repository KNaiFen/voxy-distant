package dev.voxydistant.server;

import dev.voxydistant.network.ByteBudget;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.voxydistant.server.ObjectSendArbiter.Lane.*;

class ObjectSendArbiterTest {
    @Test void saturatedTerrainKeepsEveryObserverAndLaneMovingWithoutOverspending() {
        for(int packet:new int[]{33024,33025,65535,65536})runSaturated(4,65536,packet,33024,4800,1600);
        runSaturated(2,8192,65536,33024,12000,4000);
        runSaturated(2,65536,300,65536,48000,16000);
    }

    private void runSaturated(int peers,double rate,int trackBytes,int trainBytes,int steps,int gapBound) {
        var arbiter=new ObjectSendArbiter();var total=new ByteBudget();var shape=new ByteBudget();var timely=new ByteBudget();
        var personal=new ByteBudget[peers];var ids=new UUID[peers];
        var counts=new int[peers][3];var last=new int[peers][3];var gaps=new int[peers][3];var spent=new long[peers];var terrain=new long[peers];
        long allSpent=0,shapeSpent=0,timelySpent=0;int[] sizes={trackBytes,trainBytes,256};
        long interval=trackBytes<1000?5_000_000L:50_000_000L;
        for(int i=0;i<peers;i++){personal[i]=new ByteBudget();ids[i]=new UUID(1,i);}
        for(int step=0;step<steps;step++){
            long now=1+step*interval;total.update(now,125000);shape.update(now,31250);timely.update(now,12500);
            for(int cursor=0;cursor<peers;cursor++){
                int i=(step+cursor)%peers;
                personal[i].update(now,rate);
                int bytes=arbiter.terrainAvailable(ids[i],total,personal[i],now,31250);
                total.spend(bytes);personal[i].spend(bytes);allSpent+=bytes;spent[i]+=bytes;terrain[i]+=bytes;
            }
            for(int i=0;i<peers;i++){
                arbiter.begin(ids[i]);var owner=arbiter.bulkLane(ids[i]);
                var order=owner==TRAIN?new ObjectSendArbiter.Lane[]{TRAIN,TIMELY,TRACK}:new ObjectSendArbiter.Lane[]{TRACK,TIMELY,TRAIN};
                for(var lane:order){
                    int index=lane==TRACK?0:lane==TRAIN?1:2,bytes=sizes[index];
                    if(arbiter.trySend(ids[i],lane,bytes,rate,total,personal[i],lane==TIMELY?timely:shape,now,31250)){
                        counts[i][index]++;gaps[i][index]=Math.max(gaps[i][index],step-last[i][index]);last[i][index]=step;
                        spent[i]+=bytes;allSpent+=bytes;if(lane==TIMELY)timelySpent+=bytes;else shapeSpent+=bytes;
                        assertFalse(arbiter.trySend(ids[i],lane,bytes,rate,total,personal[i],lane==TIMELY?timely:shape,now,31250,false));
                    }
                }
                arbiter.end(ids[i]);
                assertTrue(spent[i]<=.05*rate+step*interval/1e9*rate+.001,"personal accounting");
            }
            assertTrue(allSpent<=6250+step*interval/1e9*125000+.001,"total accounting");
            assertTrue(shapeSpent<=1562.5+step*interval/1e9*31250+.001,"shape accounting");
            assertTrue(timelySpent<=625+step*interval/1e9*12500+.001,"timely accounting");
            if(step>gapBound)for(int i=0;i<peers;i++)for(int lane=0;lane<3;lane++)assertTrue(step-last[i][lane]<=gapBound,"ongoing starvation peer="+i+" lane="+lane);
        }
        for(int i=0;i<peers;i++){
            assertTrue(terrain[i]>0,"terrain progress");
            for(int lane=0;lane<3;lane++){
                gaps[i][lane]=Math.max(gaps[i][lane],steps-last[i][lane]);
                assertTrue(counts[i][lane]>=2,"no progress peer="+i+" lane="+lane+" packet="+trackBytes);
                assertTrue(gaps[i][lane]<=gapBound,"unbounded gap peer="+i+" lane="+lane+" gap="+gaps[i][lane]);
            }
        }
        long min=Long.MAX_VALUE,max=0;
        for(var count:counts)for(int lane=0;lane<2;lane++){long bytes=(long)count[lane]*sizes[lane];min=Math.min(min,bytes);max=Math.max(max,bytes);}
        assertTrue(max-min<=131072,"bulk byte fairness spread="+(max-min));
    }

    @Test void currentSizeCancellationAndMissingLaneReleaseReservations() {
        var arbiter=new ObjectSendArbiter();var id=new UUID(2,1);var total=new ByteBudget();var personal=new ByteBudget();var share=new ByteBudget();
        total.update(1,125000);personal.update(1,65536);share.update(1,31250);
        arbiter.begin(id);assertFalse(arbiter.trySend(id,TRACK,65536,65536,total,personal,share,1,31250));arbiter.end(id);
        arbiter.terrainAvailable(id,total,personal,1_000_000_001L,31250);
        assertEquals(16384d,arbiter.diagnostics().get("bulkHeld"));
        share.spend(share.available());
        arbiter.begin(id);assertFalse(arbiter.trySend(id,TRACK,256,65536,total,personal,share,1_000_000_001L,31250));arbiter.end(id);
        assertEquals(256d,arbiter.diagnostics().get("bulkHeld"));
        arbiter.clear(id,TRACK);assertEquals("none",arbiter.diagnostics().get("bulkOwner"));assertEquals(0d,arbiter.diagnostics().get("bulkHeld"));
        arbiter.begin(id);assertFalse(arbiter.trySend(id,TRAIN,65536,65536,total,personal,share,1_000_000_001L,31250));arbiter.end(id);
        arbiter.begin(id);arbiter.end(id);assertEquals(0,arbiter.diagnostics().get("bulkWaiting"));
        arbiter.begin(id);assertFalse(arbiter.trySend(id,TRACK,65536,65536,total,personal,share,1_000_000_001L,31250));arbiter.end(id);
        arbiter.clear(id);assertEquals("none",arbiter.diagnostics().get("bulkOwner"));
        arbiter.begin(id);assertNull(arbiter.bulkLane(id));arbiter.end(id);
    }

    @Test void idleObjectLanesLeaveAllAvailableCapacityForTerrain() {
        var arbiter=new ObjectSendArbiter();var total=new ByteBudget();var personal=new ByteBudget[]{new ByteBudget(),new ByteBudget()};long spent=0;
        for(int step=0;step<1200;step++){
            long now=1+step*50_000_000L;total.update(now,125000);
            for(int i=0;i<2;i++){personal[i].update(now,65536);int bytes=arbiter.terrainAvailable(new UUID(3,i),total,personal[i],now,31250);total.spend(bytes);personal[i].spend(bytes);spent+=bytes;}
            assertEquals(0,total.available());
        }
        assertEquals(7_500_000L,spent);assertEquals(0d,arbiter.diagnostics().get("bulkHeld"));
    }

    @Test void roadRotatesWithEveryBulkLaneUnderTerrainAndTimelyPressure() {
        var arbiter = new ObjectSendArbiter();
        var id = new UUID(7, 1);
        var total = new ByteBudget(); var personal = new ByteBudget();
        var share = new ByteBudget(); var timely = new ByteBudget();
        var lanes = new ObjectSendArbiter.Lane[]{ROAD, TRACK, TRAIN, SUBLEVEL};
        var counts = new java.util.EnumMap<ObjectSendArbiter.Lane, Integer>(ObjectSendArbiter.Lane.class);
        long terrain = 0;
        for (int step = 0; step < 1600; step++) {
            long now = 1 + step * 50_000_000L;
            total.update(now, 262144); personal.update(now, 262144); share.update(now, 65536); timely.update(now, 16000);
            int bytes = arbiter.terrainAvailable(id, total, personal, now, 65536);
            total.spend(bytes); personal.spend(bytes); terrain += bytes;
            arbiter.begin(id);
            var owner = arbiter.bulkLane(id);
            if (owner != null && arbiter.trySend(id, owner, 65536, 262144, total, personal, share, now, 65536))
                counts.merge(owner, 1, Integer::sum);
            if (arbiter.trySend(id, TIMELY, 256, 262144, total, personal, timely, now, 65536))
                counts.merge(TIMELY, 1, Integer::sum);
            for (var lane : lanes) if (arbiter.trySend(id, lane, 65536, 262144, total, personal, share, now, 65536, lane != owner))
                counts.merge(lane, 1, Integer::sum);
            arbiter.end(id);
        }
        assertTrue(terrain > 0);
        assertTrue(counts.getOrDefault(TIMELY, 0) > 500);
        for (var lane : lanes) {
            assertTrue(counts.getOrDefault(lane, 0) > 4, "no bulk progression for " + lane);
            assertTrue(Math.abs(counts.get(lane) - counts.get(ROAD)) <= 1);
        }
    }

    @Test void controlDenialKeepsDemandAndTimelyHeadUntilNextRound() {
        var arbiter=new ObjectSendArbiter();var id=new UUID(4,1);var total=new ByteBudget();var personal=new ByteBudget();var share=new ByteBudget();
        total.update(1,125000);personal.update(1,65536);share.update(1,12500);
        arbiter.begin(id);
        assertFalse(arbiter.trySend(id,TIMELY,2048,65536,total,personal,share,1,31250,false));
        assertFalse(arbiter.trySend(id,TIMELY,1,65536,total,personal,share,1,31250,true));
        arbiter.end(id);
        assertEquals(1,arbiter.diagnostics().get("timelyWaiting"));
        assertEquals(1228,arbiter.terrainAvailable(id,total,personal,1,31250));
        total.update(1_000_000_001L,125000);personal.update(1_000_000_001L,65536);share.update(1_000_000_001L,12500);
        arbiter.begin(id);assertTrue(arbiter.trySend(id,TIMELY,2048,65536,total,personal,share,1_000_000_001L,31250));arbiter.end(id);
        assertEquals(0,arbiter.diagnostics().get("timelyWaiting"));
    }

    @Test void completedBulkTurnYieldsToTimelyBeforeItsNextSmallPacket() {
        var arbiter=new ObjectSendArbiter();var id=new UUID(5,1);var total=new ByteBudget();var personal=new ByteBudget();var shape=new ByteBudget();var timely=new ByteBudget();
        for(var bucket:new ByteBudget[]{total,personal,shape,timely}){bucket.update(1,125000);bucket.update(1_000_000_001L,125000);}
        arbiter.begin(id);
        assertFalse(arbiter.trySend(id,TIMELY,5184,65536,total,personal,timely,1_000_000_001L,31250,false));
        assertTrue(arbiter.trySend(id,TRACK,300,65536,total,personal,shape,1_000_000_001L,31250));
        assertFalse(arbiter.trySend(id,TRACK,300,65536,total,personal,shape,1_000_000_001L,31250,false));
        arbiter.end(id);
        arbiter.begin(id);assertTrue(arbiter.trySend(id,TIMELY,5184,65536,total,personal,timely,1_000_000_001L,31250));arbiter.end(id);
    }

    @Test void lateLargePacketGetsTurnAfterCurrentSmallPacketQuantum() {
        var arbiter=new ObjectSendArbiter();var id=new UUID(6,1);var total=new ByteBudget();var personal=new ByteBudget();var shape=new ByteBudget();
        for(var bucket:new ByteBudget[]{total,personal,shape}){bucket.update(1,1_000_000);bucket.update(1_000_000_001L,1_000_000);}
        arbiter.begin(id);assertTrue(arbiter.trySend(id,TRACK,300,1_000_000,total,personal,shape,1_000_000_001L,250000));
        assertFalse(arbiter.trySend(id,TRACK,300,1_000_000,total,personal,shape,1_000_000_001L,250000,false));arbiter.end(id);
        int tracks=1,trains=0;long trackBytes=300,trainBytes=0;
        for(int round=1;round<=1000;round++){
            long now=1_000_000_001L+round*10_000_000L;
            for(var bucket:new ByteBudget[]{total,personal,shape})bucket.update(now,1_000_000);
            arbiter.begin(id);
            if(arbiter.trySend(id,TRACK,300,1_000_000,total,personal,shape,now,250000)){tracks++;trackBytes+=300;assertFalse(arbiter.trySend(id,TRACK,300,1_000_000,total,personal,shape,now,250000,false));}
            if(arbiter.trySend(id,TRAIN,65536,1_000_000,total,personal,shape,now,250000)){trains++;trainBytes+=65536;assertFalse(arbiter.trySend(id,TRAIN,65536,1_000_000,total,personal,shape,now,250000,false));}
            arbiter.end(id);
            if(round==250)assertTrue(trains>0,"late large packet still waiting after small turn");
        }
        assertTrue(trains>1);assertTrue(Math.abs(trackBytes-trainBytes)<=131072,"late arrival byte fairness tracks="+tracks+" trains="+trains);
    }

    @Test void clearingObjectLanesMidTickPreservesPeerAndRoadLane() {
        var arbiter = new ObjectSendArbiter();
        var id = new UUID(8, 1);
        var total = new ByteBudget(); var personal = new ByteBudget();
        var share = new ByteBudget(); var timely = new ByteBudget();
        for (var bucket : new ByteBudget[]{total, personal, share, timely}) {
            bucket.update(1, 262144);
            bucket.update(1_000_000_001L, 262144);
        }
        arbiter.begin(id);
        assertFalse(arbiter.trySend(id, TRACK, 65536, 262144, total, personal, share, 1_000_000_001L, 65536, false));
        assertFalse(arbiter.trySend(id, TIMELY, 256, 262144, total, personal, timely, 1_000_000_001L, 65536, false));
        // ObjectServer.resetObserver clears only object lanes; peer and ROAD lane must survive in the same send().
        arbiter.clear(id, TIMELY);
        arbiter.clear(id, TRACK);
        arbiter.clear(id, TRAIN);
        arbiter.clear(id, SUBLEVEL);
        assertTrue(arbiter.trySend(id, ROAD, 1024, 262144, total, personal, share, 1_000_000_001L, 65536));
        arbiter.end(id);
        assertEquals(0, arbiter.diagnostics().get("timelyWaiting"));
    }
}
