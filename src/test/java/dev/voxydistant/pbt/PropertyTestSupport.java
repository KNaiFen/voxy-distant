package dev.voxydistant.pbt;

import dev.voxydistant.movement.RequestShape;
import java.util.SplittableRandom;

/** Lightweight deterministic property-based testing helpers (zero external dependencies). */
public final class PropertyTestSupport {
    private PropertyTestSupport() {}

    @FunctionalInterface
    public interface Trial {
        void run(SplittableRandom rng, int trial) throws Exception;
    }

    public static void forAll(String property, int trials, long seed, Trial body) {
        SplittableRandom rng = new SplittableRandom(seed);
        for (int i = 0; i < trials; i++) {
            try {
                body.run(rng, i);
            } catch (Throwable failure) {
                throw new AssertionError("Property [" + property + "] failed at trial=" + i + " seed=" + seed + ": " + failure.getMessage(), failure);
            }
        }
    }

    public static RequestShape randomShape(SplittableRandom rng, int maxRadius) {
        int px = rng.nextInt(-2000, 2001);
        int pz = rng.nextInt(-2000, 2001);
        double angle = rng.nextDouble() * Math.PI * 2.0;
        double dx = Math.cos(angle);
        double dz = Math.sin(angle);
        if (rng.nextInt(6) == 0) { // axis-aligned bias
            int dir = rng.nextInt(4);
            dx = dir == 0 ? 1 : dir == 1 ? -1 : 0;
            dz = dir == 2 ? 1 : dir == 3 ? -1 : 0;
        }
        double amount = rng.nextInt(5) == 0 ? 0.0 : rng.nextDouble();
        int radius = 4 + rng.nextInt(Math.max(1, maxRadius - 3));
        int limit = radius + rng.nextInt(Math.max(1, radius / 2 + 1));
        double offset = amount == 0 ? 0 : rng.nextDouble() * radius * 0.4;
        double cx = Math.clamp(px + dx * offset, -RequestShape.MAX_CENTER, RequestShape.MAX_CENTER);
        double cz = Math.clamp(pz + dz * offset, -RequestShape.MAX_CENTER, RequestShape.MAX_CENTER);
        double scale = 0.5 + rng.nextDouble();
        return new RequestShape(px, pz, cx, cz, dx, dz, amount, radius, limit, scale);
    }

    public static float[] randomUnitQuaternion(SplittableRandom rng) {
        double x = rng.nextGaussian();
        double y = rng.nextGaussian();
        double z = rng.nextGaussian();
        double w = rng.nextGaussian();
        double len = Math.sqrt(x * x + y * y + z * z + w * w);
        if (len < 1e-9) return new float[]{0f, 0f, 0f, 1f};
        return new float[]{(float) (x / len), (float) (y / len), (float) (z / len), (float) (w / len)};
    }
}
