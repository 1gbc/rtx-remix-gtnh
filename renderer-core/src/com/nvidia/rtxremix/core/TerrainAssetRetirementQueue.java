package com.nvidia.rtxremix.core;

import java.util.ArrayDeque;
import java.util.function.Consumer;

/** Holds detached meshes through the next native frame boundary. Render thread only. */
final class TerrainAssetRetirementQueue<T> {
    private static final long MAX_PENDING_BYTES = 128L * 1024 * 1024;
    private static final int RELEASES_PER_FRAME = 16;

    private final Consumer<T> destroyMesh;
    private final ArrayDeque<RetiredMesh<T>> meshes = new ArrayDeque<>();
    private long presentedFrames;
    private long bytes;

    TerrainAssetRetirementQueue(Consumer<T> destroyMesh) {
        this.destroyMesh = destroyMesh;
    }

    void retire(T mesh, long meshBytes) {
        meshes.addLast(new RetiredMesh<>(mesh, meshBytes, presentedFrames + 1));
        bytes += meshBytes;
    }

    void framePresented() { presentedFrames++; }

    boolean needsFrame() {
        var last = meshes.peekLast();
        return last != null && last.eligibleFrame() > presentedFrames;
    }

    boolean hasUploadBudget() { return bytes < MAX_PENDING_BYTES; }

    int size() { return meshes.size(); }

    void releaseReady() {
        // A renderer replacement can detach thousands of instances in one frame. Empty
        // already presented work faster when it blocks new uploads, never before its fence.
        if (meshes.isEmpty()) return;
        boolean pressure = !hasUploadBudget() || meshes.size() > 128;
        long start = pressure ? System.nanoTime() : 0;
        int limit = pressure ? 256 : RELEASES_PER_FRAME;
        for (int i = 0; i < limit; i++) {
            if (i >= RELEASES_PER_FRAME && System.nanoTime() - start >= 1_600_000L) break;
            var mesh = meshes.peekFirst();
            if (mesh == null || mesh.eligibleFrame() > presentedFrames) return;
            releaseFirst(mesh);
        }
    }

    void releaseAll() {
        while (!meshes.isEmpty()) releaseFirst(meshes.getFirst());
    }

    private void releaseFirst(RetiredMesh<T> mesh) {
        destroyMesh.accept(mesh.asset());
        meshes.removeFirst();
        bytes -= mesh.bytes();
    }

    private record RetiredMesh<T>(T asset, long bytes, long eligibleFrame) {}
}
