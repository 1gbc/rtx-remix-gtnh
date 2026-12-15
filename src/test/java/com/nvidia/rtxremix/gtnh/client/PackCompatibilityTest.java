package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackCompatibilityTest {
    @Test
    void acceptsGtnh290Through293KnownPairsAndRejectsUnknownVersionsUnlessOverridden() {
        assertTrue(RemixClient.isCompatiblePack("3.0.42", "2.2.43", false));
        assertTrue(RemixClient.isCompatiblePack("3.1.0", "2.2.46", false));
        assertTrue(RemixClient.isCompatiblePack("3.0.42", null, false));
        assertTrue(RemixClient.isCompatiblePack("3.1.0", null, false));
        assertFalse(RemixClient.isCompatiblePack(null, "2.2.46", false));
        assertFalse(RemixClient.isCompatiblePack("3.1.0", "2.2.99", false));
        assertFalse(RemixClient.isCompatiblePack("3.9.0", "2.2.46", false));
        assertTrue(RemixClient.isCompatiblePack("3.9.0", "2.2.99", true));
    }

    @Test
    void booleanPropertyDefaultsTrueWhenUnsetAndHonorsExplicitFalse() {
        String key = "rtxremix.gtnh.test.defaultTrueFlag";
        System.clearProperty(key);
        try {
            assertTrue(RemixClient.booleanProperty(key, true));
            assertFalse(RemixClient.booleanProperty(key, false));
            System.setProperty(key, "false");
            assertFalse(RemixClient.booleanProperty(key, true));
            System.setProperty(key, "true");
            assertTrue(RemixClient.booleanProperty(key, false));
        } finally {
            System.clearProperty(key);
        }
    }

    @Test
    void nativePresentDefaultsOnWhenHookAndBorderlessAreReadyAndRespectsExplicitOff() {
        assertTrue(RemixSession.shouldRequestNativePresent(null));
        assertTrue(RemixSession.shouldRequestNativePresent(""));
        assertTrue(RemixSession.shouldRequestNativePresent("true"));
        assertFalse(RemixSession.shouldRequestNativePresent("false"));

        assertTrue(RemixSession.shouldUseNativePresent(null, true, true));
        assertFalse(RemixSession.shouldUseNativePresent(null, true, false));
        assertFalse(RemixSession.shouldUseNativePresent(null, false, true));
        assertFalse(RemixSession.shouldUseNativePresent("false", true, true));
        assertTrue(RemixSession.shouldUseNativePresent("true", true, true));
    }

    @Test
    void resolvesAngelica2243And2246WeatherInstancingLayoutsAtRuntime() {
        var legacy = RemixWeather.InstancedWeatherLayout.resolve(LegacyAttribs.class, LegacyParams.class);
        assertEquals(48, legacy.stride);
        assertEquals(-1, legacy.locColor);
        assertEquals(-1, legacy.locLayer);
        assertEquals(1.5f, legacy.read(legacy.param2X));
        assertEquals(2.5f, legacy.read(legacy.param2Y));
        assertEquals(0.8f, legacy.read(legacy.rainStrength));
        assertEquals(0f, legacy.read(legacy.param2W));
        assertEquals(0f, legacy.read(legacy.param3X));

        var modern = RemixWeather.InstancedWeatherLayout.resolve(ModernAttribs.class, ModernParams.class);
        assertEquals(80, modern.stride);
        assertEquals(11, modern.locColor);
        assertEquals(48, modern.offsetColor);
        assertEquals(12, modern.locLayer);
        assertEquals(64, modern.offsetLayer);
        assertEquals(120f, modern.read(modern.param2X));
        assertEquals(240f, modern.read(modern.param2Y));
        assertEquals(0.75f, modern.read(modern.rainStrength));
        assertEquals(33.5f, modern.read(modern.param2W));
        assertEquals(0.1f, modern.read(modern.param3X));
    }

    public static final class LegacyAttribs {
        public static final int LOC_COLUMN_SPAN = 4;
        public static final int LOC_JITTER = 5;
        public static final int LOC_PARAMS = 6;
        public static final int OFFSET_COLUMN_SPAN = 0;
        public static final int OFFSET_JITTER = 16;
        public static final int OFFSET_PARAMS = 32;
        public static final int STRIDE = 48;
    }

    public static final class LegacyParams {
        public static float translateX = 1f, translateY = 2f, translateZ = 3f, invRadius = 0.2f;
        public static float cameraFracX = 0.1f, cameraFracZ = 0.2f, partialTicks = 0.5f, age = 12f;
        public static float rainScroll = 1.5f, snowScroll = 2.5f, rainStrength = 0.8f;
    }

    public static final class ModernAttribs {
        public static final int LOC_COLUMN_SPAN = 4;
        public static final int LOC_JITTER = 5;
        public static final int LOC_PARAMS = 6;
        public static final int LOC_COLOR = 11;
        public static final int LOC_LAYER = 12;
        public static final int OFFSET_COLUMN_SPAN = 0;
        public static final int OFFSET_JITTER = 16;
        public static final int OFFSET_PARAMS = 32;
        public static final int OFFSET_COLOR = 48;
        public static final int OFFSET_LAYER = 64;
        public static final int STRIDE = 80;
    }

    public static final class ModernParams {
        public static float translateX = 1f, translateY = 2f, translateZ = 3f, invRadius = 0.2f;
        public static float cameraFracX = 0.1f, cameraFracZ = 0.2f, partialTicks = 0.5f, age = 12f;
        public static float vanillaTick = 120f, providerTick = 240f, rainStrength = 0.75f;
        public static float providerAge = 33.5f, providerInvRadius = 0.1f;
    }
}
