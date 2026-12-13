package com.nvidia.rtxremix.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Publishes render-thread section assets and retires replacements in dependency order. */
public final class TerrainSectionStore<A> {
    public record Resident<A>(TerrainSection section, int buildTime, A assets) {}

    private final List<Resident<A>> list = new ArrayList<>();
    private final List<Resident<A>> residents = Collections.unmodifiableList(list);
    private final LongIndexMap indexByKey = new LongIndexMap();
    private final Consumer<A> retire;
    private final Consumer<A> discard;
    private final Consumer<A> clearHostResources;
    private final BiConsumer<A, A> changed;
    private long generation;

    public TerrainSectionStore(Consumer<A> retire, Consumer<A> discard, Consumer<A> clearHostResources,
            BiConsumer<A, A> changed) {
        this.retire = retire;
        this.discard = discard;
        this.clearHostResources = clearHostResources;
        this.changed = changed;
    }

    public boolean accepts(TerrainSection section, int buildTime) {
        var current = resident(section.key());
        return !section.isDisposed() && (current == null || current.section().owner() != section.owner()
                || current.buildTime() <= buildTime);
    }

    public void publish(TerrainSection section, int buildTime, Supplier<A> upload) {
        publish(section, buildTime, () -> true, upload);
    }

    void publish(TerrainSection section, int buildTime, BooleanSupplier currentCapture, Supplier<A> upload) {
        if (!accepts(section, buildTime)) return;
        long transactionGeneration = generation;
        var replacement = upload.get();
        if (generation != transactionGeneration || !currentCapture.getAsBoolean() || !accepts(section, buildTime)) {
            discard.accept(replacement);
            return;
        }
        long key = section.key();
        int existingIndex = indexByKey.get(key);
        var old = existingIndex >= 0 ? list.get(existingIndex) : null;
        if (old != null) {
            try {
                retire.accept(old.assets());
            } catch (RuntimeException | LinkageError error) {
                try {
                    discard.accept(replacement);
                } catch (RuntimeException | LinkageError cleanup) {
                    if (cleanup != error) error.addSuppressed(cleanup);
                }
                throw error;
            }
        }
        var next = new Resident<>(section, buildTime, replacement);
        if (existingIndex >= 0) {
            list.set(existingIndex, next);
        } else {
            indexByKey.put(key, list.size());
            list.add(next);
        }
        changed.accept(old == null ? null : old.assets(), replacement);
    }

    public void pruneDisposed() {
        for (int i = list.size() - 1; i >= 0; i--) {
            var resident = list.get(i);
            if (!resident.section().isDisposed()) continue;
            retire.accept(resident.assets());
            removeAt(i, resident.section().key());
            changed.accept(resident.assets(), null);
        }
    }

    public List<Resident<A>> residents() { return residents; }

    Resident<A> resident(long sectionKey) {
        int index = indexByKey.get(sectionKey);
        return index >= 0 ? list.get(index) : null;
    }

    public int size() { return list.size(); }

    /** The scene owns the native mesh teardown. Drop the remaining host resources separately. */
    public void clearHostResources() {
        generation++;
        var releases = new ArrayList<Runnable>(list.size());
        for (int i = 0, n = list.size(); i < n; i++) {
            var resident = list.get(i);
            releases.add(() -> {
                clearHostResources.accept(resident.assets());
                long key = resident.section().key();
                int index = indexByKey.get(key);
                if (index >= 0 && list.get(index) == resident) removeAt(index, key);
            });
        }
        SceneCleanup.runAll(releases.toArray(Runnable[]::new));
    }

    private void removeAt(int index, long key) {
        indexByKey.remove(key);
        int lastIndex = list.size() - 1;
        if (index != lastIndex) {
            var moved = list.get(lastIndex);
            list.set(index, moved);
            indexByKey.put(moved.section().key(), index);
        }
        list.remove(lastIndex);
    }

    /** Primitive open-addressing long -> int index map with tombstone-free backward-shift deletion. */
    private static final class LongIndexMap {
        private long[] keys = new long[64];
        private int[] values = new int[64]; // stored as index + 1; 0 means empty
        private int size;

        int get(long key) {
            int mask = keys.length - 1;
            int slot = mix(key) & mask;
            while (values[slot] != 0) {
                if (keys[slot] == key) return values[slot] - 1;
                slot = (slot + 1) & mask;
            }
            return -1;
        }

        void put(long key, int index) {
            if ((size + 1) * 2 >= keys.length) rehash();
            int mask = keys.length - 1;
            int slot = mix(key) & mask;
            while (values[slot] != 0) {
                if (keys[slot] == key) {
                    values[slot] = index + 1;
                    return;
                }
                slot = (slot + 1) & mask;
            }
            keys[slot] = key;
            values[slot] = index + 1;
            size++;
        }

        void remove(long key) {
            int mask = keys.length - 1;
            int slot = mix(key) & mask;
            while (values[slot] != 0) {
                if (keys[slot] == key) {
                    int hole = slot;
                    int next = (hole + 1) & mask;
                    while (values[next] != 0) {
                        int home = mix(keys[next]) & mask;
                        if (((hole - home) & mask) < ((next - home) & mask)) {
                            keys[hole] = keys[next];
                            values[hole] = values[next];
                            hole = next;
                        }
                        next = (next + 1) & mask;
                    }
                    values[hole] = 0;
                    size--;
                    return;
                }
                slot = (slot + 1) & mask;
            }
        }

        private void rehash() {
            long[] oldKeys = keys;
            int[] oldValues = values;
            int newLen = oldKeys.length << 1;
            keys = new long[newLen];
            values = new int[newLen];
            int mask = newLen - 1;
            for (int i = 0; i < oldKeys.length; i++) {
                int v = oldValues[i];
                if (v == 0) continue;
                long k = oldKeys[i];
                int slot = mix(k) & mask;
                while (values[slot] != 0) slot = (slot + 1) & mask;
                keys[slot] = k;
                values[slot] = v;
            }
        }

        private static int mix(long key) {
            long h = key ^ (key >>> 33);
            h *= 0xff51afd7ed558ccdL;
            h ^= h >>> 33;
            return (int) h;
        }
    }
}
