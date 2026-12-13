package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Copies a completed 1.7.10 Tessellator batch directly into the shared vertex layout. */
final class LegacyEntityVertices {
    private static final int INTS_PER_VERTEX = 8;

    private LegacyEntityVertices() {}

    static ByteBuffer decode(int[] raw, int used, boolean hasColor, boolean hasNormals, Topology topology, int currentColor) {
        byte[] bytes = decodeBytes(raw, used, hasColor, hasNormals, topology, currentColor, -1, null);
        return bytes == null ? null : ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
    }

    static CapturedEntityGeometry decodeGeometry(int[] raw, int used, boolean hasColor, boolean hasNormals,
            Topology topology, int currentColor) {
        byte[] bytes = decodeBytes(raw, used, hasColor, hasNormals, topology, currentColor, -1, null);
        return bytes == null ? null : CapturedEntityGeometry.adopt(bytes, topology);
    }

    /** Angelica's TemplateBuffer uses the same eight words per vertex as the legacy Tessellator. */
    static ByteBuffer decodeTemplate(int[] raw, int vertices, Topology topology, int tint, Matrix4fc textureMatrix) {
        if (vertices <= 0 || vertices > CapturedEntityGeometry.MAX_VERTICES) return null;
        byte[] bytes = decodeBytes(raw, vertices * INTS_PER_VERTEX, true, true, topology, -1, tint, textureMatrix);
        return bytes == null ? null : ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
    }

    static CapturedEntityGeometry decodeTemplateGeometry(int[] raw, int vertices, Topology topology, int tint,
            Matrix4fc textureMatrix) {
        if (vertices <= 0 || vertices > CapturedEntityGeometry.MAX_VERTICES) return null;
        byte[] bytes = decodeBytes(raw, vertices * INTS_PER_VERTEX, true, true, topology, -1, tint, textureMatrix);
        return bytes == null ? null : CapturedEntityGeometry.adopt(bytes, topology);
    }

    private static byte[] decodeBytes(int[] raw, int used, boolean hasColor, boolean hasNormals, Topology topology,
            int currentColor, int tint, Matrix4fc textureMatrix) {
        int faceVerts = topology.verticesPerFace();
        if (raw == null || used <= 0 || used > raw.length || used % (faceVerts * INTS_PER_VERTEX) != 0
                || used > CapturedEntityGeometry.MAX_VERTICES * INTS_PER_VERTEX) return null;

        int count = used / INTS_PER_VERTEX;
        byte[] bytes = new byte[count * HardcodedVertex.STRIDE];
        var output = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        float[] fx = new float[4];
        float[] fy = new float[4];
        float[] fz = new float[4];

        for (int face = 0; face < count; face += faceVerts) {
            for (int i = 0; i < faceVerts; i++) {
                int rawOff = (face + i) * INTS_PER_VERTEX;
                float x = Float.intBitsToFloat(raw[rawOff]);
                float y = Float.intBitsToFloat(raw[rawOff + 1]);
                float z = Float.intBitsToFloat(raw[rawOff + 2]);
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return null;
                fx[i] = x;
                fy[i] = y;
                fz[i] = z;
            }
            boolean faceNormalComputed = false;
            float fnx = 0f, fny = 1f, fnz = 0f;
            for (int i = 0; i < faceVerts; i++) {
                int rawOff = (face + i) * INTS_PER_VERTEX;
                int outOff = (face + i) * HardcodedVertex.STRIDE;
                float u = Float.intBitsToFloat(raw[rawOff + 3]);
                float v = Float.intBitsToFloat(raw[rawOff + 4]);
                if (textureMatrix != null) {
                    float transformedU = textureMatrix.m00() * u + textureMatrix.m10() * v + textureMatrix.m30();
                    v = textureMatrix.m01() * u + textureMatrix.m11() * v + textureMatrix.m31();
                    u = transformedU;
                }
                if (!Float.isFinite(u) || !Float.isFinite(v)) return null;

                float nx, ny, nz;
                boolean usedPackedNormal = false;
                if (hasNormals) {
                    int packed = raw[rawOff + 6];
                    float px = (byte) packed;
                    float py = (byte) (packed >>> 8);
                    float pz = (byte) (packed >>> 16);
                    float lenSq = px * px + py * py + pz * pz;
                    if (lenSq != 0f) {
                        float inv = 1f / (float) Math.sqrt(lenSq);
                        nx = px * inv;
                        ny = py * inv;
                        nz = pz * inv;
                        usedPackedNormal = true;
                    } else {
                        nx = 0f; ny = 1f; nz = 0f;
                    }
                } else {
                    nx = 0f; ny = 1f; nz = 0f;
                }
                if (!usedPackedNormal) {
                    if (!faceNormalComputed) {
                        float ax, ay, az, bx, by, bz;
                        if (faceVerts == 4) {
                            ax = fx[2] - fx[0]; ay = fy[2] - fy[0]; az = fz[2] - fz[0];
                            bx = fx[3] - fx[1]; by = fy[3] - fy[1]; bz = fz[3] - fz[1];
                        } else {
                            ax = fx[1] - fx[0]; ay = fy[1] - fy[0]; az = fz[1] - fz[0];
                            bx = fx[2] - fx[0]; by = fy[2] - fy[0]; bz = fz[2] - fz[0];
                        }
                        float cx = ay * bz - az * by;
                        float cy = az * bx - ax * bz;
                        float cz = ax * by - ay * bx;
                        float lenSq = cx * cx + cy * cy + cz * cz;
                        if (lenSq > 1e-12f) {
                            float inv = 1f / (float) Math.sqrt(lenSq);
                            fnx = cx * inv;
                            fny = cy * inv;
                            fnz = cz * inv;
                        } else {
                            fnx = 0f;
                            fny = 1f;
                            fnz = 0f;
                        }
                        faceNormalComputed = true;
                    }
                    nx = fnx;
                    ny = fny;
                    nz = fnz;
                }

                int color;
                if (hasColor) {
                    int rgba = raw[rawOff + 5];
                    if (tint != -1) rgba = multiplyColor(rgba, tint);
                    // Preserve entity alpha while converting packed RGBA (ABGR little-endian) to ARGB.
                    color = (rgba & 0xff00ff00) | ((rgba & 0xff) << 16) | ((rgba >>> 16) & 0xff);
                } else {
                    color = currentColor;
                }

                output.putFloat(outOff, fx[i]);
                output.putFloat(outOff + 4, fy[i]);
                output.putFloat(outOff + 8, fz[i]);
                output.putFloat(outOff + 12, nx);
                output.putFloat(outOff + 16, ny);
                output.putFloat(outOff + 20, nz);
                output.putFloat(outOff + 24, u);
                output.putFloat(outOff + 28, v);
                output.putInt(outOff + 32, color);
            }
        }
        return bytes;
    }

    private static int multiplyColor(int color, int tint) {
        return multiplyChannel(color, tint, 0) | multiplyChannel(color, tint, 8)
                | multiplyChannel(color, tint, 16) | multiplyChannel(color, tint, 24);
    }

    private static int multiplyChannel(int color, int tint, int shift) {
        int channel = ((color >>> shift) & 255) * ((tint >>> shift) & 255);
        return ((channel + 127) / 255) << shift;
    }
}
