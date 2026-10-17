package dev.voxydistant.smoke;

import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.server.RemoteServer;
import java.util.function.Consumer;

/** Enabled only while the owner-thread capacity state check is running. */
public final class TrackReadStub {
    public static boolean active;
    public static Consumer<RemoteServer.TrackRead> callback;
    public static TrackData.ChunkKey key;
    public static int reads;
    public static void complete(int blocks) {
        var block = new TrackData.Block(2048 << 8, com.simibubi.create.AllBlocks.TRACK.getDefaultState());
        var result = new RemoteServer.TrackRead(new TrackData.StraightChunk(key, 1, java.util.Collections.nCopies(blocks, block), 0), true);
        var done = callback; callback = null; done.accept(result);
    }
}
