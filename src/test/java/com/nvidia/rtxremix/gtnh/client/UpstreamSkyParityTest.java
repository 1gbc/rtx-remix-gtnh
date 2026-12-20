package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.FakeRendererScene;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class UpstreamSkyParityTest {
    @Test
    void nativeMoonAndSunQuadsInitializeEveryByteIncludingAtlasBounds() {
        assertEquals(64, HardcodedVertex.STRIDE);
        var data = ByteBuffer.allocateDirect(4 * 64).order(ByteOrder.nativeOrder());
        for (int phase = -1; phase < 8; phase++) {
            float minU = phase < 0 ? 0 : phase % 4 * 0.25f;
            float maxU = phase < 0 ? 1 : minU + 0.25f;
            float minV = phase < 0 ? 0 : phase / 4 * 0.5f;
            float maxV = phase < 0 ? 1 : minV + 0.5f;
            poison(data);
            SkyCelestials.writeQuadVertices(data, minU, minV, maxU, maxV);
            assertEquals(256, data.remaining());
            checkVertex(data, -1, -1, 0, minU, maxV);
            checkVertex(data, 1, -1, 0, maxU, maxV);
            checkVertex(data, 1, 1, 0, maxU, minV);
            checkVertex(data, -1, 1, 0, minU, minV);
            assertFalse(data.hasRemaining());
        }
    }

    @Test
    void nativeStarVerticesFollowTheAbiThroughTheLastCorner() {
        var stars = SkyCelestials.buildVanillaStarPositions();
        var data = ByteBuffer.allocateDirect(stars.length / 3 * 64).order(ByteOrder.nativeOrder());
        poison(data);
        SkyCelestials.writeStarVertices(data, stars);
        assertEquals(data.capacity(), data.remaining());
        for (int i = 0; i < stars.length; i += 3) {
            checkVertex(data, stars[i], stars[i + 1], stars[i + 2], 0, 0);
        }
        assertFalse(data.hasRemaining());
        assertThrows(IllegalArgumentException.class, () -> SkyCelestials.writeStarVertices(data, new float[9]));
    }

    private static void poison(ByteBuffer data) {
        data.clear();
        while (data.hasRemaining()) data.putInt(0xCDCDCDCD);
        data.clear();
    }

    private static void checkVertex(ByteBuffer data, float x, float y, float z, float u, float v) {
        assertEquals(x, data.getFloat());
        assertEquals(y, data.getFloat());
        assertEquals(z, data.getFloat());
        assertEquals(0f, data.getFloat());
        assertEquals(0f, data.getFloat());
        assertEquals(-1f, data.getFloat());
        assertEquals(u, data.getFloat());
        assertEquals(v, data.getFloat());
        assertEquals(0xFFFFFFFF, data.getInt());
        for (int i = 0; i < 7; i++) assertEquals(0, data.getInt());
    }

    @Test
    void rainRetainsTheSceneTextureUntilTheLastLightIsRemoved(@TempDir Path game) throws Exception {
        var fixture = new FakeRendererScene(true);
        var scene = fixture.scene;
        var lights = scene.skyLights().<String, LightInfo>registry(info -> info);
        Path dds = game.resolve(OvercastDome.RELATIVE_PATH);
        Files.createDirectories(dds.getParent());
        Files.createFile(dds);
        try (var dome = new OvercastDome(scene.textures(), game)) {
            assertNull(dome.prepare(0f, 0f));
            assertTrue(fixture.liveTextures.isEmpty());
            var rain = dome.prepare(0.5f, 1f);
            long texture = rain.domeExt.colorTexture;
            assertTrue(fixture.liveTextures.contains(texture));
            lights.update("overcast", rain);
            assertNull(dome.prepare(0.5f, 1f));
            var storm = dome.prepare(1f, 2f);
            assertEquals(texture, storm.domeExt.colorTexture);
            lights.update("overcast", storm);
            assertThrows(IllegalStateException.class, () -> scene.textures().destroy(texture));
            assertNull(dome.prepare(0f, 0f));
            assertFalse(dome.active());
            lights.remove("overcast");
            lights.update("overcast", dome.prepare(1f, 2f));
            lights.remove("overcast");
            assertEquals(1, fixture.liveTextures.size());
        }
        assertTrue(fixture.liveTextures.isEmpty());
    }

    @Test
    void absentDdsUsesTheWeatherFallbackWithoutCreatingATexture(@TempDir Path game) {
        var fixture = new FakeRendererScene(true);
        try (var dome = new OvercastDome(fixture.scene.textures(), game)) {
            assertFalse(dome.isAvailable());
            assertNull(dome.prepare(1f, 2f));
            assertFalse(dome.active());
            assertTrue(fixture.liveTextures.isEmpty());
        }
    }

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
    void atmosphereScatteringScaleMatchesUpstreamDay16Night70Curve() {
        assertEquals(16.0f, UpstreamSkyLights.atmosphereScatteringScale(0.5f), 1e-5f);
        assertEquals(16.0f, UpstreamSkyLights.atmosphereScatteringScale(0.05f), 1e-5f);
        assertEquals(43.0f, UpstreamSkyLights.atmosphereScatteringScale(-0.05f), 1e-4f);
        assertEquals(70.0f, UpstreamSkyLights.atmosphereScatteringScale(-0.15f), 1e-5f);
        assertEquals(70.0f, UpstreamSkyLights.atmosphereScatteringScale(-0.5f), 1e-5f);

        assertEquals(1.0f / 16.0f, SkyAtmosphere.displayToneScale(0.5f), 1e-5f);
        assertEquals(1.0f, SkyAtmosphere.displayToneScale(-0.5f), 1e-5f);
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
