package com.nvidia.rtxremix.gtnh.client;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Function;

/** One render-list walk shared by the terrain color decision and the early model pass. */
final class BlockEntityCandidates<T> {
    enum Kind { CULLED, TERRAIN_ONLY, MODEL, UNKNOWN }

    private final ArrayList<T> models = new ArrayList<>();
    private boolean complete, machines;

    void reset() {
        models.clear();
        complete = machines = false;
    }

    void collect(Iterator<T> candidates, int modelLimit, Function<T, Kind> classify) {
        reset();
        while (candidates.hasNext()) {
            T candidate = candidates.next();
            if (candidate == null) return;
            switch (classify.apply(candidate)) {
                case CULLED -> { }
                case TERRAIN_ONLY -> machines = true;
                case MODEL -> {
                    if (models.size() >= modelLimit) return;
                    models.add(candidate);
                }
                case UNKNOWN -> { return; }
            }
        }
        complete = true;
    }

    // TileEntityRendererDispatcher and Angelica's section-built path both require distance < limit.
    static boolean outsideDispatchRange(double distanceSquared, double limitSquared) {
        return Double.isFinite(distanceSquared) && Double.isFinite(limitSquared) && limitSquared > 0
                && distanceSquared >= limitSquared;
    }

    boolean complete() { return complete; }
    boolean needsBackground() { return !complete || !models.isEmpty(); }
    boolean machines() { return machines; }
    List<T> models() { return models; }
}
