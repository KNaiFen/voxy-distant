package dev.voxydistant.client.objects;

import dev.voxydistant.DebugLog;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import org.slf4j.Logger;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Shared bounded chunk-assembly, background decode completion, and GPU release helpers. */
final class ShapeClientSupport {
    interface MeshSet extends AutoCloseable {
        boolean complete();
        String failure();
        int bytes();
        List<ObjectMesh> meshes();
        @Override void close();
    }

    private ShapeClientSupport() {}

    static int appendChunk(Logger log, String label, int epoch, Object key, byte[] encoded, int offset, byte[] data, Runnable onMismatch) {
        if (encoded == null || data.length > encoded.length - offset) {
            DebugLog.warnObject(log, "Discarded out-of-order {} shape for {} in epoch {}", label, key, epoch);
            onMismatch.run();
            return -1;
        }
        System.arraycopy(data, 0, encoded, offset, data.length);
        return offset + data.length;
    }

    static <S> S awaitDecoded(Logger log, String label, Object key, Future<S> future, Consumer<String> onFail) {
        try { return future.get(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            DebugLog.warnObject(log, "{} decode interrupted for {}", label, key, e);
        } catch (ExecutionException | RuntimeException e) {
            DebugLog.warnObject(log, "{} decode failed for {}", label, key, e instanceof ExecutionException ? e.getCause() : e);
        }
        onFail.accept("decode");
        return null;
    }

    static void releaseMeshes(MeshSet meshes, boolean beforeDraw, Runnable onFree) {
        if (meshes != null) {
            ObjectClient.releaseShapeMeshes(meshes.meshes(), beforeDraw, onFree);
            meshes.close();
        }
    }
}
