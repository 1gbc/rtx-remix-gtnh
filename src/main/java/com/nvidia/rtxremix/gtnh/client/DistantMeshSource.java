package com.nvidia.rtxremix.gtnh.client;

import java.nio.ByteBuffer;

public interface DistantMeshSource {
    byte[] remixGtnh$lodVertices();

    static byte[] copy(ByteBuffer data, int vertices) {
        if (data == null || vertices <= 0 || vertices > 262144 || vertices % 4 != 0
                || data.remaining() != vertices * 16) return null;
        byte[] packed = new byte[vertices * 16];
        data.duplicate().get(packed);
        return packed;
    }
}
