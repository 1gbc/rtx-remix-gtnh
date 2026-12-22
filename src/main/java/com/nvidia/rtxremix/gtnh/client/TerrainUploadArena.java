package com.nvidia.rtxremix.gtnh.client;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/**
 * Render-thread staging only. MeshUploader returns every slice in its finally block
 * after both Remix and the GL depth uploader have consumed the vertex data.
 */
final class TerrainUploadArena implements AutoCloseable {
    private final int capacity;
    private final IntFunction<ByteBuffer> allocate;
    private final Consumer<ByteBuffer> free;
    private final IdentityHashMap<ByteBuffer, Boolean> overflow = new IdentityHashMap<>();
    private ByteBuffer storage;
    private int cursor;
    private int live;

    TerrainUploadArena(int capacity, IntFunction<ByteBuffer> allocate, Consumer<ByteBuffer> free) {
        this.capacity = capacity;
        this.allocate = allocate;
        this.free = free;
    }

    ByteBuffer reserve(int bytes) {
        int offset = (cursor + 15) & ~15;
        if (bytes > capacity - offset) {
            var independent = allocate.apply(bytes);
            overflow.put(independent, Boolean.TRUE);
            return independent;
        }
        if (storage == null) storage = allocate.apply(capacity);
        var slice = storage.slice(offset, bytes);
        cursor = offset + bytes;
        live++;
        return slice;
    }

    void release(ByteBuffer segment) {
        if (!overflow.isEmpty() && overflow.remove(segment) != null) {
            free.accept(segment);
            return;
        }
        if (--live == 0) cursor = 0;
    }

    @Override public void close() {
        if (storage != null) free.accept(storage);
        storage = null;
        for (var buffer : overflow.keySet()) free.accept(buffer);
        overflow.clear();
        cursor = live = 0;
    }
}
