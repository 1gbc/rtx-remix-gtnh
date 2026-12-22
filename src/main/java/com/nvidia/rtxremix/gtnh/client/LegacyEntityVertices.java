package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static org.lwjgl.opengl.GL11.*;

/** Copies a completed 1.7.10 Tessellator batch directly into the shared vertex layout. */
final class LegacyEntityVertices {
    private static final int INTS_PER_VERTEX = 8;

    private LegacyEntityVertices() {}

    // Expand directly into the same complete faces consumed by MeshUploader and its depth mesh.
    enum Primitive {
        QUADS(Topology.QUADS), TRIANGLES(Topology.TRIANGLES),
        STRIP(Topology.TRIANGLES), FAN(Topology.TRIANGLES), QUAD_STRIP(Topology.QUADS);

        final Topology topology;
        Primitive(Topology topology) { this.topology = topology; }

        static Primitive of(int mode) {
            return switch (mode) {
                case GL_QUADS -> QUADS;
                case GL_TRIANGLES -> TRIANGLES;
                case GL_TRIANGLE_STRIP -> STRIP;
                case GL_TRIANGLE_FAN -> FAN;
                case GL_QUAD_STRIP -> QUAD_STRIP;
                default -> null;
            };
        }

        int count(int vertices) {
            return switch (this) {
                case STRIP, FAN -> (vertices - 2) * 3;
                case QUAD_STRIP -> (vertices & 1) == 0 ? (vertices / 2 - 1) * 4 : 0;
                default -> vertices % topology.verticesPerFace() == 0 ? vertices : 0;
            };
        }

        int offset(int faceStart, int corner) {
            int index = switch (this) {
                case STRIP -> {
                    int triangle = faceStart / 3;
                    // NVIDIA RemixEntitySubmitter.buildIndices alternates the first two corners.
                    yield triangle + (corner < 2 ? corner ^ (triangle & 1) : corner);
                }
                case FAN -> corner == 0 ? 0 : faceStart / 3 + corner;
                case QUAD_STRIP -> faceStart / 2 + (corner < 2 ? corner : 5 - corner);
                default -> faceStart + corner;
            };
            return index * INTS_PER_VERTEX;
        }
    }

    private static Primitive faces(Topology topology) {
        return topology == Topology.QUADS ? Primitive.QUADS : Primitive.TRIANGLES;
    }

    // Repeated dropped items, equipment and TESRs often share vertices but never their pose.
    // The host reuses its array, so validate every used word against an owned snapshot.
    static final class BatchCache {
        private final Entry[] entries = new Entry[32];
        private static final int MAX_WORDS = 256 * INTS_PER_VERTEX;

        CapturedEntityGeometry read(int[] raw, int used, boolean colors, boolean normals, Primitive primitive,
                int color, Matrix4fc textureMatrix) {
            if (raw == null || used < INTS_PER_VERTEX || used > raw.length || primitive == null) return null;
            if (textureMatrix != null || used > MAX_WORDS) {
                return geometry(raw, used, colors, normals, primitive, color, -1, textureMatrix);
            }
            int key = raw[0] * 31 + raw[3] * 17 + raw[4] + raw[used - 5] + used + color;
            int slot = (key ^ key >>> 16 ^ key >>> 23) & (entries.length - 1);
            var entry = entries[slot];
            if (entry != null && entry.used == used && entry.colors == colors && entry.normals == normals
                    && entry.primitive == primitive && entry.color == color
                    && Arrays.equals(entry.words, 0, used, raw, 0, used)) return entry.geometry;
            var decoded = geometry(raw, used, colors, normals, primitive, color, -1, null);
            if (decoded == null) return null;
            if (entry == null) entries[slot] = entry = new Entry();
            if (entry.words == null || entry.words.length < used) entry.words = new int[used];
            System.arraycopy(raw, 0, entry.words, 0, used);
            entry.used = used;
            entry.primitive = primitive;
            entry.colors = colors;
            entry.normals = normals;
            entry.color = color;
            entry.geometry = decoded;
            return decoded;
        }

        void clear() { Arrays.fill(entries, null); }

        private static final class Entry {
            int[] words;
            int used, color;
            boolean colors, normals;
            Primitive primitive;
            CapturedEntityGeometry geometry;
        }
    }

    static ByteBuffer decode(int[] raw, int used, boolean hasColor, boolean hasNormals, Topology topology, int currentColor) {
        byte[] bytes = decodeBytes(raw, used, hasColor, hasNormals, faces(topology), currentColor, -1, null);
        return bytes == null ? null : ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
    }

    static CapturedEntityGeometry decodeGeometry(int[] raw, int used, boolean hasColor, boolean hasNormals,
            Topology topology, int currentColor) {
        byte[] bytes = decodeBytes(raw, used, hasColor, hasNormals, faces(topology), currentColor, -1, null);
        return bytes == null ? null : CapturedEntityGeometry.adopt(bytes, topology);
    }

    /** Angelica's TemplateBuffer uses the same eight words per vertex as the legacy Tessellator. */
    static ByteBuffer decodeTemplate(int[] raw, int vertices, Topology topology, int tint, Matrix4fc textureMatrix) {
        if (vertices <= 0 || vertices > CapturedEntityGeometry.MAX_VERTICES) return null;
        byte[] bytes = decodeBytes(raw, vertices * INTS_PER_VERTEX, true, true, faces(topology), -1, tint, textureMatrix);
        return bytes == null ? null : ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
    }

    static CapturedEntityGeometry decodeTemplateGeometry(int[] raw, int vertices, Primitive primitive, int tint,
            Matrix4fc textureMatrix) {
        if (vertices <= 0 || vertices > CapturedEntityGeometry.MAX_VERTICES) return null;
        return geometry(raw, vertices * INTS_PER_VERTEX, true, true, primitive, -1, tint, textureMatrix);
    }

    private static CapturedEntityGeometry geometry(int[] raw, int used, boolean colors, boolean normals,
            Primitive primitive, int color, int tint, Matrix4fc textureMatrix) {
        byte[] bytes = decodeBytes(raw, used, colors, normals, primitive, color, tint, textureMatrix);
        return bytes == null ? null : CapturedEntityGeometry.adopt(bytes, primitive.topology);
    }

    private static float difference(int[] raw, int a, int b) {
        return Float.intBitsToFloat(raw[a]) - Float.intBitsToFloat(raw[b]);
    }

    private static byte[] decodeBytes(int[] raw, int used, boolean hasColor, boolean hasNormals, Primitive primitive,
            int currentColor, int tint, Matrix4fc textureMatrix) {
        if (raw == null || primitive == null || used <= 0 || used > raw.length || used % INTS_PER_VERTEX != 0
                || used > CapturedEntityGeometry.MAX_VERTICES * INTS_PER_VERTEX) return null;
        if (textureMatrix != null && (textureMatrix.m03() != 0f || textureMatrix.m13() != 0f
                || textureMatrix.m33() != 1f)) return null; // Unsupported projective texture coordinates.
        int faceVerts = primitive.topology.verticesPerFace();
        int count = primitive.count(used / INTS_PER_VERTEX);
        if (count <= 0 || count > CapturedEntityGeometry.MAX_VERTICES) return null;
        byte[] bytes = new byte[count * HardcodedVertex.STRIDE];
        var output = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());

        for (int face = 0; face < count; face += faceVerts) {
            boolean faceNormalComputed = false;
            float fnx = 0f, fny = 1f, fnz = 0f;
            for (int i = 0; i < faceVerts; i++) {
                int rawOff = primitive.offset(face, i);
                float x = Float.intBitsToFloat(raw[rawOff]);
                float y = Float.intBitsToFloat(raw[rawOff + 1]);
                float z = Float.intBitsToFloat(raw[rawOff + 2]);
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return null;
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
                        int p = primitive.offset(face, 0);
                        int q = primitive.offset(face, faceVerts == 4 ? 2 : 1);
                        int r = faceVerts == 4 ? primitive.offset(face, 1) : p;
                        int s = primitive.offset(face, faceVerts - 1);
                        float ax = difference(raw, q, p), ay = difference(raw, q + 1, p + 1), az = difference(raw, q + 2, p + 2);
                        float bx = difference(raw, s, r), by = difference(raw, s + 1, r + 1), bz = difference(raw, s + 2, r + 2);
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

                output.putFloat(outOff, x);
                output.putFloat(outOff + 4, y);
                output.putFloat(outOff + 8, z);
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
