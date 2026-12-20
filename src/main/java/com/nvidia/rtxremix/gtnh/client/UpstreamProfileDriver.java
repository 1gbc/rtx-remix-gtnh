package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.RemixAPI;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Port of NVIDIA upstream {@code ConfLayerDriver}: drives native C API 0.19.0 config
 * option-layers for time-of-day (dawn/day/dusk/night), weather (rain/thunder),
 * underwater volumetrics, volumetric settling, view-distance fade, underground caves,
 * and discovered biome profiles.
 */
final class UpstreamProfileDriver implements AutoCloseable {
    interface Backend {
        long acquire(String path, float priority, float blendThreshold);
        void blend(long handle, float strength, float blendThreshold);
        void release(long handle);

        static Backend of(RemixAPI api) {
            return new Backend() {
                @Override public long acquire(String path, float priority, float blendThreshold) {
                    return api.acquireConfigLayer(path, priority, blendThreshold);
                }
                @Override public void blend(long handle, float strength, float blendThreshold) {
                    api.setConfigLayerBlending(handle, strength, blendThreshold);
                }
                @Override public void release(long handle) {
                    api.releaseConfigLayer(handle);
                }
            };
        }
    }

    record TimeStrengths(float dawn, float day, float dusk, float night) {
        static final TimeStrengths ZERO = new TimeStrengths(0f, 0f, 0f, 0f);
    }

    static final long DAY_LENGTH_TICKS = 24000L;
    static final long DAWN_TO_DAY_END_TICK = 1000L;
    static final long DAY_TO_DUSK_START_TICK = 11000L;
    static final long DUSK_TICK = 12000L;
    static final long DUSK_TO_NIGHT_END_TICK = 13000L;
    static final long NIGHT_TO_DAWN_START_TICK = 23000L;
    static final float SMOOTHING_FACTOR = 2.0f;
    static final float SNAP_EPSILON = 0.001f;
    static final float SEND_EPSILON = 1.0e-4f;
    private static final float MAX_FRAME_DT = 0.25f;
    private static final float SETTLING_HOLD_SECONDS = 0.5f;
    private static final String RESOURCE_ROOT = "/assets/rtxremixgtnh/confs/";
    private static final List<String> BUNDLED_CONFS = List.of(
            "water.conf",
            "view_distance.conf",
            "volumetrics/settling.conf",
            "weather/rain.conf",
            "weather/thunder.conf",
            "time/dawn.conf",
            "time/day.conf",
            "time/dusk.conf",
            "time/night.conf",
            "zones/cave.conf",
            "biomes/plains.conf");

    private static final class LiveLayer {
        final String key;
        final Path file;
        final float priority;
        final float threshold;
        final boolean smoothed;
        long handle;
        float current;
        float lastSent = Float.NaN;

        LiveLayer(String key, Path file, float priority, float threshold, boolean smoothed) {
            this.key = key;
            this.file = file;
            this.priority = priority;
            this.threshold = threshold;
            this.smoothed = smoothed;
        }
    }

    private final Backend backend;
    private final Path confRoot;
    private final Map<String, LiveLayer> layers = new LinkedHashMap<>();
    private final List<String> biomeKeys = new ArrayList<>();
    private boolean acquired;
    private boolean failed;
    private long lastUpdateNanos;
    private float settlingHoldRemaining;
    private float lastRainTarget;
    private float lastThunderTarget;

    UpstreamProfileDriver(RemixAPI api, Path gameDirectory) {
        this(api.isConfigLayersSupported() ? Backend.of(api) : null,
                gameDirectory.resolve("rtx-remix/mods/minecraft-logic/confs"));
    }

    UpstreamProfileDriver(Backend backend, Path confRoot) {
        this.backend = backend;
        this.confRoot = confRoot;
        if (backend == null) this.failed = true;
    }

    boolean active() {
        return acquired && !failed;
    }

    boolean ensureAcquired() {
        if (acquired) return true;
        if (failed) return false;
        try {
            extractMissingBundledConfs(confRoot);
            // UnderwaterLook owns water.conf + setCameraMediumMaterial at priority 20000.
            addLayer("zone.cave", confRoot.resolve("zones/cave.conf"), 11000f, 0.01f, true);
            addLayer("weather.thunder", confRoot.resolve("weather/thunder.conf"), 5500f, 0.01f, false);
            addLayer("weather.rain", confRoot.resolve("weather/rain.conf"), 5000f, 0.01f, false);
            addLayer("time.night", confRoot.resolve("time/night.conf"), 4003f, 0.5f, false);
            addLayer("time.dusk", confRoot.resolve("time/dusk.conf"), 4002f, 0.5f, false);
            addLayer("time.day", confRoot.resolve("time/day.conf"), 4001f, 0.5f, false);
            addLayer("time.dawn", confRoot.resolve("time/dawn.conf"), 4000f, 0.5f, false);
            addLayer("volumetrics.settling", confRoot.resolve("volumetrics/settling.conf"), 3100f, 0.01f, false);
            addLayer("view_distance", confRoot.resolve("view_distance.conf"), 3000f, 0.01f, false);

            Path biomesDir = confRoot.resolve("biomes");
            if (Files.isDirectory(biomesDir)) {
                try (var stream = Files.list(biomesDir)) {
                    stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".conf"))
                            .sorted()
                            .forEach(p -> {
                                String fileName = p.getFileName().toString();
                                String stem = fileName.substring(0, fileName.length() - 5).toLowerCase(Locale.ROOT);
                                String key = "biome." + stem;
                                addLayer(key, p, 6000f, 0.01f, true);
                                biomeKeys.add(key);
                            });
                }
            }

            for (LiveLayer layer : layers.values()) {
                if (!Files.isRegularFile(layer.file)) continue;
                try {
                    layer.handle = backend.acquire(layer.file.toAbsolutePath().toString(), layer.priority, layer.threshold);
                } catch (RuntimeException | LinkageError error) {
                    RemixClient.LOG.warn("Skipping optional RTX config layer {}: {}", layer.key, error.getMessage());
                }
            }
            if (acquiredCount() == 0) {
                throw new IllegalStateException("No RTX config option-layers acquired");
            }
            acquired = true;
            RemixClient.LOG.info("RTX Remix acquired {} upstream config option-layers (time/weather/cave/biomes).",
                    acquiredCount());
            return true;
        } catch (IOException | RuntimeException | LinkageError error) {
            failed = true;
            releaseAll();
            RemixClient.LOG.warn("RTX Remix upstream config option-layers unavailable; falling back to WeatherLook.", error);
            return false;
        }
    }

    private void addLayer(String key, Path file, float priority, float threshold, boolean smoothed) {
        layers.put(key, new LiveLayer(key, file, priority, threshold, smoothed));
    }

    int acquiredCount() {
        int count = 0;
        for (LiveLayer layer : layers.values()) {
            if (layer.handle != 0) count++;
        }
        return count;
    }

    void update(boolean atmospheric, long worldTime, float rainStrength, float thunderStrength,
            boolean underwater, boolean inCave, String biomeKey, int renderDistanceChunks,
            boolean distantHorizonsActive, long nowNanos) {
        if (!ensureAcquired()) return;
        float dt = lastUpdateNanos == 0L ? 0.016f
                : Math.max(0f, Math.min(MAX_FRAME_DT, (nowNanos - lastUpdateNanos) * 1.0e-9f));
        lastUpdateNanos = nowNanos;

        float rain = atmospheric ? UpstreamSkyLights.clamp01(rainStrength) : 0f;
        float thunder = atmospheric ? UpstreamSkyLights.clamp01(thunderStrength) : 0f;
        TimeStrengths time = atmospheric ? timeLayerStrengths(worldTime) : TimeStrengths.ZERO;
        float viewDistStrength = distantHorizonsActive ? 0f : viewDistanceStrength(renderDistanceChunks);
        float caveTarget = atmospheric && !underwater && inCave ? 1.0f : 0.0f;
        String activeBiome = atmospheric && biomeKey != null ? "biome." + biomeKey.toLowerCase(Locale.ROOT) : "";

        boolean moving = Math.abs(rain - lastRainTarget) > SEND_EPSILON
                || Math.abs(thunder - lastThunderTarget) > SEND_EPSILON;
        lastRainTarget = rain;
        lastThunderTarget = thunder;

        try {
            apply("weather.rain", rain, dt);
            apply("weather.thunder", thunder, dt);
            apply("time.dawn", time.dawn(), dt);
            apply("time.day", time.day(), dt);
            apply("time.dusk", time.dusk(), dt);
            apply("time.night", time.night(), dt);
            apply("view_distance", viewDistStrength, dt);
            if (apply("zone.cave", caveTarget, dt)) moving = true;
            for (String key : biomeKeys) {
                if (apply(key, key.equals(activeBiome) ? 1.0f : 0.0f, dt)) moving = true;
            }
            if (moving) {
                settlingHoldRemaining = SETTLING_HOLD_SECONDS;
            } else if (settlingHoldRemaining > 0f) {
                settlingHoldRemaining = Math.max(0f, settlingHoldRemaining - dt);
            }
            apply("volumetrics.settling", settlingHoldRemaining > 0f ? 1.0f : 0.0f, dt);
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            releaseAll();
            RemixClient.LOG.warn("RTX Remix upstream config option-layers failed during update.", error);
        }
    }

    /** Zeroes all dynamic layers when leaving a world (keeps handles acquired for fast re-entry). */
    void clearWorld() {
        if (!acquired || failed) return;
        lastUpdateNanos = 0L;
        settlingHoldRemaining = 0f;
        lastRainTarget = 0f;
        lastThunderTarget = 0f;
        for (LiveLayer layer : layers.values()) {
            layer.current = 0f;
            if (layer.handle != 0 && (Float.isNaN(layer.lastSent) || layer.lastSent != 0f)) {
                try {
                    backend.blend(layer.handle, 0f, layer.threshold);
                    layer.lastSent = 0f;
                } catch (RuntimeException ignored) {}
            }
        }
    }

    private boolean apply(String key, float target, float dt) {
        LiveLayer layer = layers.get(key);
        if (layer == null || layer.handle == 0) return false;
        float next = layer.smoothed ? smoothStep(layer.current, target, dt) : target;
        boolean stillMoving = layer.smoothed && Math.abs(target - next) > SNAP_EPSILON;
        layer.current = next;
        if (Float.isNaN(layer.lastSent) || Math.abs(next - layer.lastSent) > SEND_EPSILON
                || ((next == 0f || next == 1f) && next != layer.lastSent)) {
            backend.blend(layer.handle, next, layer.threshold);
            layer.lastSent = next;
        }
        return stillMoving;
    }

    static float smoothStep(float current, float target, float dtSeconds) {
        float gap = target - current;
        if (Math.abs(gap) <= SNAP_EPSILON) return target;
        float factor = 1.0f - (float) Math.pow(0.5, SMOOTHING_FACTOR * Math.max(0f, dtSeconds));
        float next = current + gap * factor;
        return Math.abs(target - next) <= SNAP_EPSILON ? target : next;
    }

    static float viewDistanceStrength(int renderDistanceChunks) {
        int clamped = Math.max(2, Math.min(32, renderDistanceChunks));
        return (32.0f - clamped) / 30.0f;
    }

    /**
     * Exact port of upstream {@code ConfLayerDriver.timeLayerStrengths(long timeOfDay)}.
     * Holds one full-strength layer in steady windows and cross-fades across 1,000-tick boundaries.
     */
    static TimeStrengths timeLayerStrengths(long timeOfDay) {
        long tick = Math.floorMod(timeOfDay, DAY_LENGTH_TICKS);
        if (tick < DAWN_TO_DAY_END_TICK) {
            float day = smoothstep(tick, 0L, DAWN_TO_DAY_END_TICK);
            return new TimeStrengths(1.0f, day, 0.0f, 0.0f);
        }
        if (tick < DAY_TO_DUSK_START_TICK) {
            return new TimeStrengths(0.0f, 1.0f, 0.0f, 0.0f);
        }
        if (tick < DUSK_TICK) {
            float dusk = smoothstep(tick, DAY_TO_DUSK_START_TICK, DUSK_TICK);
            return new TimeStrengths(0.0f, 1.0f, dusk, 0.0f);
        }
        if (tick < DUSK_TO_NIGHT_END_TICK) {
            float night = smoothstep(tick, DUSK_TICK, DUSK_TO_NIGHT_END_TICK);
            return new TimeStrengths(0.0f, 0.0f, 1.0f, night);
        }
        if (tick < NIGHT_TO_DAWN_START_TICK) {
            return new TimeStrengths(0.0f, 0.0f, 0.0f, 1.0f);
        }
        float transition = smoothstep(tick, NIGHT_TO_DAWN_START_TICK, DAY_LENGTH_TICKS);
        return new TimeStrengths(1.0f, 0.0f, 0.0f, 1.0f - transition);
    }

    private static float smoothstep(long tick, long start, long end) {
        float t = (float) (tick - start) / (float) (end - start);
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3.0f - 2.0f * t);
    }

    static void extractMissingBundledConfs(Path targetRoot) throws IOException {
        for (String rel : BUNDLED_CONFS) {
            Path dest = targetRoot.resolve(rel);
            if (Files.isRegularFile(dest)) continue;
            try (InputStream in = UpstreamProfileDriver.class.getResourceAsStream(RESOURCE_ROOT + rel)) {
                if (in == null) continue;
                Files.createDirectories(dest.getParent());
                Files.copy(in, dest);
            }
        }
    }

    void releaseAll() {
        for (LiveLayer layer : layers.values()) {
            if (layer.handle != 0) {
                try { backend.release(layer.handle); } catch (RuntimeException ignored) {}
                layer.handle = 0;
            }
            layer.current = 0f;
            layer.lastSent = Float.NaN;
        }
        layers.clear();
        biomeKeys.clear();
        acquired = false;
        lastUpdateNanos = 0L;
        settlingHoldRemaining = 0f;
    }

    @Override
    public void close() {
        releaseAll();
    }
}
