package com.nvidia.rtxremix.core;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** Queues loader snapshots and schedules CPU preparation and render-thread uploads. */
public final class SectionCapture<T> implements AutoCloseable {
    private static final int STANDARD_BATCH = 4;
    private static final int STREAM_BATCH = 24;
    // Only count time actually spent on the render thread. Assessment and publication share these slices.
    private static final long UPLOAD_SLICE_NS = 2_800_000;
    private static final long SPLIT_SLICE_NS = 1_100_000;

    private final Map<Long, Snapshot<T>> pending = new HashMap<>();
    private final Predicate<TerrainSection> visibleMiss;
    private final int limit;
    private final Snapshot<T>[] nearest;
    private final double[] distances;
    private long uploadNanos, splitNanos;
    private int batchSize;
    private int nextIndex;
    private final TerrainSectionPreparer<T> preparation;
    private final TerrainCapturePressure pressure;
    private long bytes;
    private long generation;
    private int uploadsRemaining;
    private int preparationsRemaining;

    public SectionCapture(boolean async, UnaryOperator<T> prepare) {
        this(async, prepare, null);
    }

    @SuppressWarnings("unchecked")
    SectionCapture(boolean async, UnaryOperator<T> prepare, Predicate<TerrainSection> visibleMiss) {
        boolean streaming = async && visibleMiss != null;
        this.visibleMiss = streaming ? visibleMiss : null;
        limit = streaming ? STREAM_BATCH : STANDARD_BATCH;
        nearest = (Snapshot<T>[]) new Snapshot<?>[limit];
        distances = new double[limit];
        preparation = async ? new TerrainSectionPreparer<>(prepare, streaming) : null;
        pressure = async ? new TerrainCapturePressure(streaming) : null;
        beginFrame();
    }

    void beginFrame() {
        uploadsRemaining = preparationsRemaining = limit;
        splitNanos = uploadNanos = 0;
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
        upload(x, y, z, uploadAllowed, split, null, publish);
    }

    void upload(double x, double y, double z, BooleanSupplier uploadAllowed, UnaryOperator<List<T>> split,
            UnaryOperator<List<T>> workerSplit, BiConsumer<Snapshot<T>, List<T>> publish) {
        if (pending.isEmpty()) return;
        batchSize = 0;
        try {
            uploadBatch(x, y, z, uploadAllowed, split, workerSplit, publish);
        } finally {
            batchSize = 0;
            Arrays.fill(nearest, null);
        }
    }

    private void uploadBatch(double x, double y, double z, BooleanSupplier uploadAllowed,
            UnaryOperator<List<T>> split, UnaryOperator<List<T>> workerSplit, BiConsumer<Snapshot<T>, List<T>> publish) {
        long uploadGeneration = generation;
        while (uploadsRemaining > 0 && (uploadNanos < UPLOAD_SLICE_NS || limit - uploadsRemaining < STANDARD_BATCH)
                && uploadAllowed.getAsBoolean()) {
            var snapshot = preparation == null ? nextPending(x, y, z) : nearestReady(x, y, z);
            if (snapshot == null) break;
            uploadsRemaining--;
            long key = snapshot.section().key();
            var surfaces = preparation == null ? split.apply(snapshot.surfaces()) : preparation.take(key);
            if (generation != uploadGeneration) return;
            if (!isCurrent(snapshot)) continue;
            long start = visibleMiss == null ? 0 : System.nanoTime();
            publish.accept(snapshot, surfaces);
            if (visibleMiss != null) uploadNanos += System.nanoTime() - start;
            if (generation != uploadGeneration) return;
            if (isCurrent(snapshot)) remove(key);
        }
        if (preparation == null) return;
        while (preparationsRemaining > 0 && (splitNanos < SPLIT_SLICE_NS || limit - preparationsRemaining < 6)
                && preparation.canQueue(0)) {
            var snapshot = nextPending(x, y, z);
            if (snapshot == null || !preparation.canQueue(snapshot.preparedBytes())) return;
            preparationsRemaining--;
            long start = visibleMiss == null ? 0 : System.nanoTime();
            var surfaces = workerSplit == null ? split.apply(snapshot.surfaces()) : snapshot.surfaces();
            if (visibleMiss != null) splitNanos += System.nanoTime() - start;
            if (generation != uploadGeneration) return;
            long key = snapshot.section().key();
            if (isCurrent(snapshot)) preparation.queue(key, snapshot.preparedBytes(), surfaces, workerSplit);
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
            double distance = rank(snapshot.section(), x, y, z);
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

    private double rank(TerrainSection section, double x, double y, double z) {
        double d = section.distanceSquared(x, y, z);
        // Keep a ring around the viewer for turns, shadow casters and reflections. Outside it
        // prefer missing on-screen builds without permanently excluding any section.
        double near = 48 * 48;
        return visibleMiss == null || d <= near || visibleMiss.test(section) ? d : near + (d - near) * 6;
    }

    // Keep only the ordered prefix that can still enter the queue this frame.
    private void selectPending(double x, double y, double z) {
        nextIndex = batchSize = 0;
        int cap = preparation == null ? uploadsRemaining : preparationsRemaining;
        var queued = preparation == null ? null : preparation.queuedKeys();
        if (queued != null && queued.size() == pending.size()) return;
        for (var entry : pending.entrySet()) {
            if (queued != null && queued.contains(entry.getKey())) continue;
            var candidate = entry.getValue();
            double distance = rank(candidate.section(), x, y, z);
            if (batchSize == cap && distance > distances[batchSize - 1]) continue;
            int index = batchSize;
            while (index > 0 && nearer(distance, entry.getKey(), distances[index - 1], nearest[index - 1].section())) {
                if (index < cap) {
                    distances[index] = distances[index - 1];
                    nearest[index] = nearest[index - 1];
                }
                index--;
            }
            if (index == cap) continue;
            nearest[index] = candidate;
            distances[index] = distance;
            if (batchSize < cap) batchSize++;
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
