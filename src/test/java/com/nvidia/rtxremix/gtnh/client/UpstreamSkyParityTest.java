package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.Transform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class UpstreamSkyParityTest {

    @Test
    void dualSunMoonEvaluationMatchesUpstreamNoonMidnightAndWeather() {
        var noon = UpstreamSkyLights.evaluate(0.0f, true, 0f, 0f, 1.0f);
        assertEquals(30.0f, noon.sunSourceLuminance(), 1e-5f);
        assertEquals(0.06f, noon.moonSourceLuminance(), 1e-5f);
        assertEquals((float) Math.cos(Math.toRadians(30.0)), noon.sunY(), 1e-5f);
        assertTrue(noon.hasSunDirect());
        assertFalse(noon.hasMoonDirect());
        assertTrue(noon.sunR() > 20f && noon.sunB() < noon.sunR());
        assertEquals(0f, noon.weatherOpacity(), 1e-6f);

        var midnight = UpstreamSkyLights.evaluate(0.5f, true, 0f, 0f, 1.0f);
        assertFalse(midnight.hasSunDirect());
        assertTrue(midnight.hasMoonDirect());
        assertTrue(midnight.moonB() > 0.01f);

        var rainNoon = UpstreamSkyLights.evaluate(0.0f, true, 1.0f, 0f, 1.0f);
        assertEquals(1.0f, rainNoon.weatherOpacity(), 1e-5f);
        assertTrue(rainNoon.weatherIntensity() > 1.0f);
        assertTrue(rainNoon.sunR() < noon.sunR() * 0.01f);

        var stormMidnight = UpstreamSkyLights.evaluate(0.5f, true, 1.0f, 1.0f, 1.0f);
        assertEquals(1.0f, stormMidnight.weatherOpacity(), 1e-5f);
        assertTrue(stormMidnight.moonB() > 0f);
    }

    @Test
    void celestialStarsAndBillboardsMatchUpstreamGeometry() {
        float[] stars = SkyCelestials.buildVanillaStarPositions();
        assertTrue(stars.length > 4000);
        assertEquals(0, stars.length % 12);

        assertEquals(0.0f, SkyCelestials.celestialBodyOpacity(-0.2f), 1e-6f);
        assertEquals(1.0f, SkyCelestials.celestialBodyOpacity(0.05f), 1e-6f);
        float horizon = SkyCelestials.celestialBodyOpacity(-0.035f);
        assertTrue(horizon > 0.0f && horizon < 1.0f);

        var t = new Transform();
        SkyCelestials.updateCelestialTransform(t, 10f, 70f, -20f, 0f, 1f, 0f, 30f);
        assertEquals(10f, t.matrix[3], 1e-4f);
        assertEquals(170f, t.matrix[7], 1e-4f);
        assertEquals(-20f, t.matrix[11], 1e-4f);

        SkyCelestials.updateStarTransform(t, 10f, 70f, -20f, 0.5f);
        assertEquals(10f, t.matrix[3], 1e-4f);
        assertEquals(70f, t.matrix[7], 1e-4f);
        assertEquals(-20f, t.matrix[11], 1e-4f);
    }

    @Test
    void overcastDomeLightSetsAlphaBlendAndOpacity() {
        var info = OvercastDome.buildOvercastLight(42L, 0.75f, 1.25f);
        assertNotNull(info.domeExt);
        assertEquals(42L, info.domeExt.colorTexture);
        assertEquals(0.75f, info.domeExt.opacity, 1e-6f);
        assertEquals(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA, info.domeExt.blendType);
        assertEquals(1.25f, info.radiance.x, 1e-6f);
    }

    @Test
    void upstreamProfileTimeCurvesMatchConfLayerDriverWindows() {
        var dawnMid = UpstreamProfileDriver.timeLayerStrengths(500L);
        assertEquals(1.0f, dawnMid.dawn(), 1e-6f);
        assertEquals(0.5f, dawnMid.day(), 1e-6f);
        assertEquals(0.0f, dawnMid.dusk(), 1e-6f);
        assertEquals(0.0f, dawnMid.night(), 1e-6f);

        var dayHold = UpstreamProfileDriver.timeLayerStrengths(6000L);
        assertEquals(0.0f, dayHold.dawn(), 1e-6f);
        assertEquals(1.0f, dayHold.day(), 1e-6f);
        assertEquals(0.0f, dayHold.dusk(), 1e-6f);
        assertEquals(0.0f, dayHold.night(), 1e-6f);

        var duskMid = UpstreamProfileDriver.timeLayerStrengths(11500L);
        assertEquals(1.0f, duskMid.day(), 1e-6f);
        assertEquals(0.5f, duskMid.dusk(), 1e-6f);

        var nightHold = UpstreamProfileDriver.timeLayerStrengths(18000L);
        assertEquals(0.0f, nightHold.dusk(), 1e-6f);
        assertEquals(1.0f, nightHold.night(), 1e-6f);

        var preDawn = UpstreamProfileDriver.timeLayerStrengths(23500L);
        assertEquals(1.0f, preDawn.dawn(), 1e-6f);
        assertEquals(0.5f, preDawn.night(), 1e-6f);
    }

    @Test
    void upstreamProfileDriverExtractsConfsDrivesLayersAndReleasesCleanly(@TempDir Path tempDir) {
        Map<Long, String> acquiredPaths = new HashMap<>();
        Map<String, Float> blended = new HashMap<>();
        long[] nextHandle = {1L};
        var backend = new UpstreamProfileDriver.Backend() {
            @Override public long acquire(String path, float priority, float blendThreshold) {
                long h = nextHandle[0]++;
                acquiredPaths.put(h, Path.of(path).getFileName().toString());
                return h;
            }
            @Override public void blend(long handle, float strength, float blendThreshold) {
                blended.put(acquiredPaths.get(handle), strength);
            }
            @Override public void release(long handle) {
                acquiredPaths.remove(handle);
            }
        };

        Path confRoot = tempDir.resolve("confs");
        try (var driver = new UpstreamProfileDriver(backend, confRoot)) {
            assertTrue(driver.ensureAcquired());
            assertTrue(Files.isRegularFile(confRoot.resolve("time/night.conf")));
            assertTrue(Files.isRegularFile(confRoot.resolve("zones/cave.conf")));
            assertTrue(driver.acquiredCount() >= 9);

            driver.update(true, 18000L, 0.5f, 0.25f, false, true, "plains", 12, false, 1_000_000_000L);
            assertEquals(1.0f, blended.get("night.conf"), 1e-5f);
            assertEquals(0.5f, blended.get("rain.conf"), 1e-5f);
            assertEquals(0.25f, blended.get("thunder.conf"), 1e-5f);
            assertTrue(blended.get("cave.conf") > 0f);
            assertEquals(1.0f, blended.get("settling.conf"), 1e-5f);
            assertTrue(blended.get("view_distance.conf") > 0f);

            // When Distant Horizons is active, automatic view_distance fade stays at 0.
            driver.update(true, 6000L, 0f, 0f, false, false, "plains", 12, true, 1_100_000_000L);
            assertEquals(0.0f, blended.get("view_distance.conf"), 1e-5f);
            assertEquals(1.0f, blended.get("day.conf"), 1e-5f);
            assertEquals(0.0f, blended.get("night.conf"), 1e-5f);

            driver.clearWorld();
            assertEquals(0.0f, blended.get("day.conf"), 1e-5f);
        }
        assertTrue(acquiredPaths.isEmpty());
    }
}
