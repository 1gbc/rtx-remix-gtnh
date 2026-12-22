package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Owned, native-layout entity vertices shared between capture and scene submission. */
public final class CapturedEntityGeometry {
    public static final int MAX_VERTICES = 4096;

    private final byte[] vertices;
    private final Topology topology;
    private final int hash;

    public CapturedEntityGeometry(ByteBuffer source) {
        this(source, Topology.QUADS);
    }

    public CapturedEntityGeometry(ByteBuffer source, Topology topology) {
        this(copyVertices(source, topology), topology);
    }

    /** Adopts a newly created, unshared vertex byte array without making a defensive copy. */
    public static CapturedEntityGeometry adopt(byte[] vertices, Topology topology) {
        int bytes = vertices.length;
        if (bytes == 0 || bytes % (topology.verticesPerFace() * HardcodedVertex.STRIDE) != 0
                || bytes > MAX_VERTICES * HardcodedVertex.STRIDE) {
            throw new IllegalArgumentException("Entity geometry requires a bounded number of complete faces");
        }
        return new CapturedEntityGeometry(vertices, topology);
    }

    private CapturedEntityGeometry(byte[] vertices, Topology topology) {
        this.vertices = vertices;
        this.topology = topology;
        hash = 31 * Arrays.hashCode(vertices) + topology.hashCode();
    }

    private static byte[] copyVertices(ByteBuffer source, Topology topology) {
        int bytes = source.remaining();
        if (bytes == 0 || bytes % (topology.verticesPerFace() * HardcodedVertex.STRIDE) != 0
                || bytes > MAX_VERTICES * HardcodedVertex.STRIDE) {
            throw new IllegalArgumentException("Entity geometry requires a bounded number of complete faces");
        }
        var vertices = new byte[bytes];
        source.duplicate().get(vertices);
        return vertices;
    }

    public int vertexCount() { return vertices.length / HardcodedVertex.STRIDE; }
    Topology topology() { return topology; }

    /** Applies a fixed-function color to a model whose vertices have no color array. */
    public CapturedEntityGeometry withUniformColor(int color) {
        var tinted = vertices.clone();
        var output = ByteBuffer.wrap(tinted).order(ByteOrder.nativeOrder());
        for (int offset = 0; offset < tinted.length; offset += HardcodedVertex.STRIDE) output.putInt(offset + 32, color);
        return new CapturedEntityGeometry(tinted, topology);
    }

    /** Apply the current fixed-function UV transform without modifying a cached pose-independent mesh. */
    public CapturedEntityGeometry withTextureTransform(Matrix4fc matrix) {
        if (matrix.m03() != 0f || matrix.m13() != 0f || matrix.m33() != 1f) return null;
        var transformed = vertices.clone();
        var data = ByteBuffer.wrap(transformed).order(ByteOrder.nativeOrder());
        for (int offset = 24; offset < transformed.length; offset += HardcodedVertex.STRIDE) {
            float u = data.getFloat(offset), v = data.getFloat(offset + 4);
            float x = matrix.m00() * u + matrix.m10() * v + matrix.m30();
            float y = matrix.m01() * u + matrix.m11() * v + matrix.m31();
            if (!Float.isFinite(x) || !Float.isFinite(y)) return null;
            data.putFloat(offset, x).putFloat(offset + 4, y);
        }
        return new CapturedEntityGeometry(transformed, topology);
    }

    void write(ByteBuffer destination) { destination.put(vertices).flip(); }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof CapturedEntityGeometry geometry && topology == geometry.topology
                && hash == geometry.hash
                && Arrays.equals(vertices, geometry.vertices);
    }

    @Override
    public int hashCode() { return hash; }
}
