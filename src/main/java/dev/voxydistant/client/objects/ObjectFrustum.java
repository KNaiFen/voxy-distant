package dev.voxydistant.client.objects;

import me.cortex.voxy.client.iris.IrisShaderPatch.WorldCurvature;
import org.joml.FrustumIntersection;

/** Noxy applies curvature per vertex in camera space; use its conservative envelope before submission. */
record ObjectFrustum(FrustumIntersection frustum, WorldCurvature curvature) {
    private boolean hasValidCurvature() {
        return curvature.enabled() && Float.isFinite(curvature.inverseTwoRadius()) && curvature.inverseTwoRadius() > 0f;
    }

    boolean sphere(float x, float y, float z, float radius) {
        if (!hasValidCurvature()) return frustum.testSphere(x, y, z, radius);
        return box(x - radius, y - radius, z - radius, x + radius, y + radius, z + radius);
    }

    boolean box(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        if (hasValidCurvature()) {
            double near = Math.hypot(Math.max(0, Math.max(minX, -maxX)), Math.max(0, Math.max(minZ, -maxZ)));
            double far = Math.hypot(Math.max(Math.abs(minX), Math.abs(maxX)), Math.max(Math.abs(minZ), Math.abs(maxZ)));
            minY = (float) (minY - drop(far));
            maxY = (float) (maxY - drop(near));
        }
        return frustum.testAab(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private double drop(double radius) {
        double excess = Math.max(radius - curvature.protectedRadiusBlocks(), 0);
        return excess * excess * curvature.inverseTwoRadius();
    }
}
