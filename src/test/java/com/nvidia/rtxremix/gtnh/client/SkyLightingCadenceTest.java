package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkyLightingCadenceTest {
    @Test
    void privateWorldIdsAreDynamicButOtherDimensionsKeepTheirOwnSky() {
        assertTrue(RemixSession.atmosphereDimension(0, "net.minecraft.world.WorldProviderSurface"));
        assertTrue(RemixSession.atmosphereDimension(1234, "me.eigenraven.personalspace.world.PersonalWorldProvider"));
        assertFalse(RemixSession.atmosphereDimension(1234, "other.WorldProvider"));
        assertFalse(RemixSession.atmosphereDimension(-1, "net.minecraft.world.WorldProviderHell"));
    }

    @Test
    void cloudSliderIncreasesFairWeatherCoverageForBothDomeAndShadows() {
        var option = GraphicsSettings.Option.CLOUD_COVERAGE;
        assertEquals("0", option.validValue("0"));
        assertEquals("100", option.validValue("100"));
        assertTrue(option.local());
        float coverage = Float.parseFloat(option.defaultValue) / 100f;
        var before = new SkyCloudDome.Frame(0, 64, 0, 0, 0, 0, 0.45f);
        var after = new SkyCloudDome.Frame(0, 64, 0, 0, 0, 0, coverage);
        assertTrue(after.weather(1).coverageBias() > before.weather(1).coverageBias());
    }

    @Test
    void twilightUsesFineCadenceWhileHighSunAndDeepNightStayCalm() {
        assertEquals(RemixSession.TWILIGHT_DIRECT_TICKS, RemixSession.directLightInterval(true, 0.0f));
        assertEquals(RemixSession.TWILIGHT_DIRECT_TICKS, RemixSession.directLightInterval(true, 0.05f));
        assertEquals(RemixSession.TWILIGHT_DIRECT_TICKS, RemixSession.directLightInterval(true, -0.07f));
        assertEquals(RemixSession.GOLDEN_HOUR_DIRECT_TICKS, RemixSession.directLightInterval(true, 0.20f));
        assertEquals(RemixSession.DAY_DIRECT_TICKS, RemixSession.directLightInterval(true, 0.45f));
        assertEquals(RemixSession.DAY_DIRECT_TICKS, RemixSession.directLightInterval(true, -0.40f));
        assertEquals(40, RemixSession.directLightInterval(false, 0.05f));

        assertEquals(RemixSession.TWILIGHT_CLEAR_DOME_TICKS, RemixSession.clearDomeInterval(0.03f));
        assertEquals(RemixSession.DAY_CLEAR_DOME_TICKS, RemixSession.clearDomeInterval(0.20f));
        assertEquals(RemixSession.DAY_CLEAR_DOME_TICKS, RemixSession.clearDomeInterval(0.45f));
    }

    @Test
    void skyStepAdvancesMonotonicallyAcrossMidnightAndTimeSetJumps() {
        assertTrue(RemixSession.shouldAdvanceSkyStep(Integer.MIN_VALUE, 1000, 60));
        assertFalse(RemixSession.shouldAdvanceSkyStep(1000, 1059, 60));
        assertTrue(RemixSession.shouldAdvanceSkyStep(1000, 1060, 60));

        // Crossing 24000 -> 0 wraps cleanly.
        assertFalse(RemixSession.shouldAdvanceSkyStep(23950, 9, 60));
        assertTrue(RemixSession.shouldAdvanceSkyStep(23950, 10, 60));

        // Backward /time set triggers an immediate update instead of stalling.
        assertTrue(RemixSession.shouldAdvanceSkyStep(1000, 995, 60));
        assertTrue(RemixSession.shouldAdvanceSkyStep(12000, 0, 60));
    }

    @Test
    void domeGainTransitionsFromNightToDayAndKeepsBaseAtZeroFill() {
        assertEquals(3.5f, RemixSession.atmosphereDomeStrength(-0.3f, 300f), 0.0001f);
        assertEquals(9.75f, RemixSession.atmosphereDomeStrength(-0.075f, 300f), 0.0001f);
        assertEquals(16f, RemixSession.atmosphereDomeStrength(0f, 300f), 0.0001f);
        assertEquals(16f, RemixSession.atmosphereDomeStrength(0.5f, 300f), 0.0001f);
        assertEquals(1.7f, RemixSession.atmosphereDomeStrength(-0.3f, 0f), 0.0001f);
        assertEquals(1.7f, RemixSession.atmosphereDomeStrength(0.3f, 0f), 0.0001f);
    }
}
