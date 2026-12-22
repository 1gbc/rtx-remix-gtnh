package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;

import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.HashMap;

/** Removes overlapping horizontal caps from the vanilla connected pane volume. */
final class StainedGlassPaneFaces {
    private static final int STRIDE = HardcodedVertex.STRIDE;
    private static final int QUAD_BYTES = 4 * STRIDE;
    private static final float LOWER_EDGE = 7f / 16;
    private static final float UPPER_EDGE = 9f / 16;

    private StainedGlassPaneFaces() {}

    static int removeOverlappingCaps(ByteBuffer vertices) {
        return removeOverlappingCaps(vertices, null);
    }

    static int removeOverlappingCaps(ByteBuffer vertices, TerrainMediaSnapshot stainedPanes) {
        var caps = new HashMap<Plane, Caps>();
        for (int first = 0; first < vertices.limit(); first += QUAD_BYTES) {
            float normalY = vertices.getFloat(first + 16);
            if (Math.abs(normalY) < 0.999f) continue;
            float y = vertices.getFloat(first + 4);
            float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
            float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            for (int corner = first; corner < first + QUAD_BYTES; corner += STRIDE) {
                float x = vertices.getFloat(corner), z = vertices.getFloat(corner + 8);
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minZ = Math.min(minZ, z);
                maxZ = Math.max(maxZ, z);
            }
            int x = (int) Math.floor((minX + maxX) * 0.5f);
            int z = (int) Math.floor((minZ + maxZ) * 0.5f);
            boolean narrowX = minX == x + LOWER_EDGE && maxX == x + UPPER_EDGE;
            boolean narrowZ = minZ == z + LOWER_EDGE && maxZ == z + UPPER_EDGE;
            Cap shape;
            if (narrowX && narrowZ) shape = Cap.CENTER;
            else if (narrowZ && minX == x && maxX == x + 1) shape = Cap.X_BAR;
            else if (narrowX && minZ == z && maxZ == z + 1) shape = Cap.Z_BAR;
            else continue;
            caps.computeIfAbsent(new Plane(x, y, z, normalY > 0), ignored -> new Caps()).put(shape, first);
        }

        var discarded = new BitSet();
        for (var cap : caps.entrySet()) {
            var faces = cap.getValue();
            if (faces.ambiguous || faces.center < 0) continue;
            if (faces.xBar >= 0 && faces.zBar >= 0) {
                // Keep the Z bar and reuse the center quad's capacity for the high-X arm.
                vertices.put(faces.center, vertices, faces.xBar, QUAD_BYTES);
                float x = cap.getKey().x();
                clipX(vertices, faces.xBar, x + LOWER_EDGE, true);
                clipX(vertices, faces.center, x + UPPER_EDGE, false);
            } else if (faces.xBar >= 0 || faces.zBar >= 0) {
                discarded.set(faces.center / QUAD_BYTES);
            } else if (stainedPanes != null) {
                // Et Futurum's isolated thin post can contribute both 0.999 and 0.001 caps
                // when its legacy static MCPatcher edge lookup fails on threaded Angelica.
                var plane = cap.getKey();
                int boundary = Math.round(plane.y());
                float inset = plane.upward() ? boundary - plane.y() : plane.y() - boundary;
                if (inset >= 0f && inset <= 0.002f && stainedPanes.joinsStainedPanes(plane.x(), boundary, plane.z())) {
                    discarded.set(faces.center / QUAD_BYTES);
                }
            }
        }

        // A material split containing only caps has no side wall to prove a closed replacement.
        if (discarded.isEmpty() || discarded.cardinality() == vertices.limit() / QUAD_BYTES) {
            return vertices.limit() / STRIDE;
        }
        int write = 0;
        for (int first = 0; first < vertices.limit(); first += QUAD_BYTES) {
            if (discarded.get(first / QUAD_BYTES)) continue;
            if (write != first) vertices.put(write, vertices, first, QUAD_BYTES);
            write += QUAD_BYTES;
        }
        vertices.limit(write);
        return write / STRIDE;
    }

    private static void clipX(ByteBuffer vertices, int first, float edge, boolean keepLower) {
        for (int corner = first; corner < first + QUAD_BYTES; corner += STRIDE) {
            float x = vertices.getFloat(corner);
            if (keepLower ? x <= edge : x >= edge) continue;
            for (int other = first; other < first + QUAD_BYTES; other += STRIDE) {
                float otherX = vertices.getFloat(other);
                if (vertices.getFloat(other + 8) != vertices.getFloat(corner + 8)
                        || (keepLower ? otherX > edge : otherX < edge)) continue;
                float amount = (edge - x) / (otherX - x);
                for (int uv = 24; uv <= 28; uv += Float.BYTES) {
                    float from = vertices.getFloat(corner + uv);
                    vertices.putFloat(corner + uv, from + amount * (vertices.getFloat(other + uv) - from));
                }
                vertices.putFloat(corner, edge);
                break;
            }
        }
    }

    private enum Cap { CENTER, X_BAR, Z_BAR }

    private record Plane(int x, float y, int z, boolean upward) {}

    private static final class Caps {
        private int center = -1;
        private int xBar = -1;
        private int zBar = -1;
        private boolean ambiguous;

        private void put(Cap shape, int offset) {
            switch (shape) {
                case CENTER -> { ambiguous |= center >= 0; center = offset; }
                case X_BAR -> { ambiguous |= xBar >= 0; xBar = offset; }
                case Z_BAR -> { ambiguous |= zBar >= 0; zBar = offset; }
            }
        }
    }
}
