package dev.voxydistant.client.objects;

import net.minecraft.core.Direction;
import org.joml.Vector3f;

public final class MeshNormals {
    private MeshNormals() {}

    static boolean isUsable(float x, float y, float z) {
        float lenSq = x * x + y * y + z * z;
        return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z) && Float.isFinite(lenSq) && lenSq > 1e-12f;
    }

    public static void unpack(int packed, Direction direction, Vector3f normal) {
        if ((packed & 0x00FFFFFF) != 0) {
            normal.set((byte) packed / 127f, (byte) (packed >> 8) / 127f, (byte) (packed >> 16) / 127f);
        } else if (direction != null) {
            normal.set(direction.getStepX(), direction.getStepY(), direction.getStepZ());
        } else {
            normal.set(0f, 1f, 0f);
        }
    }
}
