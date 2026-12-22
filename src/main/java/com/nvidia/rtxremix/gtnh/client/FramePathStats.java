package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.ChunkManager;

/** Optional CPU counters. Nothing crosses the GPU boundary and no visibility decision is cached. */
final class FramePathStats {
    private final long[] passes = new long[ChunkManager.TranslucentCoverage.values().length];
    private long late, optics, models, host, weather;
    private int peak, draining, longest;

    void begin(ChunkManager.CaptureStatus capture) {
        int queued = capture.pending() + capture.deferred(); // preparing is a subset of pending
        peak = Math.max(peak, queued);
        draining = queued == 0 ? 0 : draining + 1;
        longest = Math.max(longest, draining);
    }

    void translucent(ChunkManager.TranslucentCoverage coverage) {
        passes[coverage.ordinal()]++;
    }

    // Conditions can overlap, e.g. a chest behind glass.
    void late(boolean hasOptics, boolean hasModels, boolean needsHost, boolean hasWeather) {
        late++;
        if (hasOptics) optics++;
        if (hasModels) models++;
        if (needsHost) host++;
        if (hasWeather) weather++;
    }

    String status() {
        var result = new StringBuilder("terrain queue peak=").append(peak)
                .append(" longestBusyFrames=").append(longest).append(", late checks=").append(late)
                .append(" optics=").append(optics).append(" models=").append(models)
                .append(" host=").append(host).append(" weather=").append(weather).append(", translucent checks");
        for (var reason : ChunkManager.TranslucentCoverage.values()) {
            result.append(' ').append(reason).append('=').append(passes[reason.ordinal()]);
        }
        return result.append(", ").toString();
    }
}
