package com.nvidia.rtxremix.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

/** Holds CPU vertex conversion jobs selected by the render thread. Workers receive only captured bytes. */
final class TerrainSectionPreparer<T> implements AutoCloseable {
    private final int maxSections;
    private final long maxBytes;

    private final Map<Long, Job<T>> jobs = new HashMap<>();
    private final Set<Long> queuedKeys = Collections.unmodifiableSet(jobs.keySet());
    private final ThreadPoolExecutor worker;
    private long queuedBytes;
    private final UnaryOperator<T> prepare;

    TerrainSectionPreparer(UnaryOperator<T> prepare) {
        this(prepare, false);
    }

    TerrainSectionPreparer(UnaryOperator<T> prepare, boolean streaming) {
        this.prepare = prepare;
        int threads = streaming ? Math.min(3, Math.max(1, Runtime.getRuntime().availableProcessors() / 6)) : 1;
        maxSections = streaming ? 36 : 8;
        maxBytes = (streaming ? 48L : 32L) << 20;
        worker = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), task -> {
                    var thread = new Thread(task, "RTX Remix terrain preparation");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    Set<Long> queuedKeys() { return queuedKeys; }

    boolean isReady(long key) {
        var job = jobs.get(key);
        return job != null && job.result().isDone();
    }

    boolean canQueue(long bytes) {
        // Large sections can still progress, one at a time.
        return jobs.isEmpty() || (jobs.size() < maxSections && queuedBytes + bytes <= maxBytes);
    }

    void queue(long key, long bytes, List<T> splitSurfaces) {
        queue(key, bytes, splitSurfaces, null);
    }

    void queue(long key, long bytes, List<T> surfaces, UnaryOperator<List<T>> partition) {
        if (jobs.containsKey(key) || !canQueue(bytes)) throw new IllegalStateException("Terrain preparation queue is full");
        var inputs = List.copyOf(surfaces);
        var task = new FutureTask<>(() -> {
            var split = partition == null ? inputs : partition.apply(inputs);
            var prepared = new java.util.ArrayList<T>(split.size());
            for (int i = 0; i < split.size(); i++) prepared.add(prepare.apply(split.get(i)));
            return List.copyOf(prepared);
        });
        worker.execute(task);
        jobs.put(key, new Job<>(bytes, task));
        queuedBytes += bytes;
    }

    List<T> take(long key) {
        if (!isReady(key)) throw new IllegalStateException("Terrain preparation is not finished");
        var job = jobs.remove(key);
        queuedBytes -= job.bytes();
        try {
            return job.result().get();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while collecting a prepared section", error);
        } catch (ExecutionException error) {
            throw new IllegalStateException("Unable to prepare a captured terrain section", error.getCause());
        }
    }

    void cancel(long key) {
        var job = jobs.remove(key);
        if (job == null) return;
        queuedBytes -= job.bytes();
        cancel(job);
    }

    void clear() {
        jobs.values().forEach(this::cancel);
        jobs.clear();
        queuedBytes = 0;
    }

    private void cancel(Job<T> job) {
        job.result().cancel(false);
        worker.remove(job.result());
    }

    int size() { return jobs.size(); }

    @Override
    public void close() {
        clear();
        worker.shutdown();
    }

    private record Job<T>(long bytes, FutureTask<List<T>> result) {}
}
