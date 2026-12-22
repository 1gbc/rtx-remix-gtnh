package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StainedGlassPaneFacesTest {
    private static final int STRIDE = HardcodedVertex.STRIDE;
    private static final int QUAD_BYTES = 4 * STRIDE;
    private static final float LOW = 7f / 16;
    private static final float HIGH = 9f / 16;

    @Test
    void removesTheDuplicateCenterCapAndPreservesBothPhysicalHeights() {
        var vertices = ByteBuffer.allocate(5 * QUAD_BYTES);
        cap(vertices, 3f, 0.999f, 4f, 0f, 1f, LOW, HIGH, true);
        cap(vertices, 3f, 0.999f, 4f, LOW, HIGH, LOW, HIGH, true);
        cap(vertices, 3f, 0.001f, 4f, 0f, 1f, LOW, HIGH, false);
        cap(vertices, 3f, 0.001f, 4f, LOW, HIGH, LOW, HIGH, false);
        // The center cap of a different pane owns real surface area.
        cap(vertices, 4f, 0.999f, 4f, LOW, HIGH, LOW, HIGH, true);
        vertices.flip();

        assertEquals(12, StainedGlassPaneFaces.removeOverlappingCaps(vertices));
        assertEquals(3 * QUAD_BYTES, vertices.remaining());
        assertEquals(0.999f, vertices.getFloat(4));
        assertEquals(0.001f, vertices.getFloat(QUAD_BYTES + 4));
        assertEquals(-1f, vertices.getFloat(QUAD_BYTES + 16));
        assertEquals(4f + LOW, vertices.getFloat(2 * QUAD_BYTES));
    }

    @Test
    void stackedCenterCapsRequireTheSameStainedPaneOnBothSidesOfTheSectionBorder() {
        var section = new TerrainSection(-16, 32, 16, new Object(), () -> false, true);
        int cyan = TerrainMediaSnapshot.mediumId(Layer.STAINED_GLASS_PANE, 9);
        for (int above : new int[] {cyan, cyan + 1, 0, TerrainMediaSnapshot.mediumId(Layer.STAINED_GLASS, 9)}) {
            var media = TerrainMediaSnapshot.capture(section, (x, y, z) ->
                    x == -13 && z == 20 ? y == 47 ? cyan : y == 48 ? above : 0 : 0);
            var vertices = ByteBuffer.allocate(3 * QUAD_BYTES);
            cap(vertices, 3f, 15.999f, 4f, LOW, HIGH, LOW, HIGH, true);
            cap(vertices, 3f, 15.001f, 4f, LOW, HIGH, LOW, HIGH, false);
            cap(vertices, 3f, 15.5f, 4f, LOW, HIGH, LOW, HIGH, true);
            vertices.flip();
            assertEquals(above == cyan ? 8 : 12, StainedGlassPaneFaces.removeOverlappingCaps(vertices, media));
            assertEquals(above == cyan ? 15.001f : 15.999f, vertices.getFloat(4));
        }
    }

    @Test
    void splitsFourWayCapsWithoutGrowingTheMeshOrStretchingTheEdgeTexture() {
        var vertices = ByteBuffer.allocateDirect(3 * QUAD_BYTES);
        cap(vertices, 3f, 2.999f, 7f, LOW, HIGH, 0f, 1f, true);
        cap(vertices, 3f, 2.999f, 7f, 0f, 1f, LOW, HIGH, true);
        cap(vertices, 3f, 2.999f, 7f, LOW, HIGH, LOW, HIGH, true);
        vertices.flip();

        assertEquals(12, StainedGlassPaneFaces.removeOverlappingCaps(vertices));
        int lowArmHighX = QUAD_BYTES + 2 * STRIDE;
        int highArmLowX = 2 * QUAD_BYTES;
        assertEquals(3f + LOW, vertices.getFloat(lowArmHighX));
        assertEquals(LOW, vertices.getFloat(lowArmHighX + 24));
        assertEquals(3f + HIGH, vertices.getFloat(highArmLowX));
        assertEquals(HIGH, vertices.getFloat(highArmLowX + 24));
        assertEquals(2.999f, vertices.getFloat(highArmLowX + 4));
        assertEquals(7f + LOW, vertices.getFloat(highArmLowX + 8));
        assertEquals(LOW, vertices.getFloat(highArmLowX + 28));
    }

    private static void cap(ByteBuffer buffer, float x, float y, float z, float lowX, float highX,
            float lowZ, float highZ, boolean up) {
        vertex(buffer, x + lowX, y, z + lowZ, lowX, lowZ, up);
        if (up) vertex(buffer, x + lowX, y, z + highZ, lowX, highZ, true);
        else vertex(buffer, x + highX, y, z + lowZ, highX, lowZ, false);
        vertex(buffer, x + highX, y, z + highZ, highX, highZ, up);
        if (up) vertex(buffer, x + highX, y, z + lowZ, highX, lowZ, true);
        else vertex(buffer, x + lowX, y, z + highZ, lowX, highZ, false);
    }

    private static void vertex(ByteBuffer buffer, float x, float y, float z, float u, float v, boolean up) {
        int start = buffer.position();
        buffer.putFloat(x).putFloat(y).putFloat(z).putFloat(0f).putFloat(up ? 1f : -1f).putFloat(0f);
        buffer.putFloat(u).putFloat(v);
        buffer.position(start + STRIDE);
    }
}
