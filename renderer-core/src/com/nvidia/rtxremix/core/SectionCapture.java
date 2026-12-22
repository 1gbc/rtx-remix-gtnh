package com.nvidia.rtxremix.core;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** Queues loader snapshots and schedules CPU preparation and render-thread uploads. */
public final class SectionCapture<T> implements AutoCloseable {
    private static final int SECTIONS_PER_FRAME = 4;

    private final Map<Long, Snapshot<T>> pending = new HashMap<>();
    @SuppressWarnings("unchecked")
    private final Snapshot<T>[] nearest = (Snapshot<T>[]) new Snapshot<?>[SECTIONS_PER_FRAME];
    private final double[] distances = new double[SECTIONS_PER_FRAME];
    private int batchSize;
    private int nextIndex;
    private final TerrainSectionPreparer<T> preparation;
    private final TerrainCapturePressure pressure;
    private long bytes;
    private long generation;
    private int uploadsRemaining = SECTIONS_PER_FRAME;
    private int preparationsRemaining = SECTIONS_PER_FRAME;

    public SectionCapture(boolean async, UnaryOperator<T> prepare) {
        preparation = async ? new TerrainSectionPreparer<>(prepare) : null;
        pressure = async ? new TerrainCapturePressure() : null;
    }

    void beginFrame() {
        uploadsRemaining = SECTIONS_PER_FRAME;
        preparationsRemaining = SECTIONS_PER_FRAME;
        if (pressure != null) pressure.beginFrame();
    }

    public boolean hasNewerBuild(TerrainSection section, int buildTime) {
        var previous = pending.get(section.key());
        return (previous != null && previous.section().owner() == section.owner() && previous.buildTime() > buildTime)
                || (pressure != null && pressure.hasNewerBuild(section, buildTime));
    }

    /** The loader copies its capture buffers only when a snapshot fits. */
    public void accept(TerrainSection section, int buildTime, long bytes, long preparedBytes, Supplier<List<T>> copy) {
        // Splitting or publishing can call back into the loader and change the nearest batch.
        batchSize = 0;
        long key = section.key();
        remove(key);
        if (pressure != null && !pressure.fits(pending.size() + 1, this.bytes + bytes)) {
            pressure.defer(section, buildTime);
            return;
        }
        pending.put(key, new Snapshot<>(section, buildTime, copy.get(), bytes, preparedBytes));
        this.bytes += bytes;
        if (pressure != null) pressure.accepted(key);
    }

    public void pruneDisposed() {
        batchSize = 0;
        for (var it = pending.values().iterator(); it.hasNext();) {
            var snapshot = it.next();
            if (snapshot.section().isDisposed()) {
                if (preparation != null) preparation.cancel(snapshot.section().key());
                bytes -= snapshot.bytes();
                it.remove();
            }
        }
    }

    public void drainRecaptures(boolean uploadAllowed, Consumer<TerrainSection> rebuild) {
        if (pressure != null) pressure.drain(pending.size(), bytes, uploadAllowed, rebuild);
    }

    public void upload(double x, double y, double z, BooleanSupplier uploadAllowed,
            UnaryOperator<List<T>> split, BiConsumer<Snapshot<T>, List<T>> publish) {
        if (pending.isEmpty()) return;
        batchSize = 0;
        try {
            uploadBatch(x, y, z, uploadAllowed, split, publish);
        } finally {
            batchSize = 0;
            Arrays.fill(nearest, null);
        }
    }

    private void uploadBatch(double x, double y, double z, BooleanSupplier uploadAllowed,
            UnaryOperator<List<T>> split, BiConsumer<Snapshot<T>, List<T>> publish) {
        long uploadGeneration = generation;
        while (uploadsRemaining > 0 && uploadAllowed.getAsBoolean()) {
            var snapshot = preparation == null ? nextPending(x, y, z) : nearestReady(x, y, z);
            if (snapshot == null) break;
            uploadsRemaining--;
            long key = snapshot.section().key();
            var surfaces = preparation == null ? split.apply(snapshot.surfaces()) : preparation.take(key);
            if (generation != uploadGeneration) return;
            if (!isCurrent(snapshot)) continue;
            publish.accept(snapshot, surfaces);
            if (generation != uploadGeneration) return;
            if (isCurrent(snapshot)) remove(key);
        }
        if (preparation == null) return;
        while (preparationsRemaining > 0 && preparation.canQueue(0)) {
            var snapshot = nextPending(x, y, z);
            if (snapshot == null || !preparation.canQueue(snapshot.preparedBytes())) return;
            preparationsRemaining--;
            var surfaces = split.apply(snapshot.surfaces());
            if (generation != uploadGeneration) return;
            long key = snapshot.section().key();
            if (isCurrent(snapshot)) preparation.queue(key, snapshot.preparedBytes(), surfaces);
        }
    }

    /** A replaced or cleared snapshot cannot become a resident after native upload. */
    boolean isCurrent(Snapshot<T> snapshot) {
        return pending.get(snapshot.section().key()) == snapshot;
    }

    // Poll only the bounded worker queue. Jobs may finish while another section is uploaded.
    private Snapshot<T> nearestReady(double x, double y, double z) {
        Snapshot<T> closest = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (var key : preparation.queuedKeys()) {
            if (!preparation.isReady(key)) continue;
            var snapshot = pending.get(key);
            double distance = snapshot.section().distanceSquared(x, y, z);
            if (closest == null || nearer(distance, key, bestDistance, closest.section())) {
                closest = snapshot;
                bestDistance = distance;
            }
        }
        return closest;
    }

    private static boolean nearer(double distance, long key, double otherDistance, TerrainSection other) {
        return distance < otherDistance || (distance == otherDistance && key < other.key());
    }

    private Snapshot<T> nextPending(double x, double y, double z) {
        if (nextIndex >= batchSize) selectPending(x, y, z);
        return nextIndex < batchSize ? nearest[nextIndex++] : null;
    }

    // A frame takes at most four snapshots. Keep just that ordered prefix in one pass.
    private void selectPending(double x, double y, double z) {
        nextIndex = batchSize = 0;
        var queued = preparation == null ? null : preparation.queuedKeys();
        if (queued != null && queued.size() == pending.size()) return;
        for (var entry : pending.entrySet()) {
            if (queued != null && queued.contains(entry.getKey())) continue;
            var candidate = entry.getValue();
            double distance = candidate.section().distanceSquared(x, y, z);
            if (batchSize == SECTIONS_PER_FRAME && distance > distances[batchSize - 1]) continue;
            int index = batchSize;
            while (index > 0 && nearer(distance, entry.getKey(), distances[index - 1], nearest[index - 1].section())) {
                if (index < SECTIONS_PER_FRAME) {
                    distances[index] = distances[index - 1];
                    nearest[index] = nearest[index - 1];
                }
                index--;
            }
            if (index == SECTIONS_PER_FRAME) continue;
            nearest[index] = candidate;
            distances[index] = distance;
            if (batchSize < SECTIONS_PER_FRAME) batchSize++;
        }
    }

    private void remove(long key) {
        var previous = pending.remove(key);
        if (previous == null) return;
        bytes -= previous.bytes();
        if (preparation != null) preparation.cancel(key);
    }

    public int pendingCount() { return pending.size(); }
    public long pendingBytes() { return bytes; }
    public boolean async() { return preparation != null; }
    public int preparingCount() { return preparation == null ? 0 : preparation.size(); }
    public int deferredCount() { return pressure == null ? 0 : pressure.size(); }

    public void clear() {
        generation++;
        batchSize = 0;
        if (preparation != null) preparation.clear();
        if (pressure != null) pressure.clear();
        pending.clear();
        bytes = 0;
    }

    @Override
    public void close() {
        clear();
        if (preparation != null) preparation.close();
    }

    public record Snapshot<T>(TerrainSection section, int buildTime, List<T> surfaces, long bytes, long preparedBytes) {}
}
