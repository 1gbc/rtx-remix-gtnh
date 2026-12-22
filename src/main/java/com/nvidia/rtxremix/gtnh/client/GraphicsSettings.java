package com.nvidia.rtxremix.gtnh.client;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;

final class GraphicsSettings {
    static boolean reconstructedColor(String upscaler) {
        // Both DLSS (including DLAA) and TAA-U jitter the primary rays.
        return "1".equals(upscaler) || "3".equals(upscaler);
    }

    static final String DLFG_ENABLE = "rtx.dlfg.enable";
    static final String DLFG_INTERPOLATED_FRAMES = "rtx.dlfg.maxInterpolatedFrames";
    static final String MIN_INDIRECT_BOUNCES = "rtx.pathMinBounces";

    static String minIndirectBounces(String maxBounces) {
        return minIndirectBounces(maxBounces, Integer.getInteger("rtxremix.gtnh.minIndirectBounces", 1));
    }

    static String minIndirectBounces(String maxBounces, int desiredMin) {
        int max;
        try {
            max = Integer.parseInt(maxBounces);
        } catch (NumberFormatException | NullPointerException ignored) {
            max = 1;
        }
        int clampedMax = Math.max(0, max);
        int clampedMin = Math.max(0, Math.min(clampedMax, desiredMin));
        return Integer.toString(clampedMin);
    }

    static boolean useRayQueryRayGen(String renderer, String override, String preset, String current) {
        if (!"1".equals(preset) || !"0".equals(current)) return false;
        if (override != null) return Boolean.parseBoolean(override);
        return renderer != null && renderer.startsWith("NVIDIA GeForce RTX 5070/");
    }

    enum Option {
        PRESET("rtx.graphicsPreset", "5", "5", "0", "1", "2", "3", "4"),
        UPSCALER("rtx.upscalerType", "1", "1", "3", "0"),
        DLSS_MODE("rtx.qualityDLSS", "4", "4", "3", "2", "1", "0", "5"),
        RECONSTRUCTION("rtx.enableRayReconstruction", "True", "True", "False"),
        RR_MODEL("rtx.rayreconstruction.preset", "0", "0", "4", "5", "6"),
        BRIGHTNESS("rtx.userBrightness.userBrightness", "50"),
        INDIRECT_BOUNCES("rtx.pathMaxBounces", "4", "1", "2", "3", "4", "6", "8"),
        VIVID("rtx.localtonemap.boostLocalContrast", "False", "False", "True"),
        LOW_LIGHT_EV("rtx.autoExposure.evMinValue", "-2.5", "-2.5", "-6"),
        BLOCK_LIGHT_LIMIT("maxBlockLights", "384", "128", "256", "384", "512", "768"),
        FRAME_GENERATION("frameGenerationMultiplier", "0", "0", "2", "3", "4", "5", "6"),
        SKY_FILL("skyFillPercent", "300", "0", "100", "200", "300", "450", "600"),
        SATURATION("rtx.tonemap.saturation", "1.2", "0.9", "1", "1.12", "1.2", "1.3"),
        SHADOW_TONE("rtx.localtonemap.shadows", "1.4"),
        SUN_STRENGTH("sunStrengthPercent", "100"),
        SUN_SOFTNESS("sunAngularDiameter", "0.53"),
        FOG("aerialFogPercent", "100"),
        VOLUME_CLOUDS("volumeClouds", "True", "True", "False"),
        CLOUD_COVERAGE("cloudCoveragePercent", "55"),
        CLOUD_SHADOWS("cloudShadows", "True", "True", "False"),
        REFRACTIVE_WATER("refractiveWater", "True", "True", "False"),
        WATER_ANIMATION("rtx.translucentMaterial.animatedWaterEnable", "True", "True", "False"),
        WATER_WAVES("rtx.translucentMaterial.normalIntensity", "1"),
        WATER_SCATTERING("waterScatteringPercent", "100"),
        NORMAL_STRENGTH("rtx.opaqueMaterial.normalIntensity", "1"),
        ROUGHNESS("rtx.opaqueMaterial.roughnessScale", "1"),
        SOLID_LEAVES("solidDistantLeaves", "True", "True", "False"),
        BLOOM("rtx.bloom.enable", "True", "True", "False");

        final String key;
        final String defaultValue;
        final String[] choices;

        Option(String key, String defaultValue, String... choices) {
            this.key = key;
            this.defaultValue = defaultValue;
            this.choices = choices;
        }

        String validValue(String value) {
            if (value == null) return null;
            var range = range();
            if (range != null) return range.normalize(value);
            for (String choice : choices) if (choice.equalsIgnoreCase(value)) return choice;
            return null;
        }

        String next(String value) { return next(value, 1); }

        String next(String value, int step) {
            for (int i = 0; i < choices.length; i++) {
                if (choices[i].equals(value)) return choices[Math.floorMod(i + step, choices.length)];
            }
            return choices.length == 0 ? defaultValue : choices[0];
        }

        Range range() {
            return switch (this) {
                case BRIGHTNESS -> new Range(0, 100, 0, 0, "");
                case CLOUD_COVERAGE -> new Range(0, 100, 0, 0, "%");
                case SKY_FILL -> new Range(0, 600, 0, 0, "%");
                case SUN_STRENGTH, FOG, WATER_SCATTERING -> new Range(0, 200, 0, 0, "%");
                case SUN_SOFTNESS -> new Range(40, 500, 2, 2, "°");
                case SATURATION -> new Range(50, 160, 2, 0, "%");
                case SHADOW_TONE -> new Range(100, 300, 2, 2, "");
                case WATER_WAVES, NORMAL_STRENGTH, ROUGHNESS -> new Range(0, 200, 2, 0, "%");
                default -> null;
            };
        }

        Category category() {
            return switch (this) {
                case PRESET, UPSCALER, DLSS_MODE, RECONSTRUCTION, RR_MODEL, FRAME_GENERATION, INDIRECT_BOUNCES -> Category.QUALITY;
                case SUN_STRENGTH, SUN_SOFTNESS, SKY_FILL, SHADOW_TONE, LOW_LIGHT_EV, BLOCK_LIGHT_LIMIT -> Category.LIGHT;
                case BRIGHTNESS, VIVID, SATURATION, BLOOM -> Category.COLOR;
                case FOG, VOLUME_CLOUDS, CLOUD_COVERAGE, CLOUD_SHADOWS -> Category.ATMOSPHERE;
                case REFRACTIVE_WATER, WATER_ANIMATION, WATER_WAVES, WATER_SCATTERING -> Category.WATER;
                case NORMAL_STRENGTH, ROUGHNESS, SOLID_LEAVES -> Category.MATERIAL;
            };
        }

        boolean local() {
            return !key.startsWith("rtx.") && this != FRAME_GENERATION;
        }

        boolean independentOfPreset() {
            return switch (this) {
                case UPSCALER, DLSS_MODE, RECONSTRUCTION, RR_MODEL, FRAME_GENERATION, INDIRECT_BOUNCES -> false;
                default -> true;
            };
        }
    }

    enum Category { QUALITY, LIGHT, COLOR, ATMOSPHERE, WATER, MATERIAL }

    record Range(int minimum, int maximum, int valueScale, int displayScale, String suffix) {
        int ticks(String value) { return new BigDecimal(value).movePointRight(valueScale).intValueExact(); }

        String value(int tick) { return decimal(tick, valueScale); }

        String display(int tick) { return decimal(tick, displayScale) + suffix; }

        String normalize(String text) {
            try {
                int tick = ticks(text);
                return tick >= minimum && tick <= maximum ? value(tick) : null;
            } catch (IllegalArgumentException | ArithmeticException ignored) {
                return null;
            }
        }

        private static String decimal(int tick, int scale) {
            return BigDecimal.valueOf(tick, scale).stripTrailingZeros().toPlainString();
        }
    }

    private final Path file;
    private Map<Option, String> values;

    GraphicsSettings(Path gameDirectory) {
        file = gameDirectory.resolve("config/rtxremixgtnh-graphics.properties");
        var loaded = new EnumMap<Option, String>(Option.class);
        if (Files.isRegularFile(file)) {
            var properties = new Properties();
            try (var stream = Files.newInputStream(file)) {
                properties.load(stream);
                for (var option : Option.values()) {
                    String value = properties.getProperty(option.key);
                    if (option == Option.FRAME_GENERATION && value == null) {
                        String legacy = properties.getProperty(DLFG_ENABLE);
                        if ("True".equalsIgnoreCase(legacy)) value = "2";
                        if ("False".equalsIgnoreCase(legacy)) value = "0";
                    }
                    value = option.validValue(value);
                    if (value != null) loaded.put(option, value);
                }
            } catch (IOException | IllegalArgumentException error) {
                RemixClient.LOG.warn("Unable to load RTX Remix graphics settings.", error);
            }
        }
        values = Map.copyOf(loaded);
    }

    Map<Option, String> values() { return values; }

    void save(Map<Option, String> updated) throws IOException {
        if (updated.equals(values)) return;
        Files.createDirectories(file.getParent());
        var properties = new Properties();
        updated.forEach((option, value) -> properties.setProperty(option.key, value));
        Path staging = Files.createTempFile(file.getParent(), "rtxremixgtnh-graphics", ".tmp");
        try {
            try (var stream = Files.newOutputStream(staging)) {
                properties.store(stream, "RTX Remix graphics settings for GTNH");
            }
            try {
                Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING);
            }
            values = Map.copyOf(updated);
        } finally {
            Files.deleteIfExists(staging);
        }
    }
}
