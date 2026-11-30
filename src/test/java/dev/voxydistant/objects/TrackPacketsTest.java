package dev.voxydistant.objects;

import dev.voxydistant.objects.create.TrackData;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrackPacketsTest {
    // Real registry/BlockState roundtrips are exercised under ModLauncher smoke.
    @Test void roundTripsIndependentSubscriptionAndChunkRemoval() {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var subscription = new TrackPackets.Subscription(7, true, 2048, 256, 128);
            TrackPackets.writeSubscription(subscription, buffer);
            assertEquals(subscription, TrackPackets.readSubscription(buffer));
            var key = new TrackData.ChunkKey(ResourceLocation.fromNamespaceAndPath("minecraft", "overworld"), -17, 21);
            var removed = new TrackPackets.StraightRemoved(7, key, 123);
            TrackPackets.writeStraightRemoved(removed, buffer);
            assertEquals(removed, TrackPackets.readStraightRemoved(buffer));
        } finally { buffer.release(); }
    }
    @Test void rejectsOversizedChunkBeforeReadingPalette() {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeZero(65537);
            assertThrows(IllegalArgumentException.class, () -> TrackPackets.readStraightAdded(buffer));
        } finally { buffer.release(); }
    }
}
