package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.gtnh.client.LegacyEntityVertices.Primitive;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyEntityVerticesTest {
    @Test
    void preservesTextureCoordinatesTintAndPackedNormals() {
        int[] raw = quad();
        var vertices = LegacyEntityVertices.decode(raw, raw.length, true, true, Topology.QUADS, 0x00000000);

        assertNotNull(vertices);
        assertEquals(4 * HardcodedVertex.STRIDE, vertices.remaining());
        assertEquals(3.0f, vertices.getFloat(0));
        assertEquals(-1.0f, vertices.getFloat(16));
        assertEquals(0.25f, vertices.getFloat(24));
        assertEquals(0.75f, vertices.getFloat(28));
        assertEquals(0x80345678, vertices.getInt(32));

        var withoutAttributes = LegacyEntityVertices.decode(raw, raw.length, false, false, Topology.QUADS, -1);
        assertNotNull(withoutAttributes);
        assertEquals(0xffffffff, withoutAttributes.getInt(32));
        assertEquals(1.0f, withoutAttributes.getFloat(20));
    }

    @Test
    void rejectsNonFiniteAndIncompleteBatches() {
        int[] raw = quad();
        assertNull(LegacyEntityVertices.decode(raw, raw.length - 8, true, true, Topology.QUADS, -1));
        assertNull(LegacyEntityVertices.decode(raw, raw.length + 32, true, true, Topology.QUADS, -1));
        raw[4] = Float.floatToRawIntBits(Float.NaN);
        assertNull(LegacyEntityVertices.decode(raw, raw.length, true, true, Topology.QUADS, -1));
    }

    @Test
    void readsOnlyCompleteTrianglesAndDerivesTheirNormals() {
        int[] raw = quad();
        assertNull(LegacyEntityVertices.decode(raw, raw.length, true, false, Topology.TRIANGLES, -1));
        var vertices = LegacyEntityVertices.decode(raw, 24, true, false, Topology.TRIANGLES, -1);
        assertNotNull(vertices);
        assertEquals(3 * HardcodedVertex.STRIDE, vertices.remaining());
        assertEquals(1f, vertices.getFloat(20));
        assertEquals(4f, vertices.getFloat(2 * HardcodedVertex.STRIDE));
        assertEquals(0x80345678, vertices.getInt(32));
    }

    @Test
    void copiesTheFixedFunctionTintWhenTheBatchHasNoColorArray() {
        int[] raw = quad();
        var vertices = LegacyEntityVertices.decode(raw, raw.length, false, true, Topology.QUADS, 0x40557F91);
        for (int i = 0; i < 4; i++) {
            assertEquals(0x40557F91, vertices.getInt(i * HardcodedVertex.STRIDE + 32));
        }
    }

    @Test
    void cachedTemplatesMultiplyVertexTintAndApplyTheBatchedTextureMatrixWithoutMutatingTheTemplate() {
        int[] raw = quad();
        var textureMatrix = new Matrix4f().translation(0.125f, 0.25f, 0f).scale(2f, 0.5f, 1f);
        var vertices = LegacyEntityVertices.decodeTemplate(raw, 4, Topology.QUADS, 0x4080ff20, textureMatrix);

        assertNotNull(vertices);
        assertEquals(4 * HardcodedVertex.STRIDE, vertices.remaining());
        assertEquals(0.625f, vertices.getFloat(24));
        assertEquals(0.625f, vertices.getFloat(28));
        assertEquals(0x2007563c, vertices.getInt(32));
        assertEquals(-1f, vertices.getFloat(16));
        assertEquals(Float.floatToRawIntBits(0.25f), raw[3]);
        assertEquals(0x80785634, raw[5]);
    }

    @Test
    void cachedTemplatesRejectOutOfBoundsAndMalformedVertexCounts() {
        int[] raw = quad();
        assertNull(LegacyEntityVertices.decodeTemplate(raw, Integer.MAX_VALUE, Topology.QUADS, -1, null));
        assertNull(LegacyEntityVertices.decodeTemplate(raw, 3, Topology.QUADS, -1, null));
        assertNull(LegacyEntityVertices.decodeTemplate(raw, 5, Topology.QUADS, -1, null));
        assertNull(LegacyEntityVertices.decodeTemplate(raw, 4, Topology.TRIANGLES, -1, null));
        assertNotNull(LegacyEntityVertices.decodeTemplate(raw, 3, Topology.TRIANGLES, -1, null));
        assertNull(LegacyEntityVertices.decodeTemplate(raw, 4, Topology.QUADS, -1,
                new Matrix4f().translation(Float.POSITIVE_INFINITY, 0f, 0f)));
    }

    @Test
    void decodeGeometryMatchesDecodeAndFallsBackToFaceNormalWhenPackedNormalIsZero() {
        int[] raw = quad();
        // Zero out packed normal on vertex 1 only; other vertices keep packed (0, -1, 0).
        raw[8 + 6] = 0;
        var buffer = LegacyEntityVertices.decode(raw, raw.length, true, true, Topology.QUADS, -1);
        assertNotNull(buffer);
        assertEquals(-1.0f, buffer.getFloat(16));
        assertEquals(1.0f, buffer.getFloat(HardcodedVertex.STRIDE + 20));
        assertEquals(-1.0f, buffer.getFloat(2 * HardcodedVertex.STRIDE + 16));

        var adopted = LegacyEntityVertices.decodeGeometry(raw, raw.length, true, true, Topology.QUADS, -1);
        assertNotNull(adopted);
        assertEquals(new com.nvidia.rtxremix.core.CapturedEntityGeometry(buffer, Topology.QUADS), adopted);
    }

    @Test
    void mapsStripsAndFansIntoWholeFacesWithCorrectWindingAndTint() {
        checkExpansion(Primitive.STRIP, Topology.TRIANGLES, 0, 1, 2, 2, 1, 3);
        checkExpansion(Primitive.FAN, Topology.TRIANGLES, 0, 1, 2, 0, 2, 3);
        checkExpansion(Primitive.QUAD_STRIP, Topology.QUADS, 0, 1, 3, 2);
        assertNull(LegacyEntityVertices.decodeTemplateGeometry(quad(), 3, Primitive.QUAD_STRIP, -1, null));
        assertNull(LegacyEntityVertices.decodeTemplateGeometry(quad(), 2, Primitive.STRIP, -1, null));
        assertNull(LegacyEntityVertices.decodeTemplateGeometry(new int[4096 * 8], 4096, Primitive.STRIP, -1, null));
    }

    private static void checkExpansion(Primitive primitive, Topology expected, int... corners) {
        int[] input = quad();
        int[] full = new int[corners.length * 8];
        for (int i = 0; i < corners.length; i++) System.arraycopy(input, corners[i] * 8, full, i * 8, 8);
        var captured = LegacyEntityVertices.decodeTemplateGeometry(input, 4, primitive, 0xfff07744, null);
        assertNotNull(captured);
        assertEquals(new com.nvidia.rtxremix.core.CapturedEntityGeometry(
                LegacyEntityVertices.decodeTemplate(full, corners.length, expected, 0xfff07744, null), expected), captured);
    }

    @Test
    void reusesOnlyVerifiedTessellatorContentsAndRespectsUvChanges() {
        var cache = new LegacyEntityVertices.BatchCache();
        int[] input = quad();
        var first = cache.read(input, 32, true, true, Primitive.QUADS, -1, null);
        assertSame(first, cache.read(input.clone(), 32, true, true, Primitive.QUADS, -1, null));
        var matrix = new Matrix4f().translation(0.25f, -0.25f, 0f);
        var transformed = cache.read(input, 32, true, true, Primitive.QUADS, -1, matrix);
        assertEquals(first.withTextureTransform(matrix), transformed);
        assertNotEquals(first, transformed);
        assertNull(first.withTextureTransform(new Matrix4f().m03(0.1f)));
        input[8 + 5] ^= 1;
        assertNotEquals(first, cache.read(input, 32, true, true, Primitive.QUADS, -1, null));
        input[8 + 5] ^= 1;
        assertNotEquals(first, cache.read(input, 32, false, true, Primitive.QUADS, 0xff223344, null));
        cache.clear();
        assertNotSame(first, cache.read(input, 32, true, true, Primitive.QUADS, -1, null));
    }

    private static int[] quad() {
        int[] raw = new int[32];
        for (int vertex = 0; vertex < 4; vertex++) {
            int offset = vertex * 8;
            raw[offset] = Float.floatToRawIntBits(vertex == 1 || vertex == 2 ? 4f : 3f);
            raw[offset + 1] = Float.floatToRawIntBits(vertex >= 2 ? 2f : 1f);
            raw[offset + 3] = Float.floatToRawIntBits(0.25f);
            raw[offset + 4] = Float.floatToRawIntBits(0.75f);
            raw[offset + 5] = 0x80785634;
            raw[offset + 6] = 0x8100;
        }
        return raw;
    }
}
