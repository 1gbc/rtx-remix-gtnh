package com.nvidia.rtxremix.core;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Limits captured vertex data while preserving a rebuild request for each deferred section. */
final class TerrainCapturePressure {
    private final int maxSnapshots;
    private final long maxBytes;
    private final int retries;
    private final int resumeCount;
    private final long resumeBytes;
    private final Map<Long, Deferred> deferred = new LinkedHashMap<>();
    private int recapturesRemaining;

    TerrainCapturePressure() { this(false); }

    TerrainCapturePressure(boolean streaming) {
        // Most 16-chunk initial captures fit once on a large heap. Dropping a snapshot forces
        // a complete rebuild in the host renderer, including the adjacent material lookups.
        maxBytes = streaming ? Math.max(96L << 20, Math.min(448L << 20, Runtime.getRuntime().maxMemory() / 18))
                : 96L << 20;
        maxSnapshots = streaming ? (int) Math.min(6144, maxBytes >> 16) : 768;
        retries = streaming ? 8 : 4;
        resumeCount = streaming ? maxSnapshots * 7 / 8 : maxSnapshots / 2;
        resumeBytes = streaming ? maxBytes * 7 / 8 : maxBytes / 2;
        beginFrame();
    }

    void beginFrame() { recapturesRemaining = retries; }

    boolean fits(int count, long bytes) {
        return count == 1 || (count <= maxSnapshots && bytes <= maxBytes);
    }

    boolean hasNewerBuild(TerrainSection section, int buildTime) {
        var prior = deferred.get(section.key());
        return prior != null && prior.section().owner() == section.owner() && prior.buildTime() > buildTime;
    }

    void defer(TerrainSection section, int buildTime) {
        deferred.put(section.key(), new Deferred(section, buildTime));
    }

    void accepted(long key) { deferred.remove(key); }

    void drain(int queued, long queuedBytes, boolean uploadAllowed, Consumer<TerrainSection> rebuild) {
        if (deferred.isEmpty()) return;
        boolean retry = recapturesRemaining > 0 && uploadAllowed
                && queued <= resumeCount && queuedBytes <= resumeBytes;
        List<Deferred> requests = retry ? new ArrayList<>(recapturesRemaining) : null;
        for (var it = deferred.values().iterator(); it.hasNext();) {
            var request = it.next();
            if (request.section().isDisposed()) {
                it.remove();
            } else if (requests != null && requests.size() < recapturesRemaining) {
                requests.add(request);
            }
        }
        if (requests == null) return;
        // A host rebuild can complete immediately or invalidate this scene through a reload.
        for (var request : requests) {
            if (recapturesRemaining == 0) break;
            long key = request.section().key();
            if (deferred.get(key) != request) continue;
            recapturesRemaining--;
            rebuild.accept(request.section());
            if (deferred.get(key) == request) deferred.remove(key);
        }
    }

    int size() { return deferred.size(); }

    void clear() { deferred.clear(); }

    private record Deferred(TerrainSection section, int buildTime) {}
}
