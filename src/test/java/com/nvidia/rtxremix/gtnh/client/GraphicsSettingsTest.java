package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class GraphicsSettingsTest {
    @TempDir Path gameDirectory;

    @Test
    void onlyTemporalUpscalersUseReconstructedTerrain() {
        assertTrue(GraphicsSettings.reconstructedColor("1"));
        assertTrue(GraphicsSettings.reconstructedColor("3"));
        assertFalse(GraphicsSettings.reconstructedColor("0"));
        assertFalse(GraphicsSettings.reconstructedColor(null));
        assertFalse(GraphicsSettings.reconstructedColor("unknown"));
    }

    @Test
    void roundTripsDegreesAndPercentagesOnTheSliders() {
        var angle = Option.SUN_SOFTNESS.range();
        assertEquals(53, angle.ticks(Option.SUN_SOFTNESS.defaultValue));
        assertEquals("1.35", angle.value(135));
        assertEquals("1.35°", angle.display(135));
        var saturation = Option.SATURATION.range();
        assertEquals("1.12", saturation.value(112));
        assertEquals("112%", saturation.display(112));
    }

    @Test
    void migratesThePreviousFrameGenerationSetting() throws IOException {
        Path file = gameDirectory.resolve("config/rtxremixgtnh-graphics.properties");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "rtx.dlfg.enable=True\n");
        var settings = new GraphicsSettings(gameDirectory);
        assertEquals("2", settings.values().get(Option.FRAME_GENERATION));
        settings.save(Map.of(Option.FRAME_GENERATION, "3"));
        assertEquals("3", new GraphicsSettings(gameDirectory).values().get(Option.FRAME_GENERATION));
    }

    @Test
    void savesDaytimeShadowFillIndependentlyOfPreset() throws IOException {
        var settings = new GraphicsSettings(gameDirectory);
        assertEquals("300", Option.SKY_FILL.defaultValue);
        assertTrue(Option.SKY_FILL.independentOfPreset());
        assertNull(Option.SKY_FILL.validValue("800"));

        settings.save(Map.of(Option.PRESET, "1", Option.SKY_FILL, "450", Option.SATURATION, "1.2",
                Option.SHADOW_TONE, "2"));
        var reloaded = new GraphicsSettings(gameDirectory).values();
        assertEquals("450", reloaded.get(Option.SKY_FILL));
        assertEquals("1.2", reloaded.get(Option.SATURATION));
        assertEquals("2", reloaded.get(Option.SHADOW_TONE));
        assertTrue(Option.SATURATION.independentOfPreset());
        assertTrue(Option.SHADOW_TONE.independentOfPreset());
        settings.save(Map.of(Option.PRESET, "1"));
        assertNull(new GraphicsSettings(gameDirectory).values().get(Option.SKY_FILL));
    }

    @Test
    void supportsExpandedBounceAndDlssChoicesAndClampsMinimumBounces() throws IOException {
        assertEquals("1", Option.INDIRECT_BOUNCES.validValue("1"));
        assertEquals("2", Option.INDIRECT_BOUNCES.validValue("2"));
        assertEquals("0", Option.DLSS_MODE.validValue("0"));

        assertEquals("384", Option.BLOCK_LIGHT_LIMIT.defaultValue);
        assertEquals("128", Option.BLOCK_LIGHT_LIMIT.validValue("128"));
        assertEquals("768", Option.BLOCK_LIGHT_LIMIT.validValue("768"));
        assertNull(Option.BLOCK_LIGHT_LIMIT.validValue("999"));
        assertTrue(Option.BLOCK_LIGHT_LIMIT.local());
        assertTrue(Option.BLOCK_LIGHT_LIMIT.independentOfPreset());
        assertEquals(GraphicsSettings.Category.LIGHT, Option.BLOCK_LIGHT_LIMIT.category());
        assertTrue(Option.BLOCK_LIGHT_LIMIT.ordinal() < Option.VOLUME_CLOUDS.ordinal(),
                "numeric cycling options must remain before the boolean toggle block");

        assertEquals("1", GraphicsSettings.minIndirectBounces("4", 1));
        assertEquals("1", GraphicsSettings.minIndirectBounces("2", 1));
        assertEquals("1", GraphicsSettings.minIndirectBounces("1", 3));
        assertEquals("0", GraphicsSettings.minIndirectBounces("4", 0));
        assertEquals("3", GraphicsSettings.minIndirectBounces("6", 3));
        assertEquals("1", GraphicsSettings.minIndirectBounces(null, 1));

        var settings = new GraphicsSettings(gameDirectory);
        settings.save(Map.of(Option.INDIRECT_BOUNCES, "2", Option.DLSS_MODE, "0", Option.BLOCK_LIGHT_LIMIT, "256"));
        var reloaded = new GraphicsSettings(gameDirectory).values();
        assertEquals("2", reloaded.get(Option.INDIRECT_BOUNCES));
        assertEquals("0", reloaded.get(Option.DLSS_MODE));
        assertEquals("256", reloaded.get(Option.BLOCK_LIGHT_LIMIT));
    }
}
