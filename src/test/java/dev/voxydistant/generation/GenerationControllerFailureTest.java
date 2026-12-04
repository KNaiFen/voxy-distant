package dev.voxydistant.generation;

import me.cortex.voxy.common.world.WorldEngine;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GenerationControllerFailureTest {
    @Test void failedDiscoveryIsConsumedOnceWithPlannerResetAndBackoff() throws Exception {
        try(var fixture=new Fixture()){
            field(fixture.type,"discoveryTask").set(fixture.session,CompletableFuture.failedFuture(new LinkageError("planner failure")));
            var refill=fixture.type.getDeclaredMethod("refill",int.class);refill.setAccessible(true);
            refill.invoke(fixture.session,1);
            assertNull(field(fixture.type,"discoveryTask").get(fixture.session));
            assertTrue(field(fixture.type,"discoveryReset").getBoolean(fixture.session));
            long until=field(fixture.type,"discoveryRetryAt").getLong(fixture.session);
            assertTrue(until-System.nanoTime()>0);
            refill.invoke(fixture.session,1);
            assertNull(field(fixture.type,"discoveryTask").get(fixture.session));
            assertEquals(until,field(fixture.type,"discoveryRetryAt").getLong(fixture.session));
        }
    }

    @Test void retiredCancelledOrFailedDiscoveryReleasesReferenceOnlyOnce() throws Exception {
        var cancelled=new CompletableFuture<>();cancelled.cancel(false);
        for(var discovery:new CompletableFuture<?>[]{cancelled,CompletableFuture.failedFuture(new LinkageError("planner failure"))}){
            try(var fixture=new Fixture()){
                field(fixture.type,"discoveryTask").set(fixture.session,discovery);
                fixture.pool.shutdown(); assertTrue(fixture.pool.awaitTermination(5,TimeUnit.SECONDS));
                var release=fixture.type.getDeclaredMethod("releaseIfFinished");release.setAccessible(true);
                assertEquals(true,release.invoke(fixture.session));
                assertNull(field(fixture.type,"discoveryTask").get(fixture.session));
                assertEquals(true,release.invoke(fixture.session));
                assertEquals(0,fixture.refs.get());
            }
        }
    }

    private static Field field(Class<?> owner,String name) throws Exception {
        var field=owner.getDeclaredField(name);field.setAccessible(true);return field;
    }
    private static final class Fixture implements AutoCloseable {
        final Class<?> type=Class.forName(GenerationController.class.getName()+"$Session");
        final Object session;
        final ExecutorService pool=Executors.newFixedThreadPool(1);
        final AtomicInteger refs=new AtomicInteger(1);
        Fixture() throws Exception {
            var unsafe=(Unsafe)field(Unsafe.class,"theUnsafe").get(null);
            session=unsafe.allocateInstance(type);
            var engine=unsafe.allocateInstance(WorldEngine.class);
            field(WorldEngine.class,"refCount").set(engine,refs);
            field(WorldEngine.class,"isLive").setBoolean(engine,true);
            field(type,"engine").set(session,engine);
            field(type,"workers").set(session,pool);
            field(type,"finished").set(session,new ConcurrentLinkedQueue<>());
        }
        public void close(){pool.shutdownNow();}
    }
}
