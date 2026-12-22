package com.nvidia.rtxremix.gtnh.terrain;

import java.nio.FloatBuffer;

/** Immutable bounds of a single uploaded depth mesh, in its local coordinates. */
public record DepthBounds(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
    public static final DepthBounds UNBOUNDED = new DepthBounds(
            Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN);

    public boolean valid() {
        return Float.isFinite(minX) && Float.isFinite(minY) && Float.isFinite(minZ)
                && Float.isFinite(maxX) && Float.isFinite(maxY) && Float.isFinite(maxZ)
                && minX <= maxX && minY <= maxY && minZ <= maxZ;
    }

    public static DepthBounds read(FloatBuffer positions) {
        if (positions == null || positions.remaining() < 3) return DepthBounds.UNBOUNDED;
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        int start = positions.position();
        int end = positions.limit();
        for (int i = start; i + 2 < end; i += 3) {
            float x = positions.get(i);
            float y = positions.get(i + 1);
            float z = positions.get(i + 2);
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return DepthBounds.UNBOUNDED;
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
        }
        return minX <= maxX ? new DepthBounds(minX, minY, minZ, maxX, maxY, maxZ) : DepthBounds.UNBOUNDED;
    }
}
