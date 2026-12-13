/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Retains a render-thread value for each visible owner identity and stable part slot. */
public final class RetainedEntityPartRegistry<O, V> {
    private static final int DENSE_SLOT_LIMIT = 256;
    private final Map<O, OwnerSlots<V>> owners = new IdentityHashMap<>();
    private final Consumer<? super V> retire;
    private long frame;
    private boolean open;

    public RetainedEntityPartRegistry(Consumer<? super V> retire) {
        this.retire = retire;
    }

    public void beginFrame() {
        if (open) throw new IllegalStateException("Entity capture frame already open");
        frame++;
        open = true;
    }

    public V retain(O owner, int slot, Supplier<? extends V> create) {
        if (!open) throw new IllegalStateException("Entity capture frame is closed");
        var parts = owners.get(owner);
        if (parts == null) {
            parts = new OwnerSlots<>();
            owners.put(owner, parts);
        }
        var entry = parts.getOrCreate(slot, create);
        entry.lastSeen = frame;
        return entry.value;
    }

    public void endFrame() {
        if (!open) throw new IllegalStateException("Entity capture frame is closed");
        open = false;
        retireParts(false);
    }

    public void clear() {
        open = false;
        retireParts(true);
    }

    private void retireParts(boolean all) {
        Throwable failure = null;
        var ownersIt = owners.values().iterator();
        while (ownersIt.hasNext()) {
            var parts = ownersIt.next();
            failure = parts.retireUnused(all, frame, retire, failure);
            if (parts.isEmpty()) ownersIt.remove();
        }
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof LinkageError error) throw error;
    }

    private static final class OwnerSlots<V> {
        private final ArrayList<Entry<V>> dense = new ArrayList<>(4);
        private int denseCount;
        private HashMap<Integer, Entry<V>> sparse;

        Entry<V> getOrCreate(int slot, Supplier<? extends V> create) {
            if (slot >= 0 && slot < DENSE_SLOT_LIMIT) {
                while (dense.size() <= slot) dense.add(null);
                var entry = dense.get(slot);
                if (entry == null) {
                    entry = new Entry<>(create.get());
                    dense.set(slot, entry);
                    denseCount++;
                }
                return entry;
            }
            if (sparse == null) sparse = new HashMap<>(4);
            var entry = sparse.get(slot);
            if (entry == null) {
                entry = new Entry<>(create.get());
                sparse.put(slot, entry);
            }
            return entry;
        }

        Throwable retireUnused(boolean all, long frame, Consumer<? super V> retire, Throwable failure) {
            for (int i = 0, n = dense.size(); i < n; i++) {
                var entry = dense.get(i);
                if (entry == null || (!all && entry.lastSeen == frame)) continue;
                try {
                    retire.accept(entry.value);
                } catch (RuntimeException | LinkageError error) {
                    if (failure == null) failure = error;
                    else if (failure != error) failure.addSuppressed(error);
                    continue;
                }
                dense.set(i, null);
                denseCount--;
            }
            if (sparse != null && !sparse.isEmpty()) {
                var it = sparse.values().iterator();
                while (it.hasNext()) {
                    var entry = it.next();
                    if (!all && entry.lastSeen == frame) continue;
                    try {
                        retire.accept(entry.value);
                    } catch (RuntimeException | LinkageError error) {
                        if (failure == null) failure = error;
                        else if (failure != error) failure.addSuppressed(error);
                        continue;
                    }
                    it.remove();
                }
            }
            return failure;
        }

        boolean isEmpty() {
            return denseCount == 0 && (sparse == null || sparse.isEmpty());
        }
    }

    private static final class Entry<V> {
        private final V value;
        private long lastSeen;

        private Entry(V value) { this.value = value; }
    }
}
