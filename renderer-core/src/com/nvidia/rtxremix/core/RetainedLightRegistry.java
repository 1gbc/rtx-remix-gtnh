package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Associates host sources with stable Remix IDs on the render thread. */
public final class RetainedLightRegistry<K, S> {
    // Keep the native submission order of surviving lights stable across spatial budget changes.
    private final Map<K, Entry<S>> lights = new LinkedHashMap<>();
    private final RemixLightStore store;
    private final Function<S, LightInfo> describe;

    RetainedLightRegistry(RemixLightStore store, Function<S, LightInfo> describe) {
        this.store = store;
        this.describe = describe;
    }

    public void reconcile(Map<K, S> selected) {
        var it = lights.entrySet().iterator();
        while (it.hasNext()) {
            var item = it.next();
            if (!selected.containsKey(item.getKey())) {
                release(item.getValue());
                it.remove();
            }
        }
        selected.forEach(this::update);
    }

    public void update(K key, S state) {
        var light = lights.computeIfAbsent(key, unused -> new Entry<>(store.allocateHash()));
        if (light.asset != null && light.asset.isAlive() && Objects.equals(state, light.state)) return;

        var previous = light.asset;
        // Publish the replacement first so a cleanup failure cannot lose a live light.
        light.asset = store.create(describe.apply(state), light.hash);
        light.state = state;
        if (previous != null) previous.retireAfterReplacement(light.asset);
    }

    public void drawAll() {
        for (var light : lights.values()) {
            if (light.asset != null) light.asset.draw();
        }
    }

    public void draw(K key) {
        var light = lights.get(key);
        if (light != null && light.asset != null) light.asset.draw();
    }

    public void remove(K key) {
        var light = lights.get(key);
        if (light == null) return;
        release(light);
        lights.remove(key);
    }

    public int size() { return lights.size(); }

    void forget() { lights.clear(); }

    private static void release(Entry<?> light) {
        if (light.asset == null) return;
        light.asset.close();
        light.asset = null;
    }

    private static final class Entry<S> {
        private final long hash;
        private RemixLightStore.Light asset;
        private S state;

        private Entry(long hash) { this.hash = hash; }
    }
}
