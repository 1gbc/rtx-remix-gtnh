package com.nvidia.rtxremix.gtnh.client;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** One render-list walk shared by the terrain color decision and the early model pass. */
final class BlockEntityCandidates<T> {
    enum Kind { CULLED, TERRAIN_ONLY, MODEL, UNKNOWN }

    private final ArrayList<T> models = new ArrayList<>();
    private boolean complete, machines, aborted;
    private int inspected;

    void reset() {
        models.clear();
        complete = machines = aborted = false;
        inspected = 0;
    }

    void collect(Iterator<T> candidates, int modelLimit, Function<T, Kind> classify) {
        collect(visitor -> {
            while (candidates.hasNext()) {
                if (!visitor.test(candidates.next())) return;
            }
        }, modelLimit, Integer.MAX_VALUE, classify);
    }

    void collect(Consumer<Predicate<T>> visit, int modelLimit, int maxInspect, Function<T, Kind> classify) {
        reset();
        try {
            visit.accept(candidate -> {
                if (aborted) return false;
                if (candidate == null || ++inspected > maxInspect) {
                    aborted = true;
                    return false;
                }
                switch (classify.apply(candidate)) {
                    case CULLED -> { return true; }
                    case TERRAIN_ONLY -> {
                        machines = true;
                        return true;
                    }
                    case MODEL -> {
                        if (models.size() >= modelLimit) {
                            aborted = true;
                            return false;
                        }
                        models.add(candidate);
                        return true;
                    }
                    case UNKNOWN -> {
                        aborted = true;
                        return false;
                    }
                }
                aborted = true;
                return false;
            });
        } catch (RuntimeException | Error error) {
            reset();
            throw error;
        }
        if (!aborted) complete = true;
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
